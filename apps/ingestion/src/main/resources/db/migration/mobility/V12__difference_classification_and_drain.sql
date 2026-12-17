-- Repair only pending proposals; preserve the audit of historical decisions.
UPDATE change_record c
JOIN change_set s ON s.operation_id=c.operation_id
JOIN import_operation i ON i.id=c.operation_id
LEFT JOIN canonical_record old ON old.version_id=s.base_version
 AND old.entity=c.entity AND old.record_key=c.record_key
SET c.operation='inserir'
WHERE i.state='PENDING' AND c.operation='modificar' AND old.record_key IS NULL;
UPDATE change_set s JOIN import_operation i ON i.id=s.operation_id
SET s.inserted=(SELECT COUNT(*) FROM change_record c WHERE c.operation_id=s.operation_id AND c.operation='inserir'),
 s.changed=(SELECT COUNT(*) FROM change_record c WHERE c.operation_id=s.operation_id AND c.operation='modificar')
WHERE i.state='PENDING';
ALTER TABLE routing_build ADD deactivated_at TIMESTAMP(6) NULL;
ALTER TABLE import_operation ADD candidate_build_id CHAR(36) COLLATE utf8mb4_bin NULL;
UPDATE import_operation o JOIN routing_build b ON b.operation_id=o.id
 SET o.candidate_build_id=b.id WHERE o.state IN ('BUILDING','CANDIDATE');
