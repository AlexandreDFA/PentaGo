package pt.uminho.pentago.ingestion.acquisition;

import java.util.Map;

/** One configured acquisition source; adding an operator is a catalog change. */
public record FeedSource(String id, String kind, String url, String packageId, String resourceId,
                         String resourceName, String etag, String lastModified) {
    public static FeedSource from(Map<String, Object> row) {
        return new FeedSource(text(row.get("id")), text(row.get("kind")), text(row.get("url")),
            text(row.get("package_id")), text(row.get("resource_id")), text(row.get("resource_name")),
            text(row.get("etag")), text(row.get("last_modified")));
    }

    public boolean ckan() {
        return "CKAN".equalsIgnoreCase(kind);
    }

    private static String text(Object value) {
        return value == null ? null : value.toString();
    }
}
