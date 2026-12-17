ALTER TABLE user_account DROP CHECK user_account_chk_1,
 ADD CONSTRAINT account_role CHECK(role IN ('GESTOR','ADMINISTRADOR','PASSAGEIRO')),
 ADD account_id CHAR(36) COLLATE utf8mb4_bin NULL,
 ADD email VARCHAR(150) COLLATE utf8mb4_bin NULL,
 ADD privacy_version VARCHAR(20) NULL,
 ADD consent_at TIMESTAMP(6) NULL;
UPDATE user_account SET account_id=UUID() WHERE account_id IS NULL;
ALTER TABLE user_account MODIFY account_id CHAR(36) COLLATE utf8mb4_bin NOT NULL,
 ADD UNIQUE KEY account_identity(account_id), ADD UNIQUE KEY account_email(email);
ALTER TABLE SPRING_SESSION MODIFY PRINCIPAL_NAME VARCHAR(150);
CREATE TABLE favorite (
 id CHAR(36) PRIMARY KEY, account_id CHAR(36) NOT NULL,
 kind VARCHAR(16) NOT NULL, name VARCHAR(100) NOT NULL,
 origin VARCHAR(200) NULL, destination VARCHAR(200) NOT NULL,
 preferences JSON NOT NULL, content_hash CHAR(64) NOT NULL,
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 UNIQUE KEY favorite_once(account_id,content_hash),
 INDEX favorite_account(account_id,created_at),
 CHECK(kind IN ('PERCURSO','DESTINO'))
) DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
