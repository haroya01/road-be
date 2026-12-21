import hashlib
import os
from pathlib import Path
import secrets
import sys
import time
import uuid


def issue(purpose, directory, terminal):
    if purpose not in ("INITIAL", "RECOVER") or not terminal.isatty():
        raise SystemExit(2)
    directory.mkdir(mode=0o700, exist_ok=True)
    stat = directory.stat()
    if stat.st_uid != os.geteuid() or stat.st_mode & 0o077:
        raise SystemExit(1)
    identifier = str(uuid.uuid4())
    secret = secrets.token_urlsafe(32)
    digest = hashlib.sha256(secret.encode()).hexdigest()
    with (directory / identifier).open("x", encoding="ascii") as output:
        output.write(f"{purpose} {int(time.time())} {digest}")
    terminal.write(f"{purpose}  {identifier}.{secret}\n")


if __name__ == "__main__":
    os.umask(0o077)
    if len(sys.argv) != 2:
        raise SystemExit(2)
    with open("/dev/tty", "w", encoding="ascii") as tty:
        issue(sys.argv[1], Path(os.getenv("ROAD_ADMIN_APPROVAL_DIR", "/run/road-admin")), tty)
