#!/usr/bin/env bash
# Focused installer checks; fake kubectl runs the transfer in a temporary volume.
set -euo pipefail
cd "$(dirname "$0")/../.."
fixture="$(mktemp -d)"
trap 'rm -rf "$fixture"' EXIT
mkdir -p "$fixture/scripts" "$fixture/infrastructure/osm"
cp scripts/local-osm.sh "$fixture/scripts/"
cp infrastructure/osm/minho.osm.pbf.sha256 "$fixture/infrastructure/osm/"
export OSM_TEST_VOLUME="$fixture/volume"
cat > "$fixture/scripts/local-kubectl.sh" <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
if [[ "$1" == rollout ]]; then exit 0; fi
[[ "$1" == exec && "$2" == -i && "$3" == deployment/ingestion && "$4" == -- ]]
shift 4
[[ "$1" == sh && "$2" == -c ]]
code="${3/directory=\/artifacts\/osm/directory=$OSM_TEST_VOLUME/osm}"
exec sh -c "$code" "$4" "$5"
MOCK
chmod +x "$fixture/scripts/local-kubectl.sh"
source_file="$fixture/regional file.osm.pbf"
printf '\000\000\000\013\012\011OSMHeaderfixture' > "$source_file"
sha256sum "$source_file" > "$source_file.sha256"
run() { bash "$fixture/scripts/local-osm.sh" "$@"; }
must_fail() {
  if "$@" > "$fixture/failure.log" 2>&1; then
    echo "Falha: esperava rejeição de $*" >&2; exit 1
  fi
}

must_fail run --check "$fixture/absent.osm.pbf"
run --check "$source_file"
[[ ! -e "$OSM_TEST_VOLUME" ]]
run "$source_file"
cmp "$source_file" "$OSM_TEST_VOLUME/osm/minho.osm.pbf"
run "$source_file" # Idempotent installation.
[[ ! -d "$OSM_TEST_VOLUME/osm/.provided.lock" ]]

printf 'different asset' >> "$source_file"
sha256sum "$source_file" > "$source_file.sha256"
must_fail run "$source_file"
[[ "$(cat "$OSM_TEST_VOLUME/osm/minho.osm.pbf" | od -An -v -tx1 | tr -d ' \n')" == 0000000b0a094f534d48656164657266697874757265 ]]
[[ ! -d "$OSM_TEST_VOLUME/osm/.provided.lock" ]]

printf 'corruption' >> "$source_file"
must_fail run --check "$source_file" # Checksum mismatch, before cluster calls.
printf 'not a pbf' > "$source_file"
sha256sum "$source_file" > "$source_file.sha256"
must_fail run --check "$source_file" # Even with a matching checksum.
echo 'PASS: falta de ficheiro, cabeçalho, checksum, cópia, idempotência e preservação do destino.'
