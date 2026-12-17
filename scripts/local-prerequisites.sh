#!/usr/bin/env bash
# Read-only prerequisites for the current Linux/WSL2, amd64 installation scripts.
set -euo pipefail
cd "$(dirname "$0")/.."
[[ "$(uname -s)" == Linux && "$(uname -m)" == x86_64 ]] || {
  echo 'Os scripts atuais exigem Linux x86_64; em Windows usar Ubuntu no WSL 2.' >&2; exit 1
}
for tool in bash git docker curl jq openssl tar bzip2 sha256sum awk od dd tr flock find stat sed grep cut df; do
  command -v "$tool" >/dev/null || { echo "Ferramenta em falta: $tool" >&2; exit 1; }
done
docker compose version >/dev/null
docker info >/dev/null
case "${PENTAGO_OSM_MODE:-automatic}" in
  automatic) ;;
  provided) bash scripts/local-osm.sh --check ;;
  *) echo 'PENTAGO_OSM_MODE deve ser automatic ou provided.' >&2; exit 1 ;;
esac
available="$(df -Pk . | awk 'NR==2 {print $4}')"
[[ "$available" -ge 31457280 ]] || { echo 'São necessários pelo menos 30 GiB livres para instalar e construir a região.' >&2; exit 1; }
echo 'Pré-requisitos básicos disponíveis. Isto não valida uma instalação completa.'
