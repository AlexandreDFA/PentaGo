-- Additive transport and F3-owned repositories. No historical rows are rewritten.
CREATE TABLE acquisition_snapshot (
 version_id CHAR(36) PRIMARY KEY, feed_id VARCHAR(40) NOT NULL,
 source_id VARCHAR(60) NOT NULL, raw_hash CHAR(64) NOT NULL,
 artifact VARCHAR(1000) NOT NULL, source_revision VARCHAR(200), source_url VARCHAR(1000),
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 INDEX acquisition_source(feed_id,source_id,created_at)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

-- Adopt the existing acquisition cache without changing originals or versions.
INSERT INTO acquisition_snapshot(version_id,feed_id,source_id,raw_hash,artifact,source_revision,source_url,created_at)
 SELECT id,feed_id,source_id,raw_hash,artifact,source_revision,source_url,created_at FROM feed_version
 WHERE artifact IS NOT NULL AND raw_hash IS NOT NULL;

CREATE TABLE comparison_transfer_block (
 operation_id CHAR(36) NOT NULL, artifact_hash CHAR(64) NOT NULL,
 block_index INT NOT NULL, payload MEDIUMBLOB NOT NULL,
 PRIMARY KEY(operation_id,artifact_hash,block_index)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE verification_transfer_block LIKE comparison_transfer_block;

-- F2 learns reusable validation certificates from Kafka, not from F3's tables.
CREATE TABLE preparation_certificate (
 version_id CHAR(36) PRIMARY KEY, raw_hash CHAR(64) NOT NULL, semantic_hash CHAR(64) NOT NULL,
 validation_profile VARCHAR(120) NOT NULL, preparation_profile VARCHAR(120) NOT NULL
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
INSERT IGNORE INTO preparation_certificate
 SELECT v.id,v.raw_hash,v.semantic_hash,r.validation_profile,r.preparation_profile
 FROM feed_version v JOIN import_operation o ON o.feed_version=v.id
 JOIN validation_report r ON r.operation_id=o.id AND r.stage='PREPARED'
 WHERE v.raw_hash IS NOT NULL AND v.semantic_hash IS NOT NULL AND r.preparation_profile IS NOT NULL
 AND NOT EXISTS(SELECT 1 FROM validation_issue i WHERE i.operation_id=o.id AND i.stage IN ('PREPARED','MOTIS_EXT') AND i.blocking=TRUE);

-- F2 owns original/preparation findings; F3 owns candidate validation findings.
CREATE TABLE candidate_validation_issue LIKE validation_issue;
CREATE TABLE candidate_validation_report LIKE validation_report;
CREATE TABLE candidate_preparation_audit LIKE preparation_audit;
