#!/usr/bin/env bash
# One reproducible installation/update path. No approval or publication is automated.
set -euo pipefail
cd "$(dirname "$0")/.."
umask 077
requested_osm_mode="${PENTAGO_OSM_MODE:-}"
requested_profile="${PENTAGO_DEPLOYMENT_PROFILE:-}"
if [[ -f .local/installation.env ]]; then source .local/installation.env; fi
export PENTAGO_OSM_MODE="${requested_osm_mode:-${PENTAGO_OSM_MODE:-automatic}}"
export PENTAGO_DEPLOYMENT_PROFILE="${requested_profile:-${PENTAGO_DEPLOYMENT_PROFILE:-local}}"
case "$PENTAGO_DEPLOYMENT_PROFILE" in
  local|server) ;;
  *) echo 'PENTAGO_DEPLOYMENT_PROFILE deve ser local ou server.' >&2; exit 1 ;;
esac
if [[ "$PENTAGO_DEPLOYMENT_PROFILE" == server ]] && (( $(awk '/MemTotal:/ {print $2}' /proc/meminfo) < 30*1024*1024 )); then
  echo 'O perfil server foi dimensionado para uma VM de 32 GiB; usar local numa máquina menor.' >&2; exit 1
fi
bash scripts/local-prerequisites.sh
scripts/local-tools.sh
bootstrap=false
[[ -f .local/installation.env ]] || bootstrap=true
public_base="${PENTAGO_PUBLIC_BASE_URL:-}"
session_secure="${PENTAGO_SESSION_SECURE:-}"
if [[ -f .local/kubeconfig ]] && scripts/local-kubectl.sh get deployment ingestion >/dev/null 2>&1; then
  busy="$(scripts/local-kubectl.sh exec statefulset/mysql -- sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot -N -B -e "$1"' -- "SELECT (SELECT COUNT(*) FROM pentago_mobility.feed WHERE active_operation IS NOT NULL)+(SELECT COUNT(*) FROM pentago_mobility.publication_batch WHERE state IN ('REQUESTED','RETRY_REQUESTED','PREPARING','BUILDING','CANDIDATE'))")"
  [[ "$busy" == 0 ]] || { echo 'Há operações em curso. Aguardar antes de atualizar.' >&2; exit 1; }
  if [[ -z "$public_base" ]]; then public_base="$(scripts/local-kubectl.sh get deployment ticketing-api -o jsonpath='{.spec.template.spec.containers[0].env[?(@.name=="PENTAGO_PUBLIC_BASE_URL")].value}')"; fi
  if [[ -z "$session_secure" ]]; then session_secure="$(scripts/local-kubectl.sh get deployment account-api -o jsonpath='{.spec.template.spec.containers[0].env[?(@.name=="PENTAGO_SESSION_SECURE")].value}')"; fi
fi
public_base="${public_base:-https://127.0.0.1:18080}"
session_secure="${session_secure:-true}"
[[ "$public_base" =~ ^https?://[A-Za-z0-9.:/-]+$ && "$session_secure" =~ ^(true|false)$ ]] || { echo 'URL pública/configuração de cookies inválida.' >&2; exit 1; }
# Compile before reserving RAM for Kubernetes, and always rebuild from source.
PENTAGO_IMPORT_ONLY=0 scripts/local-images.sh
source .local/images.env
scripts/local-cluster.sh
scripts/local-addons.sh
scripts/local-secrets.sh
bash scripts/tls-secrets.sh
bash scripts/local-scope.sh
mkdir -p .local/install
cat > .local/install/kustomization.yaml <<YAML
apiVersion: kustomize.config.k8s.io/v1beta1
kind: Kustomization
resources:
  - ../../infrastructure/kubernetes/overlays/$PENTAGO_DEPLOYMENT_PROFILE
images:
YAML
for app in ingestion account-api mobility-api ticketing-api frontend; do
  printf '  - name: pentago/%s\n    newTag: %s\n' "$app" "$PENTAGO_IMAGE_TAG" >> .local/install/kustomization.yaml
done
cat >> .local/install/kustomization.yaml <<YAML
patches:
  - target:
      kind: Deployment
      name: ingestion(-workers)?
    patch: |-
      apiVersion: apps/v1
      kind: Deployment
      metadata:
        name: ingestion
      spec:
        template:
          spec:
            containers:
              - name: ingestion
                env:
                  - name: PENTAGO_VALIDATION_IMAGE
                    value: pentago/ingestion:$PENTAGO_IMAGE_TAG
                  - name: PENTAGO_OSM_AUTOMATIC
                    value: "$([[ "$PENTAGO_OSM_MODE" == automatic ]] && echo true || echo false)"
                  - name: PENTAGO_SCHEDULE_ENABLED
                    value: "false"
YAML
for app in account-api ingestion ticketing-api; do
  cat >> .local/install/kustomization.yaml <<YAML
  - target:
      kind: Deployment
      name: $app
    patch: |-
      apiVersion: apps/v1
      kind: Deployment
      metadata:
        name: $app
      spec:
        template:
          spec:
            containers:
              - name: $app
                env:
                  - name: PENTAGO_SESSION_SECURE
                    value: "$session_secure"
YAML
done
cat >> .local/install/kustomization.yaml <<YAML
  - target:
      kind: Deployment
      name: ticketing-api
    patch: |-
      apiVersion: apps/v1
      kind: Deployment
      metadata:
        name: ticketing-api
      spec:
        template:
          spec:
            containers:
              - name: ticketing-api
                env:
                  - name: PENTAGO_PUBLIC_BASE_URL
                    value: "$public_base"
YAML
# Import requires the cluster, build does not; the same tag is used by F4/Jobs.
if [[ "$bootstrap" == true ]]; then
  printf 'replicas:\n' >> .local/install/kustomization.yaml
  for app in account-api ingestion mobility-api ticketing-api frontend mailpit; do
    printf '  - name: %s\n    count: 0\n' "$app" >> .local/install/kustomization.yaml
  done
  if [[ "$PENTAGO_DEPLOYMENT_PROFILE" == server ]]; then
    printf '  - name: ingestion-workers\n    count: 0\n' >> .local/install/kustomization.yaml
  fi
fi
PENTAGO_IMPORT_ONLY=1 scripts/local-images.sh
scripts/local-kubectl.sh apply -k .local/install
scripts/local-kubectl.sh rollout status statefulset/mysql --timeout=300s
scripts/local-kubectl.sh rollout status statefulset/kafka --timeout=300s
scripts/local-account-migration.sh
if [[ "$bootstrap" == true ]]; then
  for app in ingestion mobility-api ticketing-api frontend mailpit; do
    scripts/local-kubectl.sh scale "deployment/$app" --replicas=1
  done
fi
for app in ingestion mobility-api ticketing-api mailpit frontend; do
  scripts/local-kubectl.sh rollout status "deployment/$app" --timeout=300s
done
if [[ "$PENTAGO_DEPLOYMENT_PROFILE" == server ]]; then
  scripts/local-kubectl.sh scale deployment/ingestion-workers --replicas=1
  scripts/local-kubectl.sh rollout status deployment/ingestion-workers --timeout=300s
  scripts/local-kubectl.sh apply -f infrastructure/kubernetes/overlays/server/autoscaling.yaml
fi
scripts/local-kubectl.sh delete deployment ingestion-classifier --ignore-not-found
if [[ "$PENTAGO_OSM_MODE" == provided ]]; then bash scripts/local-osm.sh; fi
scripts/local-kubectl.sh set env deployment/ingestion PENTAGO_SCHEDULE_ENABLED=true
scripts/local-kubectl.sh rollout status deployment/ingestion --timeout=300s
# Bootstrap-only zero replicas must never survive into the canonical update manifest.
if [[ "$bootstrap" == true ]]; then
 awk '/^replicas:/ {exit} {print}' .local/install/kustomization.yaml > .local/install/kustomization.yaml.ready
 mv .local/install/kustomization.yaml.ready .local/install/kustomization.yaml
fi
printf 'PENTAGO_OSM_MODE=%q\n' "$PENTAGO_OSM_MODE" > .local/installation.env
printf 'PENTAGO_DEPLOYMENT_PROFILE=%q\n' "$PENTAGO_DEPLOYMENT_PROFILE" >> .local/installation.env
printf '%s\n' 'Aplicação: https://localhost:18080 (confiar na CA pública .local/tls/ca.crt no browser local) (Dados exige conta administrativa).' 'Credenciais novas em .local/k8s.env. Nunca partilhar este ficheiro.' 'Aquisição iniciada pelo scheduler; aprovação e publicação exigem o Gestor.'
