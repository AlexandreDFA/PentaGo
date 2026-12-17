package pt.uminho.pentago.ingestion.validation;

import org.springframework.jdbc.core.JdbcTemplate;
import pt.uminho.pentago.ingestion.support.Errors;

/** Aggregated validation findings; individual GTFS rows are never duplicated here. */
public final class ValidationIssues {
    private final JdbcTemplate db;
    private final String table;

    public ValidationIssues(JdbcTemplate db) {
        this(db, false);
    }

    public ValidationIssues(JdbcTemplate db, boolean candidateOwned) {
        this.db = db;
        this.table = candidateOwned ? "candidate_validation_issue" : "validation_issue";
    }

    public long blockingCount(String operationId) {
        return db.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE operation_id=? "
            + "AND stage IN ('PREPARED','MOTIS_EXT') AND blocking=TRUE", Long.class, operationId);
    }

    public void insert(String operationId, String entity, String severity, String code,
                       String description, String stage, boolean blocking) {
        db.update("""
            INSERT INTO %s(operation_id,entity,severity,blocking,code,description,stage,occurrence_count,source,source_ref)
            VALUES (?,?,?,?,?,?,?,1,'PIPELINE',?)
            ON DUPLICATE KEY UPDATE severity=VALUES(severity),blocking=VALUES(blocking),
              description=VALUES(description)
            """.formatted(table), operationId, entity, severity, blocking, code, Errors.truncate(description, 950), stage, code);
    }
}
