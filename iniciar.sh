#!/usr/bin/env bash
# ZIP distribution: supply an image tag without requiring a Git checkout.
set -euo pipefail
cd -P "$(dirname "$0")"
if (( $# )); then
  echo 'Uso: bash iniciar.sh (opções através das variáveis PENTAGO_*)' >&2
  exit 2
fi
revision="$(cat SOURCE_REVISION)"
[[ "$revision" =~ ^[a-f0-9]{40}$ ]] || { echo 'SOURCE_REVISION inválido.' >&2; exit 1; }
if command -v docker >/dev/null 2>&1; then
  if storage="$(docker inspect --format '{{range .Mounts}}{{if eq .Destination "/var/lib/rancher/k3s/storage"}}{{.Source}}{{end}}{{end}}' k3d-pentago-server-0 2>/dev/null)"; then
    [[ "$storage" == "$PWD/.local/k3d-storage" ]] || {
      echo 'Já existe um cluster pentago associado a outra pasta, mesmo que esteja parado.' >&2
      echo 'Usar a instalação original ou um ambiente Docker sem esse cluster; copiar a pasta não isola a instalação.' >&2
      exit 1
    }
  fi
fi
export PENTAGO_IMAGE_TAG="${PENTAGO_IMAGE_TAG:-entrega-${revision:0:12}-$(date -u +%Y%m%dT%H%M%S)}"
exec bash scripts/local-up.sh
