#!/bin/sh
set -eu
code=$(cd "${0%/*}/timetables" && pwd)
install -d -m 700 -o 10001 -g 10001 "${STATE:?}/timetables"
exec systemd-run --quiet --wait --collect --pipe --unit=road-timetables \
  -p MemoryMax=300M -p MemorySwapMax=0 -p RuntimeMaxSec=600 -p TasksMax=16 -p Nice=10 \
  -p ProtectSystem=strict -p ProtectHome=yes -p PrivateTmp=yes -p PrivateDevices=yes \
  -p NoNewPrivileges=yes -p "CapabilityBoundingSet=CAP_SETUID CAP_SETGID" -p RestrictSUIDSGID=yes \
  -p "RestrictAddressFamilies=AF_INET AF_INET6 AF_UNIX" -p IPAddressDeny=169.254.169.254 \
  -p "TemporaryFileSystem=$STATE:ro" -p "BindReadOnlyPaths=$code" -p "BindPaths=$STATE/timetables" \
  /usr/bin/setpriv --reuid=10001 --regid=10001 --clear-groups /usr/bin/python3 -B -E -s "$code/build.py" "$STATE/timetables"
