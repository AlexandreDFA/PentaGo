package pt.uminho.pentago.transport;

import java.time.*;
import java.util.stream.*;

/** SQL predicates over existing calendars. No calendar expansion, writes or invented dates. */
final class ServiceAvailability {
    private ServiceAvailability() {}
    private static String date(LocalDate value){return "DATE '"+value+"'";}
    static String onDate(String trip,LocalDate day){
        String d=date(day),key="e.version_id="+trip+".version_id AND e.service_id="+trip+".service_id";
        return "(EXISTS (SELECT 1 FROM service_exception_version e WHERE "+key+" AND e.service_date="+d+" AND e.exception_type=1) OR EXISTS (SELECT 1 FROM service_calendar_version ac WHERE ac.version_id="+trip+".version_id AND ac.service_id="+trip+".service_id AND "+d+" BETWEEN ac.start_date AND ac.end_date AND SUBSTRING(ac.weekdays,WEEKDAY("+d+")+1,1)='1' AND NOT EXISTS (SELECT 1 FROM service_exception_version e WHERE "+key+" AND e.service_date="+d+" AND e.exception_type=2)))";
    }
    static String fromDate(String trip,LocalDate day){
        String d=date(day),first="GREATEST(ac.start_date,"+d+")",span="DATEDIFF(ac.end_date,"+first+")";
        String weekdays=IntStream.range(0,7).mapToObj(w->{String delta="MOD("+w+"-WEEKDAY("+first+")+7,7)";return "IF(SUBSTRING(ac.weekdays,"+(w+1)+",1)='1' AND "+span+">="+delta+",FLOOR(("+span+"-"+delta+")/7)+1,0)";}).collect(Collectors.joining("+"));
        String key="e.version_id="+trip+".version_id AND e.service_id="+trip+".service_id";
        return "(EXISTS (SELECT 1 FROM service_exception_version e WHERE "+key+" AND e.service_date>="+d+" AND e.exception_type=1) OR EXISTS (SELECT 1 FROM service_calendar_version ac WHERE ac.version_id="+trip+".version_id AND ac.service_id="+trip+".service_id AND ac.end_date>="+d+" AND ("+weekdays+")>(SELECT COUNT(*) FROM service_exception_version e WHERE "+key+" AND e.exception_type=2 AND e.service_date BETWEEN "+first+" AND ac.end_date AND SUBSTRING(ac.weekdays,WEEKDAY(e.service_date)+1,1)='1')))";
    }
    static String currentOrFuture(String trip,LocalDate day){
        var clauses=new java.util.ArrayList<String>();clauses.add(fromDate(trip,day));
        var now=Instant.now();
        for(int previous=1;previous<=2;previous++){
            var serviceDay=day.minusDays(previous);long elapsed=java.time.Duration.between(origin(serviceDay,"Europe/Lisbon"),now).getSeconds();
            clauses.add("("+onDate(trip,serviceDay)+" AND EXISTS (SELECT 1 FROM stop_time_version overnight WHERE overnight.version_id="+trip+".version_id AND overnight.trip_id="+trip+".source_id AND COALESCE(overnight.arrival_seconds,overnight.departure_seconds)>="+elapsed+"))");
        }
        return "("+String.join(" OR ",clauses)+")";
    }
    static String inCivilDay(String trip,LocalDate day){
        var clauses=new java.util.ArrayList<String>();var zone=ZoneId.of("Europe/Lisbon");
        for(int previous=0;previous<=2;previous++){
            var serviceDay=day.minusDays(previous);var base=origin(serviceDay,"Europe/Lisbon");
            long first=java.time.Duration.between(base,day.atStartOfDay(zone).toInstant()).getSeconds();
            long last=java.time.Duration.between(base,day.plusDays(1).atStartOfDay(zone).toInstant()).getSeconds();
            clauses.add("("+onDate(trip,serviceDay)+" AND EXISTS (SELECT 1 FROM stop_time_version civil WHERE civil.version_id="+trip+".version_id AND civil.trip_id="+trip+".source_id AND civil.departure_seconds>="+first+" AND civil.departure_seconds<"+last+"))");
        }
        return "("+String.join(" OR ",clauses)+")";
    }
    /** Evaluate calendars per service, rather than once for every trip/route probe. */
    static String catalogueServices(LocalDate today,LocalDate selected){
        var columns=new java.util.ArrayList<String>();
        columns.add(fromDate("s",today)+" AS future_available");
        for(int previous=1;previous<=2;previous++)columns.add(onDate("s",today.minusDays(previous))+" AS current_previous_"+previous);
        for(int previous=0;previous<=2;previous++)columns.add(onDate("s",selected.minusDays(previous))+" AS selected_"+previous);
        // DISTINCT deliberately materializes this small relation shared by both route predicates.
        return "WITH catalogue_service_keys AS (SELECT c.version_id,c.service_id FROM service_calendar_version c JOIN dataset_feed df ON df.version_id=c.version_id WHERE df.dataset_id=? UNION SELECT e.version_id,e.service_id FROM service_exception_version e JOIN dataset_feed df ON df.version_id=e.version_id WHERE df.dataset_id=?), catalogue_services AS (SELECT DISTINCT s.version_id,s.service_id,"+String.join(",",columns)+" FROM catalogue_service_keys s) ";
    }
    static String catalogueJoin(String trip){return " JOIN catalogue_services sf ON sf.version_id="+trip+".version_id AND sf.service_id="+trip+".service_id ";}
    static String catalogueCurrent(String trip,LocalDate today,Instant now){
        var clauses=new java.util.ArrayList<String>();clauses.add("sf.future_available=1");
        for(int previous=1;previous<=2;previous++){
            long elapsed=Duration.between(origin(today.minusDays(previous),"Europe/Lisbon"),now).getSeconds();
            clauses.add("(sf.current_previous_"+previous+"=1 AND EXISTS (SELECT 1 FROM stop_time_version overnight WHERE overnight.version_id="+trip+".version_id AND overnight.trip_id="+trip+".source_id AND COALESCE(overnight.arrival_seconds,overnight.departure_seconds)>="+elapsed+"))");
        }
        return "("+String.join(" OR ",clauses)+")";
    }
    static String catalogueDay(String trip,LocalDate selected){
        var clauses=new java.util.ArrayList<String>();var zone=ZoneId.of("Europe/Lisbon");
        for(int previous=0;previous<=2;previous++){
            Instant base=origin(selected.minusDays(previous),"Europe/Lisbon");
            long first=Duration.between(base,selected.atStartOfDay(zone).toInstant()).getSeconds();
            long last=Duration.between(base,selected.plusDays(1).atStartOfDay(zone).toInstant()).getSeconds();
            clauses.add("(sf.selected_"+previous+"=1 AND EXISTS (SELECT 1 FROM stop_time_version civil WHERE civil.version_id="+trip+".version_id AND civil.trip_id="+trip+".source_id AND civil.departure_seconds>="+first+" AND civil.departure_seconds<"+last+"))");
        }
        return "("+String.join(" OR ",clauses)+")";
    }
    static String servingStop(String stop,LocalDate day){
        String served="EXISTS (SELECT 1 FROM stop_time_version fst JOIN trip_version ft ON ft.version_id=fst.version_id AND ft.source_id=fst.trip_id WHERE fst.version_id="+stop+".version_id AND fst.stop_id="+stop+".source_id AND "+currentOrFuture("ft",day)+")";
        String parent="EXISTS (SELECT 1 FROM canonical_record parent WHERE parent.version_id="+stop+".version_id AND parent.entity='stops' AND parent.record_key=CAST(JSON_ARRAY("+stop+".source_id) AS CHAR) AND JSON_UNQUOTE(JSON_EXTRACT(parent.payload,'$.location_type'))='1') AND EXISTS (SELECT 1 FROM canonical_record child JOIN stop_time_version fst ON fst.version_id=child.version_id AND fst.stop_id=JSON_UNQUOTE(JSON_EXTRACT(child.payload,'$.stop_id')) JOIN trip_version ft ON ft.version_id=fst.version_id AND ft.source_id=fst.trip_id WHERE child.version_id="+stop+".version_id AND child.entity='stops' AND JSON_UNQUOTE(JSON_EXTRACT(child.payload,'$.parent_station'))="+stop+".source_id AND "+currentOrFuture("ft",day)+")";
        return "("+served+" OR "+parent+")";
    }
    static Instant origin(LocalDate day,String timezone){return day.atTime(12,0).atZone(ZoneId.of(timezone)).toInstant().minusSeconds(43200);}
}
