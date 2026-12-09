# Melody Cloud

自建音乐云盘的服务端、Android 客户端补丁层和 Windows 桌面客户端。手机上的本地曲库可以增量备份到自己的服务器，多端同步收藏与歌单；服务端只依赖 Python、SQLite 和 nginx，单机即可跑起来。

> Server side of a personal music cloud: upload, stream, playlists, multi-device sync, card-key quotas and APK auto-update. FastAPI + SQLite + nginx, no external services. Ships with an Android patch layer and an Electron desktop client.

## 特性

| 模块 | 说明 |
| --- | --- |
| 账号 | 注册（开放 / 邀请码 / 关闭）、登录、改密、会话管理，scrypt 口令哈希，HttpOnly Cookie |
| 曲库 | 分片上传（256 KB）、sha256 去重、Range 流式播放、封面与 CC 字幕（srt / ass / ssa / vtt）旁挂 |
| MV | 视频容器单独校验、上传携带来源标记、手机端抽帧上传封面、字幕与视频同 id 存放 |
| 歌单与收藏 | 多端增量同步，删除用墓碑（tombstone）传播，不怕离线设备复活旧数据 |
| 卡密 | 批量生成、批次筛选、叠加 / 覆盖两种兑换方式、激活后开始计时、销毁审计、CSV 导出 |
| 配额 | 免费 16 MiB；到期且超额时降为只读，7 天宽限期后自动清理账号 |
| 分发 | 内置更新源（版本号 / sha256 / 强制更新）、APK 下载限流、浏览器直接下载的落地页 |
| 桌面端 | Windows 10/11（32/64 位，兼容 Win7 SP1），安装包 + 应用内更新提示，流式播放、拖拽上传、下载落盘、卡密与管理后台 |
| 运营 | 公告弹窗、管理员后台、审计日志、在线备份友好的 SQLite WAL 模式 |

## 架构

```mermaid
flowchart LR
    A[Android 客户端] -->|HTTPS| B[nginx]
    W[Windows 客户端] -->|HTTPS| B
    B -->|/api/| C[FastAPI / uvicorn :8000]
    B -->|静态页面| D[web/]
    C --> E[(SQLite WAL)]
    C --> F[data/files 音频]
    C --> G[data/subs 字幕]
    C --> H[data/covers 封面]
    C --> I[data/apk 安装包]
```

- **服务端**：Python 3.11 + FastAPI，单进程 uvicorn，SQLite 打开 WAL，`BEGIN IMMEDIATE` 处理写竞争，无需 Redis 或消息队列。
- **反向代理**：nginx 终止 TLS、限流（API 40 r/s，登录 8 r/min）、限制连接数，并把上传请求直接透传给后端（`proxy_request_buffering off`）。
- **客户端**：在原播放器上叠加的 Java 补丁层，自绘 Material 3 组件，不依赖 AppCompat。

## 快速开始

```bash
# 1. 系统依赖
apt install -y python3-venv nginx sqlite3

# 2. 部署目录
install -d -o melody -g melody /opt/melody-cloud/{app,web,data,scripts}

# 3. 代码与虚拟环境
cp -r server/app server/web server/scripts /opt/melody-cloud/
python3 -m venv /opt/melody-cloud/venv
/opt/melody-cloud/venv/bin/pip install -r server/requirements.txt

# 4. 配置与启动
install -m 600 server/deploy/melody-cloud.env.example /etc/melody-cloud.env
install -m 644 server/deploy/melody-cloud.service /etc/systemd/system/
systemctl daemon-reload && systemctl enable --now melody-cloud
curl -s http://127.0.0.1:8000/api/health
```

首次启动会自动建表（管理员需要注册后手动提升，见部署文档第 8 节）。完整的域名、证书、nginx、备份与升级步骤见 **[docs/DEPLOY.md](docs/DEPLOY.md)**。

## 目录结构

```
server/
  app/
    main.py        # 路由与业务逻辑（认证、曲库、同步、卡密、分发）
    db.py          # 连接、schema、在线迁移、审计
    config.py      # 全部配置来自环境变量
    security.py    # scrypt、令牌、限时的口令校验
  web/             # 登录页与下载落地页（CSP 要求脚本样式外置）
  scripts/         # publish_release.py：把 APK 推进更新源
  deploy/          # systemd unit、nginx 站点、snippets、env 示例
android/
  src/app/         # 客户端补丁层源码（云同步、卡密、更新、自绘 UI）
  build/           # 构建与发布脚本
desktop/
  main.js          # 主进程：窗口、鉴权头注入、保存对话框、更新下载
  preload.js       # contextBridge 最小接口
  installer.nsi    # NSIS 安装脚本（安装 / 覆盖升级 / 卸载）
  ui/              # 单页界面：登录、曲库、播放器、上传、卡密、管理
  build.sh         # 组装运行时并产出 Melody-Setup-<ver>.exe
docs/
  DEPLOY.md        # 从一台空机器到可用的完整过程
  API.md           # 接口清单
  ARCHITECTURE.md  # 数据模型与关键机制
```

## 关键设计

**配额与到期**。每张卡密带 `quota_bytes`、`valid_days` 和 `mode`。兑换时容量按 `mode` 叠加或覆盖，时长在**兑换那一刻**才开始计时——卡密放在仓库里不会自己过期。到期后超额账号进入只读：列表和播放元数据照常返回，上传和下载返回 `403 quota_locked`，删除始终允许；连续 7 天仍未降到额度内，后台线程会清理账号、文件与目录，并写一条 `account_purge` 审计。

**去重与幂等**。上传先算 sha256，服务端命中已有文件时直接返回 `duplicate` 和既有 track id，不重复占空间；客户端在选歌阶段按 `(size, ext)` 先标出「已在云端」，批内再合并一次。

**同步**。收藏和歌单用 `(user_id, item_id)` 作为键，写入带 `updated_at`，删除写墓碑而不是物理删除，客户端按 `since` 拉增量，避免离线设备把已删条目推回来。

**下载限流**。`/api/app/download/{version}` 按 IP 计数（默认 8 次/小时、24 次/天），`/api/app/download/info` 只读查询不计数；`/api/app/download/latest` 在限流时重定向到 `/download/?wait=N`，落地页据此显示倒计时。

## 接口

全部接口见 **[docs/API.md](docs/API.md)**。鉴权是 `Authorization: Bearer <token>` 或登录时下发的 `mc_session` Cookie；除 `/api/health`、`/api/auth/*`、`/api/app/*` 外都需要登录。

## 客户端

`android/` 只包含补丁层的 Java 源码，不含原始 APK、反编译资源、第三方库和签名密钥。要产出可安装的包，需要自备基础 APK 并用 apktool 解包到 `base14/`，再按 [android/README.md](android/README.md) 的说明补齐 `build/stub` 与 `tools/`。

`desktop/` 是可以在 Windows 上直接运行的客户端，Electron 22.3.27 + 纯 HTML 界面。选这个版本是因为它是最后一个支持 Windows 7、同时仍提供 32 位构建的 Electron；Win10/Win11 的 x86 与 x64 都能跑。`bash desktop/build.sh` 会下载运行时、组装应用并调 `makensis` 产出 `Melody-Setup-<version>.exe`：带开始菜单与卸载项，覆盖安装会保留登录状态。客户端自带更新提示——启动后检查 `/api/desktop/update`，有新版本时顶栏出现入口，下载校验 sha256 后拉起安装向导，不静默安装。细节见 [desktop/README.md](desktop/README.md)。

## 安全

- 口令使用 scrypt（N=16384, r=8, p=1），登录失败有固定耗时，避免时序侧信道。
- 会话令牌只存哈希，Cookie 带 `HttpOnly` + `SameSite=Lax`，可随时在「会话」里踢掉其它设备。
- 所有 SQL 走参数绑定；文件名、扩展名、magic bytes 三重校验；上传先写临时文件再原子 rename。
- nginx 侧关闭 `server_tokens`，统一 HSTS / CSP / `X-Frame-Options` 等响应头，对常见扫描路径直接 `444`。
- 审计表记录登录、上传、删除、卡密生成与销毁、账号清理等操作，保留最近 5000 条。

> 仓库里没有任何生产环境的域名、IP、密钥或数据库。部署时请自行生成签名密钥与 TLS 证书，不要把 `data/`、`jks/`、`/etc/melody-cloud.env` 提交到版本库。

## License

[MIT](LICENSE) © zengsiyuan

客户端补丁层仅用于个人自用设备的备份与同步，请确保你拥有所备份音乐、MV 的合法使用权。
