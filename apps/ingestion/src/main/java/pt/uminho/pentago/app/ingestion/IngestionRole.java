package pt.uminho.pentago.app.ingestion;

/** Execution roles of the same ingestion application, never separate business packages. */
enum IngestionRole {
    COMBINED, COORDINATOR, WORKER;

    static IngestionRole parse(String value) {
        return switch (value) {
            case "combined" -> COMBINED;
            case "coordinator" -> COORDINATOR;
            case "worker" -> WORKER;
            default -> throw new IllegalArgumentException("PENTAGO_INGESTION_ROLE deve ser combined, coordinator ou worker");
        };
    }

    boolean coordinates() { return this != WORKER; }
    boolean processes() { return this != COORDINATOR; }
}
