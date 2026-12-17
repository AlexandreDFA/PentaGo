package pt.uminho.pentago.ingestion.validation;

import java.nio.file.Path;

/**
 * Execution boundary for the Canonical Validator. The application may run it
 * in-process (tests, small deployments) or in a dedicated Kubernetes Job that
 * reuses the same validator implementation and persistent report directory.
 */
public interface ValidationExecutor {
    /** Runs validation and returns the complete report path; blocks until done. */
    Path validate(String operationId, String stage, Path zip) throws Exception;
}
