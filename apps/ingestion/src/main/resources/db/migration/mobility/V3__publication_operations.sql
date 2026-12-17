ALTER TABLE routing_build ADD retired_at TIMESTAMP(6) NULL;
CREATE TABLE publication_action (
 id CHAR(36) COLLATE utf8mb4_bin PRIMARY KEY,
 target_publication BIGINT NOT NULL, base_publication BIGINT NOT NULL,
 actor VARCHAR(150) NOT NULL, reason VARCHAR(1000) NOT NULL, state VARCHAR(30) NOT NULL,
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 FOREIGN KEY(target_publication) REFERENCES publication(id), FOREIGN KEY(base_publication) REFERENCES publication(id)
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
