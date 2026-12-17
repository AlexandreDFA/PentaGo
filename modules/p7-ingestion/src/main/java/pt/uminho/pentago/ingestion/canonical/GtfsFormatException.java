package pt.uminho.pentago.ingestion.canonical;

import java.io.IOException;

/**
 * The archive is structurally readable but is not a valid GTFS dataset
 * (unsafe ZIP layout, missing required file, inconsistent CSV, invalid key).
 * This is a data finding, not a temporary infrastructure failure.
 */
public class GtfsFormatException extends IOException {
    public GtfsFormatException(String message) {
        super(message);
    }

    public GtfsFormatException(String message, Throwable cause) {
        super(message, cause);
    }
}
