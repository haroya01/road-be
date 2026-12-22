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
mkdir "$STATE"/{secrets,keys,approvals}
for name in root DB_PASSWORD pepper; do
  openssl rand -hex 32 | tr -d '\n' > "$STATE/secrets/$name"
done
chmod 644 "$STATE"/secrets/*
docker build --platform linux/arm64 -t "$IMAGE" .
docker compose run --rm --no-deps proxy caddy validate --config /etc/caddy/Caddyfile --adapter caddyfile
if ! docker compose up -d --wait --wait-timeout 240 app; then
  docker compose logs app
  exit 1
fi
docker compose exec -T app curl -fsS -H "Host: api.$DOMAIN" http://127.0.0.1:8080/actuator/health | grep -F '"status":"UP"'
