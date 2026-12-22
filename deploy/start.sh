#!/bin/sh
set -eu
MARK_PEPPER=$(cat /run/secrets/pepper)
export MARK_PEPPER
exec java -Xms128m -Xmx416m -Xss512k -XX:MaxMetaspaceSize=192m \
  -XX:ReservedCodeCacheSize=64m -XX:MaxDirectMemorySize=48m \
  -XX:ActiveProcessorCount=2 -XX:+UseSerialGC -XX:+ExitOnOutOfMemoryError \
  -Djava.awt.headless=true -jar app.jar
