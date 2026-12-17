package pt.uminho.pentago.contracts;

import java.net.URI;
import java.util.*;

/** Operator-managed configuration, never supplied by a passenger or HTTP request. */
public final class RealtimeSources {
    public static final String DEFAULT = "tub|https://mobibus-gateway.fleetaware.pt/gtfs-rt/feed/trip_updates.pb|https://mobibus-gateway.fleetaware.pt/gtfs-rt/feed/vehicle_positions.pb";
    public record Feed(String source, String type, String url) {}
    public static List<Feed> configured() { return parse(System.getenv().getOrDefault("PENTAGO_RT_SOURCES", DEFAULT)); }
    public static List<Feed> parse(String configuration) {
        var result = new ArrayList<Feed>();
        var seen = new HashSet<String>();
        for (String item : configuration.split(";")) {
            if (item.isBlank()) continue;
            String[] fields = item.strip().split("\\|", -1);
            if (fields.length != 3 || !fields[0].matches("[a-z0-9][a-z0-9-]{0,39}") || !seen.add(fields[0]))
                throw new IllegalArgumentException("Configuração GTFS-RT inválida ou duplicada");
            for (int i=1;i<3;i++) {
                if (fields[i].isBlank()) continue;
                URI uri = URI.create(fields[i]);
                // No query/credentials: Camel endpoint options must not be supplied by a source.
                if (!"https".equals(uri.getScheme()) || uri.getHost()==null || uri.getUserInfo()!=null || uri.getRawQuery()!=null || uri.getRawFragment()!=null)
                    throw new IllegalArgumentException("Feed GTFS-RT requer URL HTTPS sem credenciais, query ou fragmento");
                result.add(new Feed(fields[0], i==1?"trip_updates":"vehicle_positions", fields[i]));
            }
        }
        return List.copyOf(result);
    }
}
