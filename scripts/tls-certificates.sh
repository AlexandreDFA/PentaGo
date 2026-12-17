#!/usr/bin/env bash
# Idempotent private CA. Never rotates an existing identity implicitly.
set -euo pipefail
umask 077
[[ $# == 1 ]] || { echo 'Uso: tls-certificates.sh /diretorio-privado' >&2; exit 2; }
root="$(realpath -m "$1")"
mkdir -p "$root"; chmod 700 "$root"
if [[ ! -e "$root/ca.key" && ! -e "$root/ca.crt" ]]; then
 openssl req -x509 -newkey rsa:3072 -nodes -days 3650 -sha256 -subj '/CN=PentaGo installation CA' \
  -addext 'basicConstraints=critical,CA:TRUE,pathlen:0' -addext 'keyUsage=critical,keyCertSign,cRLSign' \
  -keyout "$root/ca.key" -out "$root/ca.crt" >/dev/null 2>&1
fi
[[ -s "$root/ca.key" && -s "$root/ca.crt" ]] || { echo 'CA incompleta; recuperar a cópia, sem gerar outra CA.' >&2; exit 1; }
openssl x509 -in "$root/ca.crt" -checkend 2592000 -noout >/dev/null || { echo 'CA expira em menos de 30 dias; renovação planeada necessária.' >&2; exit 1; }
if [[ ! -e "$root/password" ]]; then openssl rand -hex 24 > "$root/password"; fi
export PENTAGO_TLS_KEY_PASSWORD="$(cat "$root/password")"
for service in mysql kafka ingestion account-api mobility-api ticketing-api frontend mailpit motis; do
 dir="$root/$service"; mkdir -p "$dir"
 if [[ ! -e "$dir/tls.crt" && ! -e "$dir/tls.key" ]]; then
  dns="DNS:$service,DNS:$service.pentago,DNS:$service.pentago.svc,DNS:$service.pentago.svc.cluster.local,DNS:localhost,IP:127.0.0.1"
  [[ "$service" != kafka ]] || dns+=',DNS:kafka-0.kafka,DNS:kafka-0.kafka.pentago.svc.cluster.local'
  [[ "$service" != motis ]] || dns+=',DNS:*.pentago.svc,DNS:*.pentago.svc.cluster.local'
  printf 'basicConstraints=critical,CA:FALSE\nkeyUsage=critical,digitalSignature,keyEncipherment\nextendedKeyUsage=serverAuth\nsubjectAltName=%s\n' "$dns" > "$dir/extensions"
  openssl req -new -newkey rsa:2048 -nodes -subj "/CN=$service" -keyout "$dir/tls.key" -out "$dir/request.csr" >/dev/null 2>&1
  openssl x509 -req -in "$dir/request.csr" -CA "$root/ca.crt" -CAkey "$root/ca.key" -CAcreateserial \
   -days 365 -sha256 -extfile "$dir/extensions" -out "$dir/tls.crt" >/dev/null 2>&1
 fi
 [[ -s "$dir/tls.key" && -s "$dir/tls.crt" ]] || { echo "Certificado incompleto: $service" >&2; exit 1; }
 openssl verify -CAfile "$root/ca.crt" -verify_hostname "$service" "$dir/tls.crt" >/dev/null
 openssl x509 -in "$dir/tls.crt" -checkend 2592000 -noout >/dev/null || { echo "Certificado $service expira em menos de 30 dias." >&2; exit 1; }
 # Detect mismatched key/certificate, including interrupted generation.
 [[ "$(openssl pkey -in "$dir/tls.key" -pubout 2>/dev/null | sha256sum)" == "$(openssl x509 -in "$dir/tls.crt" -pubkey -noout | sha256sum)" ]] || { echo "Chave incompatível: $service" >&2; exit 1; }
 case "$service" in
  ingestion|account-api|mobility-api|ticketing-api)
   if [[ ! -e "$dir/server.p12" ]]; then
    openssl pkcs12 -export -in "$dir/tls.crt" -inkey "$dir/tls.key" -certfile "$root/ca.crt" -name "$service" \
     -out "$dir/server.p12.part" -passout env:PENTAGO_TLS_KEY_PASSWORD
    mv "$dir/server.p12.part" "$dir/server.p12"
   fi
   actual="$(openssl pkcs12 -in "$dir/server.p12" -clcerts -nokeys -passin env:PENTAGO_TLS_KEY_PASSWORD | openssl x509 -fingerprint -sha256 -noout)"
   [[ "$actual" == "$(openssl x509 -in "$dir/tls.crt" -fingerprint -sha256 -noout)" ]] || { echo "PKCS12 desatualizado: $service. Renovar de forma coordenada." >&2; exit 1; };;
  kafka) cat "$dir/tls.key" "$dir/tls.crt" "$root/ca.crt" > "$dir/server.pem";;
 esac
done
unset PENTAGO_TLS_KEY_PASSWORD
find "$root" -type f -exec chmod 600 {} +
echo 'Certificados verificados; CA privada preservada. Renovar antes de 30 dias da expiração.'
