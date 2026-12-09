# API 参考

所有接口挂在同一个源下（例如 `https://music.example.com`），请求与响应均为 JSON，上传接口除外（`multipart/form-data`）。

## 约定

**认证**：登录成功返回 `token`，并在响应里种下 `mc_session` Cookie。两种方式等价：

```
Authorization: Bearer <token>
Cookie: mc_session=<token>
```

**错误**：非 2xx 统一返回

```json
{"error": "人类可读的说明", "code": "machine_readable"}
```

`code` 用于客户端分支处理，常见值：`rate`、`quota_locked`、`type`、`size`、`duplicate`、`not_found`、`revoked`、`used`、`expired`、`closed`、`invite`。

**时间**：一律是 Unix 秒（整数）。容量单位是字节。

**幂等**：上传接口按 sha256 去重，命中时返回 `duplicate: true` 与已有 `id`，不重复占用空间。

---

## 认证 `/api/auth`

| 方法 | 路径 | 鉴权 | 说明 |
| --- | --- | --- | --- |
| POST | `/api/auth/register` | — | `{username, password, code?}`，注册即登录 |
| POST | `/api/auth/login` | — | `{username, password}`，返回 `{token, user}` |
| POST | `/api/auth/logout` | 登录 | 注销当前会话 |

```bash
curl -s https://music.example.com/api/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"demo","password":"********"}'
```

## 账号 `/api/me`

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/me` | 当前账号、用量、额度、到期时间 |
| POST | `/api/me/password` | `{old_password, new_password}`，改密后其它会话失效 |
| GET | `/api/me/sessions` | 列出登录设备 |
| DELETE | `/api/me/sessions/{sid}` | 踢掉指定会话 |

`/api/me` 里与配额相关的字段：

| 字段 | 含义 |
| --- | --- |
| `quota_bytes` / `used_bytes` | 当前总容量与占用 |
| `paid_bytes` | 卡密叠加出来的部分 |
| `cloud_expired` | 付费时长是否已到期 |
| `over_quota` | 到期后是否超出免费额度（true = 只读） |
| `purge_at` / `purge_days_left` | 超额的清理倒计时 |

## 曲库 `/api/tracks`

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/tracks?q=&limit=` | 当前账号的曲目列表 |
| POST | `/api/tracks` | 上传，`multipart`：`file` + `title`/`artist`/`album`/`source` |
| DELETE | `/api/tracks/{id}` | 删除曲目与磁盘文件 |
| GET | `/api/tracks/{id}/stream?download=0` | 流式播放，支持 `Range` |
| POST | `/api/tracks/{id}/subtitle` | 上传字幕（srt / ass / ssa / vtt），`file` |
| GET | `/api/tracks/{id}/subtitle` | 取字幕 |
| POST | `/api/tracks/{id}/cover` | 上传封面（jpg / png / webp），≤ 1 MiB |
| GET | `/api/tracks/{id}/cover` | 取封面 |

`source` 必填，取值 `library`（来自 Music/Movies 目录）、`player`（播放器内打开）、`manual`（手动选择）。这是为了防止老版本客户端的后台扫描误传相册内容。

上传示例：

```bash
curl -s https://music.example.com/api/tracks \
  -H "Authorization: Bearer $TOKEN" \
  -F "file=@song.flac" \
  -F "title=稻香" -F "artist=周杰伦" -F "source=library"
```

返回：

```json
{"id":"3f9c...","size":29841234,"duplicate":false,
 "title":"稻香","artist":"周杰伦","ext":"flac"}
```

超额或到期时返回 `403`：

```json
{"error":"云盘已到期，删除到 16 MB 以内即可继续使用","code":"quota_locked",
 "cloud":{"expired":true,"used":20971520,"quota":16777216,...}}
```

字幕与封面不占用配额，但到期后同样不可新增。

## 歌单 `/api/playlists`

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/playlists` | 列表 |
| POST | `/api/playlists` | `{name}` |
| GET | `/api/playlists/{id}` | 详情（含曲目） |
| DELETE | `/api/playlists/{id}` | 删除 |
| POST | `/api/playlists/{id}/items` | `{track_id}` 添加 |
| DELETE | `/api/playlists/{id}/items/{track_id}` | 移除 |

## 多端同步 `/api/sync`

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/sync/library` | 一次性拉取曲库 + 歌单 + 收藏的索引 |
| POST | `/api/sync/favorites` | `{add:[], remove:[]}`，返回最新收藏集合 |
| POST | `/api/sync/playlists` | `{playlists:[...], deleted:[]}`，增量合并 |

删除以墓碑形式记录，客户端带 `since` 拉增量时不会把旧条目复活。

## 卡密

### 兑换

| 方法 | 路径 | 鉴权 | 说明 |
| --- | --- | --- | --- |
| POST | `/api/cards/redeem` | 登录 | `{blob}`，`blob` 为卡密签名串 |

成功返回新的额度与时长：

```json
{"ok":true,"quota_bytes":1090519040,"expires_at":1800000000,
 "valid_days":30,"days_left":30,"mode":"add"}
```

失败：`403` + `code` = `revoked`（已销毁）/ `used`（已被他人使用）/ `expired`。

### 管理

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/admin/cards?page=&size=&q=&status=&batch=` | 列表，`status` = `all`/`unused`/`used`/`revoked` |
| GET | `/api/admin/cards/{code}` | 单卡详情与事件流 |
| POST | `/api/admin/cards` | 批量生成 |
| POST | `/api/admin/cards/bulk` | 批量操作：`{action:"destroy"\|"extend", codes:[], days}` |
| DELETE | `/api/admin/cards/{code}` | 销毁单张（等价于 bulk destroy） |
| GET | `/api/admin/cards/export.csv` | 按当前筛选导出 CSV |

生成参数：

| 字段 | 默认 | 说明 |
| --- | --- | --- |
| `count` | 1 | 1–500 |
| `quota_mb` | 64 | 16–131072 |
| `valid_days` | 0 | 0 = 不限时长；兑换那一刻才开始计时 |
| `mode` | `add` | `add` 叠加 / `set` 覆盖 |
| `prefix` | 空 | 最多 8 位 A-Z0-9 |
| `length` | 16 | 随机位 8–20 |
| `note` | 空 | 内部备注 |
| `codes` | — | 传入则导入自定义卡密，忽略前缀与长度 |

```bash
curl -s https://music.example.com/api/admin/cards \
  -H "Authorization: Bearer $ADMIN" -H 'Content-Type: application/json' \
  -d '{"count":10,"quota_mb":1024,"valid_days":30,"mode":"add"}'
```

`status=all` 只返回未销毁的卡；销毁后只能通过 `status=revoked` 查到。

## 管理 `/api/admin`

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/admin/overview` | 用户数、曲目数、磁盘占用、近 7 天趋势 |
| GET | `/api/admin/users` | 账号列表 |
| DELETE | `/api/admin/users/{uid}` | 删号（级联删除曲目与文件） |
| POST | `/api/admin/users/{uid}/logout` | 强制下线 |
| GET | `/api/admin/audit?limit=` | 审计日志 |
| GET | `/api/admin/announcements` | 公告列表 |
| POST | `/api/admin/announcements` | `{title, body, level, pinned, expires_at}` |
| DELETE | `/api/admin/announcements/{id}` | 删除公告 |
| GET/POST/DELETE | `/api/admin/app/unlimited` | 下载免限流白名单 |
| GET | `/api/admin/app/releases` | 已发布版本 |
| POST | `/api/admin/app/release` | 网页端发布（与脚本等价） |

## 应用分发 `/api/app`

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/app/update?version_code=&platform=android` | 更新检查，公开 |
| GET | `/api/app/download/latest` | 302 到最新公开版；限流时跳 `/download/?wait=N` |
| GET | `/api/app/download/info` | 版本、大小、sha256、本机剩余次数（不计数） |
| GET | `/api/app/download/{version_code}` | 下载 APK，按 IP 计数 |
| GET | `/api/app/pubkey` | 卡密验签公钥（PEM） |
| GET | `/api/app/announce` | 当前有效公告 |

```json
{"update": true, "current": 58,
 "latest": {"version_code": 59, "version_name": "1.13.5-MV",
            "size": 18830425, "sha256": "d993...",
            "notes": "...", "mandatory": 0,
            "download_url": "/api/app/download/59"}}
```

下载限流按 IP 计算（默认 8 次/小时、24 次/天），`Range` 请求只在第一次计一次数；超过后返回 `429` 并带 `retry_after` 秒数。计数按 `platform` 分开：安卓包和 Windows 包各算各的。

同一地址在 2 分钟窗口内重复请求同一个 `version_code` 只记一次，避免播放器/下载器分段请求被算成多次。

## 桌面客户端 `/api/desktop`

Windows 客户端有独立的版本线，`version_code` 与 APK 无关：客户端按
`major*10000 + minor*100 + patch` 把 semver 映射成整数（1.0.1 → 10001），
服务端只比较这个整数。

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/desktop/update?version_code=` | 检查桌面版更新，公开 |
| GET | `/api/desktop/download/info` | 版本、大小、sha256、本机剩余次数（不计数） |
| GET | `/api/desktop/download/latest` | 302 到最新安装包；限流时跳 `/download/?win_wait=N` |
| GET | `/api/desktop/download/{version_code}` | 下载 `Melody-Setup-<ver>.exe`，按 IP 计数 |

```json
{"update": true, "current": 10000,
 "latest": {"version_code": 10001, "version_name": "1.0.1",
            "size": 65942846, "sha256": "9e9c...",
            "notes": "…", "mandatory": false,
            "download_url": "/api/desktop/download/10001"}}
```

安装包由 `server/scripts/publish_desktop.py` 登记，文件落在
`data/desktop/Melody-Setup-<version>.exe`。旧版本记录保留，升级途中的客户端
仍能取到被自己拿到的那一份。

## 其它

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/health` | `{"ok":true,"time":...}`，不鉴权，适合探活 |

限流阈值都写在 nginx（40 r/s API、8 r/min 登录）与进程内计数器（注册、上传、更新检查）两层，命中返回 `429` 且带 `code: "rate"`。
