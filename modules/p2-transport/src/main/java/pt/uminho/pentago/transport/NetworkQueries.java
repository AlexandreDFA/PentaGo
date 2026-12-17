package pt.uminho.pentago.transport;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

/** Passenger network views over one captured publication; no writes or inferred identities. */
final class NetworkQueries {
    static final Set<String> OPERATIONS=Set.of("pesquisar-rede","consultar-paragem","paragens-proximas","consultar-variantes","consultar-percurso","proximas-partidas","posicoes-programadas");
    private final JdbcTemplate db;private final String engine;
    private static final java.net.http.HttpClient HTTP=java.net.http.HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(2)).build();
    NetworkQueries(JdbcTemplate db,String engine){this.db=db;this.engine=engine;}
    private static final String MODE="CASE WHEN CAST(JSON_UNQUOTE(JSON_EXTRACT(c.payload,'$.route_type')) AS UNSIGNED) IN (2,100,101,102,103,106,109) THEN 'RAIL' WHEN CAST(JSON_UNQUOTE(JSON_EXTRACT(c.payload,'$.route_type')) AS UNSIGNED) IN (3,700,701,702,704,707) THEN 'BUS' ELSE 'OTHER' END";
    private static final String ROUTE_NAME="COALESCE(NULLIF(r.long_name,''),(SELECT GROUP_CONCAT(DISTINCT NULLIF(nt.headsign,'') ORDER BY nt.headsign SEPARATOR ' / ') FROM trip_version nt WHERE nt.version_id=r.version_id AND nt.route_id=r.source_id),NULLIF(r.short_name,''),'Linha')";
    private static final String ROUTE_JOIN=" FROM route_version r JOIN dataset_feed f ON f.version_id=r.version_id JOIN agency_version a ON a.version_id=r.version_id AND a.source_id=r.agency_id LEFT JOIN canonical_record c ON c.version_id=r.version_id AND c.entity='routes' AND c.record_key=CAST(JSON_ARRAY(r.source_id) AS CHAR) ";
    Map<String,Object> query(String operation,String dataset,Map<String,String> request,int limit,int offset){
        return switch(operation){
            case "pesquisar-rede" -> search(dataset,request,limit,offset);
            case "consultar-paragem" -> stop(dataset,required(request,"id_paragem"));
            case "paragens-proximas" -> nearby(dataset,request,limit,offset);
            case "consultar-variantes" -> variants(dataset,request,limit,offset);
            case "consultar-percurso" -> pattern(dataset,request);
            case "proximas-partidas" -> upcoming(dataset,request);
            case "posicoes-programadas" -> new ScheduledPositions(db).query(dataset,required(request,"id_linha"),java.time.Instant.now());
            default -> throw new IllegalArgumentException("Consulta de rede desconhecida");
        };
    }
    private Map<String,Object> search(String dataset,Map<String,String> request,int limit,int offset){
        var today=java.time.LocalDate.now(java.time.ZoneId.of("Europe/Lisbon"));
        var selected=request.containsKey("data")?java.time.LocalDate.parse(request.get("data")):today;
        var cutoff=today;
        String term=request.getOrDefault("q","").strip();
        if(term.length()>100)throw new IllegalArgumentException("Pesquisa demasiado longa");
        String mode=request.getOrDefault("modo","ALL");
        if(!Set.of("ALL","BUS","RAIL").contains(mode))throw new IllegalArgumentException("Meio de transporte inválido");
        String operator=request.getOrDefault("id_operador","");
        String municipality=request.getOrDefault("municipio","");
        if(!municipality.isEmpty()&&!municipality.matches("[0-9]{4}"))throw new IllegalArgumentException("Município inválido");
        String routeFilter=" AND (?='' OR a.identity_id=?) AND (?='ALL' OR "+MODE+"=?) AND (?='' OR EXISTS (SELECT 1 FROM trip_version mt JOIN stop_time_version ms ON ms.version_id=mt.version_id AND ms.trip_id=mt.source_id JOIN stop_municipality_version mm ON mm.version_id=ms.version_id AND mm.stop_id=ms.stop_id WHERE mt.version_id=r.version_id AND mt.route_id=r.source_id AND mm.municipality_code=?))";
        String lines="SELECT 'LINHA' AS tipo,r.identity_id AS id,COALESCE(r.short_name,'') AS codigo,"+ROUTE_NAME+" AS nome,a.name AS descricao,f.feed_id AS fonte,"+MODE+" AS modo,JSON_UNQUOTE(JSON_EXTRACT(c.payload,'$.route_color')) AS cor_linha,EXISTS(SELECT 1 FROM trip_version ad"+ServiceAvailability.catalogueJoin("ad")+"WHERE ad.version_id=r.version_id AND ad.route_id=r.source_id AND "+ServiceAvailability.catalogueDay("ad",selected)+") AS tem_servico_na_data"+ROUTE_JOIN+"WHERE f.dataset_id=? AND EXISTS (SELECT 1 FROM trip_version ft"+ServiceAvailability.catalogueJoin("ft")+"WHERE ft.version_id=r.version_id AND ft.route_id=r.source_id AND "+ServiceAvailability.catalogueCurrent("ft",cutoff,java.time.Instant.now())+") AND (?='' OR LOCATE(LOWER(?),LOWER(CONCAT_WS(' ',r.short_name,"+ROUTE_NAME+",a.name)))>0)"+routeFilter;
        String stops="SELECT 'PARAGEM' AS tipo,p.identity_id AS id,'' AS codigo,p.name AS nome,f.feed_id AS descricao,f.feed_id AS fonte,'OTHER' AS modo,NULL AS cor_linha,1 AS tem_servico_na_data FROM stop_version p JOIN dataset_feed f ON f.version_id=p.version_id WHERE f.dataset_id=? AND "+ServiceAvailability.servingStop("p",cutoff)+" AND LOCATE(LOWER(?),LOWER(p.name))>0 AND (?='' OR EXISTS (SELECT 1 FROM stop_municipality_version m WHERE m.version_id=p.version_id AND m.stop_id=p.source_id AND m.municipality_code=?)) AND ((?='' AND ?='ALL') OR EXISTS (SELECT 1 FROM stop_time_version st JOIN trip_version t ON t.version_id=st.version_id AND t.source_id=st.trip_id JOIN route_version r ON r.version_id=t.version_id AND r.source_id=t.route_id JOIN agency_version a ON a.version_id=r.version_id AND a.source_id=r.agency_id LEFT JOIN canonical_record c ON c.version_id=r.version_id AND c.entity='routes' AND c.record_key=CAST(JSON_ARRAY(r.source_id) AS CHAR) WHERE st.version_id=p.version_id AND st.stop_id=p.source_id AND (?='' OR a.identity_id=?) AND (?='ALL' OR "+MODE+"=?)))";
        String agencies="SELECT 'OPERADOR' AS tipo,a.identity_id AS id,'' AS codigo,a.name AS nome,f.feed_id AS descricao,f.feed_id AS fonte,'OTHER' AS modo,NULL AS cor_linha,1 AS tem_servico_na_data FROM agency_version a JOIN dataset_feed f ON f.version_id=a.version_id WHERE f.dataset_id=? AND LOCATE(LOWER(?),LOWER(a.name))>0 AND (?='' OR a.identity_id=?) AND ?='ALL' AND ?=''";
        var args=new ArrayList<Object>(List.of(dataset,term,term,operator,operator,mode,mode,municipality,municipality));
        args.addAll(List.of(dataset,term,municipality,municipality,operator,mode,operator,operator,mode,mode));
        args.addAll(List.of(dataset,term,operator,operator,mode,municipality,limit,offset));
        String sql=ServiceAvailability.catalogueServices(today,selected)+"SELECT * FROM ("+lines+(term.isEmpty()?"": " UNION ALL "+stops+" UNION ALL "+agencies)+") results ORDER BY nome,tipo,id LIMIT ? OFFSET ?";
        if(term.isEmpty()){args=new ArrayList<>(args.subList(0,9));args.add(limit);args.add(offset);}
        args.add(0,dataset);args.add(0,dataset);
        var rows=db.queryForList(sql,args.toArray());
        return Map.of("resultados",rows,"inicio",offset,"limite",limit,"mais",rows.size()==limit);
    }
    private Map<String,Object> stop(String dataset,String id){
        var rows=db.queryForList("SELECT p.version_id,p.identity_id AS id_paragem,p.name AS nome,p.latitude,p.longitude,p.source_id AS id_original,CONCAT(f.feed_id,'_',p.source_id) AS id_motor,f.feed_id AS fonte FROM stop_version p JOIN dataset_feed f ON f.version_id=p.version_id WHERE f.dataset_id=? AND (p.identity_id=? OR CONCAT(f.feed_id,'_',p.source_id)=?)",dataset,id,id);
        if(rows.size()!=1)throw new NoSuchElementException("Paragem não disponível nesta publicação");
        var result=new LinkedHashMap<String,Object>(rows.getFirst());
        String version=result.remove("version_id").toString();
        var stopIds=new LinkedHashSet<String>();stopIds.add(result.get("id_original").toString());
        // Resolve platforms once, before touching the much larger stop-time table.
        stopIds.addAll(db.queryForList("SELECT JSON_UNQUOTE(JSON_EXTRACT(payload,'$.stop_id')) FROM canonical_record WHERE version_id=? AND entity='stops' AND JSON_UNQUOTE(JSON_EXTRACT(payload,'$.parent_station'))=?",String.class,version,result.get("id_original")));
        var args=new ArrayList<Object>(List.of(dataset,result.get("fonte"),version));args.addAll(stopIds);
        String served="SELECT t.route_id FROM stop_time_version st JOIN trip_version t ON t.version_id=st.version_id AND t.source_id=st.trip_id WHERE st.version_id=? AND st.stop_id IN ("+String.join(",",Collections.nCopies(stopIds.size(),"?"))+") AND "+ServiceAvailability.currentOrFuture("t",java.time.LocalDate.now(java.time.ZoneId.of("Europe/Lisbon")));
        result.put("linhas",db.queryForList("SELECT CONCAT(f.feed_id,'_',r.source_id) AS id_motor,r.identity_id AS id_linha,r.short_name AS designacao,r.long_name AS nome,a.name AS operador,a.identity_id AS id_operador,f.feed_id AS fonte,"+MODE+" AS modo,JSON_UNQUOTE(JSON_EXTRACT(c.payload,'$.route_color')) AS cor_linha"+ROUTE_JOIN+"WHERE f.dataset_id=? AND f.feed_id=? AND r.source_id IN ("+served+") ORDER BY r.short_name,r.identity_id",args.toArray()));
        return result;
    }
    private Map<String,Object> nearby(String dataset,Map<String,String> request,int limit,int offset){
        double lat=Double.parseDouble(required(request,"lat")),lon=Double.parseDouble(required(request,"lon"));
        double radius=Double.parseDouble(request.getOrDefault("raio","1000"));
        if(!Double.isFinite(lat)||!Double.isFinite(lon)||Math.abs(lat)>85||Math.abs(lon)>180||!Double.isFinite(radius)||radius<50||radius>3000)throw new IllegalArgumentException("Área de proximidade inválida");
        double dy=radius/111000,dx=dy/Math.cos(Math.toRadians(lat));
        var rows=db.queryForList("SELECT * FROM (SELECT p.identity_id AS id_paragem,p.name AS nome,p.latitude,p.longitude,f.feed_id AS fonte,6371000*2*ASIN(SQRT(LEAST(1,POWER(SIN(RADIANS(p.latitude-?)/2),2)+COS(RADIANS(?))*COS(RADIANS(p.latitude))*POWER(SIN(RADIANS(p.longitude-?)/2),2)))) AS distancia_m FROM stop_version p JOIN dataset_feed f ON f.version_id=p.version_id WHERE f.dataset_id=? AND "+ServiceAvailability.servingStop("p",java.time.LocalDate.now(java.time.ZoneId.of("Europe/Lisbon")))+" AND p.latitude BETWEEN ? AND ? AND p.longitude BETWEEN ? AND ?) nearby WHERE distancia_m<=? ORDER BY distancia_m,id_paragem LIMIT ? OFFSET ?",lat,lat,lon,dataset,lat-dy,lat+dy,lon-dx,lon+dx,radius,limit,offset);
        return Map.of("paragens",rows,"inicio",offset,"limite",limit,"mais",rows.size()==limit);
    }
    private Map<String,Object> variants(String dataset,Map<String,String> request,int limit,int offset){
        String line=required(request,"id_linha");
        java.time.LocalDate date=request.containsKey("data")?java.time.LocalDate.parse(request.get("data")):java.time.LocalDate.now(java.time.ZoneId.of("Europe/Lisbon"));
        var rows=new ArrayList<Map<String,Object>>();
        java.util.Set<?> active=new java.util.HashSet<>(new ObjectMapper().readValue(request.getOrDefault("_rt_instancias","[]"),java.util.List.class));
        boolean departures=!"percursos".equals(request.getOrDefault("vista","partidas"));
        var windowStart=date.atStartOfDay(java.time.ZoneId.of("Europe/Lisbon")).toInstant();
        var since=departures?DepartureWindow.selected(date,java.time.LocalTime.parse(request.getOrDefault("hora","00:00")).toSecondOfDay()):windowStart;
        if(departures&&"true".equals(request.get("agora"))&&date.equals(java.time.LocalDate.now(java.time.ZoneId.of("Europe/Lisbon"))))since=java.time.Instant.now();
        var until=date.plusDays(1).atStartOfDay(java.time.ZoneId.of("Europe/Lisbon")).toInstant();
        for(int previous=2;previous>=0;previous--){
            var serviceDay=date.minusDays(previous);var dated=variantRows(dataset,line,serviceDay);
            var trips=new LinkedHashMap<String,List<Map<String,Object>>>();for(var row:dated)trips.computeIfAbsent(row.get("id_viagem").toString(),k->new ArrayList<>()).add(row);
            for(var trip:trips.values()){
                String zone=Objects.toString(trip.getFirst().get("timezone"),"Europe/Lisbon");var base=ServiceAvailability.origin(serviceDay,zone);
                var departure=base.plusSeconds(((Number)trip.getFirst().get("departure_seconds")).longValue());
                var last=base.plusSeconds(((Number)trip.getLast().get("departure_seconds")).longValue());
                if(!departure.isBefore(until)&&!last.isBefore(until))continue;
                boolean gps=active.contains(trip.getFirst().get("fonte")+"|"+trip.getFirst().get("id_viagem")+"|"+serviceDay.toString().replace("-",""));
                if(last.isBefore(since)&&!gps)continue;
                boolean future=!departure.isBefore(since)&&departure.isBefore(until);
                for(var original:trip){var row=new LinkedHashMap<>(original);row.put("id_ocorrencia",row.get("id_viagem")+":"+serviceDay);row.put("partida_futura",future);row.put("gps_ativo",gps);row.put("em_curso_programado",!future);rows.add(row);}
            }
        }
        var all=groupVariants(rows);
        int start=Math.min(offset,all.size()),end=Math.min(start+limit,all.size());
        return Map.of("variantes",all.subList(start,end),"inicio",offset,"limite",limit,"mais",end<all.size());
    }
    private List<Map<String,Object>> variantRows(String dataset,String line,java.time.LocalDate date){
        var rows=db.queryForList("SELECT t.source_id AS id_viagem,f.feed_id AS fonte,t.direction_id AS sentido,t.headsign AS destino,t.shape_id,(SELECT a.timezone FROM agency_version a WHERE a.version_id=r.version_id AND a.source_id=r.agency_id) AS timezone,s.stop_sequence,s.stop_id,p.name AS nome_paragem,s.pickup_type,s.drop_off_type,s.departure_seconds FROM trip_version t JOIN dataset_feed f ON f.version_id=t.version_id JOIN route_version r ON r.version_id=t.version_id AND r.source_id=t.route_id JOIN stop_time_version s ON s.version_id=t.version_id AND s.trip_id=t.source_id JOIN stop_version p ON p.version_id=s.version_id AND p.source_id=s.stop_id LEFT JOIN service_calendar_version c ON c.version_id=t.version_id AND c.service_id=t.service_id WHERE f.dataset_id=? AND r.identity_id=?"+(date==null?"":calendarFilter())+" ORDER BY t.source_id,s.stop_sequence LIMIT 60001",variantArguments(dataset,line,date));
        if(rows.size()>60000)throw new IllegalStateException("Linha excede o limite de agrupamento de variantes");
        return rows;
    }
    private static Object[] variantArguments(String dataset,String line,java.time.LocalDate date){return date==null?new Object[]{dataset,line}:new Object[]{dataset,line,date,date,date,date.getDayOfWeek().getValue(),date};}
    List<String> variantTrips(String dataset,String line,java.time.LocalDate date,String representative){return variantTrips(variantRows(dataset,line,null),representative);}
    static List<?> variantKey(List<Map<String,Object>> stops){
        var first=stops.getFirst();return Arrays.asList(first.get("sentido"),first.get("destino"),first.get("shape_id"),stops.stream().map(s->Arrays.asList(s.get("stop_id"),Objects.toString(s.get("pickup_type"),"0"),Objects.toString(s.get("drop_off_type"),"0"))).toList());
    }
    static List<String> variantTrips(List<Map<String,Object>> rows,String representative){
        var trips=new LinkedHashMap<String,List<Map<String,Object>>>();for(var row:rows)trips.computeIfAbsent(row.get("id_viagem").toString(),k->new ArrayList<>()).add(row);
        var selected=trips.get(representative);if(selected==null)throw new NoSuchElementException("Variante indisponível nesta linha/data/publicação");
        var key=variantKey(selected);return trips.entrySet().stream().filter(entry->variantKey(entry.getValue()).equals(key)).map(Map.Entry::getKey).toList();
    }
    static List<Map<String,Object>> groupVariants(List<Map<String,Object>> rows){
        var trips=new LinkedHashMap<String,List<Map<String,Object>>>();
        for(var row:rows)trips.computeIfAbsent(Objects.toString(row.get("id_ocorrencia"),row.get("id_viagem").toString()),k->new ArrayList<>()).add(row);
        var grouped=new LinkedHashMap<List<?>,Map<String,Object>>();
        for(var entry:trips.entrySet()){
            var stops=entry.getValue();var first=stops.getFirst();
            var key=variantKey(stops);
            var departure=stops.stream().map(s->s.get("departure_seconds")).filter(Number.class::isInstance).mapToInt(s->((Number)s).intValue()).min().orElse(-1);
            var group=grouped.get(key);
            if(group==null){group=new LinkedHashMap<>();group.put("id_viagem",first.get("id_viagem"));group.put("chave_variante",patternKey(key));group.put("sentido",first.get("sentido"));group.put("destino",first.get("destino"));group.put("partida_segundos",departure);group.put("paragens",stops.size());group.put("origem",first.get("nome_paragem"));group.put("termino",stops.getLast().get("nome_paragem"));group.put("partidas",Boolean.FALSE.equals(first.get("partida_futura"))?0:1);group.put("em_curso_programado",Boolean.TRUE.equals(first.get("em_curso_programado")));group.put("gps_ativo",Boolean.TRUE.equals(first.get("gps_ativo")));grouped.put(key,group);}
            else {if(Boolean.TRUE.equals(first.get("gps_ativo")))group.put("gps_ativo",true);group.put("partidas",((Number)group.get("partidas")).intValue()+(Boolean.FALSE.equals(first.get("partida_futura"))?0:1));}
        }
        var ordered=grouped.values().stream().sorted(Comparator.comparing((Map<String,Object> r)->!Boolean.TRUE.equals(r.get("gps_ativo"))).thenComparing(r->((Number)r.get("partidas")).intValue()==0).thenComparing(r->Objects.toString(r.get("origem"),"")).thenComparing(r->Objects.toString(r.get("termino"),"")).thenComparing(r->Objects.toString(r.get("sentido"),"")).thenComparing(r->Objects.toString(r.get("id_viagem"),""))).toList();
        var names=new HashMap<List<String>,List<Map<String,Object>>>();
        for(var group:ordered){var name=List.of(Objects.toString(group.get("origem"),""),Objects.toString(group.get("termino"),""),group.get("origem")==null||group.get("termino")==null?Objects.toString(group.get("destino"),""):"");names.computeIfAbsent(name,k->new ArrayList<>()).add(group);}
        for(var same:names.values())if(same.size()>1)for(int i=0;i<same.size();i++)same.get(i).put("percurso_numero",i+1);
        return ordered;
    }

    private static String patternKey(List<?> key){
        try{return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(new ObjectMapper().writeValueAsString(key).getBytes(java.nio.charset.StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException unavailable){throw new IllegalStateException(unavailable);}
    }
    private Map<String,Object> pattern(String dataset,Map<String,String> request){
        String line=required(request,"id_linha"),trip=required(request,"id_viagem");
        var rows=db.queryForList("SELECT t.version_id,t.shape_id,t.source_id AS id_viagem,t.headsign AS destino,t.direction_id AS sentido,r.identity_id AS id_linha,f.feed_id AS fonte,r.short_name AS designacao,COALESCE(NULLIF(r.long_name,''),NULLIF(t.headsign,''),r.short_name) AS nome,a.name AS operador,"+MODE+" AS modo,JSON_UNQUOTE(JSON_EXTRACT(c.payload,'$.route_color')) AS cor_linha"+ROUTE_JOIN+"JOIN trip_version t ON t.version_id=r.version_id AND t.route_id=r.source_id WHERE f.dataset_id=? AND r.identity_id=? AND t.source_id=?",dataset,line,trip);
        if(rows.size()!=1)throw new NoSuchElementException("Viagem não disponível nesta publicação");
        var result=new LinkedHashMap<String,Object>(rows.getFirst());
        Object version=result.remove("version_id"),shape=result.remove("shape_id");
        var stops=db.queryForList("SELECT s.stop_sequence AS ordem,p.identity_id AS id_paragem,p.name AS nome,p.latitude,p.longitude,s.departure_seconds AS partida_segundos,s.arrival_seconds AS chegada_segundos FROM stop_time_version s JOIN stop_version p ON p.version_id=s.version_id AND p.source_id=s.stop_id WHERE s.version_id=? AND s.trip_id=? ORDER BY s.stop_sequence LIMIT 1001",version,trip);
        if(stops.size()>1000)throw new IllegalStateException("Percurso excede o limite de paragens suportado");
        result.put("paragens",stops);result.put("geometria",List.of());
        if(shape!=null&&!shape.toString().isBlank()){
            String key=new ObjectMapper().writeValueAsString(List.of(shape));String prefix=key.substring(0,key.length()-1)+",";
            var points=db.queryForList("SELECT JSON_UNQUOTE(JSON_EXTRACT(payload,'$.shape_pt_lat')) AS lat,JSON_UNQUOTE(JSON_EXTRACT(payload,'$.shape_pt_lon')) AS lon FROM canonical_record WHERE version_id=? AND entity='shapes' AND record_key>=? AND record_key<? ORDER BY CAST(JSON_UNQUOTE(JSON_EXTRACT(payload,'$.shape_pt_sequence')) AS UNSIGNED) LIMIT 20001",version,prefix,prefix+"\uffff");
            if(points.size()<=20000){var coordinates=new ArrayList<List<Double>>();for(var point:points){double lat=Double.parseDouble(point.get("lat").toString()),lon=Double.parseDouble(point.get("lon").toString());if(!Double.isFinite(lat)||!Double.isFinite(lon)||Math.abs(lat)>90||Math.abs(lon)>180)throw new IllegalStateException("Geometria inválida");coordinates.add(List.of(lon,lat));}result.put("geometria",coordinates);}
        }
        return result;
    }
    @SuppressWarnings("unchecked")
    private Map<String,Object> upcoming(String dataset,Map<String,String> request){
        var stop=stop(dataset,required(request,"id_paragem"));
        String time=motisTime(request.getOrDefault("instante",java.time.Instant.now().toString()));
        String cursor=request.getOrDefault("cursor","");if(cursor.length()>4096)throw new IllegalArgumentException("Cursor inválido");
        var query=new LinkedHashMap<String,String>();query.put("stopId",stop.get("id_motor").toString());query.put("time",time);query.put("n","20");query.put("direction","LATER");query.put("exactRadius","true");query.put("radius","0");if(!cursor.isEmpty())query.put("pageCursor",cursor);
        String encoded=query.entrySet().stream().map(e->java.net.URLEncoder.encode(e.getKey(),java.nio.charset.StandardCharsets.UTF_8)+"="+java.net.URLEncoder.encode(e.getValue(),java.nio.charset.StandardCharsets.UTF_8)).collect(java.util.stream.Collectors.joining("&"));
        try{
            var call=java.net.http.HttpRequest.newBuilder(java.net.URI.create(engine+"/api/v6/stoptimes?"+encoded)).timeout(java.time.Duration.ofSeconds(6)).header("Accept","application/json").build();
            var response=HTTP.send(call,java.net.http.HttpResponse.BodyHandlers.ofInputStream());
            try(var input=response.body()){
                if(response.statusCode()!=200||!response.headers().firstValue("Content-Type").orElse("").toLowerCase(java.util.Locale.ROOT).startsWith("application/json"))throw new IllegalStateException("Próximas partidas indisponíveis; consulta os horários programados por data");
                byte[] bytes=input.readNBytes(4_000_001);if(bytes.length>4_000_000)throw new IllegalStateException("Resposta de partidas demasiado grande");
                var nativeResult=new ObjectMapper().readValue(bytes,Map.class);
                var routes=(List<Map<String,Object>>)stop.get("linhas");
                var times=new ArrayList<Map<String,Object>>();
                for(Object raw:(List<?>)nativeResult.getOrDefault("stopTimes",List.of())){
                    if(!(raw instanceof Map<?,?> row)||!(row.get("place") instanceof Map<?,?> place))continue;
                    Object departure=place.get("departure");
                    if(departure==null||java.time.Instant.parse(departure.toString()).isBefore(java.time.Instant.parse(time)))continue;
                    var data=new LinkedHashMap<String,Object>();
                    for(var field:Map.of("routeShortName","linha","agencyName","operador","headsign","destino","mode","modo","tripId","id_viagem").entrySet())data.put(field.getValue(),row.get(field.getKey()));
                    data.put("partida",place.get("departure"));data.put("partida_programada",place.get("scheduledDeparture"));data.put("tempo_real",Boolean.TRUE.equals(row.get("realTime")));data.put("cancelada",Boolean.TRUE.equals(row.get("cancelled"))||Boolean.TRUE.equals(row.get("tripCancelled")));
                    routes.stream().filter(r->Objects.equals(r.get("id_motor"),row.get("routeId"))).findFirst().ifPresent(r->data.put("id_linha",r.get("id_linha")));
                    times.add(data);
                }
                return Map.of("partidas",times,"cursor",Objects.toString(nativeResult.get("nextPageCursor"),""),"instante",time,"id_paragem",stop.get("id_paragem"));
            }
        }catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw new IllegalStateException("Consulta interrompida",interrupted);}
        catch(java.io.IOException failure){throw new IllegalStateException("Próximas partidas indisponíveis; consulta os horários programados por data",failure);}
    }
    // MOTIS 2.11.4 misparses ISO instants with nanosecond fractions; seconds were verified against its real API.
    static String motisTime(String raw){return java.time.Instant.parse(raw).truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString();}
    static String calendarFilter(){return " AND (EXISTS (SELECT 1 FROM service_exception_version e WHERE e.version_id=t.version_id AND e.service_id=t.service_id AND e.service_date=? AND e.exception_type=1) OR (c.start_date<=? AND c.end_date>=? AND SUBSTRING(c.weekdays,?,1)='1' AND NOT EXISTS (SELECT 1 FROM service_exception_version e WHERE e.version_id=t.version_id AND e.service_id=t.service_id AND e.service_date=? AND e.exception_type=2)))";}
    private static String required(Map<String,String> request,String key){String value=request.getOrDefault(key,"");if(value.isBlank()||value.length()>255)throw new IllegalArgumentException("Seleção inválida: "+key);return value;}
}
