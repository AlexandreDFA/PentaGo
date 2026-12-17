#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
exec .tools/kubectl --kubeconfig .local/kubeconfig --context k3d-pentago -n pentago "$@"
