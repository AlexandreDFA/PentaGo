#!/usr/bin/env bash
# Real protocol handshakes through temporary, loopback-only Kubernetes forwards.
set -euo pipefail
umask 077
cd "$(dirname "$0")/.."
[[ $# == 1 ]] || exit 2
output="$1"; mkdir -p "$output"
ca=.local/tls/ca.crt
[[ -r "$ca" ]] || { echo 'CA local não encontrada; atualizar primeiro os transportes.' >&2; exit 1; }
forward_pid=''
cleanup(){ [[ -z "$forward_pid" ]] || kill "$forward_pid" 2>/dev/null || true; }
trap cleanup EXIT
probe(){
 local name="$1" port="$2" mode="$3" host="$4" path="${5:-/actuator/health/liveness}" local_port='' success=false
 [[ "$name" != motis-* ]] || path=/api/v1/health
 scripts/local-kubectl.sh port-forward --address 127.0.0.1 "service/$name" "0:$port" > "$output/forward-$name-$port.log" 2>&1 & forward_pid=$!
 for _ in $(seq 1 50); do
  local_port="$(sed -nE 's/^Forwarding from 127\.0\.0\.1:([0-9]+) ->.*/\1/p' "$output/forward-$name-$port.log" | head -1)"
  [[ -z "$local_port" ]] || break
  kill -0 "$forward_pid" 2>/dev/null || break
  sleep .2
 done
 if [[ -n "$local_port" ]]; then
  if [[ "$mode" == https ]]; then
   if curl --silent --show-error --fail --noproxy '*' --cacert "$ca" --max-time 10 --connect-to "$host:$port:127.0.0.1:$local_port" "https://$host:$port$path" > "$output/$name-$port-response.json" 2> "$output/$name-$port-error.log"; then success=true; fi
  else
   args=(); [[ "$mode" == tls ]] || args=(-starttls "$mode")
   if timeout 12 openssl s_client -connect "127.0.0.1:$local_port" -servername "$host" -CAfile "$ca" -verify_hostname "$host" -verify_return_error -brief "${args[@]}" </dev/null > "$output/$name-$port-handshake.log" 2>&1; then success=true; fi
  fi
 fi
 cleanup; wait "$forward_pid" 2>/dev/null || true; forward_pid=''
 jq -nc --arg service "$name" --arg host "$host" --arg mode "$mode" --argjson passed "$success" '{service:$service,host:$host,protocol:$mode,passed:$passed}' >> "$output/results.jsonl"
}
: > "$output/results.jsonl"
for name in account-api mobility-api ticketing-api ingestion; do probe "$name" 8080 https "$name"; done
probe frontend 8080 https frontend /
probe mailpit 8025 https mailpit /livez
probe mysql 3306 mysql mysql
probe kafka 19092 tls kafka
probe mailpit 1025 smtp mailpit
while read -r name; do [[ -z "$name" ]] || probe "$name" 8443 https "$name.pentago.svc"; done < <(scripts/local-kubectl.sh get deployments -o json | jq -r '.items[].metadata.name|select(test("^motis-[a-f0-9-]+$"))')
origin_ok=false
if curl --silent --show-error --fail --noproxy '*' --cacert "$ca" --max-time 10 https://127.0.0.1:18080/ > "$output/origin.html" 2> "$output/origin-error.log"; then
 if grep -q 'PentaGo' "$output/origin.html"; then origin_ok=true; fi
fi
jq -nc --argjson passed "$origin_ok" '{service:"ingress-origin",protocol:"https",passed:$passed}' >> "$output/results.jsonl"
jq -se 'length>=11 and all(.[];.passed==true)' "$output/results.jsonl" >/dev/null
printf '%s\n' 'Handshakes TLS/identidade e HTTPS internos verificados.'
