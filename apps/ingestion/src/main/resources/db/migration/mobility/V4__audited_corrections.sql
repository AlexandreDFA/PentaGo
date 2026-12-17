CREATE TABLE correction_revision (
 id CHAR(36) COLLATE utf8mb4_bin PRIMARY KEY, feed_id VARCHAR(40) COLLATE utf8mb4_bin NOT NULL,
 entity VARCHAR(80) NOT NULL, record_key VARCHAR(500) NOT NULL, field_name VARCHAR(100) NOT NULL,
 original_value TEXT, proposed_value TEXT, reason VARCHAR(1000) NOT NULL, evidence VARCHAR(1000) NOT NULL,
 author VARCHAR(150) NOT NULL, state VARCHAR(30) NOT NULL DEFAULT 'PROPOSED',
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 FOREIGN KEY(feed_id) REFERENCES feed(id), INDEX ix_correction(feed_id,state)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE correction_application (
 operation_id CHAR(36) COLLATE utf8mb4_bin NOT NULL, correction_id CHAR(36) COLLATE utf8mb4_bin NOT NULL,
 outcome VARCHAR(30) NOT NULL,
 PRIMARY KEY(operation_id,correction_id), FOREIGN KEY(operation_id) REFERENCES import_operation(id),
 FOREIGN KEY(correction_id) REFERENCES correction_revision(id)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
