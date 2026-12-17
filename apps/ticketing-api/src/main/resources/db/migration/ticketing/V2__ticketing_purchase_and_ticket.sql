-- P8 owned data in the personal database (DC17). No card data is ever stored.
CREATE TABLE purchase (
 id_compra VARCHAR(80) NOT NULL PRIMARY KEY,
 id_conta CHAR(36) NULL,
 id_transacao VARCHAR(100) NULL,
 valor DECIMAL(12,2) NOT NULL,
 moeda CHAR(3) NOT NULL,
 estado VARCHAR(20) NOT NULL,
 percurso JSON NOT NULL,
 preco_tipo VARCHAR(30) NOT NULL,
 preco_mensagem VARCHAR(300) NOT NULL,
 criado_em TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 atualizado_em TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
 anonimizado_em TIMESTAMP(6) NULL,
 CHECK(estado IN ('PENDENTE','APROVADO','RECUSADO'))
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE ticket (
 id_bilhete CHAR(36) NOT NULL PRIMARY KEY,
 id_compra VARCHAR(80) NOT NULL,
 id_conta CHAR(36) NULL,
 valor DECIMAL(12,2) NOT NULL,
 moeda CHAR(3) NOT NULL,
 percurso JSON NOT NULL,
 estado VARCHAR(20) NOT NULL,
 tentativas INT NOT NULL DEFAULT 0,
 criado_em TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 atualizado_em TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
 anonimizado_em TIMESTAMP(6) NULL,
 UNIQUE KEY ticket_purchase(id_compra),
 CONSTRAINT ticket_purchase_fk FOREIGN KEY(id_compra) REFERENCES purchase(id_compra),
 CHECK(estado IN ('EMITIDO','ENVIADO','ENVIO_FALHADO'))
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE ticketing_outbox (
 id CHAR(36) NOT NULL PRIMARY KEY,
 topic VARCHAR(120) NOT NULL,
 message_key VARCHAR(80) NOT NULL,
 payload JSON NOT NULL,
 attempts INT NOT NULL DEFAULT 0,
 available_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 published_at TIMESTAMP(6) NULL,
 INDEX ticketing_outbox_due(published_at, available_at)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

-- C4 idempotency: one terminal result per erasure command.
CREATE TABLE ticketing_erasure_command (
 id_comando CHAR(36) NOT NULL PRIMARY KEY,
 id_operacao CHAR(36) NOT NULL,
 id_conta CHAR(36) NOT NULL,
 resultado VARCHAR(40) NOT NULL,
 processed_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
