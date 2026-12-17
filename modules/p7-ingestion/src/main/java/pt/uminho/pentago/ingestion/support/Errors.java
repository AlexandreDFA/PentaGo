package pt.uminho.pentago.ingestion.support;

/** Stable, bounded diagnostics for logs, operation errors and API responses. */
public final class Errors {
    private Errors() {}

    public static String brief(Throwable error) {
        while (error.getCause() != null && error.getCause() != error) error = error.getCause();
        String message = error.getMessage();
        return message == null ? error.getClass().getSimpleName() : truncate(message, 950);
    }

    public static String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }
}
