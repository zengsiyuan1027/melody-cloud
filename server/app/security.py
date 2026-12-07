"""Password hashing, bearer tokens and rate limiting."""
import base64
import hashlib
import hmac
import os
import secrets
import threading
import time
from collections import deque

from . import config

# ---------------------------------------------------------------- passwords

_DUMMY = None


def _fmt(n, r, p, salt, digest):
    return "scrypt${}${}${}${}${}".format(
        n, r, p,
        base64.b64encode(salt).decode(),
        base64.b64encode(digest).decode(),
    )


def hash_password(password):
    salt = os.urandom(16)
    digest = hashlib.scrypt(password.encode("utf-8"), salt=salt,
                            n=config.SCRYPT_N, r=config.SCRYPT_R,
                            p=config.SCRYPT_P, dklen=32, maxmem=64 * 1024 * 1024)
    return _fmt(config.SCRYPT_N, config.SCRYPT_R, config.SCRYPT_P, salt, digest)


def verify_password(password, stored):
    try:
        scheme, n, r, p, salt_b64, digest_b64 = stored.split("$")
        if scheme != "scrypt":
            return False
        salt = base64.b64decode(salt_b64)
        expected = base64.b64decode(digest_b64)
        actual = hashlib.scrypt(password.encode("utf-8"), salt=salt,
                                n=int(n), r=int(r), p=int(p),
                                dklen=len(expected), maxmem=64 * 1024 * 1024)
        return hmac.compare_digest(actual, expected)
    except Exception:
        return False


def burn_time(password):
    """Run a hash for unknown accounts so login timing does not leak existence."""
    global _DUMMY
    if _DUMMY is None:
        _DUMMY = hash_password("melody-dummy-password")
    verify_password(password, _DUMMY)


# ---------------------------------------------------------------- tokens

def new_token():
    return secrets.token_urlsafe(32)


def token_hash(token):
    return hashlib.sha256(token.encode("utf-8")).hexdigest()


def new_id(nbytes=16):
    return secrets.token_hex(nbytes)


# ---------------------------------------------------------------- validation

USERNAME_RE = __import__("re").compile(r"^[A-Za-z0-9][A-Za-z0-9_.-]{2,31}$")


def valid_username(name):
    return bool(name) and bool(USERNAME_RE.match(name))


def password_problem(password):
    if not isinstance(password, str):
        return "密码格式不正确"
    if len(password) < 8:
        return "密码至少 8 位"
    if len(password) > 128:
        return "密码最多 128 位"
    if password.lower() in {"12345678", "password", "11111111", "qwertyui"}:
        return "密码过于简单"
    return None


# ---------------------------------------------------------------- rate limit

class Window:
    """Sliding-window counter keyed by an arbitrary string."""

    def __init__(self, limit, seconds):
        self.limit = limit
        self.seconds = seconds
        self._data = {}
        self._lock = threading.Lock()

    def hit(self, key, cost=1):
        now = time.time()
        with self._lock:
            bucket = self._data.get(key)
            if bucket is None:
                bucket = deque()
                self._data[key] = bucket
            while bucket and bucket[0] < now - self.seconds:
                bucket.popleft()
            if len(bucket) + cost > self.limit:
                return False
            bucket.extend([now] * cost)
            if len(self._data) > 20000:
                self._sweep(now)
            return True

    def _sweep(self, now):
        dead = [k for k, v in self._data.items() if not v or v[-1] < now - self.seconds]
        for k in dead:
            self._data.pop(k, None)

    def reset(self, key):
        with self._lock:
            self._data.pop(key, None)

    def count(self, key):
        now = time.time()
        with self._lock:
            bucket = self._data.get(key) or ()
            return sum(1 for t in bucket if t >= now - self.seconds)


# Login: 8 attempts per IP per 5 min, 8 per account per 5 min.
login_ip = Window(8, 300)
login_user = Window(8, 300)
register_ip = Window(3, 3600)
upload_ip = Window(120, 3600)
general_ip = Window(600, 60)


class Lockout:
    """Progressive lockout after repeated failures for one account+ip pair."""

    def __init__(self):
        self._hits = {}
        self._lock = threading.Lock()

    def failed(self, key):
        with self._lock:
            n, until = self._hits.get(key, (0, 0))
            n += 1
            # 6 failures -> 1 min, then doubling, capped at 30 min
            delay = 0 if n < 6 else min(60 * (2 ** (n - 6)), 1800)
            self._hits[key] = (n, time.time() + delay)
            if len(self._hits) > 20000:
                for k, v in list(self._hits.items()):
                    if v[1] < time.time() - 3600:
                        self._hits.pop(k, None)
            return delay

    def blocked_for(self, key):
        with self._lock:
            _, until = self._hits.get(key, (0, 0))
            return max(0, int(until - time.time()))

    def clear(self, key):
        with self._lock:
            self._hits.pop(key, None)


lockout = Lockout()
