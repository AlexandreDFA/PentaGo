CREATE TABLE publication_batch (
 id CHAR(36) PRIMARY KEY,
 state VARCHAR(32) NOT NULL,
 requested_by VARCHAR(150) NOT NULL,
 reason VARCHAR(1000) NOT NULL,
 requested_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 frozen_at TIMESTAMP(6) NULL,
 candidate_since TIMESTAMP(6) NULL,
 completed_at TIMESTAMP(6) NULL,
 base_publication BIGINT NULL,
 dataset_id CHAR(36) NULL,
 build_id CHAR(36) NULL,
 first_day DATE NULL,
 osm_asset JSON NULL,
 attempt INT NOT NULL DEFAULT 1,
 error_message VARCHAR(1000) NULL,
 active_key TINYINT GENERATED ALWAYS AS
   (CASE WHEN state IN ('PREPARING','BUILDING','CANDIDATE') THEN 1 ELSE NULL END) STORED,
 UNIQUE KEY one_active_publication(active_key),
 FOREIGN KEY(base_publication) REFERENCES publication(id),
 FOREIGN KEY(dataset_id) REFERENCES dataset_version(id),
 FOREIGN KEY(build_id) REFERENCES routing_build(id)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE publication_batch_item (
 batch_id CHAR(36) NOT NULL,
 operation_id CHAR(36) NOT NULL,
 feed_id VARCHAR(40) NOT NULL,
 version_id CHAR(36) NOT NULL,
 PRIMARY KEY(batch_id,feed_id), UNIQUE KEY proposal_once(operation_id),
 FOREIGN KEY(batch_id) REFERENCES publication_batch(id),
 FOREIGN KEY(operation_id) REFERENCES import_operation(id),
 FOREIGN KEY(feed_id) REFERENCES feed(id),
 FOREIGN KEY(version_id) REFERENCES feed_version(id)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE publication_batch_attempt (
 batch_id CHAR(36) NOT NULL, attempt INT NOT NULL,
 requested_by VARCHAR(150) NOT NULL, reason VARCHAR(1000) NOT NULL,
 state VARCHAR(32) NOT NULL, dataset_id CHAR(36) NULL, build_id CHAR(36) NULL,
 started_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 finished_at TIMESTAMP(6) NULL, error_message VARCHAR(1000) NULL,
 PRIMARY KEY(batch_id,attempt), FOREIGN KEY(batch_id) REFERENCES publication_batch(id),
 FOREIGN KEY(dataset_id) REFERENCES dataset_version(id), FOREIGN KEY(build_id) REFERENCES routing_build(id)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
ALTER TABLE routing_build ADD built_at TIMESTAMP(6) NULL;
UPDATE routing_build b SET built_at=(SELECT MIN(p.created_at) FROM publication p WHERE p.build_id=b.id)
 WHERE EXISTS(SELECT 1 FROM publication p WHERE p.build_id=b.id);
ALTER TABLE import_operation ADD superseded_by CHAR(36) COLLATE utf8mb4_bin NULL,
 ADD FOREIGN KEY(superseded_by) REFERENCES import_operation(id);
