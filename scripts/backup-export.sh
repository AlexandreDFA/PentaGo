#!/usr/bin/env bash
# Encrypted off-host transport; fails closed on unknown SSH host or an existing destination.
set -euo pipefail
umask 077
[[ $# == 2 ]] || { echo 'Uso: backup-export.sh /backup/completo utilizador@host:/pasta/nova' >&2; exit 2; }
backup="$(realpath "$1")"; remote="${2%%:*}"; destination="${2#*:}"
[[ "$remote" =~ ^[A-Za-z0-9_][A-Za-z0-9_.-]*@[A-Za-z0-9][A-Za-z0-9.-]*$ && "$destination" =~ ^/[A-Za-z0-9_./-]+$ && "$destination" != *'/../'* && "$destination" != */.. && "$destination" != / ]] || { echo 'Destino SSH inválido; usar utilizador@host:/pasta/nova.' >&2; exit 2; }
[[ -f "$backup/COMPLETE" ]] || { echo 'Cópia incompleta.' >&2; exit 1; }
(cd "$backup"; sha256sum --strict -c SHA256SUMS >/dev/null)
# Do not claim independence for a destination resolving to the same VM.
local_addresses="$(hostname -I 2>/dev/null || true)"
remote_addresses="$(getent ahostsv4 "${remote#*@}" | awk '{print $1}' | sort -u)"
for address in $remote_addresses; do
 if [[ "$address" == 127.* || " $local_addresses " == *" $address "* ]]; then
  echo 'Destino coincide com esta máquina; cópia não certificada como externa.' >&2; exit 1
 fi
done
[[ -n "$remote_addresses" ]] || { echo 'Não foi possível confirmar o endereço remoto.' >&2; exit 1; }
# Also reject the same VM reached through a public IP/NAT or an SSH container.
local_machine="$(sha256sum /etc/machine-id | cut -d ' ' -f1)"
local_kernel="$(sha256sum /proc/sys/kernel/random/boot_id | cut -d ' ' -f1)"
remote_identity="$(ssh -o BatchMode=yes -o StrictHostKeyChecking=yes -- "$remote" 'set -eu; sha256sum /etc/machine-id /proc/sys/kernel/random/boot_id')"
remote_machine="$(printf '%s\n' "$remote_identity" | awk '$2=="/etc/machine-id" {print $1}')"
remote_kernel="$(printf '%s\n' "$remote_identity" | awk '$2=="/proc/sys/kernel/random/boot_id" {print $1}')"
[[ "$remote_machine" =~ ^[a-f0-9]{64}$ && "$remote_kernel" =~ ^[a-f0-9]{64}$ && "$remote_machine" != "$local_machine" && "$remote_kernel" != "$local_kernel" ]] || { echo 'O destino não foi confirmado como máquina/kernel distintos; cópia não certificada como externa.' >&2; exit 1; }
# The host identity must already be trusted by the operator. Never bypass known_hosts.
files=(databases.sql.gz artifacts.tar.gz configuration.tar.gz manifest.txt SHA256SUMS COMPLETE)
[[ ! -f "$backup/mail.tar.gz" ]] || files+=(mail.tar.gz)
[[ ! -f "$backup/source.bundle" ]] || files+=(source.bundle)
tar -C "$backup" -cf - "${files[@]}" |
 ssh -o BatchMode=yes -o StrictHostKeyChecking=yes -- "$remote" \
 "set -eu; umask 077; test ! -e '$destination'; mkdir -m 700 -p '$destination'; tar -C '$destination' -xf -; cd '$destination'; sha256sum --strict -c SHA256SUMS; test -f COMPLETE" > "$backup/external-verification.log"
printf 'completed_utc=%s\ntransport=SSH\ndestination=%s:%s\nverification=remote SHA256SUMS\n' "$(date -u +%FT%TZ)" "$remote" "$destination" > "$backup/EXTERNAL_VERIFIED"
echo 'Cópia externa concluída e checksums remotos verificados. O restauro deve ser testado separadamente.'
