-- Validation provenance/details. A stage separates the immutable historical feed
-- (ORIGINAL) from the corrected candidate (PREPARED) and future MOTIS extensions.
ALTER TABLE validation_issue
  ADD COLUMN stage VARCHAR(20) NOT NULL DEFAULT 'ORIGINAL',
  ADD COLUMN file_name VARCHAR(120) NULL,
  ADD COLUMN field_name VARCHAR(120) NULL,
  ADD COLUMN line_number BIGINT NULL,
  ADD COLUMN occurrence_count INT NOT NULL DEFAULT 1,
  ADD COLUMN blocking BOOLEAN NOT NULL DEFAULT FALSE,
  ADD COLUMN sample_details JSON NULL;

CREATE INDEX ix_issue_stage ON validation_issue(operation_id,stage,blocking);

CREATE TABLE validation_report (
  operation_id CHAR(36) NOT NULL,
  stage VARCHAR(20) NOT NULL,
  validator_version VARCHAR(60) NOT NULL,
  validation_profile VARCHAR(120) NOT NULL,
  preparation_profile VARCHAR(120) NULL,
  notice_count INT NOT NULL,
  error_count INT NOT NULL,
  warning_count INT NOT NULL,
  info_count INT NOT NULL,
  report_path VARCHAR(500) NOT NULL,
  created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY(operation_id,stage),
  FOREIGN KEY(operation_id) REFERENCES import_operation(id)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

-- A profile change forces revalidation of an otherwise byte-identical feed, while
-- keeping the same publication and avoiding duplicate snapshots.
ALTER TABLE feed_version
  ADD COLUMN validation_profile VARCHAR(120) NOT NULL DEFAULT 'gtfs-validator-8.0.1+pentago-v1',
  ADD COLUMN preparation_profile VARCHAR(120) NOT NULL DEFAULT 'canonical-v1-omit-fares';
