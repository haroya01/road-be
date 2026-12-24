#!/bin/bash
set -euo pipefail
mkdir -p build
export STATE
STATE=$(mktemp -d "$PWD/build/smoke.XXXXXXXX")
export COMPOSE_PROJECT_NAME=road-smoke-$$
export IMAGE=road-smoke:$$
export DOMAIN=example.invalid CONTACT=unused SUPPORT_EMAIL=unused
export APPLE_BUNDLE_ID=com.example.smoke APP_ATTEST_ENVIRONMENT=production
export APP_ATTEST_APP_ID=AAAAAAAAAA.com.example.smoke
export S3_BUCKET=smoke-test S3_REGION=ap-northeast-1
export COMPOSE_FILE="deploy/compose.yaml:$STATE/network.yaml"

cat > "$STATE/network.yaml" <<'YAML'
services:
  db:
    volumes:
      - mysql:/var/lib/mysql
  proxy:
    ports: !override ["127.0.0.1::443", "127.0.0.1::8443"]
    volumes: !override ["${STATE}/Caddyfile:/etc/caddy/Caddyfile:ro", "./site:/srv/site:ro"]
    command: !override ["caddy", "run", "--config", "/etc/caddy/Caddyfile"]
volumes:
  mysql:
networks:
  edge:
    driver_opts: !reset {}
  database:
    driver_opts: !reset {}
YAML

cleanup() {
  docker compose down -v
  docker image rm "$IMAGE" >/dev/null || :
  rm -rf "$STATE"
}
trap cleanup EXIT
mkdir "$STATE"/{secrets,keys,approvals,status}
chmod 777 "$STATE/approvals"
for name in root DB_PASSWORD pepper; do
  openssl rand -hex 32 | tr -d '\n' > "$STATE/secrets/$name"
done
chmod 644 "$STATE"/secrets/*
docker build --platform linux/arm64 -t "$IMAGE" .
docker compose -f deploy/compose.yaml run --rm --no-deps proxy caddy validate --config /etc/caddy/Caddyfile --adapter caddyfile
sed '1a\
\	local_certs
' deploy/Caddyfile > "$STATE/Caddyfile"
if ! docker compose up -d --wait --wait-timeout 240 app; then
  docker compose logs app
  exit 1
fi
docker compose exec -T app curl -fsS -H "Host: api.$DOMAIN" http://127.0.0.1:8080/actuator/health | grep -F '"status":"UP"'

docker compose exec -T app curl -s -H "Host: api.$DOMAIN" -w ' %{http_code}' http://127.0.0.1:8080/api/timetables | grep -Fx '{"error":"not_found"} 404'
docker compose exec -T app sh -c 'test -r /bundle/timetables/build.py && ! test -w /var/lib/road-timetables'
docker compose exec -T app sh -c 'test -w /run/road-admin'
sql() {
  docker compose exec -T db sh -c 'MYSQL_PWD=$(cat /run/secrets/password) mysql -uroad -N -B road'
}
keys() {
  sql <<< 'select id, sha2(concat(public_key, private_key), 256) from observed_keys order by id'
}
for _ in {1..30}; do
  if [[ $(keys | wc -l) -eq 5 ]]; then break; fi
  sleep 1
done
before=$(keys)
[[ $(wc -l <<< "$before") -eq 5 ]]
sql <<'SQL'
insert into observed_times values ('line', 'from', 'weekday', 'to', '2026-01-02', 500, '', '', 1);
insert into observed_grants values (unhex(sha2('grant', 256)), '2026-01-02', 1);
insert into observed_spent values ('2026Q1', unhex(sha2('spent', 256)));
insert into observed_minutes values ('line', 'from', 'weekday', 'to', '2026-01-01', 500, '', '', 2);
SQL
bash deploy/backup.sh "$STATE/backup.tar"
bash deploy/restore.sh "$STATE/backup.tar"
[[ $(keys) == "$before" ]]
[[ $(sql <<< 'select (select count(*) from observed_times), (select count(*) from observed_grants), (select count(*) from observed_spent), (select count(*) from observed_minutes)') == $'0\t0\t0\t1' ]]
sql <<< 'delete from observed_minutes where days > 0'
sql <<'SQL'
insert into devices (id, token_hash, nickname, nickname_key, mark, created_at)
values (uuid_to_bin(uuid()), unhex(sha2('smoke', 256)), 'smoke', 'smoke', '0123456789abcdef', utc_timestamp());
SQL
docker compose up -d --wait --wait-timeout 60 proxy
export PUBLIC_PORT INTERNAL_PORT
PUBLIC_PORT=$(docker compose port proxy 443)
INTERNAL_PORT=$(docker compose port proxy 8443)
if ! node .github/admin.cjs; then
  docker compose logs app proxy | tail -40
  exit 1
fi
site() {
  curl -ksSf --resolve "$DOMAIN:${PUBLIC_PORT##*:}:127.0.0.1" "https://$DOMAIN:${PUBLIC_PORT##*:}$1"
}
site /timetables | grep -F '<h1>実測の時刻データ</h1>'
site /timetables.csv | grep -F 'operator,line,line_id'
site /privacy | grep -F '<h1>プライバシーポリシー</h1>'
docker compose stop app
[[ $(curl -ksS -o /dev/null -w '%{http_code}' --resolve "api.$DOMAIN:${PUBLIC_PORT##*:}:127.0.0.1" -X POST -H 'X-Observed-Ticket: smoke-ticket' "https://api.$DOMAIN:${PUBLIC_PORT##*:}/api/observed/times") == 502 ]]
docker compose logs proxy > "$STATE/proxy.log"
grep -q '/api/observed/times' "$STATE/proxy.log"
if grep -q smoke-ticket "$STATE/proxy.log"; then exit 1; fi
