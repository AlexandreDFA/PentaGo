#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
umask 077
mkdir -p .local
if [ ! -f .local/k8s.env ]; then
  for name in MYSQL_ROOT_PASSWORD INGESTION_DB_PASSWORD MOBILITY_DB_PASSWORD ACCOUNT_DB_PASSWORD TICKETING_DB_PASSWORD PENTAGO_SERVICE_TOKEN; do
    printf '%s=%s\n' "$name" "$(openssl rand -hex 24)"
  done > .local/k8s.env
  printf 'PENTAGO_ADMIN_USERNAME=gestor\n' >> .local/k8s.env
  printf 'PENTAGO_ADMIN_PASSWORD=pentago26\n' >> .local/k8s.env
else
  if ! grep -q '^PENTAGO_SERVICE_TOKEN=' .local/k8s.env; then
    printf 'PENTAGO_SERVICE_TOKEN=%s\n' "$(openssl rand -hex 24)" >> .local/k8s.env
  fi
  if ! grep -q '^PENTAGO_ADMIN_USERNAME=' .local/k8s.env; then
    printf 'PENTAGO_ADMIN_USERNAME=gestor\n' >> .local/k8s.env
  fi
  if ! grep -q '^PENTAGO_ADMIN_PASSWORD=' .local/k8s.env; then
    printf 'PENTAGO_ADMIN_PASSWORD=pentago26\n' >> .local/k8s.env
  fi
fi
if ! grep -q '^PENTAGO_PLANNING_SERVICE_TOKEN=' .local/k8s.env; then
  printf 'PENTAGO_PLANNING_SERVICE_TOKEN=%s\n' "$(openssl rand -hex 24)" >> .local/k8s.env
fi
scripts/local-kubectl.sh create namespace pentago --dry-run=client -o yaml | scripts/local-kubectl.sh apply -f -
scripts/local-kubectl.sh create secret generic pentago-local --from-env-file=.local/k8s.env --dry-run=client -o yaml | scripts/local-kubectl.sh apply -f -
