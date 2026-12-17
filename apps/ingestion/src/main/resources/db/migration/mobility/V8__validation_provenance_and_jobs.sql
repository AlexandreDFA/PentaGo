-- Provenance of validation findings. VALIDATOR findings are replaced on each
-- revalidation of a stage; CORRECTION conflicts and PIPELINE detections must
-- survive that replacement because they describe the candidate, not the report.
ALTER TABLE validation_issue
  ADD COLUMN source VARCHAR(20) NOT NULL DEFAULT 'VALIDATOR',
  ADD COLUMN source_ref VARCHAR(100) NULL,
  ADD UNIQUE KEY uk_issue_provenance(operation_id,stage,source,source_ref);

-- Durable orchestration of one isolated validation Job per operation/stage.
CREATE TABLE validation_job (
  operation_id CHAR(36) NOT NULL,
  stage VARCHAR(20) NOT NULL,
  attempt INT NOT NULL DEFAULT 1,
  job_name VARCHAR(100) NOT NULL,
  state VARCHAR(20) NOT NULL,
  report_path VARCHAR(500) NULL,
  error_message VARCHAR(1000) NULL,
  started_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  finished_at TIMESTAMP(6) NULL,
  PRIMARY KEY(operation_id,stage),
  FOREIGN KEY(operation_id) REFERENCES import_operation(id)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
