#!/bin/sh
set -eu
if [ "${1:-}" != import ]; then
  status=0
  /bin/sh "${0%/*}/timetables.sh" || status=$?
  install -d -m 700 -o 10001 -g 10001 "${STATE:?}/stations"
  trap 'docker compose up -d --wait --wait-timeout 180 app' EXIT
  docker compose stop app
  docker compose run --rm --no-deps --entrypoint sh app /bundle/stations.sh import
  exit "$status"
fi
umask 077
MARK_PEPPER=$(cat /run/secrets/pepper)
export MARK_PEPPER
exec java -Xms32m -Xmx128m -Xss512k -XX:MaxMetaspaceSize=160m \
  -XX:ReservedCodeCacheSize=32m -XX:MaxDirectMemorySize=16m \
  -XX:ActiveProcessorCount=2 -XX:+UseSerialGC -XX:+ExitOnOutOfMemoryError \
  -Djava.awt.headless=true -jar app.jar --spring.profiles.active=prod,station-import \
  --spring.main.lazy-initialization=true --server.port=-1 --road.admin.enabled=false \
  --spring.datasource.hikari.maximum-pool-size=2
