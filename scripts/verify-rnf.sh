#!/usr/bin/env bash
# Bounded public reads + optional isolated tests/load/backup. Never acquires GTFS, approves or builds MOTIS.
set -euo pipefail
cd "$(dirname "$0")/.."
umask 077
base=https://127.0.0.1:18080; isolated=false; load=false; backup=false; remote=''; offline=false
while (( $# )); do
 case "$1" in
  --base-url) base="${2:?URL necessária}"; shift 2;;
  --isolated-tests) isolated=true; shift;;
  --load-100) load=true; shift;;
  --backup) backup=true; shift;;
  --backup-remote) remote="${2:?Destino SSH necessário}"; backup=true; shift 2;;
  --offline) offline=true; shift;;
  *) echo 'Uso: verify-rnf.sh [--base-url URL] [--isolated-tests] [--load-100] [--backup] [--backup-remote user@host:/pasta/nova] [--offline]' >&2; exit 2;;
 esac
done
out=".local/rnf/$(date -u +%Y%m%dT%H%M%S)-$(git rev-parse --short HEAD)-$$"
mkdir -p "$out"; chmod 700 "$out"
printf '%s\n' "$(git rev-parse HEAD)" > "$out/revision.txt"
git diff -- apps modules common-contracts frontend scripts infrastructure tests > "$out/source.diff"
git status --porcelain -- apps modules common-contracts frontend scripts infrastructure tests pom.xml > "$out/source-status.txt"
git ls-files --cached --others --exclude-standard -z -- apps modules common-contracts frontend scripts infrastructure tests pom.xml | sort -zu | xargs -0 sha256sum > "$out/source-files.sha256"
: > "$out/checks.jsonl"
[[ ! -f .local/rnf/availability.jsonl ]] || cp .local/rnf/availability.jsonl "$out/availability.jsonl"
record(){ jq -nc --arg name "$1" --arg status "$2" --arg file "$3" --arg observed "$(date -u +%FT%TZ)" '{name:$name,status:$status,evidence:$file,observedAt:$observed}' >> "$out/checks.jsonl"; }
check(){ local name="$1"; shift; printf '[RNF] %s: a executar…\n' "$name"; if "$@" > "$out/$name.log" 2>&1; then record "$name" PASS "$name.log"; printf '[RNF] %s: aprovado\n' "$name"; else record "$name" FAIL "$name.log"; printf '[RNF] %s: falhou; consultar %s/%s.log\n' "$name" "$out" "$name"; fi; }
node_image='node:22.22.2-bookworm-slim@sha256:9f6d5975c7dca860947d3915877f85607946403fc55349f39b4bc3688448bb6e'
node_run(){ docker run --rm --network host -e NODE_EXTRA_CA_CERTS=/workspace/.local/tls/ca.crt --user "$(id -u):$(id -g)" -v "$PWD:/workspace:Z" -w /workspace "$node_image" node "$@"; }
if ! $offline; then
 if scripts/local-kubectl.sh get deployments --request-timeout=10s -o json > "$out/deployments.json" 2> "$out/kubernetes-error.log"; then
  check sql-observations scripts/local-kubectl.sh exec -i statefulset/mysql -- sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot -N -B --raw' < tests/rnf/observations.sql
  check transport-tls bash scripts/check-transport-security.sh "$out/tls"
  scripts/local-kubectl.sh get hpa -o json > "$out/hpa.json" 2> "$out/hpa-error.log" || true
  scripts/local-kubectl.sh top pods --containers > "$out/resources.txt" 2> "$out/resources-error.log" || true
 else record kubernetes SKIP kubernetes-error.log; fi
else record kubernetes SKIP 'Modo offline: não consulta a instalação.'; fi
if $isolated; then
 check certificates bash scripts/tls-certificates.sh .local/validation/rnf-current/tls
 touch "$out/tests-started"
 check java-tests bash scripts/maven.sh --integration -pl tests/foundation -am \
  -Dtest=ConfigurableScopeTest,MunicipalBoundariesTest,RegionalRailFilterTest,KubernetesRuntimeTest,TransportSecurityTest,MobilityAdmissionTest,ConnectionsErrorsTest,PlanningServiceTest,JourneyQualityTest,MotisTripIdTest,JourneyConfirmationTest,FareCompositionTest,TicketDeliveryTest,ServiceInformationTest,StopPredictionsTest,AccountErasureTest,FavoriteRejectionTest,ProgrammedRoutesTest,RealtimePollPolicyTest,RealtimeSourcesTest,VehiclePositionsErrorsTest,ArchitectureTest \
  -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=EncryptedTransportIT,SpringTlsIT,MotisTlsProxyIT,MailRecoveryIT,RnfObservationsIT,SupplierFailureIT,TicketingFlowIT,PendingPaymentIT,AccountsFavoritesIT,NetworkQueriesIT,PublicationBatchesIT \
  -Dfailsafe.failIfNoSpecifiedTests=false verify
 mkdir -p "$out/junit"
 while IFS= read -r file; do cp "$file" "$out/junit/$(printf '%s' "$file" | tr / _)"; done < <(find apps modules tests -path '*/target/*-reports/TEST-*.xml' -newer "$out/tests-started" -type f)
 check frontend-tests env LOCAL_UID="$(id -u)" LOCAL_GID="$(id -g)" docker compose -f infrastructure/docker/compose.build.yaml run --rm frontend 'node --test tests/*.test.mjs'
else record java-tests SKIP 'Testes isolados não pedidos nesta execução.'; fi
if $load && ! $offline; then
 (
  while true; do
   date -u +%FT%TZ
   scripts/local-kubectl.sh get hpa --request-timeout=5s || true
   scripts/local-kubectl.sh top pods --containers --request-timeout=5s || true
   free -h
   sleep 15
  done
 ) > "$out/load-resources.log" 2>&1 & resource_pid=$!
 trap 'kill "$resource_pid" 2>/dev/null || true' EXIT
 check load-100 node_run tests/load/passenger-load.mjs --run --base-url "$base" --users 100 --hold-seconds 180 --output "$out/load.json"
 kill "$resource_pid" 2>/dev/null || true
 wait "$resource_pid" 2>/dev/null || true
 trap - EXIT
fi
if $backup && ! $offline; then
 destination="$HOME/pentago-backups/$(basename "$out")"
 check backup bash scripts/backup.sh "$destination"
 if [[ -f "$destination/COMPLETE" ]]; then
  check backup-restore bash scripts/verify-backup.sh "$destination"
  if [[ -n "$remote" ]]; then check backup-export bash scripts/backup-export.sh "$destination" "$remote"; else record backup-export SKIP 'Indicar --backup-remote para conservar fora da VM.'; fi
 fi
fi
# Produces a report even if a selected check failed. The HTML never turns a missing proof into PASS.
report_status=0
node_run scripts/verify-rnf.mjs --base-url "$base" --directory "$out" "$($offline && echo --offline || true)" || report_status=$?
(cd "$out"; find . -maxdepth 2 -type f ! -name SHA256SUMS -print0 | sort -z | xargs -0 sha256sum > SHA256SUMS)
printf '\nRelatório: %s/relatorio-rnf.html\nDados: %s/relatorio-rnf.json\nVerificar: cd %q && sha256sum -c SHA256SUMS\n' "$out" "$out" "$out"
if (( report_status != 0 )) || jq -se 'any(.[];.status=="FAIL")' "$out/checks.jsonl" >/dev/null; then exit 1; fi
