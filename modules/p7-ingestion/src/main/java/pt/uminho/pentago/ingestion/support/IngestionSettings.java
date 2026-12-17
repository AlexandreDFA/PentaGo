package pt.uminho.pentago.ingestion.support;

/** Logical pipeline configuration; execution resources are deployment settings. */
public record IngestionSettings(int changePageSize, boolean geographyEnabled,java.nio.file.Path osmPath,boolean automaticOsm,int downloads) {
    public IngestionSettings(int changePageSize,boolean geographyEnabled,java.nio.file.Path osmPath,boolean automaticOsm) {this(changePageSize,geographyEnabled,osmPath,automaticOsm,2);}
    public IngestionSettings(int changePageSize,boolean geographyEnabled) {this(changePageSize,geographyEnabled,java.nio.file.Path.of("/artifacts/osm/minho.osm.pbf"),false);}
    public IngestionSettings(int changePageSize) { this(changePageSize,false); }
    public static final int DEFAULT_CHANGE_PAGE_SIZE = 20_000;

    public IngestionSettings {
        if (changePageSize < 1) throw new IllegalArgumentException("changePageSize must be positive");
        if (downloads < 1) throw new IllegalArgumentException("downloads must be positive");
    }

    public static IngestionSettings defaults() {
        return new IngestionSettings(DEFAULT_CHANGE_PAGE_SIZE);
    }
}
