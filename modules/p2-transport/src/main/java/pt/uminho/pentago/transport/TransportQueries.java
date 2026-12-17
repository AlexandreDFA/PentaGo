package pt.uminho.pentago.transport;

import java.time.*;
import java.util.*;
import org.apache.camel.*;
import org.apache.camel.builder.RouteBuilder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** C1–C6, read-only 07.1.4.d. Each invocation pins a publication before any data access. */
@Component
@ConditionalOnProperty(name="pentago.modules.enabled",havingValue="true")
public class TransportQueries extends RouteBuilder {
    private final JdbcTemplate db;
    private final CatalogueCache catalogue=new CatalogueCache();
    public TransportQueries(JdbcTemplate db) {this.db=db;}
    public static final Set<String> OPERATIONS;
    static {var operations=new LinkedHashSet<>(List.of("consultar-operadores","consultar-operador","consultar-linhas-municipio","consultar-linha","consultar-horarios","consultar-horarios-data"));operations.addAll(NetworkQueries.OPERATIONS);OPERATIONS=Collections.unmodifiableSet(operations);}
    public void configure() {
        for(String op:OPERATIONS)
            from("direct:"+op).routeId("p2-"+op).process(e -> {
                @SuppressWarnings("unchecked") var request=(Map<String,String>)e.getMessage().getBody(Map.class);
                e.getMessage().setBody(query(op,request));
            });
    }
    public Map<String,Object> query(String op,Map<String,String> request) {
        var response=new LinkedHashMap<String,Object>(); response.put("id_pedido",request.getOrDefault("id_pedido",UUID.randomUUID().toString()));
        var heads=db.queryForList("SELECT p.id,p.dataset_id,p.created_at,b.instance_url FROM publication_head h JOIN publication p ON p.id=h.publication_id JOIN routing_build b ON b.id=p.build_id WHERE h.id=1");
        if(heads.isEmpty()) {response.put("estado","ERRO");response.put("codigo","SEM_VERSAO_VALIDA");response.put("dados",Map.of());return response;}
        var head=heads.getFirst();String dataset=(String)head.get("dataset_id");
        response.put("versao_dados",dataset);response.put("publicacao",head.get("id"));response.put("atualizado_em",head.get("created_at"));
        response.put("estado","OK"); var warnings=new ArrayList<String>(); warnings.add("TARIFAS_NAO_VALIDADAS"); response.put("avisos",warnings);
        int limit=Integer.parseInt(request.getOrDefault("limite","100")),offset=Integer.parseInt(request.getOrDefault("inicio","0"));
        if(limit<1 || limit>1000 || offset<0) throw new IllegalArgumentException("Paginação inválida");
        if(request.containsKey("versao_dados")&&!dataset.equals(request.get("versao_dados")))throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,"A publicação foi atualizada; volta a consultar a rede");
        if(NetworkQueries.OPERATIONS.contains(op)){
            var network=new NetworkQueries(db,Objects.toString(head.get("instance_url"),""));
            response.put("dados",op.equals("pesquisar-rede")?catalogue.obtain(dataset,request,()->network.query(op,dataset,request,limit,offset)):network.query(op,dataset,request,limit,offset));return response;
        }
        String versions="SELECT version_id FROM dataset_feed WHERE dataset_id=?";
        String term=request.getOrDefault("q", "").strip();
        if(term.length()>100)throw new IllegalArgumentException("Pesquisa demasiado longa");
        String search=" AND (?='' OR LOCATE(LOWER(?),LOWER(COALESCE(r.short_name,'')))>0 OR LOCATE(LOWER(?),LOWER(COALESCE(r.long_name,'')))>0 OR LOCATE(LOWER(?),LOWER(COALESCE(a.name,'')))>0)";
        Object data;
        switch(op) {
            case "consultar-operadores" -> data=Map.of("operadores",db.queryForList("SELECT a.identity_id AS id_operador,a.source_id AS id_original,a.name AS nome,f.feed_id AS fonte FROM agency_version a JOIN dataset_feed f ON f.version_id=a.version_id WHERE f.dataset_id=? ORDER BY a.name LIMIT ? OFFSET ?",dataset,limit,offset));
            case "consultar-operador" -> {
                var agencies=db.queryForList("SELECT a.identity_id AS id_operador,a.name AS nome,a.source_id AS id_original,JSON_UNQUOTE(JSON_EXTRACT(c.payload,'$.agency_url')) AS website FROM agency_version a LEFT JOIN canonical_record c ON c.version_id=a.version_id AND c.entity='agency' AND c.record_key=CAST(JSON_ARRAY(a.source_id) AS CHAR) WHERE a.version_id IN ("+versions+") AND a.identity_id=?",dataset,request.get("id_operador"));
                var item=new LinkedHashMap<String,Object>(); if(!agencies.isEmpty()) item.putAll(agencies.getFirst());
                item.put("linhas",db.queryForList("SELECT r.identity_id AS id_linha,r.short_name AS designacao,r.long_name AS nome,a.identity_id AS id_operador FROM route_version r JOIN agency_version a ON a.version_id=r.version_id AND a.source_id=r.agency_id WHERE r.version_id IN ("+versions+") AND a.identity_id=?"+search+" ORDER BY r.short_name,r.identity_id LIMIT ? OFFSET ?",dataset,request.get("id_operador"),term,term,term,term,limit,offset));
                item.put("municipios",db.queryForList("SELECT DISTINCT m.municipality_code AS codigo FROM agency_version a JOIN route_version r ON r.version_id=a.version_id AND r.agency_id=a.source_id JOIN trip_version t ON t.version_id=r.version_id AND t.route_id=r.source_id JOIN stop_time_version st ON st.version_id=t.version_id AND st.trip_id=t.source_id JOIN stop_municipality_version m ON m.version_id=st.version_id AND m.stop_id=st.stop_id WHERE a.version_id IN ("+versions+") AND a.identity_id=? ORDER BY m.municipality_code",dataset,request.get("id_operador"))); data=item;
            }
            case "consultar-linhas-municipio" -> {
                if(request.containsKey("municipio")) {
                    String municipality=municipalityCode(request.get("municipio"));
                    data=Map.of("municipio",municipality,"linhas",db.queryForList("SELECT r.identity_id AS id_linha,r.source_id AS id_original,r.short_name AS designacao,r.long_name AS nome,a.identity_id AS id_operador FROM route_version r JOIN agency_version a ON a.version_id=r.version_id AND a.source_id=r.agency_id WHERE r.version_id IN ("+versions+") AND EXISTS (SELECT 1 FROM trip_version t JOIN stop_time_version st ON st.version_id=t.version_id AND st.trip_id=t.source_id JOIN stop_municipality_version m ON m.version_id=st.version_id AND m.stop_id=st.stop_id WHERE t.version_id=r.version_id AND t.route_id=r.source_id AND m.municipality_code=?)"+search+" ORDER BY r.short_name,r.identity_id LIMIT ? OFFSET ?",dataset,municipality,term,term,term,term,limit,offset));
                    if(db.queryForObject("SELECT COUNT(*) FROM stop_municipality_version WHERE version_id IN ("+versions+")",Long.class,dataset)==0) {
                        warnings.add("COBERTURA_TERRITORIAL_INDISPONIVEL");response.put("estado","PARCIAL");
                    }
                }
                else data=Map.of("linhas",db.queryForList("SELECT r.identity_id AS id_linha,r.source_id AS id_original,r.short_name AS designacao,r.long_name AS nome,a.identity_id AS id_operador FROM route_version r JOIN agency_version a ON a.version_id=r.version_id AND a.source_id=r.agency_id WHERE r.version_id IN ("+versions+")"+search+" ORDER BY r.short_name,r.identity_id LIMIT ? OFFSET ?",dataset,term,term,term,term,limit,offset));
            }
            case "consultar-linha" -> {
                var routes=db.queryForList("SELECT identity_id AS id_linha,source_id AS id_original,short_name AS designacao,long_name AS nome FROM route_version WHERE version_id IN ("+versions+") AND identity_id=?",dataset,request.get("id_linha"));
                var item=new LinkedHashMap<String,Object>();if(!routes.isEmpty())item.putAll(routes.getFirst());
                // Separate trip sequences, never flatten variants into an invented common order.
                item.put("percursos",db.queryForList("SELECT t.source_id AS id_viagem,t.direction_id AS sentido,t.headsign AS destino,s.stop_sequence AS ordem,p.identity_id AS id_paragem,p.name AS nome FROM trip_version t JOIN route_version r ON r.version_id=t.version_id AND r.source_id=t.route_id JOIN stop_time_version s ON s.version_id=t.version_id AND s.trip_id=t.source_id JOIN stop_version p ON p.version_id=s.version_id AND p.source_id=s.stop_id WHERE t.version_id IN ("+versions+") AND r.identity_id=? ORDER BY t.source_id,s.stop_sequence LIMIT ? OFFSET ?",dataset,request.get("id_linha"),limit,offset));data=item;
            }
            case "consultar-horarios","consultar-horarios-data" -> {
                boolean dated=op.equals("consultar-horarios-data");
                LocalDate selected=dated?LocalDate.parse(Objects.requireNonNull(request.get("data"),"Data obrigatória")):null;
                String calendarFilter=dated?NetworkQueries.calendarFilter():"";
                var parameters=new ArrayList<Object>(Arrays.asList(dataset,request.get("id_linha"),request.get("id_linha"),request.get("id_paragem"),request.get("id_paragem")));
                parameters.add(request.get("sentido"));parameters.add(request.get("sentido"));
                String variantFilter="";
                if(dated&&request.containsKey("id_variante")){
                    var trips=new NetworkQueries(db,"").variantTrips(dataset,Objects.requireNonNull(request.get("id_linha")),selected,request.get("id_variante"));
                    variantFilter=" AND t.source_id IN ("+String.join(",",Collections.nCopies(trips.size(),"?"))+")";parameters.addAll(trips);
                }
                if(dated)parameters.addAll(List.of(selected,selected,selected,selected.getDayOfWeek().getValue(),selected));
                String timeFilter="";
                if(dated && request.containsKey("desde_segundos")) {
                    int since=Integer.parseInt(request.get("desde_segundos"));
                    if(since<0||since>=259200)throw new IllegalArgumentException("Hora inicial inválida");
                    timeFilter=" AND s.departure_seconds>=?";parameters.add(since);
                }
                parameters.add(limit);parameters.add(offset);
                var times=db.queryForList("SELECT r.identity_id AS id_linha,p.identity_id AS id_paragem,p.name AS nome_paragem,r.short_name AS linha,t.headsign AS destino,t.source_id AS id_viagem,s.stop_sequence AS ordem,s.departure_seconds AS segundos,p.source_id AS stop_id_original,r.source_id AS route_id_original,a.timezone,f.feed_id AS fonte,(SELECT MIN(st.departure_seconds) FROM stop_time_version st WHERE st.version_id=t.version_id AND st.trip_id=t.source_id) AS inicio_segundos,(SELECT COUNT(*) FROM stop_time_version st WHERE st.version_id=t.version_id AND st.trip_id=t.source_id AND st.stop_id=s.stop_id) AS ocorrencias_paragem,s.pickup_type AS tipo_embarque,s.drop_off_type AS tipo_desembarque,a.identity_id AS id_operador,c.weekdays,c.start_date,c.end_date,t.service_id,t.version_id FROM stop_time_version s JOIN trip_version t ON t.version_id=s.version_id AND t.source_id=s.trip_id JOIN route_version r ON r.version_id=t.version_id AND r.source_id=t.route_id JOIN agency_version a ON a.version_id=r.version_id AND a.source_id=r.agency_id JOIN stop_version p ON p.version_id=s.version_id AND p.source_id=s.stop_id LEFT JOIN service_calendar_version c ON c.version_id=t.version_id AND c.service_id=t.service_id JOIN dataset_feed f ON f.version_id=t.version_id WHERE f.dataset_id=? AND (? IS NULL OR r.identity_id=?) AND (? IS NULL OR p.identity_id=?) AND (? IS NULL OR t.direction_id=?)"+variantFilter+calendarFilter+timeFilter+" ORDER BY s.departure_seconds,t.source_id,s.stop_sequence LIMIT ? OFFSET ?",parameters.toArray());
                for(var time:times) {
                    Object seconds=time.remove("segundos");int n=seconds==null?-1:((Number)seconds).intValue();time.put("partida_segundos",n);time.put("hora",n<0?"":String.format("%02d:%02d:%02d",n/3600,n/60%60,n%60));time.put("tipo_hora","partida");time.put("tipo_horario","programado");
                    for(String key:List.of("weekdays","start_date","end_date","service_id","version_id"))time.remove(key);
                }
                data=Map.of("horarios",times,"inicio",offset,"limite",limit);
            }
            default -> throw new IllegalArgumentException(op);
        }
        response.put("dados",data);return response;
    }
    private static String municipalityCode(String value) {
        var names=Map.of("Barcelos","0302","Braga","0303","Guimarães","0308","Vila Nova de Famalicão","0312","Viana do Castelo","1609");
        if(names.containsValue(value))return value;
        return names.entrySet().stream().filter(e->e.getKey().equalsIgnoreCase(value)).map(Map.Entry::getValue).findFirst()
            .orElseThrow(()->new IllegalArgumentException("Município não suportado"));
    }
}
