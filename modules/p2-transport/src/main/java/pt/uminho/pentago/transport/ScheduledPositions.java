package pt.uminho.pentago.transport;

import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

/** Optional, read-only line-level estimate. Never enters the GPS/RT contracts. */
final class ScheduledPositions {
    private final JdbcTemplate db;
    private record Cached(Instant time,Map<String,Object> value){}
    private static final java.util.concurrent.Semaphore COMPUTE=new java.util.concurrent.Semaphore(2);
    private static final Map<String,Cached> CACHE=new LinkedHashMap<>(32,.75f,true){
        @Override protected boolean removeEldestEntry(Map.Entry<String,Cached> entry){return size()>32;}
    };
    ScheduledPositions(JdbcTemplate db){this.db=db;}
    record Point(double lon,double lat) {
        boolean valid(){return Double.isFinite(lon)&&Double.isFinite(lat)&&Math.abs(lon)<=180&&Math.abs(lat)<=90;}
    }
    record Segment(Point a,Point b,long departure,long arrival){}
    record Projection(double offset,double error){}
    Map<String,Object> query(String dataset,String line,Instant now){
        String key=dataset+":"+line;
        synchronized(CACHE){var cached=CACHE.get(key);if(cached!=null&&!now.isBefore(cached.time())&&now.isBefore(cached.time().plusSeconds(10)))return cached.value();}
        if(!COMPUTE.tryAcquire())return Map.of("estado","OCUPADO","veiculos",List.of());
        try{
            var result=compute(dataset,line,now);
            synchronized(CACHE){CACHE.put(key,new Cached(now,result));}
            return result;
        }finally{COMPUTE.release();}
    }
    private Map<String,Object> compute(String dataset,String line,Instant now){
        var routes=db.queryForList("SELECT f.feed_id,f.version_id,r.source_id AS route_id,a.timezone FROM dataset_feed f JOIN route_version r ON r.version_id=f.version_id JOIN agency_version a ON a.version_id=r.version_id AND a.source_id=r.agency_id WHERE f.dataset_id=? AND r.identity_id=?",dataset,line);
        if(routes.size()!=1)throw new NoSuchElementException("Linha não disponível");
        var route=routes.getFirst();String source=route.get("feed_id").toString(),version=route.get("version_id").toString();
        // Do not invent individual departures for frequency-based services.
        if(Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM canonical_record WHERE version_id=? AND entity='frequencies' LIMIT 1)",Boolean.class,version)))
            return Map.of("estado","FREQUENCIAS_NAO_SUPORTADAS","fonte",source,"veiculos",List.of());
        ZoneId zone=ZoneId.of(route.get("timezone").toString());
        LocalDate today=now.atZone(zone).toLocalDate();
        // Bound this optional view: only the selected line, current and previous service day.
        var output=new ArrayList<Map<String,Object>>();var shapes=new HashMap<String,List<Point>>();int omitted=0;
        for(LocalDate date:List.of(today,today.minusDays(1))){
            Instant base=date.atTime(12,0).atZone(zone).toInstant().minusSeconds(43200);
            long seconds=Duration.between(base,now).getSeconds();
            if(seconds<0)continue;
            var trips=db.queryForList("SELECT t.source_id AS trip_id,t.shape_id,t.headsign FROM trip_version t JOIN stop_time_version s ON s.version_id=t.version_id AND s.trip_id=t.source_id LEFT JOIN service_calendar_version c ON c.version_id=t.version_id AND c.service_id=t.service_id WHERE t.version_id=? AND t.route_id=?"+NetworkQueries.calendarFilter()+" GROUP BY t.source_id,t.shape_id,t.headsign HAVING MIN(COALESCE(s.departure_seconds,s.arrival_seconds))<=? AND MAX(COALESCE(s.arrival_seconds,s.departure_seconds))>=? LIMIT 41",version,route.get("route_id"),date,date,date,date.getDayOfWeek().getValue(),date,seconds,seconds);
            if(trips.size()>40)return Map.of("estado","LIMITE","fonte",source,"veiculos",List.of());
            for(var trip:trips){
                String id=trip.get("trip_id").toString(),shape=Objects.toString(trip.get("shape_id"),"");
                if(shape.isBlank()){omitted++;continue;}
                if(!shapes.containsKey(shape)&&shapes.size()>=16){omitted++;continue;}
                var geometry=shapes.computeIfAbsent(shape,key->shape(version,key));
                if(geometry.size()<2){omitted++;continue;}
                var stops=db.queryForList("SELECT s.stop_sequence,s.arrival_seconds,s.departure_seconds,p.longitude,p.latitude FROM stop_time_version s JOIN stop_version p ON p.version_id=s.version_id AND p.source_id=s.stop_id WHERE s.version_id=? AND s.trip_id=? ORDER BY s.stop_sequence LIMIT 1001",version,id);
                if(stops.size()>1000||stops.isEmpty()){omitted++;continue;}
                var location=locate(geometry,stops,seconds);
                if(location.isEmpty()){omitted++;continue;}
                var p=location.get();
                output.add(Map.of("id",id+":"+date,"id_viagem",id,"id_linha",line,"fonte",source,"latitude",p.lat(),"longitude",p.lon(),"tipo","POSICAO_PROGRAMADA_ESTIMADA","destino",Objects.toString(trip.get("headsign"),""),"data_servico",date.toString()));
            }
        }
        return Map.of("estado","OK","fonte",source,"veiculos",output,"omitidos",omitted,"calculado_em",now.toString());
    }
    private List<Point> shape(String version,String shape){
        String key=new ObjectMapper().writeValueAsString(List.of(shape));String prefix=key.substring(0,key.length()-1)+",";
        var rows=db.queryForList("SELECT JSON_UNQUOTE(JSON_EXTRACT(payload,'$.shape_pt_lat')) AS lat,JSON_UNQUOTE(JSON_EXTRACT(payload,'$.shape_pt_lon')) AS lon FROM canonical_record WHERE version_id=? AND entity='shapes' AND record_key>=? AND record_key<? ORDER BY CAST(JSON_UNQUOTE(JSON_EXTRACT(payload,'$.shape_pt_sequence')) AS UNSIGNED) LIMIT 20001",version,prefix,prefix+"\uffff");
        if(rows.size()>20000)return List.of();
        var result=new ArrayList<Point>();
        try{for(var row:rows){var p=new Point(Double.parseDouble(row.get("lon").toString()),Double.parseDouble(row.get("lat").toString()));if(!p.valid())return List.of();result.add(p);}}catch(RuntimeException invalid){return List.of();}
        return result;
    }
    private static Point stop(Map<String,Object> row){
        if(row.get("latitude") instanceof Number lat&&row.get("longitude") instanceof Number lon){var p=new Point(lon.doubleValue(),lat.doubleValue());return p.valid()?p:null;}return null;
    }
    private static long second(Map<String,Object> row,String field){return row.get(field) instanceof Number n?n.longValue():-1;}
    static Optional<Point> locate(List<Point> shape,List<Map<String,Object>> stops,long seconds){
        for(int i=0;i<stops.size();i++){
            var from=stops.get(i);long arrival=second(from,"arrival_seconds"),departure=second(from,"departure_seconds");
            Point a=stop(from);
            if(a!=null&&arrival>=0&&departure>=arrival&&seconds>=arrival&&seconds<=departure){
                // Stationary at a scheduled stop, but only where the shape confirms its location.
                return projected(shape,a).map(p->at(shape,p.offset()));
            }
            if(i+1>=stops.size())continue;
            var to=stops.get(i+1);long next=second(to,"arrival_seconds");Point b=stop(to);
            if(a!=null&&b!=null&&departure>=0&&next>departure&&seconds>departure&&seconds<next){
                var p=projected(shape,a);var q=projected(shape,b);
                if(p.isEmpty()||q.isEmpty()||q.get().offset()<p.get().offset())return Optional.empty();
                double f=(seconds-departure)/(double)(next-departure);
                return Optional.of(at(shape,p.get().offset()+f*(q.get().offset()-p.get().offset())));
            }
        }
        return Optional.empty();
    }
    private static double distance(Point a,Point b){return Math.hypot((a.lon-b.lon)*111320*Math.cos(Math.toRadians((a.lat+b.lat)/2)),(a.lat-b.lat)*111320);}
    /** Reject distant/ambiguous stop projections on loops instead of guessing the branch. */
    static Optional<Projection> projected(List<Point> shape,Point p){
        var candidates=new ArrayList<Projection>();double offset=0;
        for(int i=1;i<shape.size();i++){
            Point a=shape.get(i-1),b=shape.get(i);double scale=111320*Math.cos(Math.toRadians(p.lat));
            double dx=(b.lon-a.lon)*scale,dy=(b.lat-a.lat)*111320,length=distance(a,b);
            double denom=dx*dx+dy*dy;if(denom<=0)continue;
            double fraction=Math.max(0,Math.min(1,((p.lon-a.lon)*scale*dx+(p.lat-a.lat)*111320*dy)/denom));
            var projected=new Point(a.lon+fraction*(b.lon-a.lon),a.lat+fraction*(b.lat-a.lat));
            candidates.add(new Projection(offset+fraction*length,distance(projected,p)));offset+=length;
        }
        var best=candidates.stream().min(Comparator.comparingDouble(Projection::error));
        if(best.isEmpty()||best.get().error()>100)return Optional.empty();
        var chosen=best.get();
        if(candidates.stream().anyMatch(x->Math.abs(x.offset()-chosen.offset())>150&&x.error()<=chosen.error()+10))return Optional.empty();
        return best;
    }
    static Point at(List<Point> shape,double offset){
        for(int i=1;i<shape.size();i++){
            var a=shape.get(i-1);var b=shape.get(i);double length=distance(a,b);
            if(length>0&&offset<=length){double f=Math.max(0,offset/length);return new Point(a.lon+f*(b.lon-a.lon),a.lat+f*(b.lat-a.lat));}offset-=length;
        }
        return shape.getLast();
    }
}
