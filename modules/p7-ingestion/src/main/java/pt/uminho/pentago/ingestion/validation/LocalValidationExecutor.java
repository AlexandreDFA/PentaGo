package pt.uminho.pentago.ingestion.validation;

import java.nio.file.Path;

/** In-process validator execution used by tests and by deployments without Kubernetes. */
public final class LocalValidationExecutor implements ValidationExecutor {
    private final CanonicalValidator validator;

    public LocalValidationExecutor(Path reportRoot) {
        this.validator = new CanonicalValidator(reportRoot);
    }

    @Override
    public Path validate(String operationId, String stage, Path zip) throws Exception {
        return validator.validateTo(zip, validator.reportPath(operationId, stage), stage);
    }
}
