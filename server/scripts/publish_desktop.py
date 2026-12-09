#!/usr/bin/env python3
"""Publish a Windows installer to the desktop release feed.

Run it on the server after copying the installer over:

    scp out/Melody-Setup-1.0.1.exe root@host:/tmp/
    cd /opt/melody-cloud
    ./venv/bin/python3 scripts/publish_desktop.py /tmp/Melody-Setup-1.0.1.exe 1.0.1 "更新说明"

It moves the file into data/desktop/Melody-Setup-<version>.exe, records its
size and sha256, and makes it the newest build. Old rows are kept: a client
that was already offered 1.0.0 must still be able to fetch exactly that file.
"""
import argparse
import hashlib
import os
import pwd
import shutil
import sys
import time

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))

from app import config, db  # noqa: E402


def version_code(version):
    """major*10000 + minor*100 + patch, matching the desktop client.

    The pair has to agree: the client sends its own mapping and the server
    only compares integers.
    """
    parts = (version.split(".") + ["0", "0", "0"])[:3]
    try:
        major, minor, patch = (int(p) for p in parts)
    except ValueError:
        raise SystemExit("version must look like 1.0.1")
    return major * 10000 + minor * 100 + patch


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("installer", help="path to Melody-Setup-x.y.z.exe")
    ap.add_argument("version", help="x.y.z")
    ap.add_argument("notes", nargs="?", default="", help="release notes")
    ap.add_argument("--mandatory", action="store_true",
                    help="mark the build as required")
    args = ap.parse_args()

    code = version_code(args.version)
    if not os.path.isfile(args.installer):
        raise SystemExit("no such file: " + args.installer)
    size = os.path.getsize(args.installer)
    if size > config.MAX_DESKTOP:
        raise SystemExit("installer is larger than MC_MAX_DESKTOP")

    digest = hashlib.sha256()
    with open(args.installer, "rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 20), b""):
            digest.update(chunk)
    sha = digest.hexdigest()

    os.makedirs(config.DESKTOP_DIR, mode=0o750, exist_ok=True)
    target = os.path.join(config.DESKTOP_DIR,
                          "Melody-Setup-{}.exe".format(args.version))
    tmp = target + ".part"
    shutil.copyfile(args.installer, tmp)
    os.chmod(tmp, 0o640)
    os.replace(tmp, target)
    # Published from a root shell, the file would stay root:root 0640 and the
    # service user could not read it: uvicorn then sends headers and dies on
    # the first read, which the client sees as a 0-byte download.
    try:
        owner = pwd.getpwnam("melody")
        os.chown(target, owner.pw_uid, owner.pw_gid)
    except KeyError:
        pass

    db.init()
    with db.cursor(write=True) as c:
        c.execute(
            "INSERT INTO desktop_releases"
            "(version_code, version_name, size, sha256, notes, mandatory, created_at) "
            "VALUES(?,?,?,?,?,?,?) "
            "ON CONFLICT(version_code) DO UPDATE SET "
            "version_name=excluded.version_name, size=excluded.size, "
            "sha256=excluded.sha256, notes=excluded.notes, "
            "mandatory=excluded.mandatory",
            (code, args.version, size, sha, args.notes, 1 if args.mandatory else 0,
             int(time.time())))

    print("published {} (code {})".format(args.version, code))
    print("  file   {}".format(target))
    print("  size   {} bytes".format(size))
    print("  sha256 {}".format(sha))


if __name__ == "__main__":
    main()
