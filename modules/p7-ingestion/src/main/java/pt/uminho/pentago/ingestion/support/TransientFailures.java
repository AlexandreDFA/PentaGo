package pt.uminho.pentago.ingestion.support;

/**
 * Distinguishes infrastructure failures that must be retried from permanent
 * data or business errors. Mirrors the classification used by the Kafka error
 * handler without introducing a dependency on the application layer.
 */
public final class TransientFailures {
    private TransientFailures() {}

    public static boolean isTransient(Throwable error) {
        for (Throwable t = error; t != null && t != t.getCause(); t = t.getCause()) {
            if (t instanceof org.apache.camel.http.base.HttpOperationFailedException http
                && java.util.Set.of(408,425,429,500,502,503,504).contains(http.getStatusCode())) return true;
            if (t instanceof org.springframework.dao.TransientDataAccessException
                || t instanceof org.springframework.dao.DataAccessResourceFailureException
                || t instanceof java.sql.SQLTransientException
                || t instanceof java.io.IOException
                || t instanceof java.net.SocketException) return true;
        }
        return false;
    }
}
