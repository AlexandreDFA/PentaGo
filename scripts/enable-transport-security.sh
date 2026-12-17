#!/usr/bin/env bash
# Called only by the grouped updater after imports stop. No DB/publication decisions or graphs changed.
set -euo pipefail
umask 077
cd "$(dirname "$0")/.."
[[ $# == 2 ]] || exit 2
preview="$1"; directory="$2"; kube=(scripts/local-kubectl.sh)
bash scripts/tls-secrets.sh
bash scripts/local-scope.sh
# Multi-document input is printed as a stream of JSON objects by kubectl, not
# necessarily a List. Normalize both forms before selecting resources.
"${kube[@]}" create --dry-run=client --validate=false -f "$preview" -o json > "$directory/desired-stream.json"
jq -s '{apiVersion:"v1",kind:"List",items:[.[]|if .kind=="List" then .items[] else . end]}' "$directory/desired-stream.json" > "$directory/desired.json.part"
mv "$directory/desired.json.part" "$directory/desired.json"
# Store small per-application transport patches, keeping live URL/cookies/resources/role and HPA.
for app in ingestion ingestion-workers account-api mobility-api ticketing-api frontend; do
 jq --arg name "$app" '
 [.items[]|select(.kind=="Deployment" and .metadata.name==$name)][0] |
 if .==null then (if $name=="ingestion-workers" then empty else error("Deployment obrigatório ausente: "+$name) end) else {spec:{template:{spec:{
  volumes:[.spec.template.spec.volumes[]?|select(.name=="tls" or .name=="tls-settings")],
  containers:[.spec.template.spec.containers[]|{name,env:[.env[]?|select(.name|test("^(SERVER_SSL_|PENTAGO_TLS_|PENTAGO_SESSION_SECURE$|CAMEL_COMPONENT_KAFKA_|PENTAGO_ACCOUNT_(BASE_)?URL$|PENTAGO_PLANNING_BASE_URL$|PENTAGO_DB_URL$|PENTAGO_MAIL_STARTTLS$|PENTAGO_NGINX_LISTEN$)"))],envFrom:(.envFrom//[]),
   volumeMounts:[.volumeMounts[]?|select(.name=="tls" or .name=="tls-settings")],readinessProbe,startupProbe}|with_entries(select(.value!=null))]
 }}}} end' "$directory/desired.json" > "$directory/tls-$app.json"
done
# SMTP contains personal data. Stop only P8, export messages with Mailpit native tooling before its rollout.
mail_database="$("${kube[@]}" get deployment mailpit -o jsonpath='{.spec.template.spec.containers[0].env[?(@.name=="MP_DATABASE")].value}')"
[[ "$mail_database" == /tmp/mailpit.db || "$mail_database" == /mail/mailpit.db ]] || { echo 'Localização Mailpit diferente da prevista; não substituir os dados sem analisar o volume existente.' >&2; exit 1; }
if [[ "$mail_database" == /tmp/mailpit.db ]]; then
 "${kube[@]}" scale deployment/ticketing-api --replicas=0
 "${kube[@]}" wait --for=delete pod -l app=ticketing-api --timeout=90s
 mail_export="/tmp/pentago-export-$(date -u +%Y%m%dT%H%M%S)-$$"
 "${kube[@]}" exec deployment/mailpit -- /mailpit dump "$mail_export" --database /tmp/mailpit.db
 "${kube[@]}" exec deployment/ingestion -- mkdir -p /artifacts/mailpit-upgrade
 "${kube[@]}" exec deployment/mailpit -- tar -C "$mail_export" -cf - . |
  "${kube[@]}" exec -i deployment/ingestion -- tar -C /artifacts/mailpit-upgrade -xf -
 "${kube[@]}" exec deployment/mailpit -- rm -r "$mail_export"
fi
# Only TLS support resources. Existing ingress/tunnel routes are never replaced.
jq '{apiVersion:"v1",kind:"List",items:[.items[]|select(.kind=="ServersTransport" or .kind=="TLSStore" or .kind=="Middleware" or (.kind=="Ingress" and .metadata.name=="pentago-redirect") or (.kind=="ConfigMap" and (.metadata.name|startswith("pentago-"))) or (.kind=="PersistentVolumeClaim" and .metadata.name=="mailpit-data"))]}' "$directory/desired.json" | "${kube[@]}" apply -f -
# Convert existing MOTIS servers in place, keeping graph files and the active publication.
"${kube[@]}" get deployments -o json | jq -r '.items[].metadata.name|select(test("^motis-[a-f0-9-]+$"))' > "$directory/motis-names.txt"
while read -r name; do
 [[ -n "$name" ]] || continue
 [[ -f "$directory/before-$name.yaml" ]] || "${kube[@]}" get "deployment/$name" -o yaml > "$directory/before-$name.yaml"
 current="$("${kube[@]}" get "deployment/$name" -o json)"
 root="$(jq -r '.spec.template.spec.containers[]|select(.name=="motis")|.args|.[index("-d")+1]' <<<"$current")"
 [[ "$root" =~ ^/artifacts/builds/[a-f0-9-]+/data$ ]] || { echo 'Diretório runtime MOTIS inesperado; instalação preservada.' >&2; exit 1; }
 # A resume after the infrastructure conversion must not depend on an old
 # ingestion pod (still without TLS) to repeat an already-applied config edit.
 if ! jq -e '.spec.template.spec.containers[]|select(.name=="transport-tls")' >/dev/null <<<"$current"; then
 "${kube[@]}" exec deployment/ingestion -- sh -ec '
 config="$1/config.yml"; test -f "$config"
 test -f "$1/config.before-tls.yml" || cp "$config" "$1/config.before-tls.yml"
 temp="$(mktemp "$1/runtime-tls-XXXXXX")"
 sed -E "s|http://ingestion:8080/internal/gtfsrt/|http://127.0.0.1:8081/internal/gtfsrt/|g;s|^  host: .*$|  host: 127.0.0.1|" "$config" > "$temp"
 grep -q "^  host: 127.0.0.1$" "$temp"; chmod 644 "$temp"; mv "$temp" "$config"
 ' -- "$root"
 cat > "$directory/tls-$name.json" <<'JSON'
{"spec":{"template":{"spec":{"volumes":[{"name":"tls","secret":{"secretName":"pentago-tls-motis","defaultMode":288}},{"name":"tls-proxy","configMap":{"name":"pentago-motis-tls"}},{"name":"proxy-tmp","emptyDir":{}}],"containers":[{"name":"motis","readinessProbe":null,"startupProbe":null},{"name":"transport-tls","image":"nginx@sha256:a3554c0d0b48177b1413c26e01f695334428020d9df01243fbae3e11cfd17417","command":["nginx","-c","/etc/pentago/nginx.conf","-g","daemon off;"],"ports":[{"containerPort":8443}],"readinessProbe":{"httpGet":{"scheme":"HTTPS","path":"/api/v1/health","port":8443},"periodSeconds":5},"resources":{"requests":{"memory":"8Mi","cpu":"10m"},"limits":{"memory":"48Mi","cpu":"500m"}},"volumeMounts":[{"name":"tls","mountPath":"/tls","readOnly":true},{"name":"tls-proxy","mountPath":"/etc/pentago","readOnly":true},{"name":"proxy-tmp","mountPath":"/tmp"}],"securityContext":{"allowPrivilegeEscalation":false,"readOnlyRootFilesystem":true,"capabilities":{"drop":["ALL"]}}}]}}}}
JSON
 jq '.spec.strategy={type:"Recreate",rollingUpdate:null}' "$directory/tls-$name.json" > "$directory/runtime-patch.json"
 "${kube[@]}" patch "deployment/$name" --type strategic --patch-file "$directory/runtime-patch.json"
 fi
 [[ -f "$directory/before-service-$name.yaml" ]] || "${kube[@]}" get "service/$name" -o yaml > "$directory/before-service-$name.yaml"
 "${kube[@]}" patch "service/$name" --type merge -p '{"spec":{"ports":[{"name":"legacy","port":8080,"targetPort":8443},{"name":"https","port":8443,"targetPort":8443}]}}'
 "${kube[@]}" rollout status "deployment/$name" --timeout=300s
done < "$directory/motis-names.txt"
for name in mysql kafka mailpit; do
 kind=statefulset; [[ "$name" != mailpit ]] || kind=deployment
 [[ -f "$directory/before-$name.yaml" ]] || "${kube[@]}" get "$kind/$name" -o yaml > "$directory/before-$name.yaml"
 jq --arg name "$name" '[.items[]|select((.kind=="StatefulSet" or .kind=="Deployment") and .metadata.name==$name)][0] | {spec:{template:{spec:(.spec.template.spec|del(.serviceAccountName))}}}' "$directory/desired.json" > "$directory/tls-$name.json"
 # Merge env/volume changes; preserve resource configuration not related to TLS.
 jq --arg name "$name" '.spec.template.spec.containers |= map(del(.resources) | if $name=="mysql" then del(.env) elif $name=="kafka" then .env|=map(select(.name=="KAFKA_LISTENER_SECURITY_PROTOCOL_MAP" or (.name|startswith("KAFKA_SSL_")))) else .env|=map(select(.name=="MP_DATABASE" or (.name|test("^MP_(SMTP|UI)_TLS_|^MP_SMTP_REQUIRE_STARTTLS$")))) end)' "$directory/tls-$name.json" > "$directory/patch-$name.json"
 if [[ "$name" == mysql ]]; then
  current_args="$("${kube[@]}" get statefulset/mysql -o json | jq '.spec.template.spec.containers[0].args')"
  jq --argjson old "$current_args" '.spec.template.spec.containers[0].args=([$old[]|select(test("^--(require-secure-transport|ssl-|tls-version)")|not)]+[.spec.template.spec.containers[0].args[]|select(test("^--(require-secure-transport|ssl-|tls-version)"))])' "$directory/patch-$name.json" > "$directory/mysql-args.json"
  mv "$directory/mysql-args.json" "$directory/patch-$name.json"
 fi
 "${kube[@]}" patch "$kind/$name" --type strategic --patch-file "$directory/patch-$name.json"
 "${kube[@]}" rollout status "$kind/$name" --timeout=300s
done
for app in ingestion account-api mobility-api ticketing-api frontend; do
 jq --arg name "$app" '[.items[]|select(.kind=="Service" and .metadata.name==$name)][0]|{metadata:{annotations:.metadata.annotations}}' "$directory/desired.json" > "$directory/tls-service-$app.json"
 [[ -f "$directory/before-service-$app.yaml" ]] || "${kube[@]}" get "service/$app" -o yaml > "$directory/before-service-$app.yaml"
 "${kube[@]}" patch "service/$app" --type merge --patch-file "$directory/tls-service-$app.json"
done
# Change only TLS/entrypoint on the existing ingress; keep its actual host/path rules.
[[ -f "$directory/before-ingress.yaml" ]] || "${kube[@]}" get ingress/pentago -o yaml > "$directory/before-ingress.yaml"
"${kube[@]}" patch ingress/pentago --type merge -p '{"metadata":{"annotations":{"traefik.ingress.kubernetes.io/router.entrypoints":"web","traefik.ingress.kubernetes.io/router.tls":"true"}},"spec":{"tls":[{"secretName":"pentago-tls-frontend"}]}}'
printf '%s\n' 'Transportes preparados. Atualizar as aplicações a seguir; não repor imagens antigas sem os snapshots deste diretório.'
