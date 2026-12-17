#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
umask 077
if [[ -z "${PENTAGO_MUNICIPALITIES:-}" && -f .local/scope.env ]]; then source .local/scope.env; fi
value="${PENTAGO_MUNICIPALITIES:-0303=Braga;0302=Barcelos;0308=Guimarães;0312=Vila Nova de Famalicão;1609=Viana do Castelo}"
printf '%s' "$value" | jq -Rse 'split(";") as $items | ($items|length)>0 and ($items|length)<=308 and all($items[]; (test("^[0-9]{4}=[^;]{1,120}$") and (test("[[:cntrl:]]")|not))) and (($items|map(split("=")[0])|unique|length)==($items|length))' >/dev/null || { echo 'Âmbito municipal inválido.' >&2; exit 1; }
scripts/local-kubectl.sh create configmap pentago-scope --from-literal="PENTAGO_MUNICIPALITIES=$value" --dry-run=client -o yaml | scripts/local-kubectl.sh apply -f -
printf 'PENTAGO_MUNICIPALITIES=%q\n' "$value" > .local/scope.env
