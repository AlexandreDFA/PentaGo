#!/usr/bin/env bash
# Install a supplied regional PBF; never replace a different existing asset.
set -euo pipefail
cd "$(dirname "$0")/.."

check_only=false
if [[ "${1:-}" == --check ]]; then check_only=true; shift; fi
if [[ "$#" -gt 1 ]]; then
  echo 'Uso: bash scripts/local-osm.sh [--check] [ficheiro.osm.pbf]' >&2; exit 2
fi
source_file="${1:-${PENTAGO_OSM_FILE:-data/osm/minho.osm.pbf}}"
[[ -r "$source_file" && -s "$source_file" ]] || {
  echo "PBF regional em falta: $source_file. Consultar docs/INSTALLATION.md." >&2; exit 1
}
reference="${source_file}.sha256"
[[ -f "$reference" ]] || reference=infrastructure/osm/minho.osm.pbf.sha256
expected="${PENTAGO_OSM_SHA256:-$(awk 'NR==1 {print $1; exit}' "$reference")}"
[[ "$expected" =~ ^[a-f0-9]{64}$ ]] || { echo 'Checksum SHA-256 inválido.' >&2; exit 1; }
actual="$(sha256sum < "$source_file")"
actual="${actual%% *}"
[[ "$actual" == "$expected" ]] || { echo 'O checksum do PBF não corresponde à referência.' >&2; exit 1; }
# Check the length-delimited PBF BlobHeader rather than trusting its extension.
read -r -a bytes <<< "$(od -An -tu1 -N4 -- "$source_file")"
[[ "${#bytes[@]}" == 4 ]] || { echo 'Cabeçalho PBF incompleto.' >&2; exit 1; }
length=$((bytes[0]*16777216 + bytes[1]*65536 + bytes[2]*256 + bytes[3]))
[[ "$length" -ge 1 && "$length" -le 65536 ]] || { echo 'Cabeçalho PBF inválido.' >&2; exit 1; }
header="$(dd if="$source_file" bs=1 skip=4 count="$length" status=none | od -An -v -tx1 | tr -d ' \n')"
[[ "$header" == *4f534d486561646572* ]] || { echo 'O ficheiro não contém um cabeçalho OSMHeader.' >&2; exit 1; }
echo "PBF regional verificado: $actual"
if [[ "$check_only" == true ]]; then exit 0; fi

kube=(scripts/local-kubectl.sh)
"${kube[@]}" rollout status deployment/ingestion --timeout=300s
# Stream through kubectl: no dependency on host PVC paths, kubectl cp or tar.
# Check both the received bytes and an existing destination before atomic rename.
"${kube[@]}" exec -i deployment/ingestion -- sh -c '
  set -eu
  expected=$1
  directory=/artifacts/osm
  target=$directory/minho.osm.pbf
  mkdir -p "$directory"
  temporary=$(mktemp "$directory/.provided-XXXXXX")
  locked=false
  cleanup() {
    rm -f "$temporary"
    if [ "$locked" = true ]; then rmdir "$directory/.provided.lock"; fi
  }
  trap cleanup EXIT
  cat > "$temporary"
  actual=$(sha256sum "$temporary"); actual=${actual%% *}
  [ "$actual" = "$expected" ] || { echo "Checksum recebido inválido." >&2; exit 1; }
  mkdir "$directory/.provided.lock" || { echo "Outra instalação OSM está em curso." >&2; exit 1; }
  locked=true
  if [ -e "$target" ]; then
    existing=$(sha256sum "$target"); existing=${existing%% *}
    [ "$existing" = "$expected" ] || {
      echo "Existe um PBF diferente; substituição automática recusada." >&2; exit 1;
    }
  else
    chmod 0644 "$temporary"
    mv "$temporary" "$target"
  fi
  echo "PBF disponível em $target; aquisição OSM automática permanece desativada por defeito."
' sh "$actual" < "$source_file"
