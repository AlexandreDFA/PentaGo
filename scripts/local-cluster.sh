#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
if docker ps --format '{{.Names}}' | grep -Eq '^k3d-pentago-fresh-'; then
 echo "Recusado: pentago-fresh está ativo. Parar o isolado antes de iniciar pentago." >&2
 exit 2
fi
mkdir -p .local/k3d-storage .local/artifacts
if ! .tools/k3d cluster list -o json | jq -e '.[] | select(.name=="pentago")' >/dev/null; then
 .tools/k3d cluster create pentago --servers 1 --agents 0 --image rancher/k3s:v1.35.5-k3s1 --api-port 127.0.0.1:6550 -p "127.0.0.1:18080:80@loadbalancer" --kubeconfig-update-default=false --kubeconfig-switch-context=false --volume "$PWD/.local/k3d-storage:/var/lib/rancher/k3s/storage@server:0" --volume "$PWD/.local/artifacts:/artifacts@server:0" --wait --timeout 120s
else
 .tools/k3d cluster start pentago --wait
fi
umask 077
.tools/k3d kubeconfig get pentago > .local/kubeconfig
