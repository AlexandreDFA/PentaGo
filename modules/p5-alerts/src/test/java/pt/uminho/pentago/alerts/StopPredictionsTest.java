package pt.uminho.pentago.alerts;
import java.time.*;
import java.util.*;
import com.google.transit.realtime.GtfsRealtime.*;
import pt.uminho.pentago.contracts.RealtimeSnapshot;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
class StopPredictionsTest {
 private final long now=Instant.parse("2026-12-11T19:00:00Z").getEpochSecond();
 private final TripDescriptor trip=TripDescriptor.newBuilder().setTripId("shared-trip").setRouteId("route").setStartDate("20261211").build();
 private final VehiclePosition vehicle=VehiclePosition.newBuilder().setTrip(trip).setCurrentStopSequence(2).build();
 private Map<String,Object> stop(int seq,String id,int seconds){return Map.of("ordem",seq,"stop_id",id,"nome",id,"chegada_segundos",seconds,"partida_segundos",seconds);}
 private List<Map<String,Object>> stops(){return List.of(stop(1,"A",68000),stop(2,"B",68400),stop(3,"C",68700));}
 private RealtimeSnapshot snapshot(String source,TripUpdate update){var feed=FeedMessage.newBuilder().setHeader(FeedHeader.newBuilder().setGtfsRealtimeVersion("2.0").setTimestamp(now)).addEntity(FeedEntity.newBuilder().setId("x").setTripUpdate(update)).build();return new RealtimeSnapshot(1,source,"trip_updates",now,"fixture",feed.toByteArray());}
 @Test void explicitPredictionAndMissingPredictionRemainDifferent()throws Exception{
  var update=TripUpdate.newBuilder().setTrip(trip).addStopTimeUpdate(TripUpdate.StopTimeUpdate.newBuilder().setStopSequence(2).setArrival(TripUpdate.StopTimeEvent.newBuilder().setDelay(180))).addStopTimeUpdate(TripUpdate.StopTimeUpdate.newBuilder().setStopSequence(3).setScheduleRelationship(TripUpdate.StopTimeUpdate.ScheduleRelationship.NO_DATA)).build();
  var rows=StopPredictions.next(stops(),vehicle,snapshot("a",update),now,"Europe/Lisbon");
  assertThat(rows).hasSize(2);
  assertThat(rows.getFirst()).containsEntry("programado_segundos",68400L).containsEntry("previsao","2026-12-11T19:03:00Z").containsEntry("estado","PREVISAO_RT");
  assertThat(rows.getLast()).containsEntry("estado","SEM_DADOS").doesNotContainKey("previsao");
 }
 @Test void wrongInstanceAndMissingProgressDoNotInventPredictions()throws Exception{
  var wrong=TripUpdate.newBuilder().setTrip(trip.toBuilder().setStartDate("20261210")).setDelay(0).build();
  assertThat(StopPredictions.next(stops(),vehicle,snapshot("a",wrong),now,"Europe/Lisbon").getFirst()).containsEntry("estado","SEM_DADOS");
  assertThat(StopPredictions.next(stops(),VehiclePosition.newBuilder().setTrip(trip).build(),null,now,"Europe/Lisbon")).isEmpty();
 }
 @Test void datedDepartureRequiresMatchingInstanceAndStop(){
  var row=Map.<String,Object>of("id_viagem","shared-trip","route_id_original","route","ordem",2,"stop_id_original","B","ocorrencias_paragem",1,"partida_segundos",68400,"timezone","Europe/Lisbon");
  var update=TripUpdate.newBuilder().setTrip(trip).addStopTimeUpdate(TripUpdate.StopTimeUpdate.newBuilder().setStopSequence(2).setDeparture(TripUpdate.StopTimeEvent.newBuilder().setDelay(120))).build();
  assertThat(StopPredictions.departure(row,"2026-12-11",List.of(update))).containsEntry("previsao","2026-12-11T19:02:00Z");
  assertThat(StopPredictions.departure(row,"2026-12-10",List.of(update))).isEmpty();
  assertThat(StopPredictions.departure(row,"2026-12-11",List.of(update,update))).isEmpty();
 }
 @Test void multipleOperatorsWithSameTripIdDoNotOverwriteEachOther()throws Exception{
  var service=new ServiceInformation(null,"unused",false);
  service.accept(snapshot("a",TripUpdate.newBuilder().setTrip(trip).setDelay(60).build()));
  service.accept(snapshot("b",TripUpdate.newBuilder().setTrip(trip).setDelay(180).build()));
  assertThat(service.vehicleTiming("a",vehicle,now)).containsEntry("atraso_segundos",60);
  assertThat(service.vehicleTiming("b",vehicle,now)).containsEntry("atraso_segundos",180);
  assertThat(service.vehicleTiming("c",vehicle,now)).containsEntry("estado_horario","SEM_DADOS");
 }
 @Test void fixedScheduleAcceptsOptionalStartTimeButRejectsAnotherDay()throws Exception{
  var timed=vehicle.toBuilder().setTrip(trip.toBuilder().setStartTime("18:53:20")).build();
  var update=TripUpdate.newBuilder().setTrip(trip).addStopTimeUpdate(TripUpdate.StopTimeUpdate.newBuilder().setStopSequence(2).setArrival(TripUpdate.StopTimeEvent.newBuilder().setTime(now+60))).build();
  assertThat(StopPredictions.next(stops(),timed,snapshot("a",update),now,"Europe/Lisbon",true).getFirst()).containsEntry("previsao","2026-12-11T19:01:00Z");
  assertThat(StopPredictions.next(stops(),timed,snapshot("a",update),now,"Europe/Lisbon",false).getFirst()).containsEntry("estado","SEM_DADOS");
  assertThat(StopPredictions.next(stops(),timed,snapshot("a",update.toBuilder().setTrip(trip.toBuilder().setStartDate("20261210")).build()),now,"Europe/Lisbon",true).getFirst()).containsEntry("estado","SEM_DADOS");
 }
 @Test void delayPropagatesUntilNoDataWithoutUsingGps()throws Exception{
  var update=TripUpdate.newBuilder().setTrip(trip).addStopTimeUpdate(TripUpdate.StopTimeUpdate.newBuilder().setStopSequence(2).setArrival(TripUpdate.StopTimeEvent.newBuilder().setDelay(120))).addStopTimeUpdate(TripUpdate.StopTimeUpdate.newBuilder().setStopSequence(4).setScheduleRelationship(TripUpdate.StopTimeUpdate.ScheduleRelationship.NO_DATA)).build();
  var calls=new ArrayList<>(stops());calls.add(stop(4,"D",69000));calls.add(stop(5,"E",69300));
  var rows=StopPredictions.next(calls,vehicle,snapshot("a",update),now,"Europe/Lisbon");
  assertThat(rows.get(1)).containsEntry("previsao","2026-12-11T19:07:00Z").containsEntry("origem_previsao","ATRASO_PROPAGADO_GTFS_RT");
  assertThat(rows.get(2)).containsEntry("estado","SEM_DADOS").doesNotContainKey("previsao");assertThat(rows.get(3)).doesNotContainKey("previsao");
 }
 @Test void noDataBarrierPreventsTripDelayFromClaimingCurrentPunctuality()throws Exception{
  var update=TripUpdate.newBuilder().setTrip(trip).setDelay(60).addStopTimeUpdate(TripUpdate.StopTimeUpdate.newBuilder().setStopSequence(1).setScheduleRelationship(TripUpdate.StopTimeUpdate.ScheduleRelationship.NO_DATA)).build();
  var service=new ServiceInformation(null,"unused",false);service.accept(snapshot("a",update));
  var details=Map.<String,Object>of("horarios_internos",stops(),"timezone","Europe/Lisbon","horario_fixo",true);
  assertThat(service.vehicleTiming("a",vehicle,now,details)).containsEntry("estado_horario","SEM_DADOS").doesNotContainKey("atraso_segundos");
 }
}
