ALTER TABLE feed_version
 ADD equivalent_to CHAR(36) COLLATE utf8mb4_bin NULL,
 ADD transformation_profile VARCHAR(100) NOT NULL DEFAULT 'canonical-v1-header-normalization',
 ADD CONSTRAINT fk_equivalent_version FOREIGN KEY(equivalent_to) REFERENCES feed_version(id);
