#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
export LOCAL_UID="$(id -u)" LOCAL_GID="$(id -g)"
service=build
if [ "${1:-}" = "--integration" ]; then
  shift
  service=integration
  export DOCKER_GID="$(stat -c '%g' /var/run/docker.sock)"
  if [ "$#" -eq 0 ]; then set -- verify; fi
  set -- -Pintegration-tests "$@"
fi
if [ "$#" -eq 0 ]; then set -- verify; fi
exec docker compose -f infrastructure/docker/compose.build.yaml run --rm "$service" "$@"
