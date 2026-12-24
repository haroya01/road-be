#!/bin/bash
set -euo pipefail
umask 077
target=${1:?}
[[ ! -e $target ]] || exit 1
work=$(mktemp -d "${STATE:?}/backup.XXXXXXXX")
trap 'rm -rf "$work"' EXIT
docker compose exec -T db sh -ec '
  export MYSQL_PWD="$(cat /run/secrets/password)"
  dump() {
    mysqldump -uroad --single-transaction --quick --no-tablespaces \
      --set-gtid-purged=OFF --hex-blob --skip-add-drop-table "$@"
  }
  without_rows="observed_times observed_grants observed_spent"
  ignored=
  for table in $without_rows; do ignored="$ignored --ignore-table=road.$table"; done
  dump $ignored road
  dump --no-data road $without_rows
' | gzip > "$work/road.sql.gz"
cp "$STATE/secrets/pepper" "$work/pepper"
COPYFILE_DISABLE=1 tar -C "$work" -cf "$work/archive" road.sql.gz pepper
mv "$work/archive" "$target"
install -d -m 755 "$STATE/status"
touch "$STATE/status/backup"
chmod 644 "$STATE/status/backup"
