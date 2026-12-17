-- Technical fixture only. No functional domain model is introduced in phase 1.
CREATE TABLE foundation_ticketing_probe (
    event_id VARCHAR(64) NOT NULL PRIMARY KEY,
    payload VARCHAR(255) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
) ENGINE=InnoDB;
