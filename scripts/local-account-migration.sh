#!/usr/bin/env bash
# E1 approved: grant ALTER on favourite only during Flyway V5, then revoke it.
set -euo pipefail
cd "$(dirname "$0")/.."
kube=(scripts/local-kubectl.sh)
image="${1:-}"
if [[ -n "$image" && ! "$image" =~ ^pentago/account-api:[A-Za-z0-9._-]+$ ]]; then
  echo 'A imagem tem de ser uma tag local pentago/account-api.' >&2; exit 1
fi
sql() {
  "${kube[@]}" exec statefulset/mysql -- sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot -N -e "$1"' -- "$1"
}
privilege_query="SELECT COUNT(*) FROM information_schema.TABLE_PRIVILEGES WHERE GRANTEE=CONCAT(QUOTE('account_owner'),'@',QUOTE('%')) AND TABLE_SCHEMA='pentago_personal' AND TABLE_NAME='favorite' AND PRIVILEGE_TYPE='ALTER'"
if [[ "$(sql "$privilege_query")" != 0 ]]; then
  echo 'Existe um grant ALTER anterior; não será alterado sem verificar a sua origem.' >&2; exit 1
fi
granted=false
cleanup() {
  status=$?
  trap - EXIT
  if [[ "$granted" == true ]]; then
    if [[ "$(sql "$privilege_query")" != 0 ]] && ! sql "REVOKE ALTER ON pentago_personal.favorite FROM 'account_owner'@'%'"; then
      echo 'ERRO: não foi possível revogar o grant temporário favorite; requer intervenção.' >&2; exit 1
    fi
    if [[ "$(sql "$privilege_query")" != 0 ]]; then
      echo 'ERRO: o grant temporário ainda está presente.' >&2; exit 1
    fi
    echo 'ALTER temporário em favorite revogado e verificado.'
  fi
  exit "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM HUP
history_exists="$(sql "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='pentago_personal' AND table_name='flyway_account_history'")"
applied=0
if [[ "$history_exists" == 1 ]]; then
  applied="$(sql "SELECT COUNT(*) FROM pentago_personal.flyway_account_history WHERE version='5' AND success=1")"
fi
if [[ "$applied" == 0 ]]; then
  # MySQL requires CREATE in the same GRANT when the target table does not yet
  # exist. CREATE is already permanent; verify it and add only temporary ALTER.
  create_query="SELECT COUNT(*) FROM information_schema.TABLE_PRIVILEGES WHERE GRANTEE=CONCAT(QUOTE('account_owner'),'@',QUOTE('%')) AND TABLE_SCHEMA='pentago_personal' AND TABLE_NAME='favorite' AND PRIVILEGE_TYPE='CREATE'"
  [[ "$(sql "$create_query")" == 1 ]] || { echo 'CREATE em favorite não corresponde ao bootstrap esperado; não conceder permissões novas.' >&2; exit 1; }
  granted=true
  sql "GRANT CREATE, ALTER ON pentago_personal.favorite TO 'account_owner'@'%'"
fi
if [[ -n "$image" ]]; then "${kube[@]}" set image deployment/account-api "account-api=$image"; fi
"${kube[@]}" scale deployment/account-api --replicas=1
"${kube[@]}" rollout status deployment/account-api --timeout=150s
if [[ "$(sql "SELECT COUNT(*) FROM pentago_personal.flyway_account_history WHERE version='5' AND success=1")" != 1 ]]; then
  echo 'A migração V5 não foi aplicada. O grant será revogado mesmo nesta falha.' >&2; exit 1
fi
echo 'Account V5 aplicada; dados anteriores preservados.'
