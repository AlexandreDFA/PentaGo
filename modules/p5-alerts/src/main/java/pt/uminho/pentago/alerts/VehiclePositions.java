package pt.uminho.pentago.alerts;
import java.time.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import com.google.transit.realtime.GtfsRealtime.FeedMessage;
import com.google.transit.realtime.GtfsRealtime.VehiclePosition;
import org.apache.camel.builder.RouteBuilder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.bind.annotation.*;
import pt.uminho.pentago.contracts.RealtimeSnapshot;
import pt.uminho.pentago.contracts.RealtimeSources;
import tools.jackson.databind.ObjectMapper;
/** Initial P5 read model only. Every replica consumes a full snapshot in its own group. */
@RestController
@org.springframework.boot.autoconfigure.condition.ConditionalOnExpression("${pentago.modules.enabled:false} and ${pentago.realtime.enabled:true}")
public class VehiclePositions extends RouteBuilder {
 private final String brokers;private final Map<String,RealtimeSnapshot> current=new ConcurrentHashMap<>();
 private final JdbcTemplate db; private final ServiceInformation service;
 public VehiclePositions(@Value("${PENTAGO_KAFKA_BROKERS:localhost:9092}")String brokers, JdbcTemplate db, ServiceInformation service){this.brokers=brokers;this.db=db;this.service=service;}
 public void configure(){from("kafka:pentago.dinamicos.vehicle_positions?brokers="+brokers+"&groupId=mobility-positions-"+UUID.randomUUID()+"&autoOffsetReset=earliest&maxPollRecords=1&fetchMaxBytes=8388608&maxPartitionFetchBytes=8388608").routeId("p5-current-positions").process(e->{var next=new ObjectMapper().readValue(e.getMessage().getBody(String.class),RealtimeSnapshot.class);accept(next);});}
 public void accept(RealtimeSnapshot next){if(next.versao_esquema()!=1||!next.fonte().matches("[a-z0-9][a-z0-9-]{0,39}")||!next.tipo().equals("vehicle_positions"))throw new IllegalArgumentException("Snapshot desconhecido");current.compute(next.fonte(),(key,old)->old==null||next.timestamp()>=old.timestamp()?next:old);}
 @GetMapping("/api/p5/posicoes")public Object positions()throws Exception{
  long now=Instant.now().getEpochSecond();
  var rows=new ArrayList<Map<String,Object>>();var sources=new ArrayList<String>();long timestamp=0;
  var heads=db.queryForList("SELECT p.dataset_id FROM publication_head h JOIN publication p ON p.id=h.publication_id WHERE h.id=1",String.class);
  if(heads.isEmpty())return Map.of("estado","DESATUALIZADO","veiculos",List.of());
  String dataset=heads.getFirst();
  var knownSources=new TreeSet<String>(current.keySet());
  for(var feed:RealtimeSources.configured())if(feed.type().equals("vehicle_positions"))knownSources.add(feed.source());
  for(var snap:current.values()){
   if(snap.timestamp()<now-90||snap.timestamp()>now+120)continue;
   if(db.queryForList("SELECT version_id FROM dataset_feed WHERE dataset_id=? AND feed_id=?",String.class,dataset,snap.fonte()).isEmpty())continue;
   var entities=FeedMessage.parseFrom(snap.protobuf()).getEntityList();
   var ids=entities.stream().filter(e->e.hasVehicle()&&e.getVehicle().hasTrip()).map(e->e.getVehicle().getTrip().getTripId()).filter(id->!id.isBlank()).distinct().toList();
   var lines=new HashMap<String,Map<String,Object>>();
   for(int offset=0;offset<ids.size();offset+=500){
    var page=ids.subList(offset,Math.min(ids.size(),offset+500));var args=new ArrayList<Object>(List.of(dataset,snap.fonte()));args.addAll(page);
    for(var row:db.queryForList("SELECT t.source_id,r.identity_id AS id_linha,r.source_id AS route_id,t.direction_id AS sentido,CASE WHEN CAST(JSON_UNQUOTE(JSON_EXTRACT(c.payload,'$.route_type')) AS UNSIGNED) IN (3,700,701,702,704,707) THEN 'BUS' WHEN CAST(JSON_UNQUOTE(JSON_EXTRACT(c.payload,'$.route_type')) AS UNSIGNED) IN (2,100,101,102,103,106,109) THEN 'RAIL' ELSE 'OTHER' END AS modo FROM dataset_feed f JOIN trip_version t ON t.version_id=f.version_id JOIN route_version r ON r.version_id=t.version_id AND r.source_id=t.route_id LEFT JOIN canonical_record c ON c.version_id=r.version_id AND c.entity='routes' AND c.record_key=CAST(JSON_ARRAY(r.source_id) AS CHAR) WHERE f.dataset_id=? AND f.feed_id=? AND t.source_id IN ("+String.join(",",Collections.nCopies(page.size(),"?"))+")",args.toArray()))lines.put(row.get("source_id").toString(),row);
   }
   sources.add(snap.fonte());timestamp=Math.max(timestamp,snap.timestamp());
   for(var e:entities)if(e.hasVehicle()){
    var v=e.getVehicle();if(!v.hasPosition()||!v.hasTimestamp()||v.getTimestamp()<now-90||v.getTimestamp()>now+120)continue;var p=v.getPosition();
    if(!Double.isFinite(p.getLatitude())||!Double.isFinite(p.getLongitude())||Math.abs(p.getLatitude())>90||Math.abs(p.getLongitude())>180)continue;
    var row=new LinkedHashMap<String,Object>();row.put("id",e.getId());row.put("id_viagem",v.getTrip().getTripId());row.put("latitude",p.getLatitude());row.put("longitude",p.getLongitude());row.put("timestamp",v.getTimestamp());row.put("tipo","GPS_REAL");row.put("data_servico",v.getTrip().getStartDate());row.put("fonte",snap.fonte());
    var line=lines.get(v.getTrip().getTripId());if(line!=null&&(!v.getTrip().hasRouteId()||v.getTrip().getRouteId().equals(line.get("route_id")))){row.put("id_linha",line.get("id_linha"));row.put("sentido",line.get("sentido"));row.put("modo",line.get("modo"));}
    if(p.hasSpeed()&&Float.isFinite(p.getSpeed())&&p.getSpeed()>=0)row.put("velocidade_m_s",p.getSpeed());
    if(p.hasBearing()&&Float.isFinite(p.getBearing())&&p.getBearing()>=0&&p.getBearing()<360)row.put("direcao",p.getBearing());
    if(v.hasCurrentStopSequence())row.put("proxima_ordem",v.getCurrentStopSequence());
    row.put("imobilizado",v.hasCurrentStatus()&&v.getCurrentStatus()==VehiclePosition.VehicleStopStatus.STOPPED_AT);
    rows.add(row);
   }
  }
  return Map.of("estado",sources.isEmpty()?"DESATUALIZADO":"OK","timestamp",timestamp,"veiculos",rows,"fontes_cobertas",sources,"fontes_conhecidas",List.copyOf(knownSources),"versao_dados",dataset);
 }
 /** A detail request is pinned to the current publication and an actual fresh vehicle entity. */
 @GetMapping("/api/p5/posicoes/detalhe")
 public Object detail(@RequestParam("fonte") String source,@RequestParam("id") String id,
                      @RequestParam("viagem") String trip,@RequestParam("dataset") String dataset,
                      @RequestParam(value="incluir_percurso",defaultValue="true") boolean includeRoute)throws Exception{
  if(source.length()>40||id.isBlank()||id.length()>255||trip.isBlank()||trip.length()>255||dataset.length()>36)
   throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
  var snap=current.get(source); long now=Instant.now().getEpochSecond();
  if(snap==null||!snap.fonte().equals(source)||snap.timestamp()<now-90||snap.timestamp()>now+120)
   return Map.of("estado","DESATUALIZADO");
  var entity=FeedMessage.parseFrom(snap.protobuf()).getEntityList().stream()
   .filter(e->e.hasVehicle()&&e.getId().equals(id)&&e.getVehicle().getTrip().getTripId().equals(trip)).findFirst();
  if(entity.isEmpty())return Map.of("estado","INDISPONIVEL");
  var vehicle=entity.get().getVehicle();
  if(!vehicle.hasPosition()||!vehicle.hasTimestamp()||vehicle.getTimestamp()<now-90||vehicle.getTimestamp()>now+120)
   return Map.of("estado","DESATUALIZADO");
  var details=new VehicleTripDetails(db).lookup(dataset,source,vehicle.getTrip(),includeRoute);
  if(!"OK".equals(details.get("estado")))return details;
  details.put("gps_timestamp",vehicle.getTimestamp());
  details.put("data_servico",vehicle.getTrip().getStartDate());
  if(vehicle.hasCurrentStopSequence())details.put("ordem_paragem",vehicle.getCurrentStopSequence());
  details.putAll(service.vehicleTiming(source,vehicle,now,details));
  details.put("proximas_paragens",service.nextStops(source,vehicle,details,now));
  details.remove("horarios_internos");
  return details;
 }
}
