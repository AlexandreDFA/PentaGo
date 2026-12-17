#!/usr/bin/env bash
# K3s supplies the pinned distribution's Traefik and Metrics Server.
set -euo pipefail
cd "$(dirname "$0")/.."
for deployment in metrics-server traefik; do
  for attempt in $(seq 1 90); do
    if .tools/kubectl --kubeconfig .local/kubeconfig --context k3d-pentago -n kube-system get "deployment/$deployment" >/dev/null 2>&1; then break; fi
    sleep 2
  done
  .tools/kubectl --kubeconfig .local/kubeconfig --context k3d-pentago -n kube-system rollout status "deployment/$deployment" --timeout=180s
done
