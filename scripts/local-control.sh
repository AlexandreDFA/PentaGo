#!/usr/bin/env bash
# Lifecycle of the main PentaGo environment only. Never prune Docker globally.
set -euo pipefail
cd "$(dirname "$0")/.."
command="${1:-status}"
case "$command" in
  status)
    .tools/k3d cluster list
    scripts/local-kubectl.sh get deployments,statefulsets,jobs,pvc
    ;;
  stop) .tools/k3d cluster stop pentago ;;
  start)
    .tools/k3d cluster list -o json | jq -e '.[] | select(.name=="pentago")' >/dev/null || { echo 'Instalar primeiro com scripts/local-up.sh.' >&2; exit 1; }
    scripts/local-cluster.sh
    ;;
  reset)
    [[ "${2:-}" == --confirm-pentago ]] || { echo 'Irreversível: usar scripts/local-control.sh reset --confirm-pentago após guardar um checkpoint Git.' >&2; exit 2; }
    [[ -z "$(git status --porcelain --untracked-files=no)" ]] || { echo 'Guardar primeiro as alterações num checkpoint Git.' >&2; exit 1; }
    echo "Checkpoint: $(git rev-parse --short HEAD)"
    .tools/k3d cluster list -o json | jq '.[] | select(.name=="pentago")'
    printf '%s\n' 'Eliminar exclusivamente: cluster pentago, respetivos volumes K3d, .local/k3d-storage, .local/artifacts e credenciais/configuração dessa instalação.'
    # Refuse to leave a running tunnel pointing at a different future installation.
    for pid in $(pgrep -f 'cloudflared.*tunnel' 2>/dev/null || true); do
      executable="$(readlink "/proc/$pid/exe" 2>/dev/null || true)"
      if [[ "${executable##*/}" == cloudflared* && "$(readlink "/proc/$pid/cwd" 2>/dev/null || true)" == "$PWD" ]]; then
        echo "Fechar primeiro o túnel PentaGo (PID $pid)." >&2; exit 1
      fi
    done
    if .tools/k3d cluster list -o json | jq -e '.[] | select(.name=="pentago")' >/dev/null; then
      .tools/k3d cluster delete pentago
    fi
    for directory in .local/k3d-storage .local/artifacts; do
      [[ ! -L "$directory" ]] || { echo 'Diretório symlink recusado.' >&2; exit 1; }
      if [[ -d "$directory" ]]; then
        docker run --rm -v "$PWD/$directory:/cleanup:Z" busybox:1.37.0@sha256:a7dbc319b1438115a207e11930dc4bb3e643dcb3ec0bdd694bb36cd8fad289ec sh -c 'find /cleanup -mindepth 1 -maxdepth 1 -exec rm -rf -- {} +'
        rmdir "$directory"
      fi
    done
    rm -f .local/k8s.env .local/kubeconfig .local/installation.env .local/images.env
    rm -rf .local/install .local/images
    echo 'Ambiente principal eliminado. Código, documentação, Git e outros projetos preservados.'
    ;;
  *) echo 'Uso: scripts/local-control.sh {status|stop|start|reset --confirm-pentago}' >&2; exit 2 ;;
esac
