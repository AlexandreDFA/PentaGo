#!/usr/bin/env bash
# Only the two new isolated measurement tests; no cluster/deployment/import/load changes.
set -euo pipefail
cd "$(dirname "$0")/.."
umask 077
mkdir -p .local/validation/rnf-completion
out=".local/validation/rnf-completion/$(date -u +%Y%m%dT%H%M%S)-$(git rev-parse --short HEAD)-$$"
mkdir -m 700 "$out"
{ date -u +%FT%TZ; hostname; uname -sm; nproc; free -h; git rev-parse HEAD; } > "$out/platform.txt"
bash scripts/tls-certificates.sh .local/validation/rnf-current/tls > .local/validation/rnf-completion/certificates.log
export LOCAL_UID="$(id -u)" LOCAL_GID="$(id -g)" DOCKER_GID="$(stat -c '%g' /var/run/docker.sock)"
echo 'A medir apenas os dois cenários novos em contentores isolados; pode demorar cerca de três minutos.'
touch "$out/started"
status=0
docker compose -f infrastructure/docker/compose.build.yaml run --rm \
 -e PENTAGO_TLS_ENABLED=true -e PENTAGO_TLS_CA=/workspace/.local/validation/rnf-current/tls/ca.crt \
 integration -Pintegration-tests -pl tests/foundation -am -Dtest=NoSelectedTests \
 -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=RnfTimingIT,RnfQueryRecoveryIT \
 -Dfailsafe.failIfNoSpecifiedTests=false "-Dpentago.rnf.output=/workspace/$out" verify > "$out/measurements.log" 2>&1 || status=$?
for name in RnfTimingIT RnfQueryRecoveryIT; do
 file="tests/foundation/target/failsafe-reports/TEST-pt.uminho.pentago.foundation.$name.xml"
 [[ ! -f "$file" || ! "$file" -nt "$out/started" ]] || cp "$file" "$out/"
done
printf '%s\n' "$status" > "$out/exit-code.txt"
(cd "$out"; find . -type f ! -name SHA256SUMS -print0 | sort -z | xargs -0 sha256sum > SHA256SUMS)
printf 'Resultados e logs: %s\n' "$out"
tar -C .local/validation/rnf-completion -czf .local/PentaGo-medicoes-complementares.tar.gz "$(basename "$out")"
printf '%s\n' "$PWD/.local/PentaGo-medicoes-complementares.tar.gz"
exit "$status"
