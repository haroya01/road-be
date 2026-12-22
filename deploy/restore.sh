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
mysql() {
  docker compose exec -T db sh -ec '
    export MYSQL_PWD="$(cat /run/secrets/password)"
    exec mysql -uroad -N -B road
  '
}
unused() {
  local tables accounts
  tables=$(mysql <<< "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='road'") || return 1
  [[ $tables =~ ^[0-9]+$ ]] || return 1
  [[ $tables != 0 ]] || return 0
  accounts=$(mysql <<< "SELECT COUNT(*) FROM devices") || return 1
  [[ $accounts == 0 ]]
}
clear() {
  mysql <<< "DROP DATABASE road; CREATE DATABASE road"
}
unused || { echo "restore accounts_exist" >&2; exit 1; }
docker compose stop proxy app
running=$(docker compose ps -q app)
[[ -z $running ]] || exit 1
unused || { echo "restore accounts_exist" >&2; exit 1; }
clear
if ! gzip -dc "$work/road.sql.gz" | mysql; then
  clear
  exit 1
fi
cat "$work/pepper" > "$STATE/secrets/pepper"
docker compose up -d --wait --wait-timeout 180
