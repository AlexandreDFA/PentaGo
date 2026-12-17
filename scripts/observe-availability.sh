#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
umask 077
mkdir -p .local/rnf
exec 9>.local/rnf/availability.lock
flock -n 9 || exit 0
docker run --rm --network host -e NODE_EXTRA_CA_CERTS=/workspace/.local/tls/ca.crt --user "$(id -u):$(id -g)" -v "$PWD:/workspace:Z" -w /workspace \
 node:22.22.2-bookworm-slim@sha256:9f6d5975c7dca860947d3915877f85607946403fc55349f39b4bc3688448bb6e \
 node scripts/observe-availability.mjs "$@"
