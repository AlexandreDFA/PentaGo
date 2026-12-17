package pt.uminho.pentago.alerts;

import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import com.google.transit.realtime.GtfsRealtime.*;
import pt.uminho.pentago.contracts.RealtimeSnapshot;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ServiceInformationTest {
    @Test void ranksSuppressionBeforeDelayAndOnlyMarksExplicitUnavailability()throws Exception{
        var db=mock(JdbcTemplate.class);
        when(db.queryForList(startsWith("SELECT p.dataset_id"))).thenReturn(List.of(Map.of("dataset_id","snapshot")));
        when(db.queryForList(startsWith("SELECT t.source_id"),any(Object[].class))).thenReturn(List.of(Map.of("source_id","trip","route_id","r","id_linha","line")));
        when(db.queryForList(eq("SELECT feed_id FROM dataset_feed WHERE dataset_id=?"),eq(String.class),eq("snapshot"))).thenReturn(List.of("tub"));
        var service=new ServiceInformation(db,"unused",false);long now=Instant.now().getEpochSecond();
        var canceled=TripUpdate.newBuilder().setTrip(TripDescriptor.newBuilder().setTripId("trip").setScheduleRelationship(TripDescriptor.ScheduleRelationship.CANCELED));
        var delayed=TripUpdate.newBuilder().setTrip(TripDescriptor.newBuilder().setTripId("trip")).setDelay(180);
        var proto=FeedMessage.newBuilder().setHeader(FeedHeader.newBuilder().setGtfsRealtimeVersion("2.0").setTimestamp(now))
            .addEntity(FeedEntity.newBuilder().setId("delay").setTripUpdate(delayed)).addEntity(FeedEntity.newBuilder().setId("cancel").setTripUpdate(canceled)).build();
        service.accept(new RealtimeSnapshot(1,"tub","trip_updates",now,"fixture",proto.toByteArray()));
        var data=service.obtain(Map.of("tipo_consulta","INDISPONIBILIDADES"));service.freshness(data);service.rank(data);service.finish(data,true);
        assertThat(data).containsEntry("estado","OK").containsEntry("cobertura_completa",false);
        @SuppressWarnings("unchecked")var items=(List<Map<String,Object>>)data.get("itens");assertThat(items).hasSize(1);assertThat(items.getFirst().get("efeito")).isEqualTo("interrupcao_total");
    }
    @Test void absentOrExpiredSnapshotsNeverClaimANormalNetwork()throws Exception{
        var db=mock(JdbcTemplate.class);when(db.queryForList(anyString())).thenReturn(List.of(Map.of("dataset_id","snapshot")));
        when(db.queryForList(eq("SELECT feed_id FROM dataset_feed WHERE dataset_id=?"),eq(String.class),eq("snapshot"))).thenReturn(List.of("tub"));
        var service=new ServiceInformation(db,"unused",false);
        var absent=service.obtain(Map.of());service.freshness(absent);service.rank(absent);service.finish(absent,false);
        assertThat(absent.get("estado")).isEqualTo("DADOS_INDISPONIVEIS");
        long old=Instant.now().getEpochSecond()-901;
        var proto=FeedMessage.newBuilder().setHeader(FeedHeader.newBuilder().setGtfsRealtimeVersion("2.0").setTimestamp(old)).build();
        service.accept(new RealtimeSnapshot(1,"tub","trip_updates",old,"fixture",proto.toByteArray()));
        var expired=service.obtain(Map.of());service.freshness(expired);service.rank(expired);service.finish(expired,true);
        assertThat(expired).containsEntry("estado","DADOS_INDISPONIVEIS").containsEntry("desatualizado",true);
        assertThat((List<?>)expired.get("itens")).isEmpty();
    }
}
