package pt.uminho.pentago.app.ingestion;

import java.time.*;
import org.springframework.jdbc.core.JdbcTemplate;

/** A candidate must expose its source stops and plan an actual scheduled journey per feed. */
final class CandidateProbe {
    private final JdbcTemplate db;
    private final KubernetesRuntime runtime;
    CandidateProbe(JdbcTemplate db,KubernetesRuntime runtime){this.db=db;this.runtime=runtime;}

    boolean verify(String url,String dataset) {
        for(var feed:db.queryForList("SELECT feed_id,version_id FROM dataset_feed WHERE dataset_id=?",dataset)) {
            String version=feed.get("version_id").toString(),tag=feed.get("feed_id").toString();
            var stops=db.queryForList("SELECT s.source_id,s.latitude,s.longitude FROM stop_version s WHERE s.version_id=? AND s.latitude IS NOT NULL AND s.longitude IS NOT NULL AND EXISTS (SELECT 1 FROM stop_time_version t WHERE t.version_id=s.version_id AND t.stop_id=s.source_id) ORDER BY s.source_id LIMIT 1",version);
            if(stops.isEmpty())return false;
            var stop=stops.getFirst();
            if(!runtime.containsStop(url,tag+"_"+stop.get("source_id"),((Number)stop.get("latitude")).doubleValue(),((Number)stop.get("longitude")).doubleValue()))return false;
            if(!journey(url,tag,version))return false;
        }
        return true;
    }
    private boolean journey(String url,String tag,String version) {
        LocalDate today=LocalDate.now(ZoneId.of("Europe/Lisbon"));
        for(int offset=0;offset<91;offset++) {
            LocalDate date=today.plusDays(offset);
            var samples=db.queryForList("""
                SELECT a.stop_id AS origin,b.stop_id AS destination,a.departure_seconds
                FROM trip_version t JOIN stop_time_version a ON a.version_id=t.version_id AND a.trip_id=t.source_id
                JOIN stop_time_version b ON b.version_id=t.version_id AND b.trip_id=t.source_id
                WHERE t.version_id=? AND a.departure_seconds IS NOT NULL
                  AND a.stop_sequence=(SELECT MIN(x.stop_sequence) FROM stop_time_version x
                    WHERE x.version_id=t.version_id AND x.trip_id=t.source_id AND COALESCE(x.pickup_type,0)=0 AND x.departure_seconds IS NOT NULL)
                  AND b.stop_sequence=(SELECT MAX(x.stop_sequence) FROM stop_time_version x
                    WHERE x.version_id=t.version_id AND x.trip_id=t.source_id AND x.stop_sequence>a.stop_sequence
                      AND x.stop_id<>a.stop_id AND COALESCE(x.drop_off_type,0)=0)
                  AND (EXISTS(SELECT 1 FROM service_exception_version e WHERE e.version_id=t.version_id
                    AND e.service_id=t.service_id AND e.service_date=? AND e.exception_type=1)
                    OR (EXISTS(SELECT 1 FROM service_calendar_version c WHERE c.version_id=t.version_id AND c.service_id=t.service_id
                      AND c.start_date<=? AND c.end_date>=? AND SUBSTRING(c.weekdays,?,1)='1')
                      AND NOT EXISTS(SELECT 1 FROM service_exception_version e WHERE e.version_id=t.version_id
                        AND e.service_id=t.service_id AND e.service_date=? AND e.exception_type=2)))
                ORDER BY t.source_id LIMIT 10
                """,version,date,date,date,date.getDayOfWeek().getValue(),date);
            for(var sample:samples) {
                var departure=date.atStartOfDay().plusSeconds(((Number)sample.get("departure_seconds")).longValue())
                    .minusSeconds(60).atZone(ZoneId.of("Europe/Lisbon"));
                if(runtime.plansTransit(url,tag+"_"+sample.get("origin"),tag+"_"+sample.get("destination"),departure,tag))return true;
            }
            // Avoid many expensive requests when a healthy engine cannot route a known service.
            if(!samples.isEmpty())return false;
        }
        return false;
    }
}
