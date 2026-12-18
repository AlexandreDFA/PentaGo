package pt.uminho.pentago.foundation;
import java.time.Instant;
import java.util.*;
import com.google.transit.realtime.GtfsRealtime.*;
import org.junit.jupiter.api.Test;
import pt.uminho.pentago.alerts.VehiclePositions;
import pt.uminho.pentago.alerts.ServiceInformation;
import pt.uminho.pentago.contracts.RealtimeSnapshot;
import static org.assertj.core.api.Assertions.*;
class RealtimeStateTest {
 @Test void fullSnapshotsReplaceRemovedEntitiesAndNeverResurrectStalePositions() throws Exception {
  var state=publishedPositions();long now=Instant.now().getEpochSecond();
  state.accept(snapshot(now,true));assertThat((List<?>)((Map<?,?>)state.positions()).get("veiculos")).hasSize(1);
  state.accept(snapshot(now+1,false));assertThat((List<?>)((Map<?,?>)state.positions()).get("veiculos")).isEmpty();
  state.accept(snapshot(now,true));assertThat((List<?>)((Map<?,?>)state.positions()).get("veiculos")).isEmpty();
  var restarted=publishedPositions();restarted.accept(snapshot(now-120,true));assertThat(((Map<?,?>)restarted.positions()).get("estado")).isEqualTo("DESATUALIZADO");
 }
 private VehiclePositions publishedPositions(){
  var db=org.mockito.Mockito.mock(org.springframework.jdbc.core.JdbcTemplate.class);
  org.mockito.Mockito.when(db.queryForList("SELECT p.dataset_id FROM publication_head h JOIN publication p ON p.id=h.publication_id WHERE h.id=1",String.class)).thenReturn(List.of("fixture-dataset"));
  org.mockito.Mockito.when(db.queryForList("SELECT version_id FROM dataset_feed WHERE dataset_id=? AND feed_id=?",String.class,"fixture-dataset","tub")).thenReturn(List.of("fixture-version"));
  return new VehiclePositions("unused",db,org.mockito.Mockito.mock(ServiceInformation.class));
 }
 private RealtimeSnapshot snapshot(long stamp,boolean vehicle){var feed=FeedMessage.newBuilder().setHeader(FeedHeader.newBuilder().setGtfsRealtimeVersion("2.0").setTimestamp(stamp));if(vehicle)feed.addEntity(FeedEntity.newBuilder().setId("v").setVehicle(VehiclePosition.newBuilder().setTimestamp(stamp).setPosition(Position.newBuilder().setLatitude(41.55f).setLongitude(-8.42f))));return new RealtimeSnapshot(1,"tub","vehicle_positions",stamp,"fixture",feed.build().toByteArray());}
}
