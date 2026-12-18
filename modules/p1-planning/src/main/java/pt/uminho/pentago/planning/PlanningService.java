package pt.uminho.pentago.planning;

import java.time.*;
import java.time.format.DateTimeParseException;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;

/** P1 owns validation/presentation/filtering. MOTIS owns street and transit routing. */
public final class PlanningService {
    private final JdbcTemplate db;
    private final MotisClient motis;
    private final long maxWaitSeconds;
    public PlanningService(JdbcTemplate db,MotisClient motis){this(db,motis,60);}
    public PlanningService(JdbcTemplate db,MotisClient motis,long maxWaitMinutes){this.db=db;this.motis=motis;this.maxWaitSeconds=Math.max(1,maxWaitMinutes)*60;}
    public static final class Search {
        final Map<String,Object> request,publication;
        final Instant deadline=Instant.now().plusSeconds(10);
        final String id,requestId;
        final Map<String,Map<String,Object>> routes=new HashMap<>();
        List<Map<String,Object>> sources=List.of();
        Map<String,Object> service=Map.of("estado","DADOS_INDISPONIVEIS");
        List<Map<String,Object>> unavailable=List.of();
        String origin,destination;Instant departure;
        Map<String,Object> response;
        Search(Map<String,Object> request,Map<String,Object> publication){
            this.request=request;this.publication=publication;
            this.id=identifier(request.get("id_pesquisa"),UUID.randomUUID().toString());this.requestId=identifier(request.get("id_pedido"),id);
        }
    }
    public Search begin(Map<String,Object> request){return new Search(request,publication());}
    public Map<String,Object> publication() {
        var rows=db.queryForList("SELECT p.id,p.dataset_id,p.created_at,b.instance_url FROM publication_head h JOIN publication p ON p.id=h.publication_id JOIN routing_build b ON b.id=p.build_id WHERE h.id=1");
        if(rows.isEmpty())throw new IllegalStateException("Ainda não existe uma versão de mobilidade publicada");
        return rows.getFirst();
    }
    public String engineForDataset(String dataset) {
        UUID.fromString(dataset);
        var urls=db.queryForList("SELECT b.instance_url FROM routing_build b WHERE b.dataset_id=? AND b.state='PUBLISHED' AND b.retired_at IS NULL AND EXISTS(SELECT 1 FROM publication p WHERE p.build_id=b.id) ORDER BY b.built_at DESC LIMIT 1",String.class,dataset);
        if(urls.isEmpty())throw new IllegalStateException("A versão do mapa já foi substituída; pesquisa novamente");
        return urls.getFirst();
    }
    /** Map overlay: only stops belonging to the displayed, published dataset. */
    public Map<String,Object> mapStops(String dataset,double south,double west,double north,double east) {
        if(!Double.isFinite(south)||!Double.isFinite(west)||!Double.isFinite(north)||!Double.isFinite(east)
            ||south < -90||north > 90||west < -180||east > 180||north<=south||east<=west
            ||north-south>0.4||east-west>0.4)throw new IllegalArgumentException("Área de mapa inválida; aproxima o mapa");
        engineForDataset(dataset);
        var rows=db.queryForList("SELECT CONCAT(f.feed_id,'_',s.source_id) AS id,s.name AS nome,s.latitude AS latitude,s.longitude AS longitude,f.feed_id AS fonte FROM dataset_feed f JOIN stop_version s ON s.version_id=f.version_id WHERE f.dataset_id=? AND s.latitude BETWEEN ? AND ? AND s.longitude BETWEEN ? AND ? ORDER BY f.feed_id,s.source_id LIMIT 501",dataset,south,north,west,east);
        return Map.of("versao_dados",dataset,"paragens",rows.stream().limit(500).toList(),"limitado",rows.size()>500);
    }
    /** 01.4.2.c: reconstruct the selected alternative in its captured publication. */
    @SuppressWarnings("unchecked")
    public Map<String,Object> reconfirm(Map<String,Object> request) {
        String dataset=Objects.toString(request.get("versao_dados"),"");
        String itinerary=Objects.toString(request.get("id_itinerario"),"");
        if(itinerary.isBlank()||itinerary.length()>16000)throw new IllegalArgumentException("Identificador de itinerário inválido");
        String engine=engineForDataset(dataset);
        var result=(Map<String,Object>)motis.get(engine,"/api/v6/refresh-itinerary",
            Map.of("itineraryId",itinerary,"withFares","true","requireDisplayNameMatch","true"));
        if(!(result.get("legs") instanceof List<?> legs)||legs.isEmpty())
            throw new IllegalStateException("O percurso selecionado já não está disponível");
        for(Object item:legs) {
            var leg=(Map<String,Object>)item;
            if(Boolean.TRUE.equals(leg.get("cancelled")))throw new IllegalStateException("O percurso selecionado foi cancelado");
        }
        // MOTIS 2.11.4 refresh reconstructs the journey but can omit fares even
        // with withFares=true. Obtain fares only from an exact transit match.
        if(!result.containsKey("fareTransfers")) {
            var first=(Map<String,Object>)legs.getFirst();var last=(Map<String,Object>)legs.getLast();
            var from=(Map<String,Object>)first.get("from");var to=(Map<String,Object>)last.get("to");
            var planned=(Map<String,Object>)motis.get(engine,"/api/v6/plan",Map.of(
                "fromPlace",Objects.toString(from.get("stopId"),from.get("lat")+","+from.get("lon")),"toPlace",Objects.toString(to.get("stopId"),to.get("lat")+","+to.get("lon")),
                "time",Instant.parse(first.get("startTime").toString()).minusSeconds(60).toString(),"withFares","true","numItineraries","10",
                "transitModes","BUS,RAIL,TRAM,SUBWAY,SUBURBAN,FERRY","maxTransfers","10"));
            var signature=transitSignature(result);
            result=((List<Map<String,Object>>)planned.getOrDefault("itineraries",List.of())).stream()
                .filter(candidate->!signature.isEmpty()&&signature.equals(transitSignature(candidate)))
                .findFirst().orElseThrow(()->new IllegalStateException("Não foi possível reconfirmar a alternativa exata"));
        }
        // Exact decimal values from the same immutable dataset, not client amounts.
        var products=db.queryForList("SELECT f.feed_id, c.payload FROM canonical_record c JOIN dataset_feed f ON f.version_id=c.version_id WHERE f.dataset_id=? AND c.entity='fare_products'",dataset);
        return Map.of("versao_dados",dataset,"id_itinerario",itinerary,"itinerario",result,"produtos_canonicos",products);
    }
    @SuppressWarnings("unchecked")
    private List<List<String>> transitSignature(Map<String,Object> itinerary) {
        var result=new ArrayList<List<String>>();
        for(var leg:(List<Map<String,Object>>)itinerary.getOrDefault("legs",List.of())) {
            if("WALK".equals(leg.get("mode")))continue;
            var from=(Map<String,Object>)leg.getOrDefault("from",Map.of());var to=(Map<String,Object>)leg.getOrDefault("to",Map.of());
            result.add(List.of(Objects.toString(leg.get("tripId"),""),Objects.toString(leg.get("routeId"),""),
                Objects.toString(from.get("stopId"),""),Objects.toString(to.get("stopId"),""),
                Objects.toString(leg.get("scheduledStartTime"),""),Objects.toString(leg.get("scheduledEndTime"),"")));
        }
        return result;
    }
    public void validateLocations(Search search) {
        check(search);search.origin=location(search,search.request.get("origem"),"origem");
        search.destination=location(search,search.request.get("destino"),"destino");
        if(search.origin.equals(search.destination))throw new IllegalArgumentException("Origem e destino devem ser diferentes");
    }
    public void validateDateTime(Search search) {
        check(search);
        try {
            var date=LocalDate.parse(Objects.toString(search.request.get("data_viagem"),""));
            var time=LocalTime.parse(Objects.toString(search.request.get("hora_viagem"),""));
            var local=date.atTime(time);var zone=ZoneId.of("Europe/Lisbon");
            if(zone.getRules().getValidOffsets(local).isEmpty())throw new IllegalArgumentException("Hora inexistente na mudança de horário");
            search.departure=local.atZone(zone).toInstant();
            LocalDate today=LocalDate.now(zone);
            if(date.isBefore(today)||date.isAfter(today.plusDays(90)))throw new IllegalArgumentException("Escolhe uma data entre hoje e os próximos 90 dias");
            integer(search.request,"max_transbordos",3,0,10);integer(search.request,"max_distancia_pe",10000,0,20000);
        }catch(DateTimeParseException e){throw new IllegalArgumentException("Data ou hora inválida");}
    }
    public void loadTransport(Search search){
        check(search);
        search.sources=db.queryForList("SELECT f.feed_id AS fonte,f.version_id AS versao,v.source_id AS origem,v.semantic_hash AS checksum_canonico FROM dataset_feed f JOIN feed_version v ON v.id=f.version_id WHERE f.dataset_id=? ORDER BY f.feed_id",search.publication.get("dataset_id"));
        if(search.sources.isEmpty())throw new IllegalStateException("A versão publicada não tem fontes consultáveis");
        // The small version references replace copying a complete timetable into the next filter.
    }
    @SuppressWarnings("unchecked") public void attachService(Search search,Map<String,Object> service){
        var metadata=new LinkedHashMap<>(service);Object items=metadata.remove("itens");
        search.service=metadata;
        if("OK".equals(service.get("estado"))&&items instanceof List<?>)search.unavailable=(List<Map<String,Object>>)items;
    }
    @SuppressWarnings("unchecked")
    public Map<String,Object> determine(Search search) {
        check(search);
        var raw=(Map<String,Object>)motis.get(search.publication.get("instance_url").toString(),"/api/v6/plan",Map.ofEntries(
            Map.entry("fromPlace",search.origin),Map.entry("toPlace",search.destination),Map.entry("time",search.departure.toString()),
            Map.entry("transitModes","BUS,RAIL,TRAM,SUBWAY,SUBURBAN,FERRY"),Map.entry("preTransitModes","WALK"),Map.entry("postTransitModes","WALK"),Map.entry("directModes","WALK"),
            Map.entry("maxTransfers","10"),Map.entry("numItineraries","10"),Map.entry("withFares","true"),Map.entry("timetableView","true"),Map.entry("searchWindow","3600")));
        check(search);
        var journeys=new ArrayList<Map<String,Object>>();
        for(String key:List.of("itineraries","direct"))for(var value:(List<Object>)raw.getOrDefault(key,List.of())) {
            var itinerary=(Map<String,Object>)value;
            var stages=new ArrayList<Map<String,Object>>();int seq=0;double walking=0;boolean walkingKnown=true;
            for(var item:(List<Object>)itinerary.getOrDefault("legs",List.of())) {
                var leg=(Map<String,Object>)item;boolean walk="WALK".equals(leg.get("mode"));
                if(Boolean.TRUE.equals(leg.get("cancelled"))){stages.clear();break;}
                if(!walk&&unavailable(search,leg)){stages.clear();break;}
                if(walk){if(leg.get("distance") instanceof Number n)walking+=n.doubleValue();else walkingKnown=false;}
                var stage=new LinkedHashMap<String,Object>();stage.put("seq",++seq);stage.put("modo",leg.get("mode"));
                stage.put("route_id",leg.get("routeId"));stage.put("id_operador",leg.get("agencyId"));stage.put("nome_operador",leg.get("agencyName"));
                stage.put("id_viagem",leg.get("tripId"));
                stage.put("continuidade_servico",Boolean.TRUE.equals(leg.get("interlineWithPreviousLeg")));
                if(leg.get("routeId") instanceof String route) {
                    var identities=search.routes.computeIfAbsent(route,routeKey->{
                        var prefixes=search.sources.stream().map(source->source.get("fonte").toString()).filter(source->routeKey.startsWith(source+"_")).toList();
                        if(prefixes.size()!=1)return Map.of();
                        String source=prefixes.getFirst(),rawRoute=routeKey.substring(source.length()+1);
                        var rows=db.queryForList("SELECT r.identity_id AS id_linha,a.identity_id AS id_operador,f.feed_id AS fonte,JSON_UNQUOTE(JSON_EXTRACT(c.payload,'$.route_color')) AS cor_linha,JSON_UNQUOTE(JSON_EXTRACT(ac.payload,'$.agency_url')) AS website_operador FROM route_version r JOIN agency_version a ON a.version_id=r.version_id AND a.source_id=r.agency_id JOIN dataset_feed f ON f.version_id=r.version_id LEFT JOIN canonical_record c ON c.version_id=r.version_id AND c.entity='routes' AND c.record_key=CAST(JSON_ARRAY(r.source_id) AS CHAR) LEFT JOIN canonical_record ac ON ac.version_id=a.version_id AND ac.entity='agency' AND ac.record_key=CAST(JSON_ARRAY(a.source_id) AS CHAR) WHERE f.dataset_id=? AND f.feed_id=? AND r.source_id=? LIMIT 1",search.publication.get("dataset_id"),source,rawRoute);
                        return rows.isEmpty()?Map.of():rows.getFirst();
                    });
                    stage.putAll(identities);
                }
                stage.put("linha",leg.getOrDefault("displayName",leg.get("routeShortName")));stage.put("destino",leg.get("headsign"));
                stage.put("paragem_partida",leg.get("from"));stage.put("paragem_chegada",leg.get("to"));
                stage.put("partida",leg.get("startTime"));stage.put("chegada",leg.get("endTime"));
                stage.put("partida_programada",leg.get("scheduledStartTime"));stage.put("chegada_programada",leg.get("scheduledEndTime"));
                stage.put("tipo_horario",walk?"estimado":Boolean.TRUE.equals(leg.get("realTime"))?"tempo_quase_real":"programado");
                stage.put("distancia_m",leg.get("distance"));stage.put("geometria",leg.get("legGeometry"));stage.put("acessibilidade",leg.get("wheelchairAccessible"));
                stages.add(stage);
            }
            if(stages.isEmpty()||!JourneyQuality.reasonable(stages,maxWaitSeconds))continue;
            var journey=new LinkedHashMap<String,Object>();journey.put("id_percurso",search.id+"-"+journeys.size());
            journey.put("id_itinerario",itinerary.get("id"));
            journey.put("etapas",stages);journey.put("hora_partida",itinerary.get("startTime"));journey.put("hora_chegada",itinerary.get("endTime"));
            journey.put("duracao_segundos",itinerary.get("duration"));journey.put("numero_transbordos",itinerary.getOrDefault("transfers",0));
            journey.put("distancia_pe",walkingKnown?walking:null);journey.put("versao_dados",search.publication.get("dataset_id"));
            // Preserve native alternatives and transfer rules. Do not fabricate a total by summing nested fare options.
            journey.put("tarifas",Map.of("estado","NAO_VALIDADO","transferencias",itinerary.getOrDefault("fareTransfers",List.of()),"mensagem","Valores técnicos do operador; preço total comercial não confirmado"));
            journeys.add(journey);
        }
        var response=new LinkedHashMap<String,Object>();response.put("id_pedido",search.requestId);response.put("id_pesquisa",search.id);
        response.put("versao_esquema",1);response.put("emitido_em",Instant.now().toString());response.put("prazo_pedido",search.deadline.toString());
        response.put("publicacao",search.publication.get("id"));response.put("versao_dados",search.publication.get("dataset_id"));
        response.put("origem_validada",search.origin);response.put("destino_validado",search.destination);
        response.put("data_viagem",search.request.get("data_viagem"));response.put("hora_viagem",search.request.get("hora_viagem"));
        response.put("fonte_dados","GTFS/OSM publicados pelo P7; MOTIS 2.11.4");response.put("percursos",journeys);
        response.put("dados_transporte",search.sources);
        response.put("avisos_servico",search.service);
        search.response=filter(response,search.request);search.response.put("id_pedido",search.requestId);search.response.put("prazo_pedido",search.deadline.toString());return search.response;
    }
    @SuppressWarnings("unchecked")
    public Map<String,Object> filter(Map<String,Object> original,Map<String,Object> criteria) {
        int transfers=integer(criteria,"max_transbordos",10,0,10),distance=integer(criteria,"max_distancia_pe",20000,0,20000);
        boolean filterDistance=criteria.containsKey("max_distancia_pe");
        var originalJourneys=(List<Map<String,Object>>)original.getOrDefault("percursos",List.of());
        if(originalJourneys.size()>20)throw new IllegalArgumentException("Demasiados percursos no pedido");
        var selected=originalJourneys.stream().filter(j->j.get("numero_transbordos") instanceof Number n&&n.intValue()<=transfers)
            .filter(j->JourneyQuality.reasonable((List<Map<String,Object>>)j.getOrDefault("etapas",List.of()),maxWaitSeconds))
            .filter(j->!filterDistance||(j.get("distancia_pe") instanceof Number n&&n.doubleValue()<=distance)).toList();
        var result=new LinkedHashMap<>(original);result.put("percursos",selected);result.put("estado","OK");
        result.put("id_pedido",identifier(criteria.get("id_pedido"),UUID.randomUUID().toString()));result.put("emitido_em",Instant.now().toString());
        result.put("prazo_pedido",Instant.now().plusSeconds(10).toString());
        result.put("resultado",selected.isEmpty()?(originalJourneys.isEmpty()?"sem_percursos":"sem_percursos_filtrados"):"sucesso");
        result.put("mensagem",selected.isEmpty()?"Não foram encontradas alternativas razoáveis para estes critérios. Experimenta outra hora; a espera máxima entre transportes é de "+(maxWaitSeconds/60)+" minutos.":"Alternativas de viagem");return result;
    }
    @SuppressWarnings("unchecked")
    public List<Map<String,Object>> places(Map<String,Object> head,String text) {
        if(text==null||text.strip().length()<2||text.length()>200)throw new IllegalArgumentException("Introduz pelo menos dois caracteres e até 200");
        try {return (List<Map<String,Object>>)motis.get(head.get("instance_url").toString(),"/api/v1/geocode",Map.of("text",text.strip(),"language","pt","numResults","6"));}
        catch(IllegalStateException unavailable) {
            return db.queryForList("SELECT CONCAT(f.feed_id,'_',s.source_id) AS id,s.name AS name,s.latitude AS lat,s.longitude AS lon,'STOP' AS type,s.identity_id AS id_paragem FROM stop_version s JOIN dataset_feed f ON f.version_id=s.version_id WHERE f.dataset_id=? AND s.name LIKE ? ORDER BY s.name LIMIT 6",head.get("dataset_id"),"%"+text.strip()+"%");
        }
    }
    private String location(Search search,Object value,String field) {
        String text=Objects.toString(value,"").strip();
        if(text.isEmpty()||text.length()>200)throw new IllegalArgumentException("Indica uma "+field+" válida");
        if(text.matches("-?\\d+(?:\\.\\d+)?,-?\\d+(?:\\.\\d+)?")) {
            String[] parts=text.split(",");double lat=Double.parseDouble(parts[0]),lon=Double.parseDouble(parts[1]);
            if(lat< -90||lat>90||lon< -180||lon>180)throw new IllegalArgumentException("Coordenadas inválidas");return text;
        }
        var stops=db.queryForList("SELECT CONCAT(f.feed_id,'_',s.source_id) AS id FROM stop_version s JOIN dataset_feed f ON f.version_id=s.version_id WHERE f.dataset_id=? AND CONCAT(f.feed_id,'_',s.source_id)=? LIMIT 1",String.class,search.publication.get("dataset_id"),text);
        if(!stops.isEmpty())return stops.getFirst();
        var found=places(search.publication,text);
        if(found.isEmpty())throw new IllegalArgumentException("Localização não encontrada: "+field);
        var place=found.getFirst();return place.get("lat")+","+place.get("lon");
    }
    private void check(Search search){if(Instant.now().isAfter(search.deadline))throw new IllegalStateException("A pesquisa excedeu o prazo; tenta novamente");}
    @SuppressWarnings("unchecked") private boolean unavailable(Search search,Map<String,Object> leg){
        for(var notice:search.unavailable) {
            String date=Objects.toString(notice.get("data_servico"),"");if(!date.matches("[0-9]{8}"))continue;
            if(!Objects.equals(leg.get("routeId"),notice.get("feed_id")+"_"+notice.get("route_id")))continue;
            if(!pt.uminho.pentago.contracts.MotisTripId.matches(leg.get("tripId"),notice.get("feed_id"),notice.get("id_viagem"),date,notice.get("hora_inicio"),Boolean.TRUE.equals(notice.get("horario_fixo"))))continue;
            if("interrupcao_total".equals(notice.get("efeito")))return true;
            if("restricao_parcial".equals(notice.get("efeito"))&&notice.get("paragens_inoperacionais") instanceof List<?> stops) {
                var from=(Map<String,Object>)leg.get("from");var to=(Map<String,Object>)leg.get("to");
                if(stops.stream().anyMatch(stop->Objects.equals(from.get("stopId"),notice.get("feed_id")+"_"+stop)||Objects.equals(to.get("stopId"),notice.get("feed_id")+"_"+stop)))return true;
            }
        }
        return false;
    }
    private static String identifier(Object value,String fallback){
        String id=value==null?fallback:value.toString();
        if(!id.matches("[A-Za-z0-9_.:-]{1,80}"))throw new IllegalArgumentException("Identificador do pedido inválido");return id;
    }
    private static int integer(Map<String,Object> request,String key,int fallback,int minimum,int maximum) {
        try{int value=Integer.parseInt(Objects.toString(request.getOrDefault(key,fallback)));if(value<minimum||value>maximum)throw new NumberFormatException();return value;}
        catch(NumberFormatException e){throw new IllegalArgumentException("Critério inválido: "+key);}
    }
}
