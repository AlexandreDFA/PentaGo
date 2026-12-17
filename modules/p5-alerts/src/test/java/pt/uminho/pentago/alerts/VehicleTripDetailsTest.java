package pt.uminho.pentago.alerts;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import com.google.transit.realtime.GtfsRealtime.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class VehicleTripDetailsTest {
    private static final long NOW=1000;
    private final TripDescriptor trip=TripDescriptor.newBuilder().setTripId("trip").setRouteId("route").setStartDate("20261211").build();
    private final VehiclePosition vehicle=VehiclePosition.newBuilder().setTrip(trip).setCurrentStopSequence(3).build();
    private FeedMessage feed(TripUpdate... updates){
        var builder=FeedMessage.newBuilder().setHeader(FeedHeader.newBuilder().setGtfsRealtimeVersion("2.0").setTimestamp(NOW));
        for(int i=0;i<updates.length;i++)builder.addEntity(FeedEntity.newBuilder().setId("e"+i).setTripUpdate(updates[i]));
        return builder.build();
    }
    private Map<String,Object> timing(TripUpdate... updates){return ServiceInformation.timing(feed(updates),vehicle,NOW,NOW);}
    @Test void onlyExplicitZeroMeansOnTime(){
        assertThat(timing(TripUpdate.newBuilder().setTrip(trip).build())).containsEntry("estado_horario","SEM_DADOS");
        assertThat(timing(TripUpdate.newBuilder().setTrip(trip).setDelay(0).build())).containsEntry("estado_horario","A_HORAS");
    }
    @Test void stopDelayOverridesTripDelay(){
        var stop=TripUpdate.StopTimeUpdate.newBuilder().setStopSequence(3).setArrival(TripUpdate.StopTimeEvent.newBuilder().setDelay(180));
        assertThat(timing(TripUpdate.newBuilder().setTrip(trip).setDelay(20).addStopTimeUpdate(stop).build())).containsEntry("atraso_segundos",180);
    }
    @Test void ignoresWrongInstanceOldAndAmbiguousUpdates(){
        var wrong=TripUpdate.newBuilder().setTrip(trip.toBuilder().setStartDate("20261210")).setDelay(0).build();
        var old=TripUpdate.newBuilder().setTrip(trip).setTimestamp(909).setDelay(0).build();
        var fresh=TripUpdate.newBuilder().setTrip(trip).setDelay(0).build();
        assertThat(timing(wrong,old)).containsEntry("estado_horario","SEM_DADOS");
        assertThat(timing(fresh,fresh)).containsEntry("estado_horario","SEM_DADOS");
    }
    @Test void reportsMissingDelayAndUnmatchedTripSeparately(){
        assertThat(timing(TripUpdate.newBuilder().setTrip(trip).build())).containsEntry("motivo_horario","SEM_ATRASO_EXPLICITO");
        assertThat(timing()).containsEntry("motivo_horario","SEM_ATUALIZACAO_CORRESPONDENTE");
    }
    @Test void uniqueStopIdWorksWithoutSequence(){
        var v=VehiclePosition.newBuilder().setTrip(trip).setStopId("stop").build();
        var stop=TripUpdate.StopTimeUpdate.newBuilder().setStopId("stop").setArrival(TripUpdate.StopTimeEvent.newBuilder().setDelay(60));
        var update=TripUpdate.newBuilder().setTrip(trip).addStopTimeUpdate(stop).build();
        assertThat(ServiceInformation.timing(feed(update),v,NOW,NOW)).containsEntry("atraso_segundos",60);
        var ambiguous=update.toBuilder().addStopTimeUpdate(stop).build();
        assertThat(ServiceInformation.timing(feed(ambiguous),v,NOW,NOW)).containsEntry("motivo_horario","SEM_ATRASO_EXPLICITO");
    }
    @Test void cancellationIsNotPunctuality(){
        assertThat(timing(TripUpdate.newBuilder().setTrip(trip.toBuilder().setScheduleRelationship(TripDescriptor.ScheduleRelationship.CANCELED)).build())).containsEntry("estado_horario","CANCELADO");
    }
    @Test void shapeIsResolvedFromPinnedVersionAndLongitudeComesFirst(){
        var db=mock(JdbcTemplate.class);
        when(db.queryForList(startsWith("SELECT t.version_id"),eq("dataset"),eq("tub"),eq("trip"))).thenReturn(List.of(Map.of("version_id","v","shape_id","shape","route_id","route","short_name","7")));
        when(db.queryForList(startsWith("SELECT s.stop_sequence"),eq("v"),eq("trip"))).thenReturn(List.of());
        when(db.queryForList(startsWith("SELECT JSON_UNQUOTE"),eq("v"),eq("[\"shape\","),eq("[\"shape\",\uffff"))).thenReturn(List.of(Map.of("lat","41.5","lon","-8.4"),Map.of("lat","41.6","lon","-8.5")));
        assertThat(new VehicleTripDetails(db).lookup("dataset","tub",trip,true)).containsEntry("geometria",List.of(List.of(-8.4,41.5),List.of(-8.5,41.6)));
    }
}
