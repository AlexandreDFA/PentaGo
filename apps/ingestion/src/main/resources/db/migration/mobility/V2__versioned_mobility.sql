-- P7 owns all these tables; mobility_reader retains SELECT only.
CREATE TABLE feed (
 id VARCHAR(40) PRIMARY KEY, name VARCHAR(150) NOT NULL,
 active_operation CHAR(36) NULL, enabled BOOLEAN NOT NULL DEFAULT TRUE
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE feed_source (
 id VARCHAR(60) PRIMARY KEY, feed_id VARCHAR(40) NOT NULL, url VARCHAR(1000) NOT NULL,
 priority INT NOT NULL DEFAULT 0, enabled BOOLEAN NOT NULL DEFAULT TRUE,
 FOREIGN KEY(feed_id) REFERENCES feed(id)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
INSERT INTO feed(id,name) VALUES ('tub','Transportes Urbanos de Braga');
INSERT INTO feed_source(id,feed_id,url) VALUES ('tub-direct','tub','https://www.tub.pt/developer/gtfs/feed/tub.zip');
CREATE TABLE feed_version (
 id CHAR(36) PRIMARY KEY, feed_id VARCHAR(40) NOT NULL, source_id VARCHAR(60) NOT NULL,
 raw_hash CHAR(64), semantic_hash CHAR(64), artifact VARCHAR(1000),
 status VARCHAR(32) NOT NULL, created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 FOREIGN KEY(feed_id) REFERENCES feed(id), FOREIGN KEY(source_id) REFERENCES feed_source(id),
 INDEX ix_feed_version(feed_id,created_at)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE import_operation (
 id CHAR(36) PRIMARY KEY, feed_id VARCHAR(40) NOT NULL, feed_version CHAR(36),
 base_publication BIGINT NULL, state VARCHAR(32) NOT NULL, requested_by VARCHAR(150) NOT NULL,
 error_message VARCHAR(1000), created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 deadline TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
 FOREIGN KEY(feed_id) REFERENCES feed(id), FOREIGN KEY(feed_version) REFERENCES feed_version(id)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE canonical_record (
 version_id CHAR(36) NOT NULL, entity VARCHAR(80) NOT NULL, record_key VARCHAR(500) NOT NULL,
 record_hash CHAR(64) NOT NULL, payload JSON NOT NULL,
 PRIMARY KEY(version_id,entity,record_key), FOREIGN KEY(version_id) REFERENCES feed_version(id)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE transport_identity (
 id CHAR(36) PRIMARY KEY, feed_id VARCHAR(40) NOT NULL, entity VARCHAR(20) NOT NULL,
 source_key VARCHAR(255) NOT NULL, UNIQUE(feed_id,entity,source_key),
 FOREIGN KEY(feed_id) REFERENCES feed(id)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE agency_version (
 version_id CHAR(36) NOT NULL, source_id VARCHAR(255) NOT NULL, identity_id CHAR(36) NOT NULL,
 name VARCHAR(255) NOT NULL, timezone VARCHAR(80) NOT NULL,
 PRIMARY KEY(version_id,source_id), FOREIGN KEY(version_id) REFERENCES feed_version(id),
 FOREIGN KEY(identity_id) REFERENCES transport_identity(id)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE stop_version (
 version_id CHAR(36) NOT NULL, source_id VARCHAR(255) NOT NULL, identity_id CHAR(36) NOT NULL,
 name VARCHAR(500) NOT NULL, latitude DOUBLE, longitude DOUBLE,
 PRIMARY KEY(version_id,source_id), FOREIGN KEY(version_id) REFERENCES feed_version(id),
 FOREIGN KEY(identity_id) REFERENCES transport_identity(id)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE route_version (
 version_id CHAR(36) NOT NULL, source_id VARCHAR(255) NOT NULL, identity_id CHAR(36) NOT NULL,
 agency_id VARCHAR(255) NOT NULL, short_name VARCHAR(255), long_name VARCHAR(1000),
 PRIMARY KEY(version_id,source_id), FOREIGN KEY(version_id,agency_id) REFERENCES agency_version(version_id,source_id),
 FOREIGN KEY(identity_id) REFERENCES transport_identity(id)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE trip_version (
 version_id CHAR(36) NOT NULL, source_id VARCHAR(255) NOT NULL, route_id VARCHAR(255) NOT NULL,
 service_id VARCHAR(255) NOT NULL, headsign VARCHAR(1000), direction_id VARCHAR(20), shape_id VARCHAR(255),
 PRIMARY KEY(version_id,source_id), FOREIGN KEY(version_id,route_id) REFERENCES route_version(version_id,source_id),
 INDEX ix_trip_route(version_id,route_id)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE stop_time_version (
 version_id CHAR(36) NOT NULL, trip_id VARCHAR(255) NOT NULL, stop_sequence INT NOT NULL,
 stop_id VARCHAR(255) NOT NULL, arrival_seconds INT, departure_seconds INT,
 PRIMARY KEY(version_id,trip_id,stop_sequence), FOREIGN KEY(version_id,trip_id) REFERENCES trip_version(version_id,source_id),
 FOREIGN KEY(version_id,stop_id) REFERENCES stop_version(version_id,source_id),
 INDEX ix_stop_time(version_id,stop_id,departure_seconds)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE service_calendar_version (
 version_id CHAR(36) NOT NULL, service_id VARCHAR(255) NOT NULL,
 weekdays CHAR(7) NOT NULL, start_date DATE NOT NULL, end_date DATE NOT NULL,
 PRIMARY KEY(version_id,service_id), FOREIGN KEY(version_id) REFERENCES feed_version(id)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE service_exception_version (
 version_id CHAR(36) NOT NULL, service_id VARCHAR(255) NOT NULL, service_date DATE NOT NULL, exception_type INT NOT NULL,
 PRIMARY KEY(version_id,service_id,service_date), FOREIGN KEY(version_id) REFERENCES feed_version(id)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE validation_issue (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, operation_id CHAR(36) NOT NULL, entity VARCHAR(80) NOT NULL,
 record_key VARCHAR(500), severity VARCHAR(10) NOT NULL, code VARCHAR(80) NOT NULL, description VARCHAR(1000) NOT NULL,
 FOREIGN KEY(operation_id) REFERENCES import_operation(id), INDEX ix_issue(operation_id,severity)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE update_proposal (
 operation_id CHAR(36) PRIMARY KEY, base_publication BIGINT, state VARCHAR(32) NOT NULL,
 decision_by VARCHAR(150), decision_reason VARCHAR(1000), decided_at TIMESTAMP(6),
 FOREIGN KEY(operation_id) REFERENCES import_operation(id)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE dataset_version (
 id CHAR(36) PRIMARY KEY, content_hash CHAR(64) NOT NULL UNIQUE,
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE dataset_feed (
 dataset_id CHAR(36) NOT NULL, feed_id VARCHAR(40) NOT NULL, version_id CHAR(36) NOT NULL,
 PRIMARY KEY(dataset_id,feed_id), FOREIGN KEY(dataset_id) REFERENCES dataset_version(id),
 FOREIGN KEY(feed_id) REFERENCES feed(id), FOREIGN KEY(version_id) REFERENCES feed_version(id)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE routing_build (
 id CHAR(36) PRIMARY KEY, operation_id CHAR(36) NOT NULL, dataset_id CHAR(36) NOT NULL,
 state VARCHAR(32) NOT NULL, artifact VARCHAR(1000) NOT NULL, instance_url VARCHAR(1000), error_message VARCHAR(1000),
 FOREIGN KEY(dataset_id) REFERENCES dataset_version(id), FOREIGN KEY(operation_id) REFERENCES import_operation(id)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE publication (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, dataset_id CHAR(36) NOT NULL, build_id CHAR(36) NOT NULL,
 previous_id BIGINT, created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 FOREIGN KEY(dataset_id) REFERENCES dataset_version(id), FOREIGN KEY(build_id) REFERENCES routing_build(id),
 FOREIGN KEY(previous_id) REFERENCES publication(id)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE publication_head (id INT PRIMARY KEY, publication_id BIGINT, FOREIGN KEY(publication_id) REFERENCES publication(id));
INSERT INTO publication_head VALUES (1,NULL);
CREATE TABLE pipeline_outbox (
 id CHAR(36) PRIMARY KEY, topic VARCHAR(100) NOT NULL, message_key VARCHAR(100) NOT NULL,
 payload JSON NOT NULL, sent BOOLEAN NOT NULL DEFAULT FALSE,
 sequence_id BIGINT NOT NULL AUTO_INCREMENT UNIQUE, INDEX ix_outbox(sent,sequence_id)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE pipeline_inbox (
 consumer VARCHAR(80) NOT NULL, message_id CHAR(36) NOT NULL, processed_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 PRIMARY KEY(consumer,message_id)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE pipeline_progress (
 operation_id CHAR(36) PRIMARY KEY, records_seen BIGINT NOT NULL DEFAULT 0,
 FOREIGN KEY(operation_id) REFERENCES import_operation(id)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
