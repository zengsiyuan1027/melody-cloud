# 设计说明

服务端只有一个进程，所有状态都在 SQLite 和一个文件目录里。这份文档记录几个不那么直观的决定，方便二次开发时知道「为什么是这样」。

## 进程模型

```
nginx :443
 ├─ 静态文件  /opt/melody-cloud/web
 └─ /api/*  →  127.0.0.1:8000  uvicorn（workers=1）
                  ├─ FastAPI 路由
                  ├─ SQLite（WAL，写用 BEGIN IMMEDIATE）
                  └─ data/{files,subs,covers,apk,tmp}
```

单 worker 是刻意的：写竞争交给 SQLite 的写锁，进程内限流计数器（注册、上传、检查更新）也不需要共享存储。代价是不能横向扩容——对个人/小团队的曲库来说这个取舍是划算的。

systemd unit 开了 `ProtectSystem=strict` + `ReadWritePaths=/opt/melody-cloud/data`，进程只能写数据目录，代码目录只读。

## 数据模型

| 表 | 作用 |
| --- | --- |
| `users` | 账号、`quota_bytes`、`used_bytes`、`quota_expires_at`（0 = 永久） |
| `sessions` | 令牌哈希（不是明文）、到期时间、IP |
| `tracks` | 曲目元数据，文件落在 `data/files/<id>.<ext>` |
| `playlists` / `playlist_items` | 服务端歌单 |
| `user_favorites` | 收藏，带 `deleted` 墓碑 |
| `sync_playlists` / `sync_playlist_items` | 客户端歌单的镜像，用于多端合并 |
| `cards` | 卡密：容量、`valid_days`、`mode`、`revoked`、`batch_id` |
| `card_events` | 每张卡的完整生命周期（生成、兑换、延期、销毁） |
| `releases` | APK 版本、sha256、更新说明、`hidden` |
| `update_downloads` | 下载计数（按 IP + 时间窗） |
| `unlimited_ips` | 免限流白名单 |
| `announcements` | 公告 |
| `audit` | 操作审计，保留最近 5000 条 |

**迁移**：`db.init()` 每次启动都跑一遍 `PRAGMA table_info`，缺列就 `ALTER TABLE`，随后补索引。历史数据的一次性换算也在这里（例如卡密从「生成即到期」改成「兑换后计时」时，把 `expires_at-created_at` 折算成天数再清零 `expires_at`）。所以升级只需要换代码 + 重启。

## 上传

```
客户端            服务端
  │  sha256 预检（本地库）
  ├── POST /api/tracks ─────────────▶ 1. 限流
  │   multipart, 256 KB 分片          2. 配额检查（到期 + 超额 → 403）
  │                                   3. 扩展名 + magic bytes
  │                                   4. 流式写 data/tmp/<rand>
  │                                   5. sha256 命中 → 删除临时文件，返回 duplicate
  │                                   6. rename 到 data/files/<id>.<ext>
  │                                   7. used_bytes += size
  ◀── {id, duplicate} ────────────────┘
```

几个细节：

- **先写临时文件再 rename**，进程被杀不会留下半个文件；启动时清理 6 小时前的 `tmp` 残留。
- **sha256 在服务端重算**，不信任客户端声明；命中已有文件时直接返回旧 `id`，所以重复上传是幂等的。
- **`source` 必填**。老版本客户端不带这个字段会被 403 拒绝，因为它们的后台扫描可能把相册视频也传上来。
- **字幕和封面单独存**（`data/subs/<track id>.<ext>`、`data/covers/<track id>.<ext>`），不计入配额，一部剧的字幕也就几百 KB。
- 视频不走转码：服务器没有 ffmpeg，封面由手机端抽帧上传。

## 配额与到期

```
free   = MC_USER_QUOTA                    # 16 MiB
paid   = max(0, quota_bytes - free)
expired= quota_expires_at > 0 && now >= quota_expires_at
over   = expired && used_bytes > free
```

- 到期前：`quota_bytes` 就是可用上限，超额返回 413。
- 到期后且 `used > free`：进入只读。列表、播放元数据、歌单、删除照常；上传、流式下载、字幕、封面全部 `403 quota_locked`，响应里带一个 `cloud` 块，客户端据此渲染「已超额，请兑换或删除」的状态卡。
- 到期后且 `used <= free`：降级为免费用户继续用，只是不能再涨。
- 连续 7 天仍 `over`：`purge_lapsed_accounts()` 删账号、曲目、磁盘文件，写一条 `account_purge` 审计。这个线程每 30 分钟跑一次，启动时补跑一次。

这样设计的目的是：不让「到期」直接变成「数据消失」，但也不能让免费额度被无限期占用。

## 卡密

卡密本身是随机串（去掉 `0/O/1/I` 的 32 字母表），真正防止被枚举的是**传输层加密**：

```
客户端：base64(RSA-OAEP-SHA256("CODE|timestamp|nonce"))
服务端：私钥解密 → 校验 |now-ts| ≤ 300s → 查库
```

公钥通过 `/api/app/pubkey` 公开，只用于加密。卡密在数据库里是明文（管理员要能导出、复制），但接口从不返回未兑换的完整卡密给普通用户。

兑换时：

- `mode=add`：`quota_bytes = min(before + card, 128 GiB)`，时长在当前到期时间上累加（已过期则从 now 起算）。
- `mode=set`：直接替换容量；时长从 now 起算。
- 永久账号（`quota_expires_at=0` 且 `paid>0`）不会被一张限时卡降级成限时账号。
- 兑换用 `UPDATE ... WHERE used_by IS NULL` 的 `rowcount` 做乐观锁，两个人同时提交只有一个人成功。

销毁是软删除：`revoked=1` + `revoked_at`，`card_events` 记录销毁前状态。列表的 `status=all` 只查 `revoked=0`，所以「全部」里看不到已销毁的卡，但「已销毁」分类仍可追溯。

## 多端同步

收藏和歌单都不是「整表覆盖」，而是**按条合并 + 墓碑**：

- 每条记录有 `updated_at`，删除写 `deleted=1` 而不是 `DELETE`。
- 客户端带 `since` 拉增量，服务端返回 `since` 之后变化的记录（含墓碑），客户端据此删除本地条目。
- 客户端推送时带 `{add:[], remove:[]}`，服务端按主键 upsert，冲突以服务端时间戳较新的为准。

这样离线设备重新上线时不会把已经删掉的歌单「复活」。

## 更新分发

- `releases.version_code` 唯一，`hidden=1` 的版本可下载但不进 `/api/app/update`，用于自测包。
- 发布脚本和服务端接口共用同一套规则：zip 头校验、大小上限、流式 sha256、保留最近 `KEEP_RELEASES` 个可见版本。
- 下载限流按 IP 计数（8/小时、24/天），`Range` 请求只在第一次计一次；`/api/app/download/info` 是只读的，页面可以放心轮询。
- `/api/app/download/latest` 永远 302 到最新公开版，适合做二维码或书签；被限流时跳到 `/download/?wait=N`，让页面解释而不是给浏览器一段 JSON。

## 安全边界

| 层 | 做了什么 |
| --- | --- |
| nginx | TLS 1.2/1.3、HSTS、CSP（禁内联脚本样式）、`client_max_body_size 520m`、API 限流、登录更严的限流、常见扫描路径 444 |
| 应用 | scrypt 口令、令牌只存哈希、参数化 SQL、扩展名 + magic bytes、按用户隔离的文件路径、审计 |
| 进程 | 非 root、只读文件系统、无 capability、限制系统调用 |

CSP 里 `script-src 'self'; style-src 'self'` 意味着前端不能写内联 `<style>`/`<script>`——这是为什么 `web/` 下的页面都把样式和脚本放在 `app.css` / `app.js` 里。改前端时要注意这条。

## 已知取舍

- **单进程**：不能水平扩容；重启期间不可用（几秒）。
- **SQLite**：写并发靠 `BEGIN IMMEDIATE` 串行化，适合几十个用户；上千并发要换 PostgreSQL。
- **无转码**：不支持的服务端转码，客户端负责格式兼容。
- **清理任务随服务运行**：服务停着的时候不执行，重启后补跑一轮。
- **卡密 nonce 未落库**：5 分钟时间窗 + 一次性使用已经能挡住重放，nonce 目前只用于扩展。
