# 部署 Melody Cloud

从一台空机器到「客户端能连上、能上传、能收到更新」的完整过程。命令以 Ubuntu 22.04 / 24.04 为准，Debian 12 同样适用。

文中 `MUSIC_DOMAIN` 指你自己的域名，例如 `music.example.com`，替换成实际值。

---

## 0. 准备

| 项目 | 要求 |
| --- | --- |
| 系统 | Ubuntu 22.04+，x86_64 或 arm64 |
| 配置 | 1 核 1 GB 起步；硬盘按曲库规模，`data/files` 是大头 |
| 域名 | 一个 A / AAAA 记录指向本机（客户端走 HTTPS，没有域名可先用自签证书调试） |
| 权限 | root 或可 sudo |

服务端不开任何对外端口：uvicorn 只监听 `127.0.0.1:8000`，对外只有 nginx 的 80/443。

## 1. 系统初始化

```bash
apt update && apt -y upgrade
timedatectl set-timezone Asia/Shanghai
apt -y install python3-venv python3-pip nginx sqlite3 rsync curl certbot python3-certbot-nginx
```

防火墙（如果启用了 ufw）：

```bash
ufw allow 22/tcp
ufw allow 80,443/tcp
ufw --force enable
```

## 2. 运行账号与目录

服务以低权限用户 `melody` 运行，systemd unit 里开了 `ProtectSystem=strict`，只允许写 `data/`。

```bash
useradd --system --home /opt/melody-cloud --shell /usr/sbin/nologin melody

install -d -o melody -g melody -m 750 /opt/melody-cloud/{app,web,scripts,bin}
install -d -o melody -g melody -m 750 /opt/melody-cloud/data
install -d -o melody -g melody -m 750 \
    /opt/melody-cloud/data/{files,subs,covers,apk,tmp}
```

## 3. 部署代码

在仓库根目录执行：

```bash
rsync -a --delete server/app/    /opt/melody-cloud/app/
rsync -a --delete server/web/    /opt/melody-cloud/web/
install -m 755 server/scripts/publish_release.py /opt/melody-cloud/scripts/
install -m 755 server/bin/mcadmin  server/bin/backup.sh /opt/melody-cloud/bin/
chown -R melody:melody /opt/melody-cloud/app /opt/melody-cloud/web \
    /opt/melody-cloud/scripts /opt/melody-cloud/bin
```

也可以 `git clone` 到 `/opt/melody-cloud-src` 再 rsync，升级时 `git pull` 后重复这一步。

## 4. 虚拟环境与依赖

```bash
python3 -m venv /opt/melody-cloud/venv
/opt/melody-cloud/venv/bin/pip install -U pip
/opt/melody-cloud/venv/bin/pip install -r server/requirements.txt
```

依赖只有四个：FastAPI、uvicorn、cryptography（口令与卡密签名）、python-multipart（表单上传）。

## 5. 配置

```bash
install -m 600 server/deploy/melody-cloud.env.example /etc/melody-cloud.env
```

按需修改（全部有默认值）：

| 变量 | 默认 | 说明 |
| --- | --- | --- |
| `MC_BASE` | `/opt/melody-cloud` | 部署根目录 |
| `MC_REGISTER_MODE` | `open` | `open` / `invite` / `closed` |
| `MC_REGISTER_CODE` | 空 | `invite` 模式下的邀请码 |
| `MC_MAX_USERS` | `0` | 0 = 不限 |
| `MC_USER_QUOTA` | 16 MiB | 免费额度，卡密在此之上叠加 |
| `MC_MAX_UPLOAD` | 512 MiB | 单文件上限，需 ≤ nginx 的 `client_max_body_size` |
| `MC_MIN_FREE_DISK` | 2 GiB | 低于此值拒绝写入 |
| `MC_TOKEN_TTL` | 30 天 | 会话有效期 |
| `MC_MAX_SESSIONS` | 8 | 每账号并发会话 |
| `MC_UPDATE_HOURLY` / `MC_UPDATE_DAILY` | 8 / 24 | APK 下载的每 IP 限额 |
| `MC_UNLIMITED_IPS` | 空 | 免限流的地址或 CIDR，逗号分隔 |
| `MC_SCRYPT_N/R/P` | 16384/8/1 | 口令哈希成本 |

## 6. 启动服务

```bash
install -m 644 server/deploy/melody-cloud.service /etc/systemd/system/
systemctl daemon-reload
systemctl enable --now melody-cloud
systemctl status melody-cloud --no-pager
curl -s http://127.0.0.1:8000/api/health
# {"ok":true,"time":...}
```

首次启动会自动建表（`db.init()`）并启动后台清理线程。日志：

```bash
journalctl -u melody-cloud -f
```

## 7. nginx 与 TLS

```bash
install -m 644 server/deploy/nginx.conf /etc/nginx/conf.d/melody.conf
install -m 644 server/deploy/snippets/mc-proxy.conf \
                 server/deploy/snippets/mc-headers.conf /etc/nginx/snippets/

sed -i "s/music\.example\.com/${MUSIC_DOMAIN}/g" /etc/nginx/conf.d/melody.conf
nginx -t && systemctl reload nginx
```

先确认 80 端口能访问到 `/.well-known/acme-challenge/`，再签发证书：

```bash
certbot --nginx -d "$MUSIC_DOMAIN" --redirect
systemctl list-timers | grep certbot   # 自动续期
```

验证：

```bash
curl -s "https://${MUSIC_DOMAIN}/api/health"
curl -sI "https://${MUSIC_DOMAIN}/" | grep -i content-security-policy
```

## 8. 第一个管理员

注册不会自动给管理员权限（避免被抢注）。先注册一个账号，再提升：

```bash
# 方式一：SQL
sqlite3 /opt/melody-cloud/data/melody.db \
  "UPDATE users SET is_admin=1 WHERE username_lc='your_name';"

# 方式二：确认账号存在后用管理 CLI 核对
sudo -u melody /opt/melody-cloud/bin/mcadmin users
```

之后用该账号登录，设置页会出现「卡密管理」「用户管理」「公告」入口。

> 密钥文件 `data/card_key.pem` 首次生成卡密时自动创建（0600）。它用于卡密签名，**必须和数据库一起备份**，丢了会导致旧卡无法校验。

## 9. 客户端构建与分发

见 [../android/README.md](../android/README.md)。构建完成后把 APK 推进更新源：

```bash
export MC_HOST=root@your-server
export MC_SSH_KEY=~/.ssh/id_ed25519
export MC_DOMAIN="https://${MUSIC_DOMAIN}"

# 构建 + 上传 + 校验更新源
bash android/build/release.sh "本次更新说明"

# 只发布已有产物，不重新构建
SKIP_BUILD=1 bash android/build/release.sh "只改服务端"
```

脚本实际做三件事：`scp` 到 `/tmp/<vc>.apk`、调用服务器上的 `publish_release.py` 写入 `releases` 表、再回读 `/api/app/update` 校验 sha256 与版本号一致。

手动发布等价于：

```bash
scp app-release.apk root@your-server:/tmp/59.apk
ssh root@your-server "/opt/melody-cloud/venv/bin/python \
  /opt/melody-cloud/scripts/publish_release.py /tmp/59.apk 59 1.13.5-MV /tmp/notes.txt 0 0 0"
```

参数依次是：APK、versionCode、versionName、更新说明文件、是否强制更新、最低支持版本、是否隐藏（隐藏 = 可下载但不进更新源）。

### Windows 桌面端

安装包由 NSIS 生成，版本线与 APK 完全独立：

```bash
cd desktop
# 先改 package.json 的 "version"，例如 1.0.1
bash build.sh                       # -> out/Melody-Setup-1.0.1.exe

scp out/Melody-Setup-1.0.1.exe root@your-server:/tmp/
ssh root@your-server "cd /opt/melody-cloud && \
  ./venv/bin/python3 scripts/publish_desktop.py \
  /tmp/Melody-Setup-1.0.1.exe 1.0.1 '这一版改了什么'"
```

`publish_desktop.py` 把文件移进 `data/desktop/`、记录大小与 sha256、让它成为
`/api/desktop/update` 的最新版本。注意：

- 目录和文件属主是 `melody:melody`，脚本以 root 跑完要 `chown -R melody:melody data/desktop`；
- 版本号必须和客户端 `package.json` 一致，服务端只存 `version_code`（`major*10000+minor*100+patch`）；
- 旧版本记录与文件都保留，升级途中的客户端仍能取到被自己拿到的那一份。

客户端更新是「提示 + 用户确认」：启动 2.5 秒后查一次，顶栏出现「新版本」，
点开下载、校验 sha256、拉起安装向导；不做静默安装。

浏览器下载入口：

- `https://${MUSIC_DOMAIN}/download` — 落地页，Android 与 Windows 两张卡片，点按钮开始下载
- `/api/app/download/latest`、`/api/desktop/download/latest` — 302 到各自最新版
- `/api/app/download/info`、`/api/desktop/download/info` — 版本、大小、sha256、剩余次数（只读，不计数）

下载限额按 IP、按平台独立计算：默认 8 次/小时、24 次/天。

## 10. 备份

```bash
install -m 755 server/bin/backup.sh /opt/melody-cloud/bin/backup.sh
```

`backup.sh` 做三件事：`sqlite3 .backup` 热备数据库、`rsync` 同步 `data/files`、清理 7 天前的备份。建议：

```bash
cat >/etc/cron.d/melody-backup <<'EOF'
17 4 * * * melody /opt/melody-cloud/bin/backup.sh >>/var/log/melody-backup.log 2>&1
EOF
```

恢复：

```bash
systemctl stop melody-cloud
cp /var/backups/melody/2026-12-07/melody.db /opt/melody-cloud/data/melody.db
rsync -a /var/backups/melody/2026-12-07/files/ /opt/melody-cloud/data/files/
chown -R melody:melody /opt/melody-cloud/data
systemctl start melody-cloud
```

## 11. 升级

```bash
cd /opt/melody-cloud-src && git pull
rsync -a --delete server/app/ /opt/melody-cloud/app/
systemctl restart melody-cloud
curl -s http://127.0.0.1:8000/api/health
```

`db.init()` 会就地补列、补索引，不需要手工迁移；升级前建议先跑一次 `backup.sh`。

## 12. 日常运维

```bash
sudo -u melody /opt/melody-cloud/bin/mcadmin users    # 账号、用量、状态
sudo -u melody /opt/melody-cloud/bin/mcadmin stats    # 用户/歌曲/歌单/会话
sudo -u melody /opt/melody-cloud/bin/mcadmin quota alice 32   # 配额改成 32 GiB
sudo -u melody /opt/melody-cloud/bin/mcadmin rm alice         # 删号并清文件
```

## 13. 排障

| 现象 | 排查方向 |
| --- | --- |
| `502 Bad Gateway` | `systemctl status melody-cloud`；确认监听 `127.0.0.1:8000` |
| 上传 413 | nginx 的 `client_max_body_size` 要 ≥ `MC_MAX_UPLOAD` |
| 大文件上传中断 | 确认 `proxy_request_buffering off` 与 `proxy_read_timeout 600s` 生效 |
| 页面白屏 | CSP 禁止内联脚本样式，静态资源必须是外链文件 |
| 下载页 404 | nginx 需要 `location = /download` 与 `/download/` 两个精确匹配 |
| 兑换返回 403 | 卡已销毁/已使用，或账号配额已满 |
| 播放报 `quota_locked` | 账号到期且超额，删除到额度内即恢复 |
| 磁盘写满 | 调 `MC_MIN_FREE_DISK`，并清理 `data/tmp` 残留 |

## 14. 上线检查清单

- [ ] `MC_REGISTER_MODE` 按需设为 `invite` 或 `closed`
- [ ] SSH 禁止密码登录，改用密钥
- [ ] 只开放 22 / 80 / 443
- [ ] `data/` 不在 nginx 的 `root` 之下（默认配置已隔离）
- [ ] 备份任务已生效，且做过一次恢复演练
- [ ] `data/card_key.pem` 已纳入备份
- [ ] 更新源里至少有一个可下载版本，`/download` 能正常触发
