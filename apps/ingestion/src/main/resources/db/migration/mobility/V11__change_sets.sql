-- Incremento 4 (P7): contrato técnico v3 — conjuntos de diferenças persistidos.
--
-- A granularidade lógica exigida pelo M2 (uma diferença individual por registo
-- novo, modificado ou eliminado, preservada e consultável) deixa de implicar uma
-- mensagem Kafka física por registo. F2 persiste o conjunto completo de forma
-- durável e idempotente, em blocos, e anuncia-o com uma única mensagem v3. F3, F4
-- e F5 trabalham sobre o conjunto persistido; a granularidade por registo continua
-- disponível ao Gestor e a auditoria em change_record.
--
-- change_record guarda apenas a identidade da diferença. Os valores anteriores e
-- novos não são duplicados: resolvem-se em canonical_record pela versão do lote
-- (change_set.feed_version) e pela versão base (change_set.base_version).

CREATE TABLE change_set (
  operation_id CHAR(36) PRIMARY KEY,
  feed_version CHAR(36) NOT NULL,
  base_version CHAR(36) NULL,
  total BIGINT NOT NULL DEFAULT 0,
  inserted BIGINT NOT NULL DEFAULT 0,
  changed BIGINT NOT NULL DEFAULT 0,
  removed BIGINT NOT NULL DEFAULT 0,
  state VARCHAR(16) NOT NULL DEFAULT 'BUILDING',
  created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  completed_at TIMESTAMP(6) NULL,
  FOREIGN KEY(operation_id) REFERENCES import_operation(id),
  FOREIGN KEY(base_version) REFERENCES feed_version(id)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE change_record (
  operation_id CHAR(36) NOT NULL,
  seq BIGINT NOT NULL,
  entity VARCHAR(80) NOT NULL,
  record_key VARCHAR(500) NOT NULL,
  operation VARCHAR(10) NOT NULL,
  PRIMARY KEY(operation_id,seq),
  INDEX ix_change_entity(operation_id,entity,seq),
  FOREIGN KEY(operation_id) REFERENCES import_operation(id)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

-- As mensagens técnicas já não guardam as diferenças de negócio. created_at
-- permite limpar apenas transporte confirmado, com retenção curta e explícita.
ALTER TABLE pipeline_outbox
  ADD COLUMN created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6);
