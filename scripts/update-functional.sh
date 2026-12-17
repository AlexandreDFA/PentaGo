#!/usr/bin/env bash
# Grouped update; --with-processing also updates the existing P7 runtime, never imports data or builds MOTIS.
set -euo pipefail
cd "$(dirname "$0")/.."
umask 077
processing=false
processing_only=false
security=false
resume=false
resume_directory=''
if [[ $# == 2 && "$1" == --resume-security ]]; then security=true; processing=true; resume=true; resume_directory="$(realpath "$2")"; shift 2; fi
if [[ $# == 1 && "$1" == --with-security ]]; then security=true; processing=true; shift; fi
if [[ $# == 1 && "$1" == --with-processing ]]; then processing=true; shift; fi
if [[ $# == 1 && "$1" == --processing-only ]]; then processing=true; processing_only=true; shift; fi
[[ $# == 0 && -f .local/installation.env && -f .local/install/kustomization.yaml ]] || { echo 'Uso numa instalação existente: update-functional.sh [--with-processing|--processing-only|--with-security]' >&2; exit 2; }
source .local/installation.env
profile="${PENTAGO_DEPLOYMENT_PROFILE:-local}"
[[ "$profile" == local || "$profile" == server ]] || exit 2
[[ -z "$(git status --porcelain -- apps modules common-contracts frontend pom.xml infrastructure/docker)" ]] || { echo 'Guardar primeiro o checkpoint das fontes.' >&2; exit 1; }
tag="functional-$(git rev-parse --short HEAD)-$(date -u +%Y%m%dT%H%M%S)"
directory=".local/functional-update/$tag"
if $resume; then
 [[ "$resume_directory" == "$PWD/.local/functional-update/"* && -f "$resume_directory/tag.txt" && -f "$resume_directory/schedule-before.txt" && ! -f "$resume_directory/COMPLETE" ]] || { echo 'Retoma exige um diretório de atualização TLS incompleta.' >&2; exit 2; }
 directory="$resume_directory"; tag="$(cat "$directory/tag.txt")"
 [[ "$tag" =~ ^functional-[a-f0-9]+-[0-9]{8}T[0-9]{6}$ ]] || { echo 'Tag de atualização inválida.' >&2; exit 1; }
 image_revision="$(cat "$directory/revision.txt")"
 if [[ "$image_revision" != "$(git rev-parse HEAD)" ]]; then
  # Operational fixes may resume existing images; any application/build change
  # requires a new build instead. Keep the original image revision for audit.
  git merge-base --is-ancestor "$image_revision" HEAD &&
   git diff --quiet "$image_revision" HEAD -- apps modules common-contracts frontend pom.xml infrastructure || {
    echo 'Fontes/imagens diferentes da atualização interrompida; não reutilizar automaticamente.' >&2; exit 1;
   }
  git rev-parse HEAD > "$directory/resume-code-revision.txt"
  echo "Retoma com correção operacional; imagens originais preservadas: $tag"
 fi
else
 mkdir -p "$directory"
 printf '%s\n' "$tag" > "$directory/tag.txt"
 git rev-parse HEAD > "$directory/revision.txt"
fi
kube=(scripts/local-kubectl.sh)
if ! $security; then
 tls_installed="$("${kube[@]}" get deployment/ingestion -o jsonpath='{.spec.template.spec.containers[0].env[?(@.name=="PENTAGO_TLS_ENABLED")].value}')"
 [[ "$tls_installed" == true ]] || { echo 'Instalação anterior a TLS: utilizar primeiro update-functional.sh --with-security.' >&2; exit 1; }
fi
java_apps=(mobility-api account-api ticketing-api)
apps=("${java_apps[@]}" frontend)
if $processing; then java_apps+=(ingestion); apps+=(ingestion); fi
if $processing_only; then java_apps=(ingestion); apps=(ingestion); fi
if $security; then java_apps=(account-api mobility-api ticketing-api ingestion); apps=("${java_apps[@]}" frontend); fi
if $security; then
 # Parentheses keep computed object values compatible with jq 1.6/1.7.
 tls_patch_filter='.spec.template.spec.containers[0].image=("pentago/"+$app+":"+$tag) | if $app=="ingestion" then .spec.template.spec.containers[0].env += [{name:"PENTAGO_VALIDATION_IMAGE",value:("pentago/ingestion:"+$tag)}] else . end'
 # Compile/evaluate the shared filter before builds or any cluster mutation.
 jq -ne --arg app ingestion --arg tag "$tag" "$tls_patch_filter" >/dev/null
fi
assert_idle() {
 local busy
 busy="$("${kube[@]}" exec statefulset/mysql -- sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot -N -B -e "SELECT (SELECT COUNT(*) FROM pentago_mobility.feed WHERE active_operation IS NOT NULL)+(SELECT COUNT(*) FROM pentago_mobility.publication_batch WHERE state IN (\"REQUESTED\",\"RETRY_REQUESTED\",\"PREPARING\",\"BUILDING\",\"CANDIDATE\"))+(SELECT COUNT(*) FROM pentago_mobility.pipeline_outbox WHERE sent=FALSE);"')"
 [[ "$busy" == 0 ]] || { echo 'Há processamento/publicação ou outbox em curso. Aguardar; nenhuma operação será alterada.' >&2; return 1; }
}
if $processing; then assert_idle; fi
publication_query="SELECT CONCAT_WS('|',h.publication_id,COALESCE(p.dataset_id,''),COALESCE(p.build_id,'')) FROM pentago_mobility.publication_head h LEFT JOIN pentago_mobility.publication p ON p.id=h.publication_id WHERE h.id=1;"
if $security && ! $resume; then
 "${kube[@]}" exec statefulset/mysql -- sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot -N -B -e "$1"' -- "$publication_query" > "$directory/publication-before.txt"
fi
# No new migrations/grants are part of this update. Refuse an older schema.
versions="$("${kube[@]}" exec statefulset/mysql -- sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot -N -B -e "SELECT MAX(CAST(version AS UNSIGNED)) FROM pentago_personal.flyway_account_history WHERE success=1; SELECT MAX(CAST(version AS UNSIGNED)) FROM pentago_personal.flyway_ticketing_history WHERE success=1;"')"
[[ "$versions" == $'5\n2' ]] || { echo 'Migrações esperadas: Account V5 e Ticketing V2. Nenhuma permissão será alterada.' >&2; exit 1; }
if ! $resume; then
cp .local/install/kustomization.yaml "$directory/before-kustomization.yaml"
# Older installers left zero-replica bootstrap entries at EOF. They are no longer runtime configuration.
awk '/^replicas:/ {skip=1; next} skip && /^[^[:space:]]/ {skip=0} !skip {print}' .local/install/kustomization.yaml > "$directory/without-bootstrap-replicas.yaml"
cp "$directory/without-bootstrap-replicas.yaml" .local/install/kustomization.yaml
for app in "${apps[@]}"; do
 "${kube[@]}" get "deployment/$app" -o yaml > "$directory/before-$app.yaml"
done
if $processing && [[ "$profile" == server ]]; then
 "${kube[@]}" get deployment/ingestion-workers -o yaml > "$directory/before-ingestion-workers.yaml"
fi
preview=.local/functional-preview
mkdir -p "$preview"
awk -v tag="$tag" -v processing="$processing" -v processing_only="$processing_only" '
 $1=="-" && $2=="name:" {selected=(processing_only=="true" ? $3=="pentago/ingestion" : ($3=="pentago/mobility-api" || $3=="pentago/account-api" || $3=="pentago/ticketing-api" || $3=="pentago/frontend" || (processing=="true" && $3=="pentago/ingestion")))}
 selected && $1=="newTag:" {$0="    newTag: " tag; count++}
 {print}
 END {if(count!=(processing_only=="true"?1:(processing=="true"?5:4)))exit 1}
' .local/install/kustomization.yaml > "$preview/kustomization.yaml"
.tools/kubectl kustomize "$preview" > "$directory/preview.yaml"
# All Java applications share one Maven reactor invocation; each image is built once.
projects="$(IFS=,; printf '%s' "${java_apps[*]/#/apps/}")"
scripts/maven.sh -pl "$projects" -am -DskipTests package > "$directory/java-build.log" 2>&1
for app in "${java_apps[@]}"; do
 mkdir -p "$directory/$app"
 cp "apps/$app/target/$app-0.1.0-SNAPSHOT-exec.jar" "$directory/$app/application.jar"
 cp infrastructure/motis/prepare-osm.sh "$directory/$app/prepare-osm.sh"
 docker build --build-arg APP="$app" -f infrastructure/docker/Dockerfile.prebuilt -t "pentago/$app:$tag" "$directory/$app"
done
if ! $processing_only; then
 LOCAL_UID="$(id -u)" LOCAL_GID="$(id -g)" docker compose -f infrastructure/docker/compose.build.yaml run --rm frontend 'npm ci --no-audit --no-fund && npm run build' > "$directory/frontend-build.log" 2>&1
 docker build -t "pentago/frontend:$tag" frontend
fi
for app in "${apps[@]}"; do
 .tools/k3d image import -c pentago "pentago/$app:$tag" > "$directory/import-$app.log" 2>&1
 docker exec k3d-pentago-server-0 crictl inspecti "pentago/$app:$tag" >/dev/null
done
fi
if $processing; then
 schedule="$("${kube[@]}" get deployment/ingestion -o jsonpath='{.spec.template.spec.containers[0].env[?(@.name=="PENTAGO_SCHEDULE_ENABLED")].value}')"
 if $resume; then schedule="$(cat "$directory/schedule-before.txt")"; fi
 schedule="${schedule:-true}"
 [[ "$schedule" == true || "$schedule" == false ]] || { echo 'Configuração do scheduler inválida.' >&2; exit 1; }
 if ! $resume; then printf '%s\n' "$schedule" > "$directory/schedule-before.txt"; fi
 assert_idle
 if ! $resume; then
  "${kube[@]}" set env deployment/ingestion PENTAGO_SCHEDULE_ENABLED=false
  "${kube[@]}" rollout status deployment/ingestion --timeout=300s
 fi
 if ! assert_idle; then
  echo "Scheduler pausado. Aguardar conclusão e repetir; depois repor PENTAGO_SCHEDULE_ENABLED=$schedule se necessário." >&2
  exit 1
 fi
fi
if $security; then bash scripts/enable-transport-security.sh "$directory/preview.yaml" "$directory"; fi
for app in "${apps[@]}"; do
 # Prepare the canonical tag; record it after patching so partial rollout is recoverable.
 awk -v app="pentago/$app" -v tag="$tag" '
  $1=="-" && $2=="name:" {selected=($3==app)}
  selected && $1=="newTag:" {$0="    newTag: " tag; count++}
  {print}
  END {if(count!=1)exit 1}
 ' .local/install/kustomization.yaml > "$directory/next-kustomization.yaml"
 if [[ "$app" == ingestion ]]; then
  patch="$(printf '{"spec":{"template":{"spec":{"containers":[{"name":"ingestion","image":"pentago/ingestion:%s","env":[{"name":"PENTAGO_VALIDATION_IMAGE","value":"pentago/ingestion:%s"}]}]}}}}' "$tag" "$tag")"
  if [[ "$profile" == server ]]; then
   if $security; then
    jq --arg app ingestion --arg tag "$tag" "$tls_patch_filter" "$directory/tls-ingestion-workers.json" > "$directory/worker-patch.json"
    "${kube[@]}" patch deployment/ingestion-workers --type strategic --patch-file "$directory/worker-patch.json"
   else
    "${kube[@]}" patch deployment/ingestion-workers --type=strategic -p "$patch"
   fi
   "${kube[@]}" rollout status deployment/ingestion-workers --timeout=1900s
  fi
  if ! $security; then "${kube[@]}" patch deployment/ingestion --type=strategic -p "$patch"; fi
 else
  if ! $security; then "${kube[@]}" set image "deployment/$app" "$app=pentago/$app:$tag"; fi
 fi
 if $security; then
  jq --arg app "$app" --arg tag "$tag" "$tls_patch_filter" "$directory/tls-$app.json" > "$directory/application-patch.json"
  "${kube[@]}" patch "deployment/$app" --type strategic --patch-file "$directory/application-patch.json"
  # P8 was stopped only to preserve the Mailpit contents during migration.
  if [[ "$app" == ticketing-api ]]; then "${kube[@]}" scale deployment/ticketing-api --replicas=1; fi
 fi
 cp "$directory/next-kustomization.yaml" .local/install/kustomization.yaml.new
 mv .local/install/kustomization.yaml.new .local/install/kustomization.yaml
 "${kube[@]}" rollout status "deployment/$app" --timeout=300s
done
if $processing; then
 # Append the effective runtime settings to the existing patches; preserve URL,
 # cookies, resource limits and HPA instead of reapplying a whole environment.
 cat >> .local/install/kustomization.yaml <<YAML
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
  - target:
      kind: Deployment
      name: ingestion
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
                  - name: PENTAGO_SCHEDULE_ENABLED
                    value: "$schedule"
YAML
 "${kube[@]}" set env deployment/ingestion "PENTAGO_SCHEDULE_ENABLED=$schedule"
 "${kube[@]}" rollout status deployment/ingestion --timeout=300s
fi
if $security; then
 publication_after="$("${kube[@]}" exec statefulset/mysql -- sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot -N -B -e "$1"' -- "$publication_query")"
 [[ "$publication_after" == "$(cat "$directory/publication-before.txt")" ]] || { echo 'A publicação mudou durante a janela. Verificar decisões concorrentes; não há rollback ou alteração automática dos dados.' >&2; exit 1; }
fi
touch "$directory/COMPLETE"
printf '%s\n' "Atualização concluída: $tag" 'MOTIS, publicação, segredos, volumes e HTTPS preservados.'
if $processing; then printf '%s\n' "Scheduler reposto em $schedule; poderá adquirir fontes vencidas no funcionamento normal."; fi
"${kube[@]}" get deployments,hpa
