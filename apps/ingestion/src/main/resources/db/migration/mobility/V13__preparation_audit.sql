CREATE TABLE preparation_audit (
 operation_id CHAR(36) NOT NULL, kind VARCHAR(50) NOT NULL, details JSON NOT NULL,
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 PRIMARY KEY(operation_id,kind), FOREIGN KEY(operation_id) REFERENCES import_operation(id)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE preparation_record (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 operation_id CHAR(36) NOT NULL, entity VARCHAR(100) NOT NULL,
 record_key VARCHAR(512) NOT NULL, field_name VARCHAR(100) NOT NULL,
 original_value JSON NOT NULL, reason VARCHAR(100) NOT NULL,
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 INDEX preparation_operation(operation_id,id),
 FOREIGN KEY(operation_id) REFERENCES import_operation(id)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE stop_municipality_version (
 version_id CHAR(36) NOT NULL, stop_id VARCHAR(255) NOT NULL,
 municipality_code CHAR(4) NOT NULL, boundary_hash CHAR(64) NOT NULL,
 PRIMARY KEY(version_id,stop_id),
 FOREIGN KEY(version_id) REFERENCES feed_version(id)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

-- Unknown for historical projections; new candidates preserve the original GTFS restrictions.
ALTER TABLE stop_time_version
 ADD pickup_type TINYINT NULL,
 ADD drop_off_type TINYINT NULL;
