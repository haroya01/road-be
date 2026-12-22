#!/bin/bash
set -euo pipefail
umask 077
archive=${1:?}
work=$(mktemp -d "${STATE:?}/restore.XXXXXXXX")
trap 'rm -rf "$work"' EXIT
tar -xOf "$archive" road.sql.gz > "$work/road.sql.gz"
tar -xOf "$archive" pepper > "$work/pepper"
gzip -t "$work/road.sql.gz"
[[ $(wc -c < "$work/pepper") -eq 64 ]] || exit 1
grep -Eq '^[0-9a-f]{64}$' "$work/pepper"
running=$(docker compose ps -q app)
[[ -z $running ]] || exit 1
mysql() {
  docker compose exec -T db sh -ec '
    export MYSQL_PWD="$(cat /run/secrets/password)"
    exec mysql -uroad -N -B road
  '
}
tables=$(mysql <<< "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='road'")
[[ $tables == 0 ]] || exit 1
gzip -dc "$work/road.sql.gz" | mysql
cat "$work/pepper" > "$STATE/secrets/pepper"
