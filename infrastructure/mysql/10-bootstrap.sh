#!/usr/bin/env bash
(
set -euo pipefail
# SQL interpolation is restricted to generated URL-safe secrets; reject all others.
for variable in MYSQL_ROOT_PASSWORD INGESTION_DB_PASSWORD MOBILITY_DB_PASSWORD ACCOUNT_DB_PASSWORD TICKETING_DB_PASSWORD; do
  value=${!variable:-}
  case "$value" in ""|CHANGE_ME*|*[!A-Za-z0-9_-]*) echo "Invalid local secret: $variable (use scripts/local-secrets.sh)" >&2; exit 1;; esac
  if [ "${#value}" -lt 24 ]; then echo "Local secret too short: $variable" >&2; exit 1; fi
done
MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql --protocol=socket -uroot <<SQL
CREATE DATABASE pentago_mobility CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE pentago_personal CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE USER 'ingestion_owner'@'%' IDENTIFIED BY '${INGESTION_DB_PASSWORD}';
CREATE USER 'mobility_reader'@'%' IDENTIFIED BY '${MOBILITY_DB_PASSWORD}';
CREATE USER 'account_owner'@'%' IDENTIFIED BY '${ACCOUNT_DB_PASSWORD}';
CREATE USER 'ticketing_owner'@'%' IDENTIFIED BY '${TICKETING_DB_PASSWORD}';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, DROP, REFERENCES ON pentago_mobility.* TO 'ingestion_owner'@'%';
GRANT SELECT ON pentago_mobility.* TO 'mobility_reader'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, DROP, REFERENCES ON pentago_personal.foundation_account_probe TO 'account_owner'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, DROP, REFERENCES ON pentago_personal.flyway_account_history TO 'account_owner'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, DROP, REFERENCES ON pentago_personal.foundation_ticketing_probe TO 'ticketing_owner'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, DROP, REFERENCES ON pentago_personal.flyway_ticketing_history TO 'ticketing_owner'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, DROP, REFERENCES ON pentago_personal.user_account TO 'account_owner'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, DROP, REFERENCES ON pentago_personal.SPRING_SESSION TO 'account_owner'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, DROP, REFERENCES ON pentago_personal.SPRING_SESSION_ATTRIBUTES TO 'account_owner'@'%';
GRANT SELECT, INSERT, DELETE, CREATE ON pentago_personal.favorite TO 'account_owner'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, DROP, REFERENCES ON pentago_personal.account_operation TO 'account_owner'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, DROP, REFERENCES ON pentago_personal.account_operation_dependency TO 'account_owner'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, DROP, REFERENCES ON pentago_personal.account_outbox TO 'account_owner'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, DROP, REFERENCES ON pentago_personal.purchase TO 'ticketing_owner'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, DROP, REFERENCES ON pentago_personal.ticket TO 'ticketing_owner'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, DROP, REFERENCES ON pentago_personal.ticketing_outbox TO 'ticketing_owner'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, DROP, REFERENCES ON pentago_personal.ticketing_erasure_command TO 'ticketing_owner'@'%';
SQL

)
