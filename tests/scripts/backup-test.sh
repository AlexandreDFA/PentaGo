#!/usr/bin/env bash
# Real isolated restore with synthetic data. Never calls kubectl or any operator.
set -euo pipefail
cd "$(dirname "$0")/../.."
fixture="$(mktemp -d .local/backup-fixture-XXXXXX)"
trap 'rm -rf "$fixture"' EXIT
cat <<'SQL' | gzip > "$fixture/databases.sql.gz"
CREATE DATABASE pentago_mobility;
CREATE DATABASE pentago_personal;
CREATE TABLE pentago_personal.user_account(id INT PRIMARY KEY); INSERT INTO pentago_personal.user_account VALUES (1),(2);
CREATE TABLE pentago_personal.purchase(id INT PRIMARY KEY); INSERT INTO pentago_personal.purchase VALUES (1);
CREATE TABLE pentago_personal.ticket(id INT PRIMARY KEY); INSERT INTO pentago_personal.ticket VALUES (1);
CREATE TABLE pentago_mobility.publication(id INT PRIMARY KEY,dataset_id VARCHAR(40)); INSERT INTO pentago_mobility.publication VALUES (1,'synthetic-dataset');
CREATE TABLE pentago_mobility.publication_head(id INT PRIMARY KEY,publication_id INT); INSERT INTO pentago_mobility.publication_head VALUES (1,1);
CREATE TABLE pentago_mobility.pipeline_outbox(id INT,sent BOOLEAN); INSERT INTO pentago_mobility.pipeline_outbox VALUES (1,FALSE);
SQL
mkdir "$fixture/artifacts" "$fixture/configuration"
printf 'synthetic artifact\n' > "$fixture/artifacts/manifest.txt"
printf 'synthetic configuration\n' > "$fixture/configuration/installation.env"
tar -C "$fixture/artifacts" -czf "$fixture/artifacts.tar.gz" .
tar -C "$fixture/configuration" -czf "$fixture/configuration.tar.gz" .
printf 'scope=synthetic restore test\n' > "$fixture/manifest.txt"
(cd "$fixture"; sha256sum databases.sql.gz artifacts.tar.gz configuration.tar.gz manifest.txt > SHA256SUMS; touch COMPLETE)
bash scripts/verify-backup.sh "$fixture" | tee "$fixture/restore.log"
rg -q synthetic-dataset "$fixture/restore.log"
printf 'tampered\n' >> "$fixture/databases.sql.gz"
if bash scripts/verify-backup.sh "$fixture" >/dev/null 2>&1; then echo 'Backup alterado aceite indevidamente.' >&2; exit 1; fi
echo 'PASS: restauro isolado e rejeição de checksum alterado.'
