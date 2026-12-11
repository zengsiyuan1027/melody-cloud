"""Melody Cloud - personal music storage API."""
import hashlib
import ipaddress
import os
import re
import shutil
import threading
import time
import unicodedata
import urllib.parse
from typing import Optional

from fastapi import (Depends, FastAPI, File, Form, HTTPException, Request,
                     UploadFile)
from fastapi.responses import (JSONResponse, RedirectResponse, Response,
                               StreamingResponse)

from . import config, db, security

app = FastAPI(title="Melody Cloud", docs_url=None, redoc_url=None, openapi_url=None)

CHUNK = 256 * 1024


# ----------------------------------------------------------------- helpers

def client_ip(request: Request) -> str:
    # nginx sets X-Real-IP; never trust the first XFF entry from the internet
    return (request.headers.get("x-real-ip")
            or (request.client.host if request.client else "?"))


def err(status, message, code="error"):
    return JSONResponse({"error": message, "code": code}, status_code=status)


def clean_text(value, limit=200):
    if not value:
        return ""
    value = unicodedata.normalize("NFC", str(value)).replace("\x00", "")
    value = re.sub(r"[\r\n\t]+", " ", value).strip()
    return value[:limit]


def track_json(row):
    keys = row.keys()
    sub_ext = row["subtitle_ext"] if "subtitle_ext" in keys else ""
    cover_ext = row["cover_ext"] if "cover_ext" in keys else ""
    return {
        "id": row["id"],
        "title": row["title"],
        "artist": row["artist"],
        "album": row["album"],
        "size": row["size"],
        "ext": row["ext"],
        "mime": config.ALLOWED_EXT.get(row["ext"], ("application/octet-stream", None))[0],
        "sha256": row["sha256"] if "sha256" in keys else "",
        "favorite": bool(row["favorite"]),
        "subtitle_ext": sub_ext or "",
        "has_subtitle": bool(sub_ext),
        "has_cover": bool(cover_ext),
        "created_at": row["created_at"],
        "updated_at": row["updated_at"],
        "stream_url": "/api/tracks/{}/stream".format(row["id"]),
    }


# How long a lapsed account keeps its files before the excess is thrown away.
# The clock starts when the paid quota stops; within that window the only way
# out is deleting files (or redeeming another card).
GRACE_DAYS = 7


def _field(row, name, default=0):
    """Read one column from a sqlite3.Row or a plain dict."""
    if isinstance(row, dict):
        return row.get(name, default)
    try:
        return row[name] if name in row.keys() else default
    except Exception:
        return default


def quota_view(user, now=None):
    """Storage allowance and lock state for this account right now.

    A lapsed account drops back to the free allowance instead of being shut
    out completely: it can still browse and delete, but the moment it sits
    above the allowance both uploads and downloads are refused so the only
    way forward is freeing space.
    """
    now = now or int(time.time())
    used = int(_field(user, "used_bytes", 0) or 0)
    paid = int(_field(user, "quota_bytes", 0) or 0)
    expires = int(_field(user, "quota_expires_at", 0) or 0)
    expired = bool(expires and expires <= now)
    quota = config.USER_QUOTA if expired else paid
    over = bool(expired and used > quota)
    grace_end = expires + GRACE_DAYS * 86400 if expired else 0
    purge_in = max(0, grace_end - now) if grace_end else 0
    return {
        "expired": expired,
        "used": used,
        "quota": quota,
        "paid": paid,
        "over": over,
        "free": max(0, quota - used),
        "grace_end": grace_end,
        "purge_in": purge_in,
        "purge_days": int((purge_in + 86399) // 86400) if purge_in else 0,
    }


def cloud_json(view):
    """Shape sent to the client so it can explain the lock itself."""
    return {
        "expired": view["expired"],
        "locked": view["over"],
        "used_bytes": view["used"],
        "quota_bytes": view["quota"],
        "free_bytes": view["free"],
        "over_bytes": max(0, view["used"] - view["quota"]),
        "grace_days": GRACE_DAYS,
        "purge_at": view["grace_end"],
        "purge_days_left": view["purge_days"],
    }


def quota_locked_error(view):
    return JSONResponse({
        "error": "容量已超出免费的 {} MB，请删除文件后再试".format(
            config.USER_QUOTA // (1024 * 1024)),
        "code": "quota_locked",
        "cloud": cloud_json(view),
    }, status_code=403)


def user_json(row):
    view = quota_view(row)
    expires = int(_field(row, "quota_expires_at", 0) or 0)
    now = int(time.time())
    days_left = 0 if view["expired"] or not expires else max(
        0, int((expires - now + 86399) // 86400))
    return {
        "id": row["id"],
        "username": row["username"],
        "created_at": row["created_at"],
        "used_bytes": view["used"],
        "quota_bytes": view["quota"],
        "paid_bytes": view["paid"],
        "is_admin": bool(row["is_admin"]),
        "quota_expires_at": expires,
        "cloud_active": not view["expired"],
        "cloud_days_left": days_left,
        "cloud_expired": view["expired"],
        "over_quota": view["over"],
        "free_bytes": view["free"],
        "purge_at": view["grace_end"],
        "purge_days_left": view["purge_days"],
    }


class CloudExpired(Exception):
    """Kept for older builds; the cloud endpoints no longer raise it."""


def current_user(request: Request):
    token = None
    header = request.headers.get("authorization", "")
    if header.lower().startswith("bearer "):
        token = header[7:].strip()
    elif request.method in ("GET", "HEAD"):
        # Cookie auth is accepted for read-only requests only, so a cross-site
        # form cannot mutate data. Media tags rely on this path.
        token = request.cookies.get("mc_session")
    if not token or len(token) > 128:
        raise HTTPException(status_code=401, detail="未登录")
    th = security.token_hash(token)
    now = int(time.time())
    with db.cursor() as c:
        c.execute("""SELECT s.id AS sid, u.* FROM sessions s
                     JOIN users u ON u.id = s.user_id
                     WHERE s.token_hash = ? AND s.expires_at > ? AND u.disabled = 0""",
                  (th, now))
        row = c.fetchone()
        if row is None:
            raise HTTPException(status_code=401, detail="登录已失效")
        c.execute("UPDATE sessions SET last_seen = ? WHERE id = ?", (now, row["sid"]))
    data = dict(row)
    data["sid"] = row["sid"]
    return data


def active_user(user=Depends(current_user)):
    """Identity used by everything that touches the stored library.

    A lapsed account is *not* rejected here any more: it may sign in, list,
    play while under the free allowance, and delete. The endpoints that can
    add or hand out bytes (upload, stream) call quota_view() and refuse on
    their own, so the user can always get back under the cap by deleting.
    """
    return user


def create_session(user_id, request):
    token = security.new_token()
    now = int(time.time())
    with db.cursor(write=True) as c:
        c.execute("""INSERT INTO sessions(token_hash, user_id, created_at, last_seen,
                                         expires_at, ip, ua)
                     VALUES(?,?,?,?,?,?,?)""",
                  (security.token_hash(token), user_id, now, now,
                   now + config.TOKEN_TTL, client_ip(request)[:45],
                   clean_text(request.headers.get("user-agent"), 160)))
        # cap concurrent sessions per account
        c.execute("""DELETE FROM sessions WHERE user_id = ? AND id NOT IN
                     (SELECT id FROM sessions WHERE user_id = ?
                      ORDER BY last_seen DESC LIMIT ?)""",
                  (user_id, user_id, config.MAX_SESSIONS))
    return token


def sniff_ok(head: bytes, ext: str) -> bool:
    if not head:
        return False
    rule = config.ALLOWED_EXT[ext][1]
    if rule is None:                       # ISO base media: ....ftyp
        return len(head) >= 12 and head[4:8] == b"ftyp"
    if ext == "aac":
        return head[:1] == b"\xff" or (len(head) > 4 and head[4:8] == b"ftyp")
    return head.startswith(rule)


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as fh:
        while True:
            block = fh.read(1024 * 1024)
            if not block:
                break
            h.update(block)
    return h.hexdigest()


def serve_file(path, mime, request, download_name=None):
    size = os.path.getsize(path)
    etag = '"{}"'.format(hashlib.sha256(
        "{}:{}:{}".format(path, size, os.path.getmtime(path)).encode()).hexdigest()[:32])

    headers = {
        "Accept-Ranges": "bytes",
        "ETag": etag,
        "Cache-Control": "private, max-age=0, must-revalidate",
        "X-Content-Type-Options": "nosniff",
        "Content-Type": mime,
    }
    if download_name:
        quoted = urllib.parse.quote(download_name)
        headers["Content-Disposition"] = "attachment; filename*=UTF-8''{}".format(quoted)

    if request.headers.get("if-none-match") == etag:
        return Response(status_code=304, headers=headers)

    start, end = 0, size - 1
    status = 200
    rng = request.headers.get("range")
    if rng:
        m = re.match(r"^bytes=(\d*)-(\d*)$", rng.strip())
        if not m:
            return Response(status_code=416, headers={"Content-Range": "bytes */{}".format(size)})
        s, e = m.group(1), m.group(2)
        if s == "" and e == "":
            return Response(status_code=416, headers={"Content-Range": "bytes */{}".format(size)})
        if s == "":                      # suffix range
            length = int(e)
            if length <= 0:
                return Response(status_code=416, headers={"Content-Range": "bytes */{}".format(size)})
            start = max(0, size - length)
        else:
            start = int(s)
            end = int(e) if e else size - 1
        if start >= size or start > end:
            return Response(status_code=416, headers={"Content-Range": "bytes */{}".format(size)})
        end = min(end, size - 1)
        status = 206
        headers["Content-Range"] = "bytes {}-{}/{}".format(start, end, size)

    length = end - start + 1
    headers["Content-Length"] = str(length)

    def body():
        with open(path, "rb") as fh:
            fh.seek(start)
            remaining = length
            while remaining > 0:
                block = fh.read(min(CHUNK, remaining))
                if not block:
                    break
                remaining -= len(block)
                yield block

    return StreamingResponse(body(), status_code=status, headers=headers)


# ----------------------------------------------------------------- auth

@app.post("/api/auth/register")
def register(request: Request, payload: dict):
    ip = client_ip(request)
    if config.REGISTER_MODE == "closed":
        return err(403, "当前未开放注册", "closed")
    if not security.register_ip.hit(ip):
        return err(429, "注册过于频繁，请稍后再试", "rate")

    username = clean_text(payload.get("username"), 64)
    password = payload.get("password") or ""
    if not security.valid_username(username):
        return err(400, "用户名需为 3-32 位字母、数字或 _ . -，且以字母或数字开头", "username")
    problem = security.password_problem(password)
    if problem:
        return err(400, problem, "password")

    if config.REGISTER_MODE == "invite":
        code = str(payload.get("code") or "")
        if not config.REGISTER_CODE or not secrets_equal(code, config.REGISTER_CODE):
            return err(403, "邀请码不正确", "invite")

    pass_hash = security.hash_password(password)
    now = int(time.time())
    try:
        with db.cursor(write=True) as c:
            c.execute("SELECT COUNT(*) AS n FROM users")
            if config.MAX_USERS > 0 and c.fetchone()["n"] >= config.MAX_USERS:
                return err(403, "站点用户数已达上限", "full")
            c.execute("""INSERT INTO users(username, username_lc, pass_hash, created_at,
                                           quota_bytes, used_bytes)
                         VALUES(?,?,?,?,?,0)""",
                      (username, username.lower(), pass_hash, now, config.USER_QUOTA))
            uid = c.execute("SELECT last_insert_rowid() AS id").fetchone()["id"]
    except Exception as exc:
        if "UNIQUE" in str(exc):
            return err(409, "该用户名已被使用", "exists")
        raise

    token = create_session(uid, request)
    db.audit(ip, "register", username)
    with db.cursor() as c:
        c.execute("SELECT * FROM users WHERE id = ?", (uid,))
        row = c.fetchone()
    return session_response(token, row)


def secrets_equal(a, b):
    import hmac
    return hmac.compare_digest(a.encode(), b.encode())


@app.post("/api/auth/login")
def login(request: Request, payload: dict):
    ip = client_ip(request)
    username = clean_text(payload.get("username"), 64)
    password = payload.get("password") or ""
    if not username or not isinstance(password, str) or len(password) > 128:
        return err(400, "请输入用户名和密码", "input")

    pair = "{}|{}".format(username.lower(), ip)
    wait = security.lockout.blocked_for(pair)
    if wait:
        return err(429, "尝试次数过多，请 {} 分钟后再试".format(max(1, wait // 60)), "lockout")
    if not security.login_ip.hit(ip) or not security.login_user.hit(username.lower()):
        return err(429, "尝试次数过多，请稍后再试", "rate")

    with db.cursor() as c:
        c.execute("SELECT * FROM users WHERE username_lc = ?", (username.lower(),))
        row = c.fetchone()

    if row is None:
        security.burn_time(password)
        security.lockout.failed(pair)
        db.audit(ip, "login_fail", username)
        return err(401, "用户名或密码错误", "bad_credentials")

    if not security.verify_password(password, row["pass_hash"]):
        security.lockout.failed(pair)
        db.audit(ip, "login_fail", username)
        return err(401, "用户名或密码错误", "bad_credentials")

    if row["disabled"]:
        return err(403, "账号已被停用", "disabled")

    security.lockout.clear(pair)
    token = create_session(row["id"], request)
    db.audit(ip, "login", username)
    return session_response(token, row)


def session_response(token, row):
    resp = JSONResponse({"token": token, "user": user_json(row)})
    resp.set_cookie("mc_session", token, max_age=config.TOKEN_TTL, httponly=True,
                    secure=True, samesite="lax", path="/")
    return resp


@app.post("/api/auth/logout")
def logout(request: Request, user=Depends(current_user)):
    with db.cursor(write=True) as c:
        c.execute("DELETE FROM sessions WHERE id = ?", (user["sid"],))
    resp = JSONResponse({"ok": True})
    resp.delete_cookie("mc_session", path="/")
    return resp


@app.get("/api/me")
def me(user=Depends(current_user)):
    return {"user": user_json(user)}


@app.post("/api/me/password")
def change_password(request: Request, payload: dict, user=Depends(current_user)):
    old = payload.get("old_password") or ""
    new = payload.get("new_password") or ""
    ip = client_ip(request)
    if not security.verify_password(old, user["pass_hash"]):
        security.lockout.failed("chpwd|{}".format(ip))
        return err(403, "原密码不正确", "bad_credentials")
    problem = security.password_problem(new)
    if problem:
        return err(400, problem, "password")
    if security.verify_password(new, user["pass_hash"]):
        return err(400, "新密码不能与原密码相同", "same")

    with db.cursor(write=True) as c:
        c.execute("UPDATE users SET pass_hash = ?, pwd_changed = ? WHERE id = ?",
                  (security.hash_password(new), int(time.time()), user["id"]))
        c.execute("DELETE FROM sessions WHERE user_id = ? AND id <> ?",
                  (user["id"], user["sid"]))
    db.audit(ip, "change_password", user["username"])
    return {"ok": True}


@app.get("/api/me/sessions")
def list_sessions(user=Depends(current_user)):
    now = int(time.time())
    with db.cursor() as c:
        c.execute("""SELECT id, created_at, last_seen, expires_at, ip, ua
                     FROM sessions WHERE user_id = ? AND expires_at > ?
                     ORDER BY last_seen DESC""", (user["id"], now))
        rows = [dict(r) for r in c.fetchall()]
    for r in rows:
        r["current"] = (r["id"] == user["sid"])
    return {"sessions": rows}


@app.delete("/api/me/sessions/{sid}")
def revoke_session(sid: int, user=Depends(current_user)):
    with db.cursor(write=True) as c:
        c.execute("DELETE FROM sessions WHERE id = ? AND user_id = ?", (sid, user["id"]))
    return {"ok": True}


# ----------------------------------------------------------------- tracks

@app.get("/api/tracks")
def list_tracks(user=Depends(active_user), q: Optional[str] = None,
                favorite: Optional[int] = None, limit: int = 500):
    sql = "SELECT * FROM tracks WHERE user_id = ?"
    args = [user["id"]]
    if favorite:
        sql += " AND favorite = 1"
    if q:
        like = "%{}%".format(clean_text(q, 100).replace("%", "").replace("_", ""))
        sql += " AND (title LIKE ? OR artist LIKE ? OR album LIKE ?)"
        args += [like, like, like]
    sql += " ORDER BY created_at DESC LIMIT ?"
    args.append(max(1, min(int(limit), 1000)))
    with db.cursor() as c:
        c.execute(sql, args)
        rows = c.fetchall()
    return {"tracks": [track_json(r) for r in rows],
            "cloud": cloud_json(quota_view(user))}


@app.post("/api/tracks")
def upload_track(request: Request, file: UploadFile = File(...),
                 title: str = Form(""), artist: str = Form(""),
                 album: str = Form(""), source: str = Form(""),
                 user=Depends(active_user)):
    ip = client_ip(request)
    if not security.upload_ip.hit(ip, 2):
        return err(429, "上传过于频繁", "rate")

    view = quota_view(user)
    if view["over"]:
        return quota_locked_error(view)

    name = os.path.basename((file.filename or "").replace("\\", "/"))
    ext = name.rsplit(".", 1)[-1].lower() if "." in name else ""
    if ext not in config.ALLOWED_EXT:
        return err(415, "仅支持 mp3 / flac / m4a / aac / ogg / opus / wav / ape / wv"
                        " / mp4 / mkv / webm / mov / avi", "type")

    # Every upload must say where it came from:
    # "library" = a Music/Movies folder, "player" = opened in the player,
    # "manual" = a deliberate pick. Builds before 1.8.1 never sent this field
    # and their background scan could reach the camera roll, so an untagged
    # body is refused outright — that also stops an old install from pushing
    # audio out of DCIM / recorders / chat caches.
    if source not in ("library", "player", "manual"):
        return err(415, "客户端版本过旧，请更新后再上传", "source_required")

    free = shutil.disk_usage(config.DATA_DIR).free
    if free < config.MIN_FREE_DISK:
        return err(507, "服务器存储空间不足", "disk")

    tmp = os.path.join(config.TMP_DIR, security.new_id(12) + ".part")
    total = 0
    head = b""
    try:
        with open(tmp, "wb") as out:
            while True:
                block = file.file.read(CHUNK)
                if not block:
                    break
                if len(head) < 16:
                    head += block[:16 - len(head)]
                total += len(block)
                if total > config.MAX_UPLOAD:
                    raise HTTPException(status_code=413, detail="文件超过大小限制")
                out.write(block)
            out.flush()
            os.fsync(out.fileno())

        if total == 0:
            return err(400, "文件为空", "empty")
        if not sniff_ok(head, ext):
            return err(415, "文件内容与扩展名不符", "type")
        if view["used"] + total > view["quota"]:
            if view["expired"]:
                return err(413, "云盘已到期，免费额度只有 {} MB".format(
                    config.USER_QUOTA // (1024 * 1024)), "quota")
            return err(413, "已超出存储配额", "quota")

        digest = sha256_file(tmp)
        with db.cursor() as c:
            c.execute("SELECT * FROM tracks WHERE user_id = ? AND sha256 = ? LIMIT 1",
                      (user["id"], digest))
            dup = c.fetchone()
        if dup:
            return {"track": track_json(dup), "duplicate": True}

        tid = security.new_id(16)
        final = os.path.join(config.FILES_DIR, "{}.{}".format(tid, ext))
        os.replace(tmp, final)
        os.chmod(final, 0o640)

        base = os.path.splitext(name)[0]
        final_title = clean_text(title, 200) or clean_text(base, 200) or "未命名"
        now = int(time.time())
        with db.cursor(write=True) as c:
            c.execute("""INSERT INTO tracks(id, user_id, title, artist, album, ext, mime,
                                            size, sha256, favorite, created_at, updated_at)
                         VALUES(?,?,?,?,?,?,?,?,?,0,?,?)""",
                      (tid, user["id"], final_title, clean_text(artist, 100),
                       clean_text(album, 100), ext, config.ALLOWED_EXT[ext][0],
                       total, digest, now, now))
            c.execute("UPDATE users SET used_bytes = used_bytes + ? WHERE id = ?",
                      (total, user["id"]))
        db.audit(ip, "upload", "{} {} bytes".format(user["username"], total))
        with db.cursor() as c:
            c.execute("SELECT * FROM tracks WHERE id = ?", (tid,))
            row = c.fetchone()
        return {"track": track_json(row), "duplicate": False}
    finally:
        if os.path.exists(tmp):
            try:
                os.unlink(tmp)
            except OSError:
                pass


@app.patch("/api/tracks/{tid}")
def update_track(tid: str, payload: dict, user=Depends(active_user)):
    fields, args = [], []
    for key, limit in (("title", 200), ("artist", 100), ("album", 100)):
        if key in payload:
            value = clean_text(payload.get(key), limit)
            if key == "title" and not value:
                return err(400, "标题不能为空", "title")
            fields.append("{}=?".format(key))
            args.append(value)
    if "favorite" in payload:
        fields.append("favorite=?")
        args.append(1 if payload.get("favorite") else 0)
    if not fields:
        return err(400, "没有可更新的字段", "noop")
    fields.append("updated_at=?")
    args.append(int(time.time()))
    args += [tid, user["id"]]
    with db.cursor(write=True) as c:
        cur = c.execute("UPDATE tracks SET {} WHERE id=? AND user_id=?".format(", ".join(fields)), args)
        if cur.rowcount == 0:
            return err(404, "歌曲不存在", "missing")
        c.execute("SELECT * FROM tracks WHERE id = ?", (tid,))
        row = c.fetchone()
    return {"track": track_json(row)}


@app.delete("/api/tracks/{tid}")
def delete_track(tid: str, request: Request, user=Depends(active_user)):
    with db.cursor(write=True) as c:
        c.execute("SELECT * FROM tracks WHERE id = ? AND user_id = ?", (tid, user["id"]))
        row = c.fetchone()
        if row is None:
            return err(404, "歌曲不存在", "missing")
        c.execute("DELETE FROM tracks WHERE id = ?", (tid,))
        c.execute("UPDATE users SET used_bytes = MAX(0, used_bytes - ?) WHERE id = ?",
                  (row["size"], user["id"]))
    try:
        os.unlink(os.path.join(config.FILES_DIR, "{}.{}".format(row["id"], row["ext"])))
    except OSError:
        pass
    remove_subtitles(row["id"])
    remove_covers(row["id"])
    db.audit(client_ip(request), "delete", "{} {}".format(user["username"], tid))
    return {"ok": True}


@app.get("/api/tracks/{tid}/stream")
def stream_track(tid: str, request: Request, download: int = 0, user=Depends(active_user)):
    view = quota_view(user)
    if view["over"]:
        return quota_locked_error(view)
    with db.cursor() as c:
        c.execute("SELECT * FROM tracks WHERE id = ? AND user_id = ?", (tid, user["id"]))
        row = c.fetchone()
    if row is None:
        raise HTTPException(status_code=404, detail="歌曲不存在")
    path = os.path.join(config.FILES_DIR, "{}.{}".format(row["id"], row["ext"]))
    if not os.path.isfile(path):
        raise HTTPException(status_code=410, detail="文件已丢失")
    name = "{}.{}".format(row["title"], row["ext"]) if download else None
    return serve_file(path, row["mime"], request, name)


# ----------------------------------------------------------------- subtitles

def subtitle_path(tid, ext):
    return os.path.join(config.SUBS_DIR, "{}.{}".format(tid, ext))


def remove_subtitles(tid):
    """One video keeps at most one subtitle; drop every candidate extension."""
    for ext in config.SUBTITLE_EXT:
        try:
            os.unlink(subtitle_path(tid, ext))
        except OSError:
            pass


@app.post("/api/tracks/{tid}/subtitle")
def upload_subtitle(tid: str, request: Request, file: UploadFile = File(...),
                    user=Depends(active_user)):
    with db.cursor() as c:
        c.execute("SELECT * FROM tracks WHERE id = ? AND user_id = ?", (tid, user["id"]))
        row = c.fetchone()
    if row is None:
        return err(404, "视频不存在", "missing")
    if row["ext"] not in config.VIDEO_EXT:
        return err(400, "只有视频可以带字幕", "not_video")

    name = os.path.basename((file.filename or "").replace("\\", "/"))
    ext = name.rsplit(".", 1)[-1].lower() if "." in name else ""
    if ext not in config.SUBTITLE_EXT:
        return err(415, "只支持 SRT / ASS / SSA / VTT 字幕", "subtitle_type")

    data = file.file.read(config.MAX_SUBTITLE + 1)
    if len(data) > config.MAX_SUBTITLE:
        return err(413, "字幕文件过大", "subtitle_size")
    if not data:
        return err(400, "字幕文件是空的", "subtitle_empty")
    # SRT / ASS / VTT are plain text. An image or an archive renamed to .srt
    # is refused here so the endpoint cannot be used as a second file store.
    head = data[:4096]
    utf16 = head.startswith(b"\xff\xfe") or head.startswith(b"\xfe\xff")
    if not utf16 and b"\x00" in head:
        return err(415, "字幕文件不是文本", "subtitle_binary")

    os.makedirs(config.SUBS_DIR, mode=0o750, exist_ok=True)
    tmp = os.path.join(config.TMP_DIR, security.new_id(12) + ".sub")
    try:
        with open(tmp, "wb") as out:
            out.write(data)
            out.flush()
            os.fsync(out.fileno())
        os.chmod(tmp, 0o640)
        os.replace(tmp, subtitle_path(tid, ext))
    finally:
        if os.path.exists(tmp):
            try:
                os.unlink(tmp)
            except OSError:
                pass

    old = row["subtitle_ext"] if "subtitle_ext" in row.keys() else ""
    if old and old != ext:
        try:
            os.unlink(subtitle_path(tid, old))
        except OSError:
            pass
    with db.cursor(write=True) as c:
        c.execute("UPDATE tracks SET subtitle_ext = ?, updated_at = ? WHERE id = ?",
                  (ext, int(time.time()), tid))
    db.audit(client_ip(request), "subtitle",
             "{} {} .{}".format(user["username"], tid, ext))
    return {"ok": True, "subtitle_ext": ext, "has_subtitle": True}


@app.get("/api/tracks/{tid}/subtitle")
def stream_subtitle(tid: str, user=Depends(active_user)):
    view = quota_view(user)
    if view["over"]:
        return quota_locked_error(view)
    with db.cursor() as c:
        c.execute("SELECT * FROM tracks WHERE id = ? AND user_id = ?", (tid, user["id"]))
        row = c.fetchone()
    if row is None:
        raise HTTPException(status_code=404, detail="视频不存在")
    ext = row["subtitle_ext"] if "subtitle_ext" in row.keys() else ""
    if not ext:
        raise HTTPException(status_code=404, detail="这个视频还没有字幕")
    path = subtitle_path(tid, ext)
    if not os.path.isfile(path):
        raise HTTPException(status_code=410, detail="字幕文件已丢失")
    with open(path, "rb") as fh:
        data = fh.read()
    filename = "{}.{}".format(row["title"], ext)
    quoted = urllib.parse.quote(filename)
    return Response(data, media_type="application/octet-stream",
                    headers={"Content-Disposition":
                             "attachment; filename*=UTF-8''" + quoted})


# ------------------------------------------------------------------- covers

def cover_path(tid, ext):
    return os.path.join(config.COVERS_DIR, "{}.{}".format(tid, ext))


def remove_covers(tid):
    for ext in config.COVER_EXT:
        try:
            os.unlink(cover_path(tid, ext))
        except OSError:
            pass


def sniff_image(head, ext):
    if ext in ("jpg", "jpeg"):
        return head.startswith(b"\xff\xd8\xff")
    if ext == "png":
        return head.startswith(b"\x89PNG\r\n\x1a\n")
    if ext == "webp":
        return len(head) >= 12 and head[:4] == b"RIFF" and head[8:12] == b"WEBP"
    return False


@app.post("/api/tracks/{tid}/cover")
def upload_cover(tid: str, request: Request, file: UploadFile = File(...),
                 user=Depends(active_user)):
    with db.cursor() as c:
        c.execute("SELECT * FROM tracks WHERE id = ? AND user_id = ?", (tid, user["id"]))
        row = c.fetchone()
    if row is None:
        return err(404, "文件不存在", "missing")

    name = os.path.basename((file.filename or "").replace("\\", "/"))
    ext = name.rsplit(".", 1)[-1].lower() if "." in name else ""
    if ext not in config.COVER_EXT:
        return err(415, "封面只支持 JPG / PNG / WebP", "cover_type")

    data = file.file.read(config.MAX_COVER + 1)
    if len(data) > config.MAX_COVER:
        return err(413, "封面图片过大", "cover_size")
    if not data or not sniff_image(data[:16], ext):
        return err(415, "封面不是有效图片", "cover_broken")

    os.makedirs(config.COVERS_DIR, mode=0o750, exist_ok=True)
    tmp = os.path.join(config.TMP_DIR, security.new_id(12) + ".cov")
    try:
        with open(tmp, "wb") as out:
            out.write(data)
            out.flush()
            os.fsync(out.fileno())
        os.chmod(tmp, 0o640)
        os.replace(tmp, cover_path(tid, ext))
    finally:
        if os.path.exists(tmp):
            try:
                os.unlink(tmp)
            except OSError:
                pass

    old = row["cover_ext"] if "cover_ext" in row.keys() else ""
    if old and old != ext:
        try:
            os.unlink(cover_path(tid, old))
        except OSError:
            pass
    with db.cursor(write=True) as c:
        c.execute("UPDATE tracks SET cover_ext = ? WHERE id = ?", (ext, tid))
    return {"ok": True, "has_cover": True}


@app.get("/api/tracks/{tid}/cover")
def stream_cover(tid: str, user=Depends(active_user)):
    with db.cursor() as c:
        c.execute("SELECT * FROM tracks WHERE id = ? AND user_id = ?", (tid, user["id"]))
        row = c.fetchone()
    if row is None:
        raise HTTPException(status_code=404, detail="文件不存在")
    ext = row["cover_ext"] if "cover_ext" in row.keys() else ""
    if not ext:
        raise HTTPException(status_code=404, detail="这个文件还没有封面")
    path = cover_path(tid, ext)
    if not os.path.isfile(path):
        raise HTTPException(status_code=410, detail="封面文件已丢失")
    with open(path, "rb") as fh:
        data = fh.read()
    return Response(data, media_type=config.COVER_EXT[ext],
                    headers={"Cache-Control": "private, max-age=86400"})


# ----------------------------------------------------------------- playlists

def playlist_json(c, row, with_tracks=False):
    item = {"id": row["id"], "name": row["name"], "created_at": row["created_at"]}
    if with_tracks:
        c.execute("""SELECT t.* FROM playlist_items pi
                     JOIN tracks t ON t.id = pi.track_id
                     WHERE pi.playlist_id = ? ORDER BY pi.position""", (row["id"],))
        item["tracks"] = [track_json(t) for t in c.fetchall()]
    return item


@app.get("/api/playlists")
def list_playlists(user=Depends(active_user)):
    with db.cursor() as c:
        c.execute("""SELECT p.*, (SELECT COUNT(*) FROM playlist_items i
                                  WHERE i.playlist_id = p.id) AS count
                     FROM playlists p WHERE p.user_id = ? ORDER BY p.created_at""",
                  (user["id"],))
        rows = c.fetchall()
    return {"playlists": [
        {"id": r["id"], "name": r["name"], "count": r["count"], "created_at": r["created_at"]}
        for r in rows]}


@app.post("/api/playlists")
def create_playlist(payload: dict, user=Depends(active_user)):
    name = clean_text(payload.get("name"), 80)
    if not name:
        return err(400, "请输入歌单名称", "name")
    with db.cursor() as c:
        c.execute("SELECT COUNT(*) AS n FROM playlists WHERE user_id = ?", (user["id"],))
        if c.fetchone()["n"] >= 100:
            return err(400, "歌单数量已达上限", "limit")
    pid = security.new_id(12)
    with db.cursor(write=True) as c:
        c.execute("INSERT INTO playlists(id, user_id, name, created_at) VALUES(?,?,?,?)",
                  (pid, user["id"], name, int(time.time())))
    return {"playlist": {"id": pid, "name": name, "count": 0,
                         "created_at": int(time.time())}}


@app.get("/api/playlists/{pid}")
def get_playlist(pid: str, user=Depends(active_user)):
    with db.cursor() as c:
        c.execute("SELECT * FROM playlists WHERE id = ? AND user_id = ?", (pid, user["id"]))
        row = c.fetchone()
        if row is None:
            return err(404, "歌单不存在", "missing")
        return {"playlist": playlist_json(c, row, with_tracks=True)}


@app.patch("/api/playlists/{pid}")
def rename_playlist(pid: str, payload: dict, user=Depends(active_user)):
    name = clean_text(payload.get("name"), 80)
    if not name:
        return err(400, "请输入歌单名称", "name")
    with db.cursor(write=True) as c:
        cur = c.execute("UPDATE playlists SET name = ? WHERE id = ? AND user_id = ?",
                        (name, pid, user["id"]))
        if cur.rowcount == 0:
            return err(404, "歌单不存在", "missing")
    return {"ok": True, "name": name}


@app.delete("/api/playlists/{pid}")
def delete_playlist(pid: str, user=Depends(active_user)):
    with db.cursor(write=True) as c:
        cur = c.execute("DELETE FROM playlists WHERE id = ? AND user_id = ?", (pid, user["id"]))
        if cur.rowcount == 0:
            return err(404, "歌单不存在", "missing")
    return {"ok": True}


@app.post("/api/playlists/{pid}/items")
def add_item(pid: str, payload: dict, user=Depends(active_user)):
    tid = str(payload.get("track_id") or "")
    with db.cursor(write=True) as c:
        c.execute("SELECT 1 FROM playlists WHERE id = ? AND user_id = ?", (pid, user["id"]))
        if c.fetchone() is None:
            return err(404, "歌单不存在", "missing")
        c.execute("SELECT 1 FROM tracks WHERE id = ? AND user_id = ?", (tid, user["id"]))
        if c.fetchone() is None:
            return err(404, "歌曲不存在", "missing")
        c.execute("SELECT COALESCE(MAX(position), 0) + 1 AS pos FROM playlist_items WHERE playlist_id = ?",
                  (pid,))
        pos = c.fetchone()["pos"]
        c.execute("INSERT OR IGNORE INTO playlist_items(playlist_id, track_id, position) VALUES(?,?,?)",
                  (pid, tid, pos))
    return {"ok": True}


@app.delete("/api/playlists/{pid}/items/{tid}")
def remove_item(pid: str, tid: str, user=Depends(active_user)):
    with db.cursor(write=True) as c:
        c.execute("SELECT 1 FROM playlists WHERE id = ? AND user_id = ?", (pid, user["id"]))
        if c.fetchone() is None:
            return err(404, "歌单不存在", "missing")
        c.execute("DELETE FROM playlist_items WHERE playlist_id = ? AND track_id = ?", (pid, tid))
    return {"ok": True}


# ----------------------------------------------------------------- admin
# Everything below is reachable only with a session whose user has is_admin=1.

def require_admin(user=Depends(current_user)):
    if not user.get("is_admin"):
        raise HTTPException(status_code=403, detail="需要管理员权限")
    return user


def admin_user_json(row):
    keys = row.keys()
    item = user_json(row)
    item["disabled"] = bool(row["disabled"])
    item["track_count"] = row["track_count"] if "track_count" in keys else 0
    item["session_count"] = row["session_count"] if "session_count" in keys else 0
    return item


@app.get("/api/admin/overview")
def admin_overview(user=Depends(require_admin)):
    now = int(time.time())
    with db.cursor() as c:
        c.execute("SELECT COUNT(*) AS n, COALESCE(SUM(used_bytes),0) AS used FROM users")
        u = c.fetchone()
        c.execute("SELECT COUNT(*) AS n, COALESCE(SUM(size),0) AS total FROM tracks")
        t = c.fetchone()
        c.execute("SELECT COUNT(*) AS n FROM sessions WHERE expires_at > ?", (now,))
        s = c.fetchone()
    free = shutil.disk_usage(config.DATA_DIR).free
    return {
        "users": u["n"],
        "users_max": config.MAX_USERS,   # 0 = unlimited
        "tracks": t["n"],
        "sessions": s["n"],
        "bytes_used": u["used"],
        "bytes_files": t["total"],
        "disk_free": free,
        "register_mode": config.REGISTER_MODE,
        "quota_default": config.USER_QUOTA,
    }


@app.get("/api/admin/users")
def admin_users(user=Depends(require_admin)):
    now = int(time.time())
    with db.cursor() as c:
        c.execute("""SELECT u.*,
                     (SELECT COUNT(*) FROM tracks t WHERE t.user_id = u.id) AS track_count,
                     (SELECT COUNT(*) FROM sessions s
                      WHERE s.user_id = u.id AND s.expires_at > ?) AS session_count
                     FROM users u ORDER BY u.id""", (now,))
        rows = c.fetchall()
    return {"users": [admin_user_json(r) for r in rows]}


@app.patch("/api/admin/users/{uid}")
def admin_update_user(uid: int, request: Request, payload: dict,
                      user=Depends(require_admin)):
    quota = None
    disabled = None
    is_admin = None
    pass_hash = None

    if "quota_mb" in payload:
        try:
            mb = int(payload["quota_mb"])
        except (TypeError, ValueError):
            return err(400, "配额必须是整数（MB）", "quota")
        if mb < 100 or mb > 131072:
            return err(400, "配额需在 100 MB 到 128 GB 之间", "quota")
        quota = mb * 1024 * 1024
    if "disabled" in payload:
        disabled = 1 if payload["disabled"] else 0
    if "is_admin" in payload:
        is_admin = 1 if payload["is_admin"] else 0
    if payload.get("password"):
        problem = security.password_problem(str(payload["password"]))
        if problem:
            return err(400, problem, "password")
        pass_hash = security.hash_password(str(payload["password"]))

    if quota is None and disabled is None and is_admin is None and pass_hash is None:
        return err(400, "没有可修改的内容", "empty")
    if uid == user["id"]:
        if disabled:
            return err(400, "不能禁用自己", "self")
        if is_admin == 0:
            return err(400, "不能取消自己的管理员权限", "self")

    with db.cursor(write=True) as c:
        c.execute("SELECT * FROM users WHERE id = ?", (uid,))
        if c.fetchone() is None:
            return err(404, "用户不存在", "missing")
        sets, params = [], []
        if quota is not None:
            sets.append("quota_bytes = ?")
            params.append(quota)
        if disabled is not None:
            sets.append("disabled = ?")
            params.append(disabled)
            if disabled:
                c.execute("DELETE FROM sessions WHERE user_id = ?", (uid,))
        if is_admin is not None:
            sets.append("is_admin = ?")
            params.append(is_admin)
        if pass_hash is not None:
            sets.append("pass_hash = ?")
            sets.append("pwd_changed = 1")
            params.append(pass_hash)
            c.execute("DELETE FROM sessions WHERE user_id = ?", (uid,))
        params.append(uid)
        c.execute("UPDATE users SET " + ", ".join(sets) + " WHERE id = ?", params)
        c.execute("""SELECT u.*,
                     (SELECT COUNT(*) FROM tracks t WHERE t.user_id = u.id) AS track_count,
                     (SELECT COUNT(*) FROM sessions s WHERE s.user_id = u.id) AS session_count
                     FROM users u WHERE u.id = ?""", (uid,))
        row = c.fetchone()

    detail = ",".join(sorted(payload.keys()))
    db.audit(client_ip(request), "admin_user_update",
             "{} -> {} ({})".format(user["username"], uid, detail))
    return {"user": admin_user_json(row)}


@app.delete("/api/admin/users/{uid}")
def admin_delete_user(uid: int, request: Request, user=Depends(require_admin)):
    if uid == user["id"]:
        return err(400, "不能删除自己的账号", "self")
    with db.cursor(write=True) as c:
        c.execute("SELECT username FROM users WHERE id = ?", (uid,))
        row = c.fetchone()
        if row is None:
            return err(404, "用户不存在", "missing")
        name = row["username"]
        c.execute("SELECT id, ext FROM tracks WHERE user_id = ?", (uid,))
        files = [(r["id"], r["ext"]) for r in c.fetchall()]
        c.execute("DELETE FROM users WHERE id = ?", (uid,))
    removed = 0
    for tid, ext in files:
        try:
            os.unlink(os.path.join(config.FILES_DIR, "{}.{}".format(tid, ext)))
            removed += 1
        except OSError:
            pass
        remove_subtitles(tid)
        remove_covers(tid)
    db.audit(client_ip(request), "admin_user_delete",
             "{} -> {} ({} files)".format(user["username"], name, removed))
    return {"ok": True, "files_removed": removed}


@app.post("/api/admin/users/{uid}/logout")
def admin_logout_user(uid: int, request: Request, user=Depends(require_admin)):
    """Kick every session of one account without disabling it."""
    with db.cursor(write=True) as c:
        c.execute("SELECT username FROM users WHERE id = ?", (uid,))
        row = c.fetchone()
        if row is None:
            return err(404, "用户不存在", "missing")
        name = row["username"]
        c.execute("SELECT COUNT(*) AS n FROM sessions WHERE user_id = ?", (uid,))
        kicked = c.fetchone()["n"]
        c.execute("DELETE FROM sessions WHERE user_id = ?", (uid,))
    db.audit(client_ip(request), "admin_user_logout",
             "{} -> {} ({} sessions)".format(user["username"], uid, kicked))
    return {"ok": True, "kicked": kicked}


@app.get("/api/admin/audit")
def admin_audit(limit: int = 120, user=Depends(require_admin)):
    limit = max(1, min(limit, 500))
    with db.cursor() as c:
        c.execute("SELECT * FROM audit ORDER BY id DESC LIMIT ?", (limit,))
        rows = c.fetchall()
    return {"entries": [dict(r) for r in rows]}


# ----------------------------------------------------------------- misc

@app.get("/api/health")
def health():
    try:
        with db.cursor() as c:
            c.execute("SELECT 1")
        return {"ok": True, "time": int(time.time())}
    except Exception:
        return err(503, "数据库不可用", "db")


# ------------------------------------------------------------- app updates

# Metadata polls are cheap but still worth capping so nobody uses the endpoint
# as a free uptime probe. In-memory is fine: a restart only resets a counter.
update_meta_ip = security.Window(config.UPDATE_META_HOURLY, 3600)


def release_json(row, current=None):
    return {
        "version_code": row["version_code"],
        "version_name": row["version_name"],
        "size": row["size"],
        "sha256": row["sha256"],
        "notes": row["notes"] or "",
        "mandatory": bool(row["mandatory"]),
        "min_supported": row["min_supported"],
        "published_at": row["created_at"],
        "download_url": "/api/app/download/{}".format(row["version_code"]),
        # A client older than min_supported must update before it can sync.
        "update": current is None or current < row["version_code"],
        "force": bool(row["mandatory"])
                or (current is not None and 0 < current < row["min_supported"]),
    }


def unlimited_ip(c, ip):
    """True when this address is exempt from the download caps.

    Two sources: MC_UNLIMITED_IPS from the environment (survives restarts,
    hand edited) and the unlimited_ips table (changed at runtime through the
    admin routes without bouncing the service).
    """
    if config.is_unlimited(ip):
        return True
    try:
        addr = ipaddress.ip_address((ip or "").strip())
    except ValueError:
        return False
    for (item,) in c.execute("SELECT ip FROM unlimited_ips").fetchall():
        try:
            if addr in ipaddress.ip_network(item, strict=False):
                return True
        except ValueError:
            continue
    return False


# A segmented download fires its ranges almost simultaneously. Anything inside
# this window from the same address for the same build is the same install.
BURST_WINDOW = 180


def take_download(ip, version_code, platform="android"):
    """Counts one download for this IP or refuses it.

    Returns (allowed, retry_after_seconds, left_this_hour, left_today).
    The counters live in SQLite so a service restart cannot be used to reset
    the daily cap. Counters are per platform: installing the phone build and
    the PC build on the same network are two separate products.
    """
    now = int(time.time())
    hour_ago = now - 3600
    day_ago = now - 86400
    with db.cursor(write=True) as c:
        if unlimited_ip(c, ip):
            # -1 means "no cap"; the route turns that into a header value.
            return True, 0, -1, -1
        # Two days of history is enough for a 24 h window plus clock slack.
        c.execute("DELETE FROM update_downloads WHERE ts < ?", (day_ago - 3600,))
        hour = c.execute(
            "SELECT COUNT(*) FROM update_downloads WHERE ip=? AND platform=? AND ts>?",
            (ip, platform, hour_ago)).fetchone()[0]
        day = c.execute(
            "SELECT COUNT(*) FROM update_downloads WHERE ip=? AND platform=? AND ts>?",
            (ip, platform, day_ago)).fetchone()[0]
        # One install costs one unit of quota, not one per socket. A client
        # that splits the APK into ranges opens them within a few hundred
        # milliseconds, so a short window collapses the burst back into a
        # single download while repeated taps still count separately.
        recent = c.execute(
            "SELECT 1 FROM update_downloads WHERE ip=? AND platform=? "
            "AND version_code=? AND ts>?",
            (ip, platform, version_code, now - BURST_WINDOW)).fetchone()
        if recent is not None:
            return (True, 0, max(0, config.UPDATE_HOURLY - hour),
                    max(0, config.UPDATE_DAILY - day))
        if hour >= config.UPDATE_HOURLY or day >= config.UPDATE_DAILY:
            if hour >= config.UPDATE_HOURLY:
                oldest = c.execute(
                    "SELECT MIN(ts) FROM update_downloads "
                    "WHERE ip=? AND platform=? AND ts>?",
                    (ip, platform, hour_ago)).fetchone()[0] or now
                wait = max(1, oldest + 3600 - now)
            else:
                oldest = c.execute(
                    "SELECT MIN(ts) FROM update_downloads "
                    "WHERE ip=? AND platform=? AND ts>?",
                    (ip, platform, day_ago)).fetchone()[0] or now
                wait = max(1, oldest + 86400 - now)
            return False, wait, 0, 0
        c.execute("INSERT INTO update_downloads(ip, platform, version_code, ts) "
                  "VALUES(?,?,?,?)", (ip, platform, version_code, now))
        return True, 0, config.UPDATE_HOURLY - hour - 1, config.UPDATE_DAILY - day - 1


def peek_download(ip, platform="android"):
    """Read-only view of the same counters take_download() maintains.

    Same return shape, but nothing is recorded. The download page and the
    /latest redirect use it to explain a cap *before* a browser starts a
    transfer, so nobody gets a raw JSON error instead of a file.
    """
    now = int(time.time())
    hour_ago = now - 3600
    day_ago = now - 86400
    with db.cursor() as c:
        if unlimited_ip(c, ip):
            return True, 0, -1, -1
        hour = c.execute(
            "SELECT COUNT(*) FROM update_downloads WHERE ip=? AND platform=? AND ts>?",
            (ip, platform, hour_ago)).fetchone()[0]
        day = c.execute(
            "SELECT COUNT(*) FROM update_downloads WHERE ip=? AND platform=? AND ts>?",
            (ip, platform, day_ago)).fetchone()[0]
        # Any transfer in the burst window means the next request would be
        # folded into the same unit of quota, so it cannot be refused.
        recent = c.execute(
            "SELECT 1 FROM update_downloads WHERE ip=? AND platform=? AND ts>?",
            (ip, platform, now - BURST_WINDOW)).fetchone()
        if recent is not None:
            return (True, 0, max(0, config.UPDATE_HOURLY - hour),
                    max(0, config.UPDATE_DAILY - day))
        if hour >= config.UPDATE_HOURLY or day >= config.UPDATE_DAILY:
            if hour >= config.UPDATE_HOURLY:
                oldest = c.execute(
                    "SELECT MIN(ts) FROM update_downloads "
                    "WHERE ip=? AND platform=? AND ts>?",
                    (ip, platform, hour_ago)).fetchone()[0] or now
            else:
                oldest = c.execute(
                    "SELECT MIN(ts) FROM update_downloads "
                    "WHERE ip=? AND platform=? AND ts>?",
                    (ip, platform, day_ago)).fetchone()[0] or now
            window = 3600 if hour >= config.UPDATE_HOURLY else 86400
            return False, max(1, oldest + window - now), 0, 0
        return (True, 0, config.UPDATE_HOURLY - hour, config.UPDATE_DAILY - day)


@app.get("/api/app/update")
def app_update(request: Request, version_code: int = 0, platform: str = "android"):
    """Latest release for the client. Public: an expired token cannot block an
    update, which is exactly when users need one."""
    if not update_meta_ip.hit(client_ip(request)):
        return err(429, "检查更新过于频繁，请稍后再试", "rate")
    with db.cursor() as c:
        # hidden=1 builds are diagnostic or private: downloadable by code, but
        # never offered as "the latest version".
        row = c.execute(
            "SELECT * FROM releases WHERE COALESCE(hidden, 0) = 0 "
            "ORDER BY version_code DESC LIMIT 1").fetchone()
    if not row:
        return {"update": False, "latest": None, "current": version_code}
    current = version_code if version_code > 0 else None
    return {"update": current is None or current < row["version_code"],
            "current": version_code,
            "latest": release_json(row, current)}


@app.get("/api/app/download/latest")
def app_download_latest(request: Request):
    """Stable link that always resolves to the newest public build.

    Handy for a QR code or a bookmark that must outlive a release. The
    redirect itself is free; the file response charges the quota once, and a
    visitor who has already spent it is sent back to the page with ``wait`` so
    the cap is explained in the page instead of as JSON in the browser.
    """
    with db.cursor() as c:
        row = c.execute(
            "SELECT version_code FROM releases WHERE COALESCE(hidden, 0) = 0 "
            "ORDER BY version_code DESC LIMIT 1").fetchone()
    if row is None:
        return err(404, "还没有发布任何版本", "not_found")
    allowed, wait, _, _ = peek_download(client_ip(request))
    if not allowed:
        return RedirectResponse("/download/?wait={}".format(wait),
                                status_code=302)
    return RedirectResponse(
        "/api/app/download/{}".format(row["version_code"]), status_code=302)


@app.get("/api/app/download/info")
def app_download_info(request: Request):
    """Everything the download page needs in one call: build info plus the
    remaining quota for this address. Never records a download."""
    ip = client_ip(request)
    if not update_meta_ip.hit(ip):
        return err(429, "请求过于频繁，请稍后再试", "rate")
    with db.cursor() as c:
        row = c.execute(
            "SELECT * FROM releases WHERE COALESCE(hidden, 0) = 0 "
            "ORDER BY version_code DESC LIMIT 1").fetchone()
    if row is None:
        return {"latest": None, "allowed": False, "retry_after": 0,
                "remaining_hour": 0, "remaining_day": 0,
                "limit_hour": config.UPDATE_HOURLY,
                "limit_day": config.UPDATE_DAILY, "unlimited": False}
    allowed, wait, left_hour, left_day = peek_download(ip)
    return {
        "latest": {
            "version_code": row["version_code"],
            "version_name": row["version_name"],
            "size": row["size"],
            "sha256": row["sha256"],
            "notes": row["notes"] or "",
            "published_at": row["created_at"],
            "download_url": "/api/app/download/{}".format(row["version_code"]),
        },
        "allowed": allowed,
        "retry_after": wait,
        "remaining_hour": left_hour,
        "remaining_day": left_day,
        "limit_hour": config.UPDATE_HOURLY,
        "limit_day": config.UPDATE_DAILY,
        "unlimited": left_hour < 0,
    }


@app.get("/api/app/download/{version_code}")
def app_download(version_code: int, request: Request):
    with db.cursor() as c:
        row = c.execute("SELECT * FROM releases WHERE version_code=?",
                        (version_code,)).fetchone()
    if row is None:
        return err(404, "没有这个版本", "not_found")
    path = os.path.join(config.APK_DIR, "{}.apk".format(version_code))
    if not os.path.isfile(path):
        return err(404, "安装包已下架", "gone")

    ip = client_ip(request)
    allowed, wait, left_hour, left_day = take_download(ip, version_code)
    if not allowed:
        if wait >= 3600:
            hint = "{} 小时".format((wait + 3599) // 3600)
        else:
            hint = "{} 分钟".format(max(1, wait // 60))
        response = err(429, "下载次数已达上限，请 {}后再试".format(hint), "rate")
        response.headers["Retry-After"] = str(wait)
        return response

    response = serve_file(path, "application/vnd.android.package-archive",
                          request,
                          download_name="Melody-{}.apk".format(row["version_name"]))
    response.headers["X-RateLimit-Limit"] = str(config.UPDATE_HOURLY)
    if left_hour < 0:
        response.headers["X-RateLimit-Remaining"] = "unlimited"
    else:
        response.headers["X-RateLimit-Remaining"] = str(min(left_hour, left_day))
    response.headers["X-RateLimit-Reset"] = str(wait or 3600)
    response.headers["Cache-Control"] = "no-store"
    return response


# --------------------------------------------------------- desktop client
#
# The Windows build versions itself: its version code has nothing to do with
# the APK's, and the two products ship on their own schedule. Rather than
# pretending they are the same feed with a flag, the desktop line gets its own
# table and its own endpoints. The download counters are still the same table,
# split by the platform column, so one address cannot dodge the cap by
# switching from one product to the other.

def desktop_release_json(row, current=None):
    return {
        "version_code": row["version_code"],
        "version_name": row["version_name"],
        "size": row["size"],
        "sha256": row["sha256"],
        "notes": row["notes"] or "",
        "mandatory": bool(row["mandatory"]),
        "published_at": row["created_at"],
        "download_url": "/api/desktop/download/{}".format(row["version_code"]),
        "update": current is None or current < row["version_code"],
        "force": bool(row["mandatory"]),
    }


@app.get("/api/desktop/update")
def desktop_update(request: Request, version_code: int = 0):
    """Latest Windows build. Public, like the APK check: an expired session
    must never be the reason a client cannot update."""
    if not update_meta_ip.hit(client_ip(request)):
        return err(429, "检查更新过于频繁，请稍后再试", "rate")
    with db.cursor() as c:
        row = c.execute(
            "SELECT * FROM desktop_releases ORDER BY version_code DESC LIMIT 1"
        ).fetchone()
    if not row:
        return {"update": False, "latest": None, "current": version_code}
    return {"update": version_code < row["version_code"],
            "current": version_code,
            "latest": desktop_release_json(row, version_code)}


@app.get("/api/desktop/download/info")
def desktop_download_info(request: Request):
    """Build info plus this address's remaining desktop allowance. Read-only:
    the page can describe the cap before a transfer is started."""
    ip = client_ip(request)
    if not update_meta_ip.hit(ip):
        return err(429, "请求过于频繁，请稍后再试", "rate")
    with db.cursor() as c:
        row = c.execute(
            "SELECT * FROM desktop_releases ORDER BY version_code DESC LIMIT 1"
        ).fetchone()
    if row is None:
        return {"latest": None, "allowed": False, "retry_after": 0,
                "remaining_hour": 0, "remaining_day": 0,
                "limit_hour": config.UPDATE_HOURLY,
                "limit_day": config.UPDATE_DAILY, "unlimited": False}
    allowed, wait, left_hour, left_day = peek_download(ip, "desktop")
    return {
        "latest": {
            "version_code": row["version_code"],
            "version_name": row["version_name"],
            "size": row["size"],
            "sha256": row["sha256"],
            "notes": row["notes"] or "",
            "published_at": row["created_at"],
            "download_url": "/api/desktop/download/{}".format(row["version_code"]),
        },
        "allowed": allowed,
        "retry_after": wait,
        "remaining_hour": left_hour,
        "remaining_day": left_day,
        "limit_hour": config.UPDATE_HOURLY,
        "limit_day": config.UPDATE_DAILY,
        "unlimited": left_hour < 0,
    }


@app.get("/api/desktop/download/latest")
def desktop_download_latest(request: Request):
    with db.cursor() as c:
        row = c.execute(
            "SELECT version_code FROM desktop_releases "
            "ORDER BY version_code DESC LIMIT 1").fetchone()
    if row is None:
        return err(404, "还没有发布 Windows 版本", "not_found")
    allowed, wait, _, _ = peek_download(client_ip(request), "desktop")
    if not allowed:
        return RedirectResponse("/download/?win_wait={}".format(wait),
                                status_code=302)
    return RedirectResponse(
        "/api/desktop/download/{}".format(row["version_code"]), status_code=302)


@app.get("/api/desktop/download/{version_code}")
def desktop_download(version_code: int, request: Request):
    with db.cursor() as c:
        row = c.execute("SELECT * FROM desktop_releases WHERE version_code=?",
                        (version_code,)).fetchone()
    if row is None:
        return err(404, "没有这个版本", "not_found")
    path = os.path.join(config.DESKTOP_DIR,
                        "Melody-Setup-{}.exe".format(row["version_name"]))
    if not os.path.isfile(path):
        return err(404, "安装包已下架", "gone")

    ip = client_ip(request)
    allowed, wait, left_hour, left_day = take_download(ip, version_code, "desktop")
    if not allowed:
        if wait >= 3600:
            hint = "{} 小时".format((wait + 3599) // 3600)
        else:
            hint = "{} 分钟".format(max(1, wait // 60))
        response = err(429, "下载次数已达上限，请 {}后再试".format(hint), "rate")
        response.headers["Retry-After"] = str(wait)
        return response

    response = serve_file(path, "application/octet-stream", request,
                          download_name="Melody-Setup-{}.exe".format(
                              row["version_name"]))
    response.headers["X-RateLimit-Limit"] = str(config.UPDATE_HOURLY)
    if left_hour < 0:
        response.headers["X-RateLimit-Remaining"] = "unlimited"
    else:
        response.headers["X-RateLimit-Remaining"] = str(min(left_hour, left_day))
    response.headers["X-RateLimit-Reset"] = str(wait or 3600)
    response.headers["Cache-Control"] = "no-store"
    return response


# ------------------------------------------------------------- card keys
#
# A card is a code bound to one quota. The client never sends the code in
# clear text: it encrypts "<code>|<ts>|<nonce>" with the RSA key served by
# /api/app/pubkey, and this side decrypts it. That keeps the code out of
# access logs, proxy logs and any TLS-terminating hop.
#
# Card lifecycle:
#   unused  --redeem-->  used
#   unused  --destroy-->  revoked
# A card never expires on the shelf. Its valid_days is a duration that starts
# ticking at redemption and lands in users.quota_expires_at; once that passes
# the cloud endpoints answer 403 cloud_expired until the next card is redeemed.

CARD_KEY_PATH = os.path.join(config.DATA_DIR, "card_key.pem")
CARD_ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"   # no 0/O/1/I
CARD_MAX_BATCH = 500
CARD_MIN_MB = 16
CARD_MAX_MB = 131072


def _card_key():
    from cryptography.hazmat.primitives import serialization
    from cryptography.hazmat.primitives.asymmetric import rsa

    if os.path.exists(CARD_KEY_PATH):
        with open(CARD_KEY_PATH, "rb") as fh:
            return serialization.load_pem_private_key(fh.read(), password=None)

    key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    pem = key.private_bytes(
        serialization.Encoding.PEM,
        serialization.PrivateFormat.PKCS8,
        serialization.NoEncryption())
    try:
        fd = os.open(CARD_KEY_PATH, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    except FileExistsError:
        with open(CARD_KEY_PATH, "rb") as fh:
            return serialization.load_pem_private_key(fh.read(), password=None)
    with os.fdopen(fd, "wb") as fh:
        fh.write(pem)
    return key


def _new_card_body(length):
    import secrets

    return "".join(secrets.choice(CARD_ALPHABET) for _ in range(length))


def _norm_card(code):
    return str(code or "").strip().upper().replace(" ", "").replace("-", "")


def _fmt_card(code):
    """Groups a code in fours, keeping any prefix as its own first group."""
    code = _norm_card(code)
    return "-".join(code[i:i + 4] for i in range(0, len(code), 4))


def _norm_prefix(prefix):
    raw = str(prefix or "").strip().upper()
    raw = re.sub(r"[^A-Z0-9]", "", raw)
    return raw[:8]


def _card_status(row, now):
    if row["revoked"]:
        return "revoked"
    if row["used_by"]:
        return "used"
    return "unused"


def _card_status_clause(status):
    """SQL predicate matching _card_status() for list filtering."""
    now = int(time.time())
    if status == "revoked":
        return "c.revoked = 1"
    if status == "used":
        return "c.revoked = 0 AND c.used_by IS NOT NULL"
    if status == "expired":
        # kept for old clients: cards no longer expire before redemption
        return "0 = 1"
    if status == "unused":
        return "c.revoked = 0 AND c.used_by IS NULL"
    # "all" deliberately hides destroyed cards. They are kept for the record
    # and stay reachable through the destroyed filter, but the default view is
    # live stock only.
    return "c.revoked = 0"


def _card_row_json(row, now):
    return {
        "code": _fmt_card(row["code"]),
        "raw_code": row["code"],
        "prefix": row["prefix"] or "",
        "length": row["code_len"] or len(row["code"]),
        "quota_bytes": row["quota_bytes"],
        "mode": (row["mode"] or "set") if "mode" in row.keys() else "set",
        "note": row["note"] or "",
        "batch_id": row["batch_id"] or "",
        "created_at": row["created_at"],
        "expires_at": row["expires_at"] or 0,
        "valid_days": (row["valid_days"] or 0) if "valid_days" in row.keys() else 0,
        "used_at": row["used_at"] or 0,
        "used_by": (row["used_by_name"] or "") if "used_by_name" in row.keys() else "",
        "revoked": bool(row["revoked"]),
        "revoked_at": row["revoked_at"] or 0,
        "status": _card_status(row, now),
    }


def _log_card(c, code, action, actor, detail=""):
    c.execute("INSERT INTO card_events(code, ts, action, actor, detail) "
              "VALUES(?,?,?,?,?)",
              (code, int(time.time()), action, actor or "", detail[:200]))


CARD_SELECT = (
    "SELECT c.code, c.quota_bytes, c.mode, c.note, c.prefix, c.code_len, c.batch_id, "
    "c.created_at, c.expires_at, c.valid_days, c.used_at, c.used_by, "
    "c.created_by, c.revoked, c.revoked_at, "
    "u.username AS used_by_name "
    "FROM cards c LEFT JOIN users u ON u.id = c.used_by ")


@app.get("/api/app/pubkey")
def app_pubkey():
    """Public half of the card key. Safe to expose: it only encrypts."""
    from cryptography.hazmat.primitives import serialization

    pub = _card_key().public_key().public_bytes(
        serialization.Encoding.PEM,
        serialization.PublicFormat.SubjectPublicKeyInfo)
    return {"key": pub.decode("ascii")}


@app.post("/api/cards/redeem")
def card_redeem(payload: dict, request: Request, user=Depends(current_user)):
    """Redeem a card. Body: {"blob": "<base64 RSA-OAEP ciphertext>"}."""
    import base64
    import binascii
    from cryptography.hazmat.primitives import hashes
    from cryptography.hazmat.primitives.asymmetric import padding

    blob = str(payload.get("blob") or "")
    try:
        raw = _card_key().decrypt(
            base64.b64decode(blob),
            padding.OAEP(mgf=padding.MGF1(hashes.SHA256()),
                         algorithm=hashes.SHA256(), label=None))
        code, ts, _nonce = raw.decode("utf-8").split("|", 2)
        ts = int(ts)
    except (ValueError, binascii.Error, Exception):
        return err(400, "兑换码无法识别", "card")

    if abs(int(time.time()) - ts) > 300:
        return err(400, "兑换请求已过期，请重新输入", "card")

    code = _norm_card(code)
    if len(code) < 8 or len(code) > 32:
        return err(400, "兑换码格式不正确", "card")

    now = int(time.time())
    with db.cursor(write=True) as c:
        row = c.execute("SELECT * FROM cards WHERE code = ?", (code,)).fetchone()
        if not row:
            return err(404, "兑换码不存在", "card")
        if row["revoked"]:
            return err(403, "兑换码已销毁", "card")
        if row["used_by"]:
            return err(409, "兑换码已被使用", "card")
        c.execute(
            "UPDATE cards SET used_by = ?, used_at = ? "
            "WHERE code = ? AND used_by IS NULL", (user["id"], now, code))
        if c.rowcount != 1:
            return err(409, "兑换码已被使用", "card")

        # 'add' stacks onto whatever the account already has (capped at the
        # hard ceiling), 'set' replaces it. Old cards default to 'set' so the
        # historical behaviour is unchanged for codes already in the wild.
        mode = (row["mode"] or "set") if "mode" in row.keys() else "set"
        days = (row["valid_days"] or 0) if "valid_days" in row.keys() else 0
        fresh = c.execute("SELECT quota_bytes, quota_expires_at FROM users "
                          "WHERE id = ?", (user["id"],)).fetchone()
        before = fresh["quota_bytes"] if fresh else 0
        current_expiry = (fresh["quota_expires_at"] or 0) if fresh else 0
        if mode == "add":
            after = min(before + row["quota_bytes"], CARD_MAX_MB * 1024 * 1024)
        else:
            after = row["quota_bytes"]

        # The duration starts now. 'add' extends an account that is still
        # running; a permanent account (no expiry and paid quota) never
        # becomes time-limited by topping it up.
        if days <= 0:
            expires = 0
        elif mode == "add" and current_expiry == 0 and before > config.USER_QUOTA:
            expires = 0
        else:
            base = current_expiry if (mode == "add" and current_expiry > now) else now
            expires = base + days * 86400

        c.execute("UPDATE users SET quota_bytes = ?, quota_expires_at = ? "
                  "WHERE id = ?", (after, expires, user["id"]))
        _log_card(c, code, "redeem", user["username"],
                  "{} {} -> {} ({}MB, {}d)".format(
                      mode, before, after, row["quota_bytes"] // (1024 * 1024),
                      days))
    db.audit(client_ip(request), "card_redeem", user["username"])
    left = 0 if not expires else max(0, int((expires - now + 86399) // 86400))
    return {"ok": True, "quota_bytes": after, "mode": mode,
            "previous_bytes": before, "card_bytes": row["quota_bytes"],
            "valid_days": days, "expires_at": expires, "days_left": left}


@app.get("/api/admin/cards")
def admin_cards_list(page: int = 1, size: int = 20, q: str = "",
                     status: str = "all", batch: str = "",
                     user=Depends(require_admin)):
    """Paged list with free-text search and a lifecycle filter.

    Every page also carries the counters and the batch list, so the client
    can draw the filter chips and the batch dropdown without a second call.
    """
    now = int(time.time())
    size = max(1, min(100, size))
    page = max(1, page)
    where = [_card_status_clause(status)]
    args = []
    term = clean_text(q, 64)
    if term:
        like = "%" + term.replace("%", "").replace("_", "") + "%"
        where.append("(c.code LIKE ? OR c.note LIKE ? OR u.username LIKE ? "
                     "OR c.batch_id LIKE ?)")
        args.extend([like, like, like, like])
    if batch:
        where.append("c.batch_id = ?")
        args.append(clean_text(batch, 32))
    clause = " WHERE " + " AND ".join(where)

    with db.cursor() as c:
        total = c.execute("SELECT COUNT(*) FROM cards c "
                          "LEFT JOIN users u ON u.id = c.used_by" + clause,
                          args).fetchone()[0]
        rows = c.execute(
            CARD_SELECT + clause +
            " ORDER BY c.created_at DESC, c.code LIMIT ? OFFSET ?",
            args + [size, (page - 1) * size]).fetchall()
        stats = {}
        for key in ("all", "unused", "used", "expired", "revoked"):
            sql = ("SELECT COUNT(*) FROM cards c LEFT JOIN users u "
                   "ON u.id = c.used_by WHERE " + _card_status_clause(key))
            stats[key] = c.execute(sql).fetchone()[0]
        batches = [r[0] for r in c.execute(
            "SELECT DISTINCT batch_id FROM cards WHERE batch_id <> '' "
            "ORDER BY batch_id DESC LIMIT 50").fetchall()]

    return {
        "items": [_card_row_json(r, now) for r in rows],
        "total": total,
        "page": page,
        "size": size,
        "pages": max(1, (total + size - 1) // size),
        "stats": stats,
        "batches": batches,
        "server_time": now,
    }


@app.get("/api/admin/cards/export.csv")
def admin_cards_export(request: Request, q: str = "", status: str = "all",
                       batch: str = "", user=Depends(require_admin)):
    """CSV of whatever the current filter selects, ready for Excel."""
    import csv
    import io

    now = int(time.time())
    where = [_card_status_clause(status)]
    args = []
    term = clean_text(q, 64)
    if term:
        like = "%" + term.replace("%", "").replace("_", "") + "%"
        where.append("(c.code LIKE ? OR c.note LIKE ? OR u.username LIKE ? "
                     "OR c.batch_id LIKE ?)")
        args.extend([like, like, like, like])
    if batch:
        where.append("c.batch_id = ?")
        args.append(clean_text(batch, 32))

    with db.cursor() as c:
        rows = c.execute(CARD_SELECT + " WHERE " + " AND ".join(where) +
                         " ORDER BY c.created_at DESC, c.code", args).fetchall()

    buf = io.StringIO()
    buf.write("\ufeff")
    writer = csv.writer(buf)
    writer.writerow(["卡密", "状态", "容量MB", "方式", "批次", "备注", "创建时间",
                     "有效期", "使用者", "使用时间"])
    labels = {"unused": "未使用", "used": "已使用",
              "expired": "已过期", "revoked": "已作废"}
    for r in rows:
        writer.writerow([
            _fmt_card(r["code"]),
            labels.get(_card_status(r, now), "未使用"),
            r["quota_bytes"] // (1024 * 1024),
            "叠加" if (r["mode"] or "set") == "add" else "覆盖",
            r["batch_id"] or "",
            r["note"] or "",
            time.strftime("%Y-%m-%d %H:%M", time.localtime(r["created_at"])),
            "不限" if not r["valid_days"] else "激活后 {} 天".format(r["valid_days"]),
            r["used_by_name"] or "",
            time.strftime("%Y-%m-%d %H:%M", time.localtime(r["used_at"]))
            if r["used_at"] else "",
        ])
    db.audit(client_ip(request), "card_export", "{} rows".format(len(rows)))
    filename = "cards-{}.csv".format(time.strftime("%Y%m%d-%H%M%S"))
    return Response(buf.getvalue(), media_type="text/csv; charset=utf-8",
                    headers={"Content-Disposition":
                             'attachment; filename="{}"'.format(filename)})


@app.get("/api/admin/cards/{code}")
def admin_card_detail(code: str, user=Depends(require_admin)):
    now = int(time.time())
    plain = _norm_card(code)
    with db.cursor() as c:
        row = c.execute(CARD_SELECT + " WHERE c.code = ?", (plain,)).fetchone()
        if not row:
            return err(404, "卡密不存在", "card")
        events = c.execute(
            "SELECT ts, action, actor, detail FROM card_events "
            "WHERE code = ? ORDER BY ts DESC, id DESC LIMIT 50",
            (plain,)).fetchall()
    data = _card_row_json(row, now)
    data["events"] = [{"ts": e["ts"], "action": e["action"],
                       "actor": e["actor"], "detail": e["detail"]}
                      for e in events]
    return data


CARD_CODE_RE = re.compile(r"^[A-Z0-9]{8,28}$")


def _norm_custom_code(value):
    """An admin-typed code: letters and digits only, 8-28 after normalising."""
    code = _norm_card(value)
    return code if CARD_CODE_RE.match(code) else None


@app.post("/api/admin/cards")
def admin_cards_create(payload: dict, request: Request,
                       user=Depends(require_admin)):
    """Generate a batch, or register a list of admin-supplied codes.

    Body: {"count": 10, "quota_mb": 512, "prefix": "VIP", "length": 16,
           "valid_days": 30, "mode": "add"|"set", "note": "...",
           "codes": ["VIP2026AAAA", ...]}   # optional custom batch

    ``mode`` is what the code does on redemption: ``add`` stacks the card
    amount onto the account's current quota, ``set`` replaces it. Custom codes
    skip the prefix/length rules but still get the same quota, expiry and mode.
    """
    try:
        count = int(payload.get("count") or 1)
        quota_mb = int(payload.get("quota_mb") or 64)
        length = int(payload.get("length") or 16)
        valid_days = int(payload.get("valid_days") or 0)
    except (TypeError, ValueError):
        return err(400, "数量、容量、长度或有效期不是整数", "card")

    mode = str(payload.get("mode") or "add").strip().lower()
    if mode not in ("add", "set"):
        return err(400, "兑换方式只能是叠加或覆盖", "mode")

    raw_codes = payload.get("codes")
    custom = []
    if isinstance(raw_codes, list) and raw_codes:
        if len(raw_codes) > CARD_MAX_BATCH:
            return err(400, "一次最多导入 {} 张".format(CARD_MAX_BATCH), "count")
        seen = set()
        for item in raw_codes:
            code = _norm_custom_code(item)
            if not code:
                return err(400, "自定义卡密只能包含 A-Z 和 0-9，长度 8-28 位",
                           "code")
            if code not in seen:
                seen.add(code)
                custom.append(code)
        count = len(custom)
    elif raw_codes is not None:
        return err(400, "请至少填写一个卡密", "code")

    prefix = _norm_prefix(payload.get("prefix"))
    note = clean_text(payload.get("note"), 64)

    if count < 1 or count > CARD_MAX_BATCH:
        return err(400, "一次可生成 1-{} 张".format(CARD_MAX_BATCH), "count")
    if quota_mb < CARD_MIN_MB or quota_mb > CARD_MAX_MB:
        return err(400, "单张容量需在 16 MB 到 128 GB 之间", "quota")
    if not custom:
        if length < 8 or length > 20:
            return err(400, "随机位需在 8-20 位之间", "length")
        if len(prefix) + length > 28:
            return err(400, "前缀加随机位不能超过 28 位", "length")
    if valid_days < 0 or valid_days > 3650:
        return err(400, "有效期需在 0-3650 天之间", "expiry")

    quota = quota_mb * 1024 * 1024
    now = int(time.time())
    # valid_days is a duration, not a deadline: it is applied to the account
    # at redemption, so the card itself carries no expiry date.
    expires_at = 0
    batch_id = time.strftime("B%Y%m%d%H%M%S", time.localtime(now)) + \
        "-" + _new_card_body(4)
    made = []
    skipped = []
    with db.cursor(write=True) as c:
        if custom:
            for code in custom:
                exists = c.execute("SELECT 1 FROM cards WHERE code = ?",
                                   (code,)).fetchone()
                if exists:
                    skipped.append({"code": _fmt_card(code), "reason": "已存在"})
                    continue
                c.execute(
                    "INSERT INTO cards(code, quota_bytes, mode, note, prefix, "
                    "code_len, batch_id, created_at, created_by, expires_at, "
                    "valid_days) VALUES(?,?,?,?,?,?,?,?,?,?,?)",
                    (code, quota, mode, note, "", len(code), batch_id, now,
                     user["id"], expires_at, valid_days))
                _log_card(c, code, "create", user["username"],
                          "batch={} custom".format(batch_id))
                made.append(code)
        else:
            guard = 0
            while len(made) < count and guard < count * 20:
                guard += 1
                body = _new_card_body(length)
                code = prefix + body
                try:
                    c.execute(
                        "INSERT INTO cards(code, quota_bytes, mode, note, prefix, "
                        "code_len, batch_id, created_at, created_by, expires_at, "
                        "valid_days) VALUES(?,?,?,?,?,?,?,?,?,?,?)",
                        (code, quota, mode, note, prefix, length, batch_id, now,
                         user["id"], expires_at, valid_days))
                except Exception:
                    continue
                _log_card(c, code, "create", user["username"],
                          "batch={}".format(batch_id))
                made.append(code)
    if not made:
        if skipped:
            return err(409, "这些卡密都已存在", "card")
        return err(500, "生成失败，请重试", "card")
    db.audit(client_ip(request), "card_create",
             "{} cards quota={}MB mode={} batch={}".format(
                 len(made), quota_mb, mode, batch_id))
    return {"ok": True, "codes": [_fmt_card(x) for x in made],
            "skipped": skipped, "batch_id": batch_id, "quota_bytes": quota,
            "mode": mode, "expires_at": expires_at, "count": len(made)}


@app.post("/api/admin/cards/bulk")
def admin_cards_bulk(payload: dict, request: Request,
                     user=Depends(require_admin)):
    """Apply one action to many cards: {"codes": [...], "action": "destroy"}.

    ``destroy`` retires a card in any state, used ones included — the admin
    sees the usage warning in the client and confirms explicitly. ``revoke``
    keeps the older, stricter behaviour for clients that still send it.
    ``extend`` needs ``days`` and adds them to the current expiry, or starts
    from now when the card never expired.
    """
    action = str(payload.get("action") or "")
    codes = payload.get("codes") or []
    if not isinstance(codes, list) or not codes:
        return err(400, "没有选择卡密", "codes")
    if len(codes) > CARD_MAX_BATCH:
        return err(400, "一次最多处理 {} 张".format(CARD_MAX_BATCH), "codes")
    if action not in ("revoke", "extend", "destroy"):
        return err(400, "不支持的操作", "action")
    try:
        days = int(payload.get("days") or 0)
    except (TypeError, ValueError):
        return err(400, "延期天数不是整数", "days")
    if action == "extend" and (days < 1 or days > 3650):
        return err(400, "延期需在 1-3650 天之间", "days")

    done = 0
    failed = []
    now = int(time.time())
    with db.cursor(write=True) as c:
        for raw in codes:
            plain = _norm_card(raw)
            row = c.execute("SELECT * FROM cards WHERE code = ?",
                            (plain,)).fetchone()
            if not row:
                failed.append({"code": raw, "reason": "不存在"})
                continue
            if row["revoked"]:
                failed.append({"code": raw, "reason": "已销毁"})
                continue
            if action == "destroy":
                # no state check on purpose: a used or expired card can still
                # be retired, it just keeps its history
                c.execute("UPDATE cards SET revoked = 1, revoked_at = ? "
                          "WHERE code = ?", (now, plain))
                _log_card(c, plain, "destroy", user["username"],
                          "was " + ("used" if row["used_by"] else "unused"))
                done += 1
                continue
            if action == "revoke":
                if row["used_by"]:
                    failed.append({"code": raw, "reason": "已使用，不能作废"})
                    continue
                c.execute("UPDATE cards SET revoked = 1, revoked_at = ? "
                          "WHERE code = ?", (now, plain))
                _log_card(c, plain, "revoke", user["username"], "批量")
            else:
                if row["used_by"]:
                    failed.append({"code": raw, "reason": "已使用，不能延期"})
                    continue
                base = row["expires_at"] if row["expires_at"] > now else now
                c.execute("UPDATE cards SET expires_at = ? WHERE code = ?",
                          (base + days * 86400, plain))
                _log_card(c, plain, "extend", user["username"],
                          "+{}d".format(days))
            done += 1
    db.audit(client_ip(request), "card_" + action,
             "{} ok / {} failed".format(done, len(failed)))
    return {"ok": True, "done": done, "failed": failed}


@app.delete("/api/admin/cards/{code}")
def admin_cards_revoke(code: str, request: Request,
                       user=Depends(require_admin)):
    """Destroy one card, whatever state it is in. Kept for older clients;
    bulk is the new path. The row survives so the destroyed filter can still
    list it."""
    plain = _norm_card(code)
    now = int(time.time())
    with db.cursor(write=True) as c:
        row = c.execute("SELECT used_by, revoked FROM cards WHERE code = ?",
                        (plain,)).fetchone()
        if not row:
            return err(404, "卡密不存在", "card")
        if row["revoked"]:
            return err(409, "卡密已销毁", "card")
        c.execute("UPDATE cards SET revoked = 1, revoked_at = ? WHERE code = ?",
                  (now, plain))
        _log_card(c, plain, "destroy", user["username"],
                  "was " + ("used" if row["used_by"] else "unused"))
    db.audit(client_ip(request), "card_destroy", plain)
    return {"ok": True}


# ------------------------------------------------------------- announcements
#
# A broadcast feed, not a mailbox. One row is shown to every client until it
# is taken down or its expiry passes. Read state is kept on the device (the
# last id the user dismissed), so the table stays the same size whether there
# are two accounts or two thousand.
#
# Lifecycle:
#   active=1, expires_at=0 or in the future  -> visible
#   active=0                                -> hidden immediately ("take down")
#   expires_at reached                      -> hidden automatically
# Nothing is deleted unless an admin deletes it, so the history stays intact.

ANN_LEVELS = ("info", "important", "warning")
ANN_TITLE_MAX = 80
ANN_BODY_MAX = 2000


def _ann_level(value):
    value = str(value or "").strip().lower()
    return value if value in ANN_LEVELS else "info"


def _ann_body(value):
    """Like clean_text but keeps paragraphs — a notice is prose, not a label."""
    if not value:
        return ""
    value = unicodedata.normalize("NFC", str(value)).replace("\x00", "")
    value = value.replace("\r\n", "\n").replace("\r", "\n")
    value = "\n".join(line.rstrip() for line in value.split("\n")).strip()
    return value[:ANN_BODY_MAX]


def _ann_json(row, now=None):
    now = int(time.time()) if now is None else now
    expires_at = row["expires_at"] or 0
    return {
        "id": row["id"],
        "title": row["title"],
        "body": row["body"] or "",
        "level": _ann_level(row["level"]),
        "pinned": bool(row["pinned"]),
        "active": bool(row["active"]),
        "expires_at": expires_at,
        "expired": bool(expires_at and expires_at <= now),
        "created_at": row["created_at"],
        "updated_at": row["updated_at"],
        "created_by": (row["created_by_name"]
                       if "created_by_name" in row.keys() else ""),
    }


def _ann_visible_clause(now):
    return "a.active = 1 AND (a.expires_at = 0 OR a.expires_at > {})".format(now)


@app.get("/api/app/announce")
def app_announce():
    """Public feed. Auth-free on purpose: a maintenance notice still has to
    reach a client whose token has already expired, and nothing here is
    account-scoped."""
    now = int(time.time())
    with db.cursor() as c:
        rows = c.execute(
            "SELECT a.id, a.title, a.body, a.level, a.pinned, a.active, "
            "a.expires_at, a.created_at, a.updated_at "
            "FROM announcements a WHERE " + _ann_visible_clause(now) +
            " ORDER BY a.pinned DESC, a.created_at DESC LIMIT 20").fetchall()
        version = c.execute(
            "SELECT COALESCE(MAX(updated_at), 0) FROM announcements").fetchone()[0]
    return {"items": [_ann_json(r, now) for r in rows],
            "server_time": now,
            "version": version}


@app.get("/api/admin/announcements")
def admin_announcements(page: int = 1, size: int = 20, q: str = "",
                        status: str = "all", user=Depends(require_admin)):
    now = int(time.time())
    page = max(1, page)
    size = max(1, min(100, size))

    where = ["1 = 1"]
    args = []
    q = clean_text(q, 80)
    if q:
        where.append("(a.title LIKE ? OR a.body LIKE ?)")
        args.extend(["%" + q + "%", "%" + q + "%"])
    if status == "active":
        where.append(_ann_visible_clause(now))
    elif status == "inactive":
        where.append("a.active = 0")
    elif status == "expired":
        where.append("a.active = 1 AND a.expires_at > 0 AND a.expires_at <= {}"
                     .format(now))
    elif status == "pinned":
        where.append(_ann_visible_clause(now) + " AND a.pinned = 1")
    clause = " AND ".join(where)

    with db.cursor() as c:
        total = c.execute("SELECT COUNT(*) FROM announcements a WHERE " + clause,
                          args).fetchone()[0]
        rows = c.execute(
            "SELECT a.*, u.username AS created_by_name FROM announcements a "
            "LEFT JOIN users u ON u.id = a.created_by WHERE " + clause +
            " ORDER BY a.pinned DESC, a.created_at DESC LIMIT ? OFFSET ?",
            args + [size, (page - 1) * size]).fetchall()
        stats = {
            "total": c.execute("SELECT COUNT(*) FROM announcements").fetchone()[0],
            "active": c.execute(
                "SELECT COUNT(*) FROM announcements a WHERE " +
                _ann_visible_clause(now)).fetchone()[0],
            "pinned": c.execute(
                "SELECT COUNT(*) FROM announcements a WHERE " +
                _ann_visible_clause(now) + " AND a.pinned = 1").fetchone()[0],
            "expired": c.execute(
                "SELECT COUNT(*) FROM announcements WHERE active = 1 "
                "AND expires_at > 0 AND expires_at <= ?", (now,)).fetchone()[0],
        }
    pages = max(1, (total + size - 1) // size)
    return {"items": [_ann_json(r, now) for r in rows],
            "total": total, "page": page, "size": size, "pages": pages,
            "stats": stats, "server_time": now}


@app.post("/api/admin/announcements")
def admin_announce_create(payload: dict, request: Request,
                          user=Depends(require_admin)):
    title = clean_text(payload.get("title"), ANN_TITLE_MAX)
    body = _ann_body(payload.get("body"))
    if not title:
        return err(400, "公告标题不能为空", "announce")
    if not body:
        return err(400, "公告内容不能为空", "announce")
    level = _ann_level(payload.get("level"))
    pinned = 1 if payload.get("pinned") else 0
    try:
        expires_at = int(payload.get("expires_at") or 0)
    except (TypeError, ValueError):
        return err(400, "有效期格式不正确", "announce")
    if expires_at and expires_at <= int(time.time()):
        return err(400, "有效期必须晚于现在", "announce")

    now = int(time.time())
    with db.cursor(write=True) as c:
        cur = c.execute(
            "INSERT INTO announcements(title, body, level, pinned, active, "
            "expires_at, created_by, created_at, updated_at) "
            "VALUES(?,?,?,?,1,?,?,?,?)",
            (title, body, level, pinned, expires_at, user["id"], now, now))
        aid = cur.lastrowid
    db.audit(client_ip(request), "announce.create", "#{} {}".format(aid, title))
    return {"ok": True, "id": aid}


@app.patch("/api/admin/announcements/{aid}")
def admin_announce_update(aid: int, payload: dict, request: Request,
                          user=Depends(require_admin)):
    with db.cursor(write=True) as c:
        row = c.execute("SELECT * FROM announcements WHERE id = ?", (aid,)).fetchone()
        if not row:
            return err(404, "公告不存在", "announce")

        title = row["title"]
        body = row["body"] or ""
        level = row["level"]
        pinned = row["pinned"]
        active = row["active"]
        expires_at = row["expires_at"] or 0

        if "title" in payload:
            title = clean_text(payload.get("title"), ANN_TITLE_MAX)
        if "body" in payload:
            body = _ann_body(payload.get("body"))
        if "level" in payload:
            level = _ann_level(payload.get("level"))
        if "pinned" in payload:
            pinned = 1 if payload.get("pinned") else 0
        if "active" in payload:
            active = 1 if payload.get("active") else 0
        if "expires_at" in payload:
            try:
                expires_at = int(payload.get("expires_at") or 0)
            except (TypeError, ValueError):
                return err(400, "有效期格式不正确", "announce")

        if not title:
            return err(400, "公告标题不能为空", "announce")
        if not body:
            return err(400, "公告内容不能为空", "announce")

        c.execute(
            "UPDATE announcements SET title = ?, body = ?, level = ?, "
            "pinned = ?, active = ?, expires_at = ?, updated_at = ? WHERE id = ?",
            (title, body, level, pinned, active, expires_at,
             int(time.time()), aid))
    db.audit(client_ip(request), "announce.update", "#{} {}".format(aid, title))
    return {"ok": True}


@app.delete("/api/admin/announcements/{aid}")
def admin_announce_delete(aid: int, request: Request,
                          user=Depends(require_admin)):
    with db.cursor(write=True) as c:
        row = c.execute("SELECT title FROM announcements WHERE id = ?",
                        (aid,)).fetchone()
        if not row:
            return err(404, "公告不存在", "announce")
        c.execute("DELETE FROM announcements WHERE id = ?", (aid,))
    db.audit(client_ip(request), "announce.delete",
             "#{} {}".format(aid, row["title"]))
    return {"ok": True}


# ------------------------------------------------------------- library sync
#
# Favourites and playlists live on the device in SharedPreferences, keyed by a
# track id that is a hash of the absolute file path. Those ids never match on a
# second device, so the sync endpoints key everything by the file's sha256 —
# the same digest the uploader already stores in tracks.sha256.
#
# Deletions are kept as tombstones (deleted = 1) rather than dropped: a tablet
# that has been offline for a week must learn that the phone removed a song,
# otherwise the first diff it pushes would bring it back.

SYNC_MAX_FAVORITES = 5000
SYNC_MAX_PLAYLISTS = 100
SYNC_MAX_ITEMS = 2000
SYNC_TOMBSTONE_SECONDS = 30 * 86400


def _sha_ok(value):
    """A lowercase 64-char hex digest, or '' when the value is not one."""
    text = str(value or "").strip().lower()
    return text if re.fullmatch(r"[0-9a-f]{64}", text) else ""


@app.get("/api/sync/library")
def sync_library(user=Depends(active_user)):
    """Favourites and playlists for this account, hashes only.

    ``removed`` carries tombstones from the last 30 days so a client can tell
    "I deleted it" from "the other device never had it".
    """
    now = int(time.time())
    cutoff = now - SYNC_TOMBSTONE_SECONDS
    with db.cursor() as c:
        c.execute("SELECT sha256, created_at, deleted FROM user_favorites "
                  "WHERE user_id = ? ORDER BY created_at", (user["id"],))
        favorites = []
        removed_favorites = []
        for r in c.fetchall():
            item = {"sha256": r["sha256"], "at": r["created_at"]}
            if r["deleted"]:
                if r["created_at"] >= cutoff:
                    removed_favorites.append(item)
            else:
                favorites.append(item)

        c.execute("SELECT client_id, name, updated_at, deleted FROM sync_playlists "
                  "WHERE user_id = ? ORDER BY updated_at", (user["id"],))
        rows = c.fetchall()
        playlists = []
        removed_playlists = []
        for row in rows:
            if row["deleted"]:
                if row["updated_at"] >= cutoff:
                    removed_playlists.append({"id": row["client_id"],
                                              "at": row["updated_at"]})
                continue
            c.execute("SELECT sha256, title, artist FROM sync_playlist_items "
                      "WHERE user_id = ? AND client_id = ? ORDER BY position",
                      (user["id"], row["client_id"]))
            playlists.append({
                "id": row["client_id"],
                "name": row["name"],
                "at": row["updated_at"],
                "tracks": [{"sha256": i["sha256"], "title": i["title"],
                            "artist": i["artist"]} for i in c.fetchall()],
            })
    return {"favorites": favorites, "removed_favorites": removed_favorites,
            "playlists": playlists, "removed_playlists": removed_playlists,
            "server_time": now}


@app.post("/api/sync/favorites")
def sync_favorites(payload: dict, user=Depends(active_user)):
    """Incremental: {'add': [sha...], 'remove': [sha...]}."""
    raw_add = payload.get("add") or []
    raw_remove = payload.get("remove") or []
    if not isinstance(raw_add, list) or not isinstance(raw_remove, list):
        return err(400, "add / remove 必须是数组", "favorites")
    if len(raw_add) > SYNC_MAX_FAVORITES or len(raw_remove) > SYNC_MAX_FAVORITES:
        return err(400, "一次同步的收藏过多", "favorites")

    add = [x for x in (_sha_ok(v) for v in raw_add) if x]
    remove = [x for x in (_sha_ok(v) for v in raw_remove) if x]
    now = int(time.time())

    with db.cursor(write=True) as c:
        for sha in add:
            c.execute(
                "INSERT INTO user_favorites(user_id, sha256, created_at, deleted) "
                "VALUES(?,?,?,0) ON CONFLICT(user_id, sha256) DO UPDATE SET "
                "deleted = 0, created_at = excluded.created_at",
                (user["id"], sha, now))
        for sha in remove:
            c.execute("UPDATE user_favorites SET deleted = 1, created_at = ? "
                      "WHERE user_id = ? AND sha256 = ?", (now, user["id"], sha))
        c.execute("SELECT COUNT(*) AS n FROM user_favorites "
                  "WHERE user_id = ? AND deleted = 0", (user["id"],))
        total = c.fetchone()["n"]

    # No audit row here: this fires every time a heart is tapped, and the audit
    # table only keeps the last 5000 entries.
    return {"ok": True, "add": len(add), "remove": len(remove), "total": total}


@app.post("/api/sync/playlists")
def sync_playlists(payload: dict, user=Depends(active_user)):
    """Upsert whole playlists by client uuid, plus a list of deleted uuids.

    Each list is sent complete — it is only a name plus hashes — which avoids
    writing a merge algorithm on both ends. ``at`` guards against an old device
    overwriting a newer edit.
    """
    rows = payload.get("playlists") or []
    deleted = payload.get("deleted") or []
    if not isinstance(rows, list) or not isinstance(deleted, list):
        return err(400, "playlists / deleted 必须是数组", "playlists")
    if len(rows) > SYNC_MAX_PLAYLISTS:
        return err(400, "歌单数量超过上限", "playlists")

    now = int(time.time())
    saved = 0
    stale = []
    with db.cursor(write=True) as c:
        for row in rows:
            if not isinstance(row, dict):
                continue
            client_id = clean_text(row.get("id"), 64)
            if not client_id:
                continue
            name = clean_text(row.get("name"), 80) or "未命名歌单"
            tracks = row.get("tracks") or []
            if not isinstance(tracks, list):
                continue
            if len(tracks) > SYNC_MAX_ITEMS:
                return err(400, "单个歌单曲目过多", "tracks")
            try:
                at = int(row.get("at") or now)
            except (TypeError, ValueError):
                at = now

            c.execute("SELECT updated_at FROM sync_playlists "
                      "WHERE user_id = ? AND client_id = ?",
                      (user["id"], client_id))
            existing = c.fetchone()
            if existing is not None and existing["updated_at"] > at:
                stale.append(client_id)
                continue

            c.execute(
                "INSERT INTO sync_playlists(user_id, client_id, name, updated_at, deleted) "
                "VALUES(?,?,?,?,0) ON CONFLICT(user_id, client_id) DO UPDATE SET "
                "name = excluded.name, updated_at = excluded.updated_at, deleted = 0",
                (user["id"], client_id, name, at))
            c.execute("DELETE FROM sync_playlist_items "
                      "WHERE user_id = ? AND client_id = ?", (user["id"], client_id))
            pos = 0
            for item in tracks:
                if not isinstance(item, dict):
                    continue
                c.execute(
                    "INSERT INTO sync_playlist_items"
                    "(user_id, client_id, position, sha256, title, artist) "
                    "VALUES(?,?,?,?,?,?)",
                    (user["id"], client_id, pos, _sha_ok(item.get("sha256")),
                     clean_text(item.get("title"), 120),
                     clean_text(item.get("artist"), 80)))
                pos += 1
            saved += 1

        for value in deleted:
            client_id = clean_text(value, 64)
            if not client_id:
                continue
            c.execute("UPDATE sync_playlists SET deleted = 1, updated_at = ? "
                      "WHERE user_id = ? AND client_id = ?",
                      (now, user["id"], client_id))
            c.execute("DELETE FROM sync_playlist_items "
                      "WHERE user_id = ? AND client_id = ?", (user["id"], client_id))

    return {"ok": True, "saved": saved, "deleted": len(deleted),
            "stale": stale, "server_time": now}


@app.get("/api/admin/app/unlimited")
def admin_unlimited_list(user=Depends(require_admin)):
    with db.cursor() as c:
        rows = c.execute("SELECT ip, note, created_at FROM unlimited_ips "
                         "ORDER BY created_at").fetchall()
    return {"ips": [{"ip": r["ip"], "note": r["note"],
                     "created_at": r["created_at"]} for r in rows],
            "env": list(config.UNLIMITED_IPS)}


@app.post("/api/admin/app/unlimited")
def admin_unlimited_add(ip: str = Form(...), note: str = Form(""),
                        user=Depends(require_admin)):
    item = (ip or "").strip()
    try:
        ipaddress.ip_network(item, strict=False)
    except ValueError:
        return err(400, "地址或网段不合法", "bad_ip")
    with db.cursor(write=True) as c:
        c.execute("INSERT INTO unlimited_ips(ip, note, created_at) VALUES(?,?,?) "
                  "ON CONFLICT(ip) DO UPDATE SET note=excluded.note",
                  (item, clean_text(note, 120), int(time.time())))
    return {"ok": True, "ip": item}


@app.delete("/api/admin/app/unlimited")
def admin_unlimited_del(ip: str, user=Depends(require_admin)):
    with db.cursor(write=True) as c:
        c.execute("DELETE FROM unlimited_ips WHERE ip=?", ((ip or "").strip(),))
    return {"ok": True}


@app.get("/api/admin/app/releases")
def admin_releases(user=Depends(require_admin)):
    with db.cursor() as c:
        rows = c.execute(
            "SELECT * FROM releases ORDER BY version_code DESC").fetchall()
    return {"releases": [release_json(r) for r in rows]}


@app.post("/api/admin/app/release")
async def admin_release(request: Request,
                        version_code: int = Form(...),
                        version_name: str = Form(...),
                        notes: str = Form(""),
                        mandatory: int = Form(0),
                        min_supported: int = Form(0),
                        file: UploadFile = File(...),
                        user=Depends(require_admin)):
    """Publishes a new APK. Only an admin may call this; it is the single way a
    release enters the update feed."""
    if version_code <= 0:
        return err(400, "version_code 不合法", "bad_version")
    name = clean_text(version_name, 40)
    if not name:
        return err(400, "版本名不能为空", "bad_version")
    # Release notes are multi-line on purpose; clean_text collapses newlines,
    # which would turn the changelog into one long sentence.
    body = (notes or "").replace("\r\n", "\n").replace("\r", "\n").replace("\t", " ")
    body = re.sub(r"\n{3,}", "\n\n", body).strip()[:4000]
    if min_supported < 0 or min_supported > version_code:
        min_supported = 0

    tmp = os.path.join(config.TMP_DIR, "apk-{}.part".format(security.new_id(8)))
    digest = hashlib.sha256()
    size = 0
    head = b""
    try:
        with open(tmp, "wb") as out:
            while True:
                chunk = await file.read(1024 * 1024)
                if not chunk:
                    break
                if not head:
                    head = chunk[:8]
                size += len(chunk)
                if size > config.MAX_APK:
                    raise ValueError("too large")
                digest.update(chunk)
                out.write(chunk)
        if size == 0:
            raise ValueError("empty")
        if not head.startswith(b"PK\x03\x04"):
            raise ValueError("not a zip")
        final = os.path.join(config.APK_DIR, "{}.apk".format(version_code))
        os.replace(tmp, final)
        os.chmod(final, 0o640)
    except ValueError as exc:
        try:
            os.unlink(tmp)
        except OSError:
            pass
        reason = {"too large": "安装包超过上限",
                  "empty": "文件是空的",
                  "not a zip": "这不是一个 APK"}.get(str(exc), "上传失败")
        return err(400, reason, "bad_apk")
    except Exception:
        try:
            os.unlink(tmp)
        except OSError:
            pass
        return err(500, "保存安装包失败", "io")

    now = int(time.time())
    with db.cursor(write=True) as c:
        c.execute("""INSERT INTO releases
                     (version_code, version_name, size, sha256, notes, mandatory,
                      min_supported, created_at)
                     VALUES(?,?,?,?,?,?,?,?)
                     ON CONFLICT(version_code) DO UPDATE SET
                       version_name=excluded.version_name,
                       size=excluded.size,
                       sha256=excluded.sha256,
                       notes=excluded.notes,
                       mandatory=excluded.mandatory,
                       min_supported=excluded.min_supported,
                       created_at=excluded.created_at""",
                  (version_code, name, size, digest.hexdigest(), body,
                   1 if mandatory else 0, min_supported, now))
        # Keep the feed tidy: old installers are dead weight on a small disk.
        rows = c.execute(
            "SELECT version_code FROM releases ORDER BY version_code DESC").fetchall()
        stale = [r["version_code"] for r in rows[config.KEEP_RELEASES:]]
        for old in stale:
            c.execute("DELETE FROM releases WHERE version_code=?", (old,))
    for old in stale:
        try:
            os.unlink(os.path.join(config.APK_DIR, "{}.apk".format(old)))
        except OSError:
            pass

    db.audit(client_ip(request), "release",
             "{} {} {}B".format(version_code, name, size))
    with db.cursor() as c:
        row = c.execute("SELECT * FROM releases WHERE version_code=?",
                        (version_code,)).fetchone()
    return {"ok": True, "latest": release_json(row)}


@app.exception_handler(CloudExpired)
def cloud_expired_error(request: Request, exc: CloudExpired):
    return JSONResponse({"error": "云盘已到期，兑换卡密即可恢复", "code": "cloud_expired"},
                        status_code=403)


@app.exception_handler(HTTPException)
def http_error(request: Request, exc: HTTPException):
    message = exc.detail if isinstance(exc.detail, str) else "请求失败"
    return JSONResponse({"error": message, "code": "http_{}".format(exc.status_code)},
                        status_code=exc.status_code,
                        headers=dict(exc.headers or {}))


# ------------------------------------------------------ expired accounts


def purge_lapsed_accounts():
    """Deletes accounts that stayed over the free allowance for GRACE_DAYS.

    Uploads and downloads are already refused for such an account, so freeing
    space is the only thing it can still do. A week past the expiry with the
    allowance still exceeded means the data was abandoned; files and rows go
    together.
    """
    cutoff = int(time.time()) - GRACE_DAYS * 86400
    victims = []
    with db.cursor(write=True) as c:
        c.execute("SELECT id, username, used_bytes FROM users "
                  "WHERE is_admin = 0 AND quota_expires_at > 0 "
                  "AND quota_expires_at <= ? AND used_bytes > ?",
                  (cutoff, config.USER_QUOTA))
        rows = [dict(r) for r in c.fetchall()]
        for row in rows:
            c.execute("SELECT id, ext FROM tracks WHERE user_id = ?", (row["id"],))
            files = [(t["id"], t["ext"]) for t in c.fetchall()]
            c.execute("DELETE FROM users WHERE id = ?", (row["id"],))
            victims.append((row, files))
    for row, files in victims:
        for tid, ext in files:
            try:
                os.unlink(os.path.join(config.FILES_DIR,
                                       "{}.{}".format(tid, ext)))
            except OSError:
                pass
            remove_subtitles(tid)
            remove_covers(tid)
        db.audit("system", "account_purge",
                 "{} ({}) removed: {} files, {} days over quota".format(
                     row["username"], row["id"], len(files), GRACE_DAYS))
    return len(victims)


def _purge_forever():
    while True:
        try:
            purge_lapsed_accounts()
        except Exception:
            pass
        time.sleep(1800)


@app.on_event("startup")
def startup():
    db.init()
    # one sweep at boot, then every half hour while the service runs
    threading.Thread(target=_purge_forever, name="purge", daemon=True).start()
    # remove stale temporary uploads
    cutoff = time.time() - 6 * 3600
    for name in os.listdir(config.TMP_DIR):
        path = os.path.join(config.TMP_DIR, name)
        try:
            if os.path.getmtime(path) < cutoff:
                os.unlink(path)
        except OSError:
            pass
