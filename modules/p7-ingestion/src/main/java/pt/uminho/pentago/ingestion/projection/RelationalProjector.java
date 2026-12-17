package pt.uminho.pentago.ingestion.projection;

import pt.uminho.pentago.ingestion.canonical.CanonicalGtfs;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;

/** Typed read model projected from the same immutable canonical snapshot as the MOTIS ZIP. */
public final class RelationalProjector {
    private final JdbcTemplate db;
    private final CanonicalGtfs gtfs;
    public RelationalProjector(JdbcTemplate db,CanonicalGtfs gtfs) { this.db=db; this.gtfs=gtfs; }
    private Map<String,String> loadIdentities(String feed,String entity) {
        var map=new HashMap<String,String>();
        db.query("SELECT source_key,id FROM transport_identity WHERE feed_id=? AND entity=?",rs->{map.put(rs.getString(1),rs.getString(2));},feed,entity);
        return map;
    }
    private String resolveIdentity(String feed,String entity,String key,Map<String,String> existing,List<Object[]> missing) {
        String id=existing.get(key);
        if(id!=null) return id;
        id=UUID.nameUUIDFromBytes((feed+"\0"+entity+"\0"+key).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        existing.put(key,id);
        missing.add(new Object[]{id,feed,entity,key});
        return id;
    }
    private void flushIdentities(List<Object[]> missing) {
        if(!missing.isEmpty()) {
            db.batchUpdate("INSERT IGNORE INTO transport_identity(id,feed_id,entity,source_key) VALUES (?,?,?,?)",missing);
            missing.clear();
        }
    }
    public void project(String feed,String v) {
        var missingIds=new ArrayList<Object[]>(500);

        var agencyIds=loadIdentities(feed,"agency");
        var agencies=new ArrayList<Object[]>(64);
        gtfs.rows(v,"agency",r -> {
            String key=r.get("agency_id");
            agencies.add(new Object[]{v,key,resolveIdentity(feed,"agency",key,agencyIds,missingIds),required(r,"agency_name"),required(r,"agency_timezone")});
            if(missingIds.size()>=500) flushIdentities(missingIds);
            if(agencies.size()>=500) { batch("INSERT INTO agency_version VALUES (?,?,?,?,?) ON DUPLICATE KEY UPDATE version_id=VALUES(version_id)",agencies); }
        });
        flushIdentities(missingIds);
        batch("INSERT INTO agency_version VALUES (?,?,?,?,?) ON DUPLICATE KEY UPDATE version_id=VALUES(version_id)",agencies);
        String defaultAgency=db.queryForObject("SELECT source_id FROM agency_version WHERE version_id=? ORDER BY source_id LIMIT 1",String.class,v);

        var stopIds=loadIdentities(feed,"stop");
        var stops=new ArrayList<Object[]>(500);
        gtfs.rows(v,"stops",r -> {
            String key=r.get("stop_id");
            stops.add(new Object[]{v,key,resolveIdentity(feed,"stop",key,stopIds,missingIds),r.getOrDefault("stop_name",""),number(r.get("stop_lat")),number(r.get("stop_lon"))});
            if(stops.size()>=500) { flushIdentities(missingIds); batch("INSERT INTO stop_version VALUES (?,?,?,?,?,?) ON DUPLICATE KEY UPDATE version_id=VALUES(version_id)",stops); }
        });
        flushIdentities(missingIds);
        batch("INSERT INTO stop_version VALUES (?,?,?,?,?,?) ON DUPLICATE KEY UPDATE version_id=VALUES(version_id)",stops);

        var routeIds=loadIdentities(feed,"route");
        var routes=new ArrayList<Object[]>(500);
        gtfs.rows(v,"routes",r -> {
            String key=r.get("route_id");
            String agency=r.getOrDefault("agency_id",defaultAgency);
            routes.add(new Object[]{v,key,resolveIdentity(feed,"route",key,routeIds,missingIds),agency.isBlank()?defaultAgency:agency,r.getOrDefault("route_short_name",""),r.getOrDefault("route_long_name","")});
            if(routes.size()>=500) { flushIdentities(missingIds); batch("INSERT INTO route_version VALUES (?,?,?,?,?,?) ON DUPLICATE KEY UPDATE version_id=VALUES(version_id)",routes); }
        });
        flushIdentities(missingIds);
        batch("INSERT INTO route_version VALUES (?,?,?,?,?,?) ON DUPLICATE KEY UPDATE version_id=VALUES(version_id)",routes);

        var trips=new ArrayList<Object[]>(500);
        gtfs.rows(v,"trips",r -> {
            trips.add(new Object[]{v,r.get("trip_id"),required(r,"route_id"),required(r,"service_id"),r.get("trip_headsign"),r.get("direction_id"),r.get("shape_id")});
            if(trips.size()>=500) batch("INSERT INTO trip_version VALUES (?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE version_id=VALUES(version_id)",trips);
        });
        batch("INSERT INTO trip_version VALUES (?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE version_id=VALUES(version_id)",trips);

        var stopTimes=new ArrayList<Object[]>(500);
        gtfs.rows(v,"stop_times",r -> {
            int a=CanonicalGtfs.seconds(r.get("arrival_time")),d=CanonicalGtfs.seconds(r.get("departure_time"));
            stopTimes.add(new Object[]{v,required(r,"trip_id"),Integer.parseInt(required(r,"stop_sequence")),required(r,"stop_id"),a<0?null:a,d<0?null:d,boardingType(r,"pickup_type"),boardingType(r,"drop_off_type")});
            if(stopTimes.size()>=500) batch("INSERT INTO stop_time_version(version_id,trip_id,stop_sequence,stop_id,arrival_seconds,departure_seconds,pickup_type,drop_off_type) VALUES (?,?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE version_id=VALUES(version_id)",stopTimes);
        });
        batch("INSERT INTO stop_time_version(version_id,trip_id,stop_sequence,stop_id,arrival_seconds,departure_seconds,pickup_type,drop_off_type) VALUES (?,?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE version_id=VALUES(version_id)",stopTimes);

        var calendars=new ArrayList<Object[]>(500);
        gtfs.rows(v,"calendar",r -> {
            String days=String.join("",List.of("monday","tuesday","wednesday","thursday","friday","saturday","sunday").stream().map(k->required(r,k)).toList());
            if(!days.matches("[01]{7}")) throw new IllegalArgumentException("Dias de serviço inválidos");
            calendars.add(new Object[]{v,r.get("service_id"),days,date(required(r,"start_date")),date(required(r,"end_date"))});
            if(calendars.size()>=500) batch("INSERT INTO service_calendar_version VALUES (?,?,?,?,?) ON DUPLICATE KEY UPDATE version_id=VALUES(version_id)",calendars);
        });
        batch("INSERT INTO service_calendar_version VALUES (?,?,?,?,?) ON DUPLICATE KEY UPDATE version_id=VALUES(version_id)",calendars);

        var exceptions=new ArrayList<Object[]>(500);
        gtfs.rows(v,"calendar_dates",r -> {
            int type=Integer.parseInt(required(r,"exception_type")); if(type!=1 && type!=2) throw new IllegalArgumentException("Exceção inválida");
            exceptions.add(new Object[]{v,r.get("service_id"),date(required(r,"date")),type});
            if(exceptions.size()>=500) batch("INSERT INTO service_exception_version VALUES (?,?,?,?) ON DUPLICATE KEY UPDATE version_id=VALUES(version_id)",exceptions);
        });
        batch("INSERT INTO service_exception_version VALUES (?,?,?,?) ON DUPLICATE KEY UPDATE version_id=VALUES(version_id)",exceptions);
    }
    private void batch(String sql,List<Object[]> rows) {
        if(!rows.isEmpty()) { db.batchUpdate(sql,rows); rows.clear(); }
    }
    private static String required(Map<String,String> r,String key) {String s=r.get(key); if(s==null || s.isBlank()) throw new IllegalArgumentException("Campo obrigatório: "+key); return s;}
    private static int boardingType(Map<String,String> row,String key) {
        String value=row.getOrDefault(key,"");int type=value.isBlank()?0:Integer.parseInt(value);
        if(type<0||type>3)throw new IllegalArgumentException("Restrição GTFS inválida: "+key);return type;
    }
    private static Double number(String value) {return value==null || value.isBlank()?null:Double.valueOf(value);}
    private static LocalDate date(String value) {return LocalDate.parse(value,DateTimeFormatter.BASIC_ISO_DATE);}
}
