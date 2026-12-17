package pt.uminho.pentago.app.ingestion;

import java.time.*;
import java.time.format.DateTimeFormatter;

/** A provider retry hint is a lower bound, including when it exceeds our backoff cap. */
final class RealtimePollPolicy {
    private RealtimePollPolicy() {}
    static long delay(int status, int attempts, String retryAfter, Instant now, long interval) {
        long delay = status == 429 ? Math.max(interval, Math.min(900L, 60L << Math.min(4, Math.max(0, attempts - 1)))) : interval;
        if (retryAfter != null) {
            try { delay = Math.max(delay, Long.parseLong(retryAfter.trim())); }
            catch (NumberFormatException ignored) {
                try { delay = Math.max(delay, ZonedDateTime.parse(retryAfter, DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond() - now.getEpochSecond()); }
                catch (DateTimeException invalid) { /* retain the bounded backoff */ }
            }
        }
        return delay;
    }
}
