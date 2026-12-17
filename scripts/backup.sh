#!/usr/bin/env bash
# Read-only logical backup. Never stops services, changes decisions or copies live database files.
set -euo pipefail
cd "$(dirname "$0")/.."
umask 077
[[ $# == 1 ]] || { echo 'Uso: bash scripts/backup.sh /destino/novo-backup' >&2; exit 2; }
target="$(realpath -m "$1")"
[[ ! -e "$target" && -d .local/artifacts && -f .local/k8s.env ]] || { echo 'Destino novo e instalação existente necessários.' >&2; exit 1; }
case "$target/" in "$PWD/"*) echo 'Guardar fora do estado operacional.' >&2; exit 2;; esac
sql(){ scripts/local-kubectl.sh exec statefulset/mysql -- sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot -N -B -e "$1"' -- "$1"; }
[[ -z "$(git status --porcelain -- apps modules common-contracts frontend scripts infrastructure tests pom.xml)" ]] || { echo 'Guardar primeiro o checkpoint do código para uma cópia reproduzível.' >&2; exit 1; }
revision="$(git rev-parse HEAD)"
state_sql="SELECT CONCAT_WS(':',COALESCE((SELECT publication_id FROM pentago_mobility.publication_head WHERE id=1),0),(SELECT COUNT(*) FROM pentago_mobility.import_operation),(SELECT COUNT(*) FROM pentago_mobility.publication_batch));"
busy_sql="SELECT (SELECT COUNT(*) FROM pentago_mobility.feed WHERE active_operation IS NOT NULL)+(SELECT COUNT(*) FROM pentago_mobility.publication_batch WHERE state IN ('REQUESTED','RETRY_REQUESTED','PREPARING','BUILDING','CANDIDATE'));"
[[ "$(sql "$busy_sql")" == 0 ]] || { echo 'Aguardar conclusão de aquisições/publicações antes da cópia.' >&2; exit 1; }
before="$(sql "$state_sql")"
mkdir -m 700 -p "$target"
# On failure leave the private directory for diagnosis; absence of COMPLETE means unusable.
scripts/local-kubectl.sh exec statefulset/mysql -- sh -c '
MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysqldump -uroot --single-transaction --quick --hex-blob --no-tablespaces --set-gtid-purged=OFF --routines --triggers --events --databases pentago_mobility pentago_personal
' | gzip -1 > "$target/databases.sql.gz"
# Mailpit dump reads its SQLite database safely; captures message bodies, not SMTP credentials.
mail_database="$(scripts/local-kubectl.sh get deployment mailpit -o jsonpath='{.spec.template.spec.containers[0].env[?(@.name=="MP_DATABASE")].value}')"
if [[ "$mail_database" == /mail/mailpit.db || "$mail_database" == /tmp/mailpit.db ]]; then
 mail_dir="/tmp/backup-$(date -u +%Y%m%dT%H%M%S)-$"
 scripts/local-kubectl.sh exec deployment/mailpit -- /mailpit dump "$mail_dir" --database "$mail_database"
 scripts/local-kubectl.sh exec deployment/mailpit -- tar -C "$mail_dir" -czf - . > "$target/mail.tar.gz"
 scripts/local-kubectl.sh exec deployment/mailpit -- rm -r "$mail_dir"
fi
tar -C .local/artifacts -czf "$target/artifacts.tar.gz" .
configuration=(k8s.env installation.env install/kustomization.yaml images.env)
for item in tls scope.env; do [[ ! -e ".local/$item" ]] || configuration+=("$item"); done
tar -C .local -czf "$target/configuration.tar.gz" "${configuration[@]}"
[[ "$(sql "$busy_sql")" == 0 && "$(sql "$state_sql")" == "$before" ]] || { echo 'A mobilidade mudou durante a cópia; backup não certificado. Repetir noutra janela.' >&2; exit 1; }
[[ "$(git rev-parse HEAD)" == "$revision" ]] || { echo 'O código mudou durante a cópia.' >&2; exit 1; }
git bundle create "$target/source.bundle" --all
git bundle verify "$target/source.bundle" >/dev/null
printf '%s\n' "revision=$revision" "created_utc=$(date -u +%FT%TZ)" "mobility_state=$before" 'scope=databases,artifacts,private-configuration; Kafka log and database users excluded' > "$target/manifest.txt"
(cd "$target"; sha256sum databases.sql.gz artifacts.tar.gz configuration.tar.gz source.bundle manifest.txt > SHA256SUMS; [[ ! -f mail.tar.gz ]] || sha256sum mail.tar.gz >> SHA256SUMS; touch COMPLETE)
echo "Backup concluído em $target. Contém dados pessoais e segredos: guardar numa cópia externa com acesso restrito."
