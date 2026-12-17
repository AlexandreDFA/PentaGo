package pt.uminho.pentago.ingestion.support;

import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;

/** Operation states shared by every filter; terminal states are never replayed. */
public final class PipelineStates {
    private static final Set<String> TERMINAL =
        Set.of("FAILED", "BLOCKED", "REJECTED", "OBSOLETE", "PUBLISHED", "UNCHANGED", "PENDING",
            "APPROVED","CONSOLIDATING","BUILDING","CANDIDATE","BUILD_FAILED","SUPERSEDED","REPROCESS_REQUIRED");

    private PipelineStates() {}

    public static boolean terminal(String state) {
        return TERMINAL.contains(state);
    }

    public static void requireWithinDeadline(JdbcTemplate db, String operationId) {
        Boolean expired = db.queryForObject(
            "SELECT deadline<CURRENT_TIMESTAMP FROM import_operation WHERE id=?", Boolean.class, operationId);
        if (Boolean.TRUE.equals(expired)) throw new IllegalStateException("LOTE_EXPIRADO");
    }

    public static void setState(JdbcTemplate db, String operationId, String state) {
        db.update("UPDATE import_operation SET state=? WHERE id=?", state, operationId);
    }
}
