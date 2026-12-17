package pt.uminho.pentago.alerts;

import java.util.*;
import com.google.transit.realtime.GtfsRealtime.TripDescriptor;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

/** Read-only projection of the exact trip and shape in the active, approved GTFS dataset. */
final class VehicleTripDetails {
    private final JdbcTemplate db;
    VehicleTripDetails(JdbcTemplate db){this.db=db;}
    Map<String,Object> lookup(String dataset,String source,TripDescriptor descriptor,boolean includeRoute){
        String calendar="";
        if(descriptor.hasStartDate()&&!descriptor.getStartDate().isBlank()){
            java.time.LocalDate day;
            try{day=java.time.LocalDate.parse(descriptor.getStartDate(),java.time.format.DateTimeFormatter.BASIC_ISO_DATE);}catch(java.time.DateTimeException invalid){return Map.of("estado","SEM_PERCURSO");}
            String date="DATE '"+day+"'";
            calendar=" AND (EXISTS (SELECT 1 FROM service_exception_version e WHERE e.version_id=t.version_id AND e.service_id=t.service_id AND e.service_date="+date+" AND e.exception_type=1) OR EXISTS (SELECT 1 FROM service_calendar_version c WHERE c.version_id=t.version_id AND c.service_id=t.service_id AND "+date+" BETWEEN c.start_date AND c.end_date AND SUBSTRING(c.weekdays,WEEKDAY("+date+")+1,1)='1' AND NOT EXISTS (SELECT 1 FROM service_exception_version e WHERE e.version_id=t.version_id AND e.service_id=t.service_id AND e.service_date="+date+" AND e.exception_type=2)))";
        }
        var rows=db.queryForList("""
            SELECT t.version_id,t.shape_id,t.route_id,t.headsign,r.short_name,r.long_name,r.identity_id AS id_linha,a.name AS operador,a.timezone AS timezone,
                   (SELECT COUNT(*) FROM canonical_record frequency WHERE frequency.version_id=t.version_id AND frequency.entity='frequencies' AND JSON_UNQUOTE(JSON_EXTRACT(frequency.payload,'$.trip_id'))=t.source_id) AS frequencias
            FROM publication_head h JOIN publication p ON p.id=h.publication_id
            JOIN dataset_feed f ON f.dataset_id=p.dataset_id
            JOIN trip_version t ON t.version_id=f.version_id
            JOIN route_version r ON r.version_id=t.version_id AND r.source_id=t.route_id
            JOIN agency_version a ON a.version_id=r.version_id AND a.source_id=r.agency_id
            WHERE h.id=1 AND p.dataset_id=? AND f.feed_id=? AND t.source_id=?
            """+calendar,dataset,source,descriptor.getTripId());
        if(rows.size()!=1)return Map.of("estado","SEM_PERCURSO");
        var row=rows.getFirst();
        if(descriptor.hasRouteId()&&!descriptor.getRouteId().equals(row.get("route_id")))return Map.of("estado","SEM_PERCURSO");
        String version=Objects.toString(row.get("version_id"),"");
        var stops=db.queryForList("""
            SELECT s.stop_sequence AS ordem,p.name AS nome,p.latitude,p.longitude,s.stop_id AS stop_id,s.arrival_seconds AS chegada_segundos,s.departure_seconds AS partida_segundos
            FROM stop_time_version s JOIN stop_version p ON p.version_id=s.version_id AND p.source_id=s.stop_id
            WHERE s.version_id=? AND s.trip_id=? ORDER BY s.stop_sequence LIMIT 1001
            """,version,descriptor.getTripId());
        var geometry=new ArrayList<List<Double>>();
        String shape=Objects.toString(row.get("shape_id"),"");
        if(includeRoute&&!shape.isBlank()){
            String key=new ObjectMapper().writeValueAsString(List.of(shape));
            String prefix=key.substring(0,key.length()-1)+",";
            // Same indexed key range as the ingestion preparation; no full feed scan.
            var points=db.queryForList("""
                SELECT JSON_UNQUOTE(JSON_EXTRACT(payload,'$.shape_pt_lat')) AS lat,
                       JSON_UNQUOTE(JSON_EXTRACT(payload,'$.shape_pt_lon')) AS lon
                FROM canonical_record WHERE version_id=? AND entity='shapes' AND record_key>=? AND record_key<?
                ORDER BY CAST(JSON_UNQUOTE(JSON_EXTRACT(payload,'$.shape_pt_sequence')) AS UNSIGNED) LIMIT 20001
                """,version,prefix,prefix+"\uffff");
            if(points.size()<=20000)for(var point:points){
                try{
                    double lat=Double.parseDouble(Objects.toString(point.get("lat"),""));
                    double lon=Double.parseDouble(Objects.toString(point.get("lon"),""));
                    if(!Double.isFinite(lat)||!Double.isFinite(lon)||Math.abs(lat)>90||Math.abs(lon)>180){geometry.clear();break;}
                    geometry.add(List.of(lon,lat));
                }catch(NumberFormatException e){geometry.clear();break;}
            }
        }
        var result=new LinkedHashMap<String,Object>();
        result.put("estado","OK");result.put("linha",Objects.toString(row.get("short_name"),""));
        result.put("nome_linha",Objects.toString(row.get("long_name"),""));result.put("operador",Objects.toString(row.get("operador"),source));
        result.put("destino",Objects.toString(row.get("headsign"),""));
        result.put("id_linha",row.get("id_linha"));
        result.put("timezone",row.get("timezone"));
        result.put("paragens",includeRoute&&stops.size()<=1000?stops:List.of());
        result.put("horarios_internos",stops.size()>1000?List.of():stops);
        boolean fixed=row.get("frequencias") instanceof Number n&&n.longValue()==0;
        if(fixed&&descriptor.hasStartTime()&&!descriptor.getStartTime().isBlank()&&!stops.isEmpty()){
            long seconds=((Number)stops.getFirst().get("partida_segundos")).longValue();
            fixed=String.format(Locale.ROOT,"%02d:%02d:%02d",seconds/3600,seconds/60%60,seconds%60).equals(descriptor.getStartTime());
        }
        result.put("horario_fixo",fixed);
        result.put("geometria",geometry.size()>1?geometry:List.of());
        return result;
    }
}
