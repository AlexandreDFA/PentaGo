#!/usr/bin/env bash
# Update the existing installation; never resets data, imports feeds or approves proposals.
set -euo pipefail
cd "$(dirname "$0")/.."
umask 077
mode="${1:-}"
[[ $# -le 1 && ( -z "$mode" || "$mode" == --mobility-only ) ]] || { echo 'Uso: update-processing.sh [--mobility-only]' >&2; exit 2; }
[[ -f .local/installation.env ]] || { echo 'Instalação existente necessária; usar local-up.sh numa máquina nova.' >&2; exit 1; }
source .local/installation.env
profile="${PENTAGO_DEPLOYMENT_PROFILE:-local}"
[[ "$profile" == local || "$profile" == server ]] || exit 2
if [[ "$profile" == server ]] && (( $(awk '/MemTotal:/ {print $2}' /proc/meminfo) < 30*1024*1024 )); then
  echo 'O perfil server foi dimensionado para uma VM de 32 GiB; usar local numa máquina menor.' >&2; exit 1
fi
kube=(scripts/local-kubectl.sh)
tls_installed="$("${kube[@]}" get deployment/ingestion -o jsonpath='{.spec.template.spec.containers[0].env[?(@.name=="PENTAGO_TLS_ENABLED")].value}')"
[[ "$tls_installed" == true ]] || { echo 'Instalação anterior a TLS: utilizar primeiro update-functional.sh --with-security.' >&2; exit 1; }
if [[ "$mode" == --mobility-only ]]; then
  # P1/P2/P3/P5 have no scheduler or migrations: update only their existing API.
  tag="mobility-$(git rev-parse --short HEAD)-$(date -u +%Y%m%dT%H%M%S)"
  directory=.local/mobility-update
  mkdir -p "$directory/image"
  [[ -f .local/install/kustomization.yaml ]] || { echo 'Overlay instalado ausente; atualização recusada.' >&2; exit 1; }
  awk -v tag="$tag" '
    $1=="-" && $2=="name:" {selected=($3=="pentago/mobility-api")}
    selected && $1=="newTag:" {$0="    newTag: " tag; count++}
    {print}
    END {if(count!=1)exit 1}
  ' .local/install/kustomization.yaml > "$directory/kustomization.yaml"
  .tools/kubectl kustomize "$directory" > "$directory/rendered.yaml"
  scripts/maven.sh -pl apps/mobility-api -am -DskipTests package > "$directory/build.log" 2>&1
  cp apps/mobility-api/target/mobility-api-0.1.0-SNAPSHOT-exec.jar "$directory/image/application.jar"
  cp infrastructure/motis/prepare-osm.sh "$directory/image/prepare-osm.sh"
  docker build --build-arg APP=mobility-api -f infrastructure/docker/Dockerfile.prebuilt -t "pentago/mobility-api:$tag" "$directory/image"
  .tools/k3d image import -c pentago "pentago/mobility-api:$tag" > "$directory/import.log" 2>&1
  docker exec k3d-pentago-server-0 crictl inspecti "pentago/mobility-api:$tag" >/dev/null
  pool=3; if [[ "$profile" == server ]]; then pool=6; fi
  kube_patch="$(printf '{"spec":{"template":{"spec":{"containers":[{"name":"mobility-api","image":"pentago/mobility-api:%s","env":[{"name":"PENTAGO_DB_POOL_SIZE","value":"%s"}]}]}}}}' "$tag" "$pool")"
  "${kube[@]}" get deployment/mobility-api -o yaml > "$directory/before.yaml"
  "${kube[@]}" patch deployment/mobility-api --type=strategic -p "$kube_patch"
  "${kube[@]}" rollout status deployment/mobility-api --timeout=300s
  cp "$directory/kustomization.yaml" .local/install/kustomization.yaml.new
  mv .local/install/kustomization.yaml.new .local/install/kustomization.yaml
  echo 'Mobility API atualizada. Pipeline, frontend, dados, publicação e HTTPS preservados.'
  "${kube[@]}" get deployment/mobility-api hpa/mobility-api
  exit 0
fi
sql() { "${kube[@]}" exec statefulset/mysql -- sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot -N -B -e "$1"' -- "$1"; }
busy="$(sql "SELECT (SELECT COUNT(*) FROM pentago_mobility.feed WHERE active_operation IS NOT NULL)+(SELECT COUNT(*) FROM pentago_mobility.publication_batch WHERE state IN ('REQUESTED','RETRY_REQUESTED','PREPARING','BUILDING','CANDIDATE'))")"
[[ "$busy" == 0 ]] || { echo 'Há processamento/publicação em curso. Aguardar antes de atualizar; não serão alteradas operações.' >&2; exit 1; }
tag="processing-$(git rev-parse --short HEAD)-$(date -u +%Y%m%dT%H%M%S)"
directory=.local/processing-update
mkdir -p "$directory"
# Build only modified applications, while the existing application stays available.
reuse_ingestion="${PENTAGO_REUSE_INGESTION_IMAGE:-}"
if [[ -n "$reuse_ingestion" ]]; then
  [[ "$reuse_ingestion" =~ ^pentago/ingestion:processing-([a-f0-9]{7,40})-[0-9]{8}T[0-9]{6}$ ]] || { echo 'Imagem de reutilização inválida.' >&2; exit 2; }
  source_revision="${BASH_REMATCH[1]}"
  source_paths=(apps/ingestion modules common-contracts pom.xml .mvn scripts/maven.sh infrastructure/docker/compose.build.yaml infrastructure/docker/Dockerfile.prebuilt infrastructure/motis/prepare-osm.sh)
  git cat-file -e "$source_revision^{commit}"
  git diff --quiet "$source_revision" -- "${source_paths[@]}" || { echo 'A fonte Java/build mudou; não é seguro reutilizar esta imagem.' >&2; exit 2; }
  [[ -z "$(git ls-files --others --exclude-standard -- "${source_paths[@]}")" ]] || { echo 'Há fontes não versionadas; não reutilizar imagem.' >&2; exit 2; }
  docker image inspect "$reuse_ingestion" >/dev/null
  docker tag "$reuse_ingestion" "pentago/ingestion:$tag"
  printf 'Reutilizada imagem local %s: fontes Java e build idênticos a %s.\n' "$reuse_ingestion" "$source_revision" > "$directory/backend-build.log"
else
  scripts/maven.sh -pl apps/ingestion -am -DskipTests package > "$directory/backend-build.log" 2>&1
  mkdir -p "$directory/image"
  cp apps/ingestion/target/ingestion-0.1.0-SNAPSHOT-exec.jar "$directory/image/application.jar"
  cp infrastructure/motis/prepare-osm.sh "$directory/image/prepare-osm.sh"
  docker build --build-arg APP=ingestion -f infrastructure/docker/Dockerfile.prebuilt -t "pentago/ingestion:$tag" "$directory/image"
fi
LOCAL_UID="$(id -u)" LOCAL_GID="$(id -g)" docker compose -f infrastructure/docker/compose.build.yaml run --rm frontend \
  'npm ci --no-audit --no-fund && npm run build' > "$directory/frontend-build.log" 2>&1
docker build -t "pentago/frontend:$tag" frontend
for image in "pentago/ingestion:$tag" "pentago/frontend:$tag"; do
  image_name="${image##*/}"
  .tools/k3d image import -c pentago "$image" > "$directory/import-${image_name%%:*}.log" 2>&1
  docker exec k3d-pentago-server-0 crictl inspecti "$image" >/dev/null
done
# Capture exact current images and public address. Never restore an old image set or HTTP cookies.
cat > "$directory/kustomization.yaml" <<YAML
apiVersion: kustomize.config.k8s.io/v1beta1
kind: Kustomization
resources:
  - ../../infrastructure/kubernetes/overlays/$profile
images:
YAML
for app in ingestion account-api mobility-api ticketing-api frontend; do
  image="$("${kube[@]}" get "deployment/$app" -o jsonpath='{.spec.template.spec.containers[0].image}')"
  if [[ "$app" == ingestion || "$app" == frontend ]]; then image="pentago/$app:$tag"; fi
  [[ "$image" == *:* && "$image" != *@* ]] || { echo "Imagem sem tag explícita: $app" >&2; exit 1; }
  printf '  - name: pentago/%s\n    newName: %s\n    newTag: %s\n' "$app" "${image%:*}" "${image##*:}" >> "$directory/kustomization.yaml"
done
printf 'patches:\n' >> "$directory/kustomization.yaml"
for app in account-api ingestion ticketing-api; do
  secure="$("${kube[@]}" get "deployment/$app" -o jsonpath='{.spec.template.spec.containers[0].env[?(@.name=="PENTAGO_SESSION_SECURE")].value}')"
  [[ "$secure" == true || "$secure" == false ]] || { echo "Cookies sem configuração explícita: $app" >&2; exit 1; }
  cat >> "$directory/kustomization.yaml" <<YAML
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
                    value: "$secure"
YAML
done
public_url="$("${kube[@]}" get deployment/ticketing-api -o jsonpath='{.spec.template.spec.containers[0].env[?(@.name=="PENTAGO_PUBLIC_BASE_URL")].value}')"
[[ "$public_url" =~ ^https?://[A-Za-z0-9.:/-]+$ ]] || exit 2
motis_image="$("${kube[@]}" get deployment/ingestion -o jsonpath='{.spec.template.spec.containers[0].env[?(@.name=="PENTAGO_MOTIS_IMAGE")].value}')"
motis_image="${motis_image:-pentago/motis:2.11.4}"
cat >> "$directory/kustomization.yaml" <<YAML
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
                    value: pentago/ingestion:$tag
                  - name: PENTAGO_OSM_AUTOMATIC
                    value: "$([[ "${PENTAGO_OSM_MODE:-automatic}" == automatic ]] && echo true || echo false)"
                  - name: PENTAGO_MOTIS_IMAGE
                    value: "$motis_image"
                  - name: PENTAGO_SCHEDULE_ENABLED
                    value: "false"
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
                    value: "$public_url"
YAML
# Validate locally before any rollout; validation includes exact image and HTTPS patches.
.tools/kubectl kustomize "$directory" > "$directory/rendered.yaml"
"${kube[@]}" get deployments,statefulsets,hpa -o yaml > "$directory/before.yaml"
"${kube[@]}" set env deployment/ingestion PENTAGO_SCHEDULE_ENABLED=false
"${kube[@]}" rollout status deployment/ingestion --timeout=300s
busy="$(sql "SELECT (SELECT COUNT(*) FROM pentago_mobility.feed WHERE active_operation IS NOT NULL)+(SELECT COUNT(*) FROM pentago_mobility.publication_batch WHERE state IN ('REQUESTED','RETRY_REQUESTED','PREPARING','BUILDING','CANDIDATE'))+(SELECT COUNT(*) FROM pentago_mobility.pipeline_outbox WHERE sent=FALSE)")"
[[ "$busy" == 0 ]] || { echo 'Surgiu processamento durante o build. Scheduler pausado; aguardar conclusão e repetir a atualização.' >&2; exit 1; }
"${kube[@]}" delete hpa ingestion-workers mobility-api --ignore-not-found
if "${kube[@]}" get deployment ingestion-workers >/dev/null 2>&1; then
  "${kube[@]}" scale deployment/ingestion-workers --replicas=0
  if [[ -n "$("${kube[@]}" get pods -l app=ingestion-workers -o name)" ]]; then
    "${kube[@]}" wait --for=delete pod -l app=ingestion-workers --timeout=1900s
  fi
fi
"${kube[@]}" delete deployment ingestion-classifier --ignore-not-found
"${kube[@]}" apply -f "$directory/rendered.yaml"
for database in mysql kafka; do "${kube[@]}" rollout status "statefulset/$database" --timeout=300s; done
"${kube[@]}" rollout status deployment/ingestion --timeout=300s
for app in account-api mobility-api ticketing-api frontend; do "${kube[@]}" rollout status "deployment/$app" --timeout=300s; done
if [[ "$profile" == server ]]; then
  "${kube[@]}" rollout status deployment/ingestion-workers --timeout=300s
  "${kube[@]}" apply -f infrastructure/kubernetes/overlays/server/autoscaling.yaml
fi
"${kube[@]}" set env deployment/ingestion PENTAGO_SCHEDULE_ENABLED=true
"${kube[@]}" rollout status deployment/ingestion --timeout=300s
# Keep the canonical generated overlay in sync; never leave an old image set ready to reapply.
mkdir -p .local/install
awk 'schedule && /value: "false"/ {sub(/"false"/,"\"true\"")} {schedule=($0 ~ /name: PENTAGO_SCHEDULE_ENABLED/); print}' \
  "$directory/kustomization.yaml" > .local/install/kustomization.yaml
echo 'Atualização concluída. Dados e decisões preservados; nenhuma importação, aprovação ou construção foi executada pelo script.'
echo 'O scheduler retomou o funcionamento normal e poderá adquirir fontes que estejam vencidas.'
"${kube[@]}" get deployments,hpa
