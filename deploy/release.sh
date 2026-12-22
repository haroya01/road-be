#!/bin/bash
set -euo pipefail
candidate=${1:?}
current=
if [[ -s current ]]; then
  current=$(<current)
fi

stack() {
  export IMAGE=$1
  shift
  docker compose -p "${COMPOSE_PROJECT_NAME:-road}" -f "releases/${IMAGE##*:}/compose.yaml" "$@"
}

start() {
  stack "$1" up -d --wait --wait-timeout 180
}

if ! start "$candidate"; then
  if [[ -n $current ]]; then
    start "$current" || exit 2
  else
    stack "$candidate" stop proxy app
  fi
  exit 1
fi
if [[ -n $current && $current != "$candidate" ]]; then
  printf '%s\n' "$current" > previous.new
  mv previous.new previous
fi
printf '%s\n' "$candidate" > current.new
mv current.new current
