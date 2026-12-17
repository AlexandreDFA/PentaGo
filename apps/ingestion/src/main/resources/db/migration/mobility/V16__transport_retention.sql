-- Receiver-owned acknowledgements. Business audit data is never transport retention.
CREATE TABLE transfer_receipt (
 receiver VARCHAR(20) NOT NULL, operation_id CHAR(36) NOT NULL, artifact_hash CHAR(64) NOT NULL,
 message_id CHAR(36) NOT NULL, acknowledged_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 cleaned_at TIMESTAMP(6) NULL,
 PRIMARY KEY(receiver,operation_id,artifact_hash)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
ALTER TABLE pipeline_inbox ADD operation_id CHAR(36) NULL, ADD INDEX ix_inbox_operation(operation_id,processed_at);
-- v4 carries complete totals; no per-record progress relay remains.
DROP TABLE pipeline_progress;
