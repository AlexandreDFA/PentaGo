package pt.uminho.pentago.app.ingestion;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.springframework.jdbc.core.JdbcTemplate;
import pt.uminho.pentago.ingestion.validation.ValidationExecutor;
import pt.uminho.pentago.ingestion.validation.CanonicalValidator;
import pt.uminho.pentago.ingestion.canonical.CanonicalGtfs;

/**
 * Runs the Canonical Validator in a dedicated Kubernetes Job. Only one Job runs
 * at a time; attempts are durable so a replay after a pod restart reuses a
 * successful report instead of validating the same feed again.
 */
final class KubernetesValidationExecutor implements ValidationExecutor {
    private final JdbcTemplate db;
    private final KubernetesRuntime runtime;
    private final Path reportRoot;
    private final String image;
    private final Semaphore slots;
    private final long timeoutSeconds;

    KubernetesValidationExecutor(JdbcTemplate db, KubernetesRuntime runtime, Path reportRoot, String image,
                                 int maxConcurrent, long timeoutSeconds) {
        this.db = db;
        this.runtime = runtime;
        this.reportRoot = reportRoot;
        this.image = image;
        this.slots = new Semaphore(Math.max(1, maxConcurrent));
        this.timeoutSeconds = timeoutSeconds;
    }

    @Override
    public Path validate(String operationId, String stage, Path zip) throws Exception {
        String identity = CanonicalGtfs.hash((CanonicalGtfs.fileHash(zip) + "|"
            + CanonicalValidator.VALIDATION_PROFILE + "|" + CanonicalGtfs.CANONICAL_PREPARATION_PROFILE)
            .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Path report = reportRoot.resolve(operationId).resolve(stage.toLowerCase(Locale.ROOT) + "-" + identity + ".json");
        Files.createDirectories(report.getParent());
        try {
            if (!slots.tryAcquire(timeoutSeconds, TimeUnit.SECONDS))
                throw new IllegalStateException("Limite de validações concorrentes excedido");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Validação interrompida", e);
        }
        try {
            var rows = db.queryForList("SELECT attempt,state,job_name,report_path FROM validation_job WHERE operation_id=? AND stage=?", operationId, stage);
            Map<String, Object> row = rows.isEmpty() ? null : rows.getFirst();
            String state = row == null ? "NEW" : row.get("state").toString();
            int attempt = row == null ? 0 : ((Number) row.get("attempt")).intValue();
            String jobName;
            boolean sameInput = row != null && report.toString().equals(row.get("report_path"));
            if (sameInput && "SUCCEEDED".equals(state) && Files.exists(report)) {
                return report;
            } else if (sameInput && "RUNNING".equals(state)) {
                jobName = row.get("job_name").toString();
                if ("MISSING".equals(runtime.jobState(jobName)))
                    runtime.validationJob(jobName, zip.toString(), report.toString(), stage, image);
            } else {
                attempt++;
                jobName = jobName(operationId, stage, attempt);
                db.update("""
                    INSERT INTO validation_job(operation_id,stage,attempt,job_name,state,report_path)
                    VALUES (?,?,?,?,'RUNNING',?)
                    ON DUPLICATE KEY UPDATE attempt=VALUES(attempt),job_name=VALUES(job_name),state='RUNNING',
                      report_path=VALUES(report_path),error_message=NULL,started_at=CURRENT_TIMESTAMP(6),finished_at=NULL
                    """, operationId, stage, attempt, jobName, report.toString());
                runtime.validationJob(jobName, zip.toString(), report.toString(), stage, image);
            }
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
            while (System.nanoTime() < deadline) {
                String jobState = runtime.jobState(jobName);
                if ("SUCCEEDED".equals(jobState)) {
                    if (!Files.exists(report))
                        throw new IllegalStateException("Job de validação terminou sem relatório: " + report);
                    db.update("UPDATE validation_job SET state='SUCCEEDED',finished_at=CURRENT_TIMESTAMP(6) WHERE operation_id=? AND stage=?", operationId, stage);
                    return report;
                }
                if ("FAILED".equals(jobState) || "MISSING".equals(jobState)) {
                    db.update("UPDATE validation_job SET state='FAILED',error_message=?,finished_at=CURRENT_TIMESTAMP(6) WHERE operation_id=? AND stage=?",
                        "Job " + jobState, operationId, stage);
                    throw new IllegalStateException("Job de validação " + jobState + ": " + jobName);
                }
                Thread.sleep(2000);
            }
            db.update("UPDATE validation_job SET state='FAILED',error_message='Tempo limite',finished_at=CURRENT_TIMESTAMP(6) WHERE operation_id=? AND stage=?", operationId, stage);
            throw new IllegalStateException("Tempo limite da validação excedido: " + jobName);
        } finally {
            slots.release();
        }
    }

    private static String jobName(String operationId, String stage, int attempt) {
        String op = operationId.replaceAll("[^a-zA-Z0-9]", "").toLowerCase(Locale.ROOT);
        String st = stage.toLowerCase(Locale.ROOT).replace('_', '-');
        String name = "validate-" + op.substring(0, Math.min(8, op.length())) + "-" + st + "-" + attempt;
        return name.length() <= 63 ? name : name.substring(0, 63);
    }
}
