package pt.uminho.pentago.alerts;

import java.time.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import com.google.transit.realtime.GtfsRealtime.*;
import org.apache.camel.builder.RouteBuilder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import pt.uminho.pentago.contracts.RealtimeSnapshot;

/** Read-only P5 view of complete, durable snapshots published by P7. */
@Component
@ConditionalOnProperty(name="pentago.modules.enabled",havingValue="true")
public class ServiceInformation extends RouteBuilder {
    private final JdbcTemplate db;private final String brokers;private final boolean realtime;
    private final Map<String,RealtimeSnapshot> current=new ConcurrentHashMap<>();
    public ServiceInformation(JdbcTemplate db,@Value("${pentago.integration.kafka.brokers:localhost:9092}") String brokers,@Value("${pentago.realtime.enabled:true}") boolean realtime){this.db=db;this.brokers=brokers;this.realtime=realtime;}
    public void configure(){
        if(realtime)onException(Exception.class).onWhen(e->!"p5-publicar-rejeicao".equals(e.getFromRouteId())).maximumRedeliveries(0).handled(false)
            .process(e->{
                var error=new LinkedHashMap<String,Object>();
                error.put("tipo","ERRO_PROCESSAMENTO");error.put("versao_esquema",1);error.put("id_mensagem",UUID.randomUUID().toString());
                error.put("id_correlacao",e.getExchangeId());error.put("emitido_em",Instant.now().toString());
                error.put("componente",e.getFromRouteId());error.put("codigo","FALHA_PROCESSAMENTO");
                error.put("descricao","Não foi possível processar a informação de serviço");
                // No coordinates, raw message, session, user data or supplier URL in this diagnostic.
                e.getMessage().setHeader(org.apache.camel.component.kafka.KafkaConstants.KEY,e.getExchangeId());
                e.getMessage().setBody(new ObjectMapper().writeValueAsString(error));
            }).wireTap("direct:p5-rejeitar");
        if(realtime)from("direct:p5-rejeitar").routeId("p5-publicar-rejeicao")
            .to("kafka:"+ServiceTopics.REJECTED+"?brokers="+brokers+"&requestRequiredAcks=all&maxBlockMs=1000&requestTimeoutMs=3000&deliveryTimeoutMs=10000");
        if(realtime)from("kafka:pentago.dinamicos.trip_updates?brokers="+brokers+"&groupId=pentago-p5-service-"+UUID.randomUUID()+"&autoOffsetReset=earliest&maxPollRecords=1&fetchMaxBytes=8388608&maxPartitionFetchBytes=8388608")
            .routeId("p5-current-trip-updates").process(e->accept(new ObjectMapper().readValue(e.getMessage().getBody(String.class),RealtimeSnapshot.class)));
        from("direct:servico-pedido").routeId("p5-obter-avisos").process(e->{@SuppressWarnings("unchecked")var request=(Map<String,Object>)e.getMessage().getBody(Map.class);e.getMessage().setBody(obtain(request));}).to("direct:servico-obtidos");
        from("direct:servico-obtidos").routeId("p5-verificar-atualidade").process(e->freshness(body(e))).to("direct:servico-verificados");
        from("direct:servico-verificados").routeId("p5-hierarquizar-avisos").process(e->rank(body(e)))
            .choice().when(e->"INDISPONIBILIDADES".equals(body(e).get("tipo_consulta"))).to("direct:servico-hierarquizados").otherwise().process(e->finish(body(e),false)).end();
        from("direct:servico-hierarquizados").routeId("p5-identificar-indisponiveis").process(e->finish(body(e),true));
    }
    public void accept(RealtimeSnapshot snapshot){
        if(snapshot.versao_esquema()!=1||!snapshot.fonte().matches("[a-z0-9][a-z0-9-]{0,39}")||!"trip_updates".equals(snapshot.tipo()))throw new IllegalArgumentException("Snapshot de serviço desconhecido");
        current.compute(snapshot.fonte(),(key,old)->old==null||snapshot.timestamp()>=old.timestamp()?snapshot:old);
    }
    public Map<String,Object> obtain(Map<String,Object> request)throws java.io.IOException{
        String type=Objects.toString(request.getOrDefault("tipo_consulta","AVISOS"));
        if(!Set.of("AVISOS","INDISPONIBILIDADES").contains(type))throw new IllegalArgumentException("Tipo de consulta inválido");
        var response=new LinkedHashMap<String,Object>();var notices=new ArrayList<Map<String,Object>>();
        response.put("id_pedido",request.getOrDefault("id_pedido",UUID.randomUUID().toString()));response.put("versao_esquema",1);response.put("tipo_consulta",type);
        response.put("emitido_em",Instant.now().toString());response.put("prazo_resposta",Instant.now().plusSeconds(3).toString());
        var covered=new ArrayList<String>();response.put("fontes_cobertas",covered);response.put("cobertura_completa",false);response.put("avisos",notices);
        var heads=request.get("versao_dados")==null?db.queryForList("SELECT p.dataset_id FROM publication_head h JOIN publication p ON p.id=h.publication_id WHERE h.id=1")
            :db.queryForList("SELECT dataset_id FROM publication WHERE dataset_id=? LIMIT 1",request.get("versao_dados"));
        String dataset=heads.isEmpty()?null:heads.getFirst().get("dataset_id").toString();response.put("versao_dados",dataset);
        long now=Instant.now().getEpochSecond();
        response.put("atualizado_em",null);
        if(dataset==null)return response;
        var publishedSources=new HashSet<>(db.queryForList("SELECT feed_id FROM dataset_feed WHERE dataset_id=?",String.class,dataset));
        long latest=0;
        for(var snapshot:current.values()){
        if(!publishedSources.contains(snapshot.fonte()))continue;
        if(snapshot.timestamp()>now+120)continue;
        latest=Math.max(latest,snapshot.timestamp());
        if(snapshot.timestamp()<now-90)continue;
        String source=snapshot.fonte();covered.add(source);
        var message=FeedMessage.parseFrom(snapshot.protobuf());
        var knownTrips=resolveTrips(dataset,source,message);
        for(var entity:message.getEntityList())if(entity.hasTripUpdate()) {
            var update=entity.getTripUpdate();String trip=update.getTrip().getTripId();
            var resolved=knownTrips.get(trip);if(resolved==null)continue;
            var context=new LinkedHashMap<>(resolved);context.put("hora_inicio",update.getTrip().getStartTime());
            if(update.getTrip().hasRouteId()&&!Objects.equals(update.getTrip().getRouteId(),context.get("route_id")))continue;
            String start=update.getTrip().getStartDate();
            if(update.getTrip().getScheduleRelationship()==TripDescriptor.ScheduleRelationship.CANCELED)
                notices.add(notice(source,entity.getId(),"interrupcao_total","Viagem suprimida comunicada pelo operador",trip,start,context,List.of(),snapshot.timestamp()));
            else {
                var skipped=update.getStopTimeUpdateList().stream().filter(s->s.getScheduleRelationship()==TripUpdate.StopTimeUpdate.ScheduleRelationship.SKIPPED).map(TripUpdate.StopTimeUpdate::getStopId).filter(s->!s.isBlank()).distinct().toList();
                if(!skipped.isEmpty())notices.add(notice(source,entity.getId()+"-stops","restricao_parcial","Paragens omitidas comunicadas pelo operador",trip,start,context,skipped,snapshot.timestamp()));
                Integer delay=update.hasDelay()?update.getDelay():null;
                if(delay==null)for(var stop:update.getStopTimeUpdateList())if(stop.hasDeparture()&&stop.getDeparture().hasDelay()){delay=stop.getDeparture().getDelay();break;}
                if(delay!=null&&delay!=0) {
                    var n=notice(source,entity.getId()+"-delay","informacao",(delay>0?"Atraso":"Adiantamento")+" comunicado: "+Math.abs(delay)+" segundos",trip,start,context,List.of(),snapshot.timestamp());n.put("atraso_segundos",delay);notices.add(n);
                }
            }
        }
        }
        if(latest>0)response.put("atualizado_em",Instant.ofEpochSecond(latest).toString());
        return response;
    }
    /** Only explicit, fresh TripUpdates for the same trip instance justify a punctuality claim. */
    public Map<String,Object> vehicleTiming(String source,VehiclePosition vehicle,long now)throws java.io.IOException{
        return vehicleTiming(source,vehicle,now,Map.of());
    }
    @SuppressWarnings("unchecked")
    public Map<String,Object> vehicleTiming(String source,VehiclePosition vehicle,long now,Map<String,Object> details)throws java.io.IOException{
        var snapshot=current.get(source);
        if(snapshot==null)return Map.of("estado_horario","SEM_DADOS","motivo_horario",pt.uminho.pentago.contracts.RealtimeSources.configured().stream().anyMatch(feed->feed.source().equals(source)&&feed.type().equals("trip_updates"))?"FEED_INDISPONIVEL":"SEM_COBERTURA");
        if(!snapshot.fonte().equals(source)||snapshot.timestamp()<now-90||snapshot.timestamp()>now+120)return Map.of("estado_horario","SEM_DADOS","motivo_horario","FEED_EXPIRADO");
        boolean fixed=Boolean.TRUE.equals(details.get("horario_fixo"));
        var knownStops=(List<Map<String,Object>>)details.getOrDefault("horarios_internos",List.of());
        var resolved=vehicle;
        if(fixed&&vehicle.getTrip().getStartTime().isBlank()&&!knownStops.isEmpty()&&knownStops.getFirst().get("partida_segundos") instanceof Number n){
            long seconds=n.longValue();
            resolved=vehicle.toBuilder().setTrip(vehicle.getTrip().toBuilder().setStartTime(String.format(Locale.ROOT,"%02d:%02d:%02d",seconds/3600,seconds/60%60,seconds%60))).build();
        }
        var result=timing(FeedMessage.parseFrom(snapshot.protobuf()),resolved,now,snapshot.timestamp(),fixed);
        // Absolute operator events are also predictions; derive deviation from the
        // same dated canonical stop, never from distance or the GPS position.
        if(!knownStops.isEmpty()&&!"CANCELADO".equals(result.get("estado_horario"))&&!"ATUALIZACAO_AMBIGUA".equals(result.get("motivo_horario"))&&vehicle.getTrip().hasStartDate()){
            var stops=(List<Map<String,Object>>)details.getOrDefault("horarios_internos",List.of());
            var next=nextStops(source,vehicle,details,now);
            if(next.isEmpty())return Map.of("estado_horario","SEM_DADOS","motivo_horario","PROGRESSO_NAO_CONFIRMADO");
            if(!"PREVISAO_RT".equals(next.getFirst().get("estado")))return Map.of("estado_horario","SEM_DADOS","motivo_horario","PARAGEM_SEM_PREVISAO");
            if("PREVISAO_RT".equals(next.getFirst().get("estado"))){
                var call=next.getFirst();var stop=stops.stream().filter(s->Objects.equals(s.get("ordem"),call.get("ordem"))).findFirst();
                if(stop.isPresent())try{
                    String field="partida".equals(call.get("tipo_previsao"))?"partida_segundos":"chegada_segundos";
                    if(stop.get().get(field) instanceof Number seconds){
                        var base=LocalDate.parse(vehicle.getTrip().getStartDate(),java.time.format.DateTimeFormatter.BASIC_ISO_DATE).atTime(12,0).atZone(ZoneId.of(Objects.toString(details.get("timezone"),"Europe/Lisbon"))).toInstant().minusSeconds(43200);
                        long delay=Duration.between(base.plusSeconds(seconds.longValue()),Instant.parse(call.get("previsao").toString())).getSeconds();
                        return Map.of("estado_horario",delay>0?"ATRASADO":delay<0?"ADIANTADO":"A_HORAS","atraso_segundos",delay,"horario_timestamp",snapshot.timestamp());
                    }
                }catch(DateTimeException|ArithmeticException invalid){/* Preserve absence of a trustworthy deviation. */}
            }
        }
        return result;
    }
    @SuppressWarnings("unchecked")
    public List<Map<String,Object>> nextStops(String source,VehiclePosition vehicle,Map<String,Object> details,long now)throws java.io.IOException{
        var stops=(List<Map<String,Object>>)details.getOrDefault("horarios_internos",List.of());
        return StopPredictions.next(stops,vehicle,current.get(source),now,Objects.toString(details.get("timezone"),"Europe/Lisbon"),Boolean.TRUE.equals(details.get("horario_fixo")));
    }
    /** Enrich only the dated departure rows from P2, using the same source and exact trip instance. */
    @SuppressWarnings("unchecked")
    public void enrichDepartures(List<?> rows,String date){
        if(date==null)return;
        long now=Instant.now().getEpochSecond();
        var feeds=new HashMap<String,Map<String,List<TripUpdate>>>();
        for(Object raw:rows){
            if(!(raw instanceof Map<?,?>))continue;
            var row=(Map<String,Object>)raw;
            String source=Objects.toString(row.get("fonte"),"");
            var updates=feeds.computeIfAbsent(source,key->{
                var grouped=new HashMap<String,List<TripUpdate>>();var snap=current.get(key);
                if(snap==null||snap.timestamp()<now-90||snap.timestamp()>now+120)return grouped;
                try{
                    for(var entity:FeedMessage.parseFrom(snap.protobuf()).getEntityList())if(entity.hasTripUpdate()){
                        var u=entity.getTripUpdate();
                        if(!u.hasTimestamp()||u.getTimestamp()>=now-90&&u.getTimestamp()<=now+120)grouped.computeIfAbsent(u.getTrip().getTripId(),x->new ArrayList<>()).add(u);
                    }
                }catch(java.io.IOException invalid){return Map.of();}
                return grouped;
            });
            try {row.putAll(StopPredictions.departure(row,date,updates.getOrDefault(Objects.toString(row.get("id_viagem"),""),List.of())));}
            catch(DateTimeException|ArithmeticException invalid){ /* Keep programmed time when an RT event is invalid. */ }
        }
    }
    static Map<String,Object> timing(FeedMessage message,VehiclePosition vehicle,long now,long snapshotTime){
        return timing(message,vehicle,now,snapshotTime,false);
    }
    static Map<String,Object> timing(FeedMessage message,VehiclePosition vehicle,long now,long snapshotTime,boolean fixedSchedule){
        var trip=vehicle.getTrip();
        var matches=message.getEntityList().stream().filter(FeedEntity::hasTripUpdate).map(FeedEntity::getTripUpdate)
            .filter(u->sameInstance(trip,u.getTrip(),fixedSchedule)&&(!u.hasTimestamp()||(u.getTimestamp()>=now-90&&u.getTimestamp()<=now+120)))
            .toList();
        if(matches.size()!=1)return Map.of("estado_horario","SEM_DADOS","motivo_horario",matches.isEmpty()?"SEM_ATUALIZACAO_CORRESPONDENTE":"ATUALIZACAO_AMBIGUA");
        var update=matches.getFirst();
        long timestamp=update.hasTimestamp()?update.getTimestamp():snapshotTime;
        if(update.getTrip().getScheduleRelationship()==TripDescriptor.ScheduleRelationship.CANCELED)
            return Map.of("estado_horario","CANCELADO","horario_timestamp",timestamp);
        if(update.getTrip().getScheduleRelationship()!=TripDescriptor.ScheduleRelationship.SCHEDULED)
            return Map.of("estado_horario","SEM_DADOS","motivo_horario","SERVICO_NAO_PROGRAMADO");
        var currentCalls=update.getStopTimeUpdateList().stream().filter(stop->
            vehicle.hasCurrentStopSequence()?stop.hasStopSequence()&&stop.getStopSequence()==vehicle.getCurrentStopSequence()
                &&(!vehicle.hasStopId()||vehicle.getStopId().isBlank()||!stop.hasStopId()||vehicle.getStopId().equals(stop.getStopId())):
                vehicle.hasStopId()&&!vehicle.getStopId().isBlank()&&stop.hasStopId()&&stop.getStopId().equals(vehicle.getStopId())).toList();
        if(currentCalls.size()==1&&currentCalls.getFirst().getScheduleRelationship()==TripUpdate.StopTimeUpdate.ScheduleRelationship.NO_DATA)
            return Map.of("estado_horario","SEM_DADOS","motivo_horario","PARAGEM_SEM_PREVISAO");
        if(currentCalls.size()==1&&currentCalls.getFirst().getScheduleRelationship()==TripUpdate.StopTimeUpdate.ScheduleRelationship.SKIPPED)
            return Map.of("estado_horario","SEM_DADOS","motivo_horario","PARAGEM_OMITIDA");
        Integer delay=null;
        var matchingStops=update.getStopTimeUpdateList().stream().filter(stop->
            stop.getScheduleRelationship()==TripUpdate.StopTimeUpdate.ScheduleRelationship.SCHEDULED
            && (vehicle.hasCurrentStopSequence()?stop.hasStopSequence()&&stop.getStopSequence()==vehicle.getCurrentStopSequence():
                vehicle.hasStopId()&&!vehicle.getStopId().isBlank()&&stop.hasStopId()&&stop.getStopId().equals(vehicle.getStopId()))).toList();
        if(matchingStops.size()==1)for(var stop:matchingStops){
            if(stop.hasArrival()&&stop.getArrival().hasDelay())delay=stop.getArrival().getDelay();
            else if(stop.hasDeparture()&&stop.getDeparture().hasDelay())delay=stop.getDeparture().getDelay();
            if(delay!=null)break;
        }
        if(delay==null&&update.hasDelay())delay=update.getDelay();
        if(delay==null)return Map.of("estado_horario","SEM_DADOS","motivo_horario","SEM_ATRASO_EXPLICITO");
        return Map.of("estado_horario",delay>0?"ATRASADO":delay<0?"ADIANTADO":"A_HORAS","atraso_segundos",delay,"horario_timestamp",timestamp);
    }
    static boolean sameInstance(TripDescriptor a,TripDescriptor b){
        return sameInstance(a,b,false);
    }
    static boolean sameInstance(TripDescriptor a,TripDescriptor b,boolean fixedSchedule){
        return !a.getTripId().isBlank()&&a.getTripId().equals(b.getTripId())
            &&!a.getStartDate().isBlank()&&a.getStartDate().equals(b.getStartDate())
            &&(a.getStartTime().equals(b.getStartTime())||(fixedSchedule&&(a.getStartTime().isBlank()||b.getStartTime().isBlank())))
            &&(!a.hasRouteId()||!b.hasRouteId()||a.getRouteId().equals(b.getRouteId()));
    }
    private Map<String,Map<String,Object>> resolveTrips(String dataset,String source,FeedMessage message){
        var ids=message.getEntityList().stream().filter(FeedEntity::hasTripUpdate).map(e->e.getTripUpdate().getTrip().getTripId()).distinct().toList();
        var resolved=new HashMap<String,Map<String,Object>>();
        for(int offset=0;offset<ids.size();offset+=500){
            var page=ids.subList(offset,Math.min(ids.size(),offset+500));var args=new ArrayList<Object>();args.add(dataset);args.add(source);args.addAll(page);
            for(var stored:db.queryForList("SELECT t.source_id,t.version_id,r.source_id AS route_id,r.identity_id AS id_linha,a.identity_id AS id_operador,r.short_name AS linha,NOT EXISTS (SELECT 1 FROM canonical_record fr WHERE fr.version_id=t.version_id AND fr.entity='frequencies' AND JSON_UNQUOTE(JSON_EXTRACT(fr.payload,'$.trip_id'))=t.source_id) AS horario_fixo FROM trip_version t JOIN route_version r ON r.version_id=t.version_id AND r.source_id=t.route_id JOIN agency_version a ON a.version_id=r.version_id AND a.source_id=r.agency_id JOIN dataset_feed f ON f.version_id=t.version_id WHERE f.dataset_id=? AND f.feed_id=? AND t.source_id IN ("+String.join(",",Collections.nCopies(page.size(),"?"))+")",args.toArray())){
                var row=new LinkedHashMap<String,Object>(stored);
                Object fixed=row.get("horario_fixo");row.put("horario_fixo",Boolean.TRUE.equals(fixed)||fixed instanceof Number n&&n.intValue()!=0);
                resolved.put(row.get("source_id").toString(),row);
            }
        }
        return resolved;
    }
    public void freshness(Map<String,Object> data){
        Object stamp=data.get("atualizado_em");Double minutes=stamp==null?null:Math.max(0,Duration.between(Instant.parse(stamp.toString()),Instant.now()).toMillis()/60000.0);
        data.put("idade_min",minutes);data.put("desatualizado",minutes==null||minutes>15);data.put("expirado",minutes==null||minutes>1.5);
    }
    @SuppressWarnings("unchecked") public void rank(Map<String,Object> data){
        var notices=(List<Map<String,Object>>)data.get("avisos");notices.sort(Comparator.comparingInt(n->switch(n.get("efeito").toString()){case "interrupcao_total"->0;case "restricao_parcial"->1;default->2;}));
        for(int i=0;i<notices.size();i++)notices.get(i).put("posicao",i+1);
    }
    @SuppressWarnings("unchecked") public void finish(Map<String,Object> data,boolean unavailable){
        var notices=(List<Map<String,Object>>)data.get("avisos");boolean expired=Boolean.TRUE.equals(data.get("expirado"));
        var selected=expired?List.<Map<String,Object>>of():notices.stream().filter(n->!unavailable||!"informacao".equals(n.get("efeito"))).toList();
        data.put("itens",selected);data.remove("avisos");
        data.put("estado",expired?"DADOS_INDISPONIVEIS":selected.isEmpty()?"SEM_AVISOS":"OK");
        data.put("mensagem",expired?"Sem informação dinâmica válida neste momento. Não significa rede sem perturbações.":"Informação comunicada em GTFS-RT pelas fontes monitorizadas; não cobre todos os operadores nem todos os avisos programados.");
    }
    private Map<String,Object> notice(String source,String id,String effect,String reason,String trip,String start,Map<String,Object> route,List<String> stops,long stamp){
        var data=new LinkedHashMap<String,Object>(route);data.put("id_aviso",source+":"+id);data.put("efeito",effect);data.put("motivo",reason);
        data.put("feed_id",source);
        data.put("id_viagem",trip);data.put("data_servico",start);data.put("paragens_inoperacionais",stops);data.put("tipo_dado","tempo_real");data.put("fonte",source+"/GTFS-RT");
        data.put("observado_em",Instant.ofEpochSecond(stamp).toString());data.put("expira_em",Instant.ofEpochSecond(stamp+90).toString());return data;
    }
    @SuppressWarnings("unchecked")private Map<String,Object> body(org.apache.camel.Exchange e){return (Map<String,Object>)e.getMessage().getBody(Map.class);}
}
