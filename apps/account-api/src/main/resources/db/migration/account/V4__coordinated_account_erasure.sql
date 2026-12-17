-- Coordinated account erasure (UC 6.4). One pending operation per account.
CREATE TABLE account_operation (
 id_operacao CHAR(36) NOT NULL PRIMARY KEY,
 account_id CHAR(36) NOT NULL,
 id_pedido VARCHAR(80) NOT NULL,
 state VARCHAR(20) NOT NULL,
 proof_hash CHAR(64) NOT NULL,
 active TINYINT NULL,
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
 completed_at TIMESTAMP(6) NULL,
 UNIQUE KEY account_operation_pending(account_id, active),
 CHECK(state IN ('PENDENTE','CONCLUIDO','FALHA'))
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE account_operation_dependency (
 id_operacao CHAR(36) NOT NULL,
 component VARCHAR(8) NOT NULL,
 command_id CHAR(36) NOT NULL,
 state VARCHAR(20) NOT NULL,
 result VARCHAR(40) NULL,
 updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
 PRIMARY KEY(id_operacao, component),
 CONSTRAINT account_operation_dependency_fk FOREIGN KEY(id_operacao) REFERENCES account_operation(id_operacao) ON DELETE CASCADE,
 CHECK(component IN ('P4','P8')),
 CHECK(state IN ('PENDENTE','CONCLUIDO','FALHA'))
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

-- Transactional outbox shared by P4/P6 within the Account API. P4 inserts its
-- result here; P6 publishes commands and results. Consumers must be idempotent.
CREATE TABLE account_outbox (
 id CHAR(36) NOT NULL PRIMARY KEY,
 topic VARCHAR(120) NOT NULL,
 message_key VARCHAR(80) NOT NULL,
 payload JSON NOT NULL,
 attempts INT NOT NULL DEFAULT 0,
 available_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 published_at TIMESTAMP(6) NULL,
 INDEX account_outbox_due(published_at, available_at)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
