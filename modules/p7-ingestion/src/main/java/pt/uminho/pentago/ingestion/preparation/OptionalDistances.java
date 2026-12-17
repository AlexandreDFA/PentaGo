package pt.uminho.pentago.ingestion.preparation;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Optional GTFS distances may be absent; no coordinates, calls or times are changed. */
public final class OptionalDistances {
    public record Removal(String recordKey, String originalValue) {}

    public List<Removal> invalidGroup(List<Map<String, String>> orderedRows) {
        BigDecimal previous = null;
        boolean invalid = false;
        var removals = new ArrayList<Removal>();
        for (var row : orderedRows) {
            String value = row.getOrDefault("shape_dist_traveled", "");
            if (value.isBlank()) continue;
            removals.add(new Removal(row.get("_key"), value));
            try {
                var distance = new BigDecimal(value);
                if (distance.signum() < 0 || previous != null && distance.compareTo(previous) <= 0) invalid = true;
                previous = distance;
            } catch (NumberFormatException error) {
                invalid = true;
            }
        }
        // A decreasing series does not identify which value is wrong. Remove the
        // optional series for this trip/shape rather than fabricate replacement values.
        return invalid ? List.copyOf(removals) : List.of();
    }
}
