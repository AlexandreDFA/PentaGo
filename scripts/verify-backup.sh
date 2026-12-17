#!/usr/bin/env bash
# Restore only into an isolated, disposable MySQL container; never uses kubectl or a live database.
set -euo pipefail
umask 077
[[ $# == 1 ]] || { echo 'Uso: bash scripts/verify-backup.sh /caminho/backup' >&2; exit 2; }
backup="$(realpath "$1")"
[[ -f "$backup/COMPLETE" ]] || { echo 'Backup incompleto.' >&2; exit 1; }
(cd "$backup"; sha256sum --strict -c SHA256SUMS)
gzip -t "$backup/databases.sql.gz"
tar -tzf "$backup/artifacts.tar.gz" >/dev/null
tar -tzf "$backup/configuration.tar.gz" >/dev/null
[[ ! -f "$backup/mail.tar.gz" ]] || tar -tzf "$backup/mail.tar.gz" >/dev/null
if [[ -f "$backup/source.bundle" ]]; then git -C "$(dirname "$0")/.." bundle verify "$backup/source.bundle"; fi
name="pentago-backup-check-$(date -u +%Y%m%dT%H%M%S)-$$"
secret="$(mktemp)"
cleanup(){ docker rm -fv "$name" >/dev/null 2>&1 || true; rm -f "$secret"; }
trap cleanup EXIT
printf 'MYSQL_ROOT_PASSWORD=%s\n' "$(od -An -N24 -tx1 /dev/urandom | tr -d ' \n')" > "$secret"
docker run -d --name "$name" --network none --env-file "$secret" mysql:8.4.13.1@sha256:32e5836cf9530d670b55a27114f647c7d6bca27efacb87b47f83b41e7362c378 >/dev/null
ready=false
for _ in $(seq 1 90); do
 if docker exec "$name" sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot -N -e "SELECT 1"' >/dev/null 2>&1; then ready=true; break; fi
 sleep 1
done
[[ "$ready" == true ]] || { echo 'MySQL isolado não arrancou.' >&2; exit 1; }
gzip -dc "$backup/databases.sql.gz" | docker exec -i "$name" sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot'
docker exec "$name" sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot -B -e "
SELECT COUNT(*) AS contas FROM pentago_personal.user_account;
SELECT COUNT(*) AS compras FROM pentago_personal.purchase;
SELECT COUNT(*) AS bilhetes FROM pentago_personal.ticket;
SELECT p.id,p.dataset_id FROM pentago_mobility.publication_head h JOIN pentago_mobility.publication p ON p.id=h.publication_id;
SELECT COUNT(*) AS outbox_p7_pendente FROM pentago_mobility.pipeline_outbox WHERE sent=FALSE;
"'
echo 'Restauro SQL isolado e integridade dos arquivos verificados. Não alterou a instalação nem enviou mensagens.'
