#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
umask 077
if [[ ! -f .local/tls/ca.crt ]] && scripts/local-kubectl.sh get secret pentago-tls-ca >/dev/null 2>&1; then
 echo 'A instalação já tem CA, mas a cópia privada local está ausente. Recuperar o backup; não substituir a autoridade implicitamente.' >&2
 exit 1
fi
bash scripts/tls-certificates.sh .local/tls
# The PKCS12 key store uses the password without the file's trailing newline.
password_file="$(mktemp)"
trap 'rm -f "$password_file"' EXIT
tr -d '\r\n' < .local/tls/password > "$password_file"
scripts/local-kubectl.sh create secret generic pentago-tls-ca --from-file=ca.crt=.local/tls/ca.crt --dry-run=client -o yaml | scripts/local-kubectl.sh apply -f -
for service in mysql kafka ingestion account-api mobility-api ticketing-api frontend mailpit motis; do
 type=Opaque
 [[ "$service" != frontend ]] || type=kubernetes.io/tls
 files=(--from-file="ca.crt=.local/tls/ca.crt")
 case "$service" in
  ingestion|account-api|mobility-api|ticketing-api) files+=(--from-file="password=$password_file" --from-file="server.p12=.local/tls/$service/server.p12");;
  kafka) files+=(--from-file="server.pem=.local/tls/$service/server.pem");;
  *) files+=(--from-file="tls.crt=.local/tls/$service/tls.crt" --from-file="tls.key=.local/tls/$service/tls.key");;
 esac
 scripts/local-kubectl.sh create secret generic "pentago-tls-$service" --type="$type" \
  "${files[@]}" \
  --dry-run=client -o yaml | scripts/local-kubectl.sh apply -f -
done
# Env vars are captured at pod creation. Restart only deployments already using
# the TLS listeners so they reload corrected secret values without a rebuild.
for app in ingestion ingestion-workers account-api mobility-api ticketing-api; do
 if [[ "$(scripts/local-kubectl.sh get "deployment/$app" -o jsonpath='{.spec.template.spec.containers[0].env[?(@.name=="SERVER_SSL_ENABLED")].value}' 2>/dev/null || true)" == true ]]; then
  scripts/local-kubectl.sh rollout restart "deployment/$app"
 fi
done
