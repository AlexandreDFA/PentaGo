package pt.uminho.pentago.app.ingestion;

import java.time.*;
import java.util.*;
import pt.uminho.pentago.contracts.RealtimeSources;
import java.util.concurrent.ConcurrentHashMap;
import com.google.transit.realtime.GtfsRealtime.*;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.component.kafka.KafkaConstants;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.*;
import pt.uminho.pentago.contracts.RealtimeSnapshot;
import pt.uminho.pentago.ingestion.canonical.CanonicalGtfs;
import tools.jackson.databind.ObjectMapper;

@Component
@RestController
@org.springframework.boot.autoconfigure.condition.ConditionalOnExpression("${pentago.modules.enabled:false} and ${pentago.realtime.enabled:true} and '${pentago.ingestion.role:combined}' != 'worker'")
final class RealtimeRoutes extends RouteBuilder {
    private final ProducerTemplate producer;private final JdbcTemplate db;private final String brokers;
    private final Map<String,Integer> throttles=new ConcurrentHashMap<>();
    private final Map<String,Long> pollIntervals;
    private final Map<String,Long> nextPoll=new ConcurrentHashMap<>();
    private final Map<String,Object> quality=new ConcurrentHashMap<>();
    private final ObjectMapper json=new ObjectMapper();private final Map<String,RealtimeSnapshot> current=new ConcurrentHashMap<>();
    RealtimeRoutes(ProducerTemplate producer,JdbcTemplate db,@Value("${pentago.integration.kafka.brokers}") String brokers,
            @Value("${pentago.realtime.trip-updates-poll-seconds:${pentago.realtime.poll-seconds:30}}") long tripSeconds,
            @Value("${pentago.realtime.vehicle-positions-poll-seconds:${pentago.realtime.poll-seconds:30}}") long gpsSeconds){
        this.producer=producer;this.db=db;this.brokers=brokers;
        pollIntervals=Map.of("trip_updates",Math.max(1,tripSeconds),"vehicle_positions",Math.max(1,gpsSeconds));
    }
    public void configure(){
        for(var sourceFeed:RealtimeSources.configured()) {
            String type=sourceFeed.type(), source=sourceFeed.source(), key=source+":"+type;
            long pollSeconds=pollIntervals.get(type);
            from("timer:rt-"+key.replace(':','-')+"?period="+(pollSeconds*1000)+"&delay=15000").routeId("p7-rt-fetch-"+key.replace(':','-')).streamCache(false)
                .filter(e->Instant.now().getEpochSecond()>=nextPoll.getOrDefault(key,0L))
                .doTry().setProperty("rtStage",constant("HTTP")).setHeader("CamelHttpMethod",constant("GET")).setHeader("User-Agent",constant("PentaGo-academic-prototype/0.2"))
                .to(sourceFeed.url()+"?connectTimeout=3000&responseTimeout=5000&automaticRetriesDisabled=true&throwExceptionOnFailure=false&disableStreamCache=true")
                .process(e->{
                    try(var input=e.getMessage().getBody(java.io.InputStream.class)) {
                        byte[] bytes=input==null?new byte[0]:input.readNBytes(4*1024*1024+1);
                        if(bytes.length>4*1024*1024)throw new IllegalArgumentException("Snapshot demasiado grande");
                        e.getMessage().setBody(bytes);
                    }
                }).process(e->{
                    int code=e.getMessage().getHeader("CamelHttpResponseCode",Integer.class);
                    if(code!=200){
                        int attempts=code==429?throttles.merge(key,1,Integer::sum):0;
                        long delay=RealtimePollPolicy.delay(code,attempts,e.getMessage().getHeader("Retry-After",String.class),Instant.now(),pollSeconds);
                        nextPoll.put(key,Instant.now().getEpochSecond()+delay);recordQuality(key,Map.of("estado","INDISPONIVEL","motivo","HTTP_"+code,"http_status",code,"proxima_tentativa",nextPoll.get(key)));return;
                    }
                    throttles.remove(key);nextPoll.put(key,Instant.now().getEpochSecond()+pollSeconds);
                    byte[] bytes=e.getMessage().getBody(byte[].class);if(bytes.length>4*1024*1024)throw new IllegalArgumentException("Snapshot demasiado grande");
                    e.setProperty("rtStage","PROTOBUF");
                    var feed=FeedMessage.parseFrom(bytes);long now=Instant.now().getEpochSecond(),stamp=feed.getHeader().getTimestamp();
                    e.setProperty("rtStage","VALIDATION");validateSnapshot(feed,type,now);
                    recordQuality(key,Map.of("estado","VALIDADO","http_status",200,"timestamp",stamp,"entidades",feed.getEntityCount(),"ultima_aquisicao_valida",now));
                    e.setProperty("rtStage","KAFKA");
                    var snapshot=new RealtimeSnapshot(1,source,type,stamp,CanonicalGtfs.hash(bytes),bytes);
                    producer.sendBodyAndHeader("kafka:pentago.dinamicos."+type+"?brokers="+brokers+"&requestRequiredAcks=all",json.writeValueAsString(snapshot),KafkaConstants.KEY,source);
                    recordQuality(key,Map.of("estado","OK","motivo","","ultimo_envio_kafka",now));
                }).doCatch(Exception.class).process(e->{
                    Throwable failure=e.getProperty(org.apache.camel.Exchange.EXCEPTION_CAUGHT,Throwable.class);
                    String stage=e.getProperty("rtStage",String.class),reason=stage==null?"PIPELINE":stage;
                    if(failure instanceof SnapshotRejected)reason=failure.getMessage();
                    else for(Throwable cause=failure;cause!=null;cause=cause.getCause())if(cause.getClass().getSimpleName().contains("Timeout")){reason="HTTP_TIMEOUT";break;}
                    recordQuality(key,Map.of("estado","INDISPONIVEL","motivo",reason,"erro_tipo",failure==null?"Unknown":failure.getClass().getSimpleName()));
                    org.slf4j.LoggerFactory.getLogger(RealtimeRoutes.class).warn("Aquisição realtime rejeitada: fonte/tipo={}, motivo={}",key,reason);
                }).end().end();
        }
        for(String type:List.of("trip_updates","vehicle_positions")) {
            // Single ingestion worker initially; replay compacted latest snapshots after restart.
            from("kafka:pentago.dinamicos."+type+"?brokers="+brokers+"&groupId=pentago-rt-"+type+"-"+UUID.randomUUID()+"&autoOffsetReset=earliest")
                .routeId("p7-rt-state-"+type).process(e->{var s=json.readValue(e.getMessage().getBody(String.class),RealtimeSnapshot.class);if(s.versao_esquema()==1&&s.fonte()!=null&&s.fonte().matches("[a-z0-9][a-z0-9-]{0,39}")&&type.equals(s.tipo()))current.compute(s.fonte()+":"+type,(k,old)->old==null||s.timestamp()>=old.timestamp()?s:old);});
        }
    }
    private void recordQuality(String key,Map<String,Object> fields){
        quality.compute(key,(k,old)->{var row=new LinkedHashMap<String,Object>();if(old instanceof Map<?,?> prior)prior.forEach((name,value)->row.put(name.toString(),value));row.putAll(fields);row.put("observado_em",Instant.now().toString());return row;});
    }
    static final class SnapshotRejected extends IllegalArgumentException {SnapshotRejected(String reason){super(reason);}}
    static void validateSnapshot(FeedMessage feed,String type,long now){
        var header=feed.getHeader();String reason=null;
        if(!"2.0".equals(header.getGtfsRealtimeVersion()))reason="VERSAO_NAO_SUPORTADA";
        else if(header.getIncrementality()!=FeedHeader.Incrementality.FULL_DATASET)reason="DIFFERENTIAL_NAO_SUPORTADO";
        else if(!header.hasTimestamp())reason="TIMESTAMP_AUSENTE";
        else if(header.getTimestamp()<now-90)reason="FEED_EXPIRADO";
        else if(header.getTimestamp()>now+120)reason="TIMESTAMP_FUTURO";
        else if(feed.getEntityList().stream().anyMatch(entity->entity.getIsDeleted()||!(type.equals("trip_updates")?entity.hasTripUpdate():entity.hasVehicle())))reason="TIPO_ENTIDADE_INCOMPATIVEL";
        if(reason!=null)throw new SnapshotRejected(reason);
    }
    @GetMapping("/api/admin/realtime") Object quality(){
        var result=new LinkedHashMap<String,Object>();long now=Instant.now().getEpochSecond();
        for(var configured:RealtimeSources.configured()){
            String key=configured.source()+":"+configured.type();var row=new LinkedHashMap<String,Object>();
            if(quality.get(key) instanceof Map<?,?> observed)observed.forEach((name,value)->row.put(name.toString(),value));
            else row.put("estado","A_AGUARDAR");
            row.put("intervalo_aquisicao_segundos",pollIntervals.get(configured.type()));
            row.put("proxima_tentativa",nextPoll.getOrDefault(key,0L));
            var snapshot=current.get(key);if(snapshot!=null){row.put("ultimo_snapshot_valido",snapshot.timestamp());row.put("idade_segundos",Math.max(0,now-snapshot.timestamp()));row.put("expirado",snapshot.timestamp()<now-90||snapshot.timestamp()>now+120);}
            result.put(key,row);
        }
        return result;
    }
    @GetMapping(value="/internal/gtfsrt/{dataset}/{source}/trip_updates.pb",produces="application/x-protobuf")
    ResponseEntity<byte[]> updates(@PathVariable("dataset") String dataset,@PathVariable("source") String source) throws Exception {
        var snapshot=current.get(source+":trip_updates");

        var versions=db.queryForList("SELECT version_id FROM dataset_feed WHERE dataset_id=? AND feed_id=?",String.class,dataset,source);
        if(versions.isEmpty())return ResponseEntity.notFound().build();String version=versions.getFirst();
        long now=Instant.now().getEpochSecond();
        if(snapshot==null || snapshot.timestamp()<now-90 || snapshot.timestamp()>now+120) {
            // An empty FULL snapshot explicitly clears obsolete delays in a clean-slate MOTIS update.
            var empty=FeedMessage.newBuilder().setHeader(FeedHeader.newBuilder().setGtfsRealtimeVersion("2.0")
                .setIncrementality(FeedHeader.Incrementality.FULL_DATASET).setTimestamp(now)).build();
            return ResponseEntity.ok().header("X-PentaGo-Realtime-State","EXPIRED").cacheControl(CacheControl.noStore()).body(empty.toByteArray());
        }
        var compatible=new pt.uminho.pentago.ingestion.preparation.RealtimeCompatibility(db).filter(version,FeedMessage.parseFrom(snapshot.protobuf()));
        return ResponseEntity.ok().header("X-PentaGo-Realtime-State","CURRENT").cacheControl(CacheControl.noStore()).body(compatible.toByteArray());
    }
}
