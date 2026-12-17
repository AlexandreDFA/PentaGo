package pt.uminho.pentago.app.ingestion;

import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import pt.uminho.pentago.ingestion.publication.PublicationBatches;
import static org.mockito.Mockito.*;

class PublicationCoordinatorTest {
    @TempDir Path temp;
    @Test void failedJobReleasesTheBatchWithoutTouchingThePublicationHead() throws Exception {
        var db=mock(JdbcTemplate.class);var runtime=mock(KubernetesRuntime.class);var batches=mock(PublicationBatches.class);
        var batch=batch();var build=new HashMap<String,Object>();build.put("id","build");build.put("artifact",temp.toString());
        when(batches.next(0)).thenReturn(batch);
        when(db.queryForMap("SELECT * FROM publication_batch WHERE id=?","batch")).thenReturn(batch);
        when(db.queryForMap("SELECT * FROM routing_build WHERE id=?","build")).thenReturn(build);
        when(runtime.buildState("build")).thenReturn("FAILED");
        new PublicationCoordinator(db,runtime,mock(PlatformTransactionManager.class),batches,temp.toString(),0,10,30).tick();
        verify(batches).fail(eq("batch"),contains("Job falhou"));
        verify(runtime,never()).start(anyString(),anyString());
        verify(db,never()).update(startsWith("UPDATE publication_head"),any(Object[].class));
    }
    @Test void unhealthyCandidateTimesOutInsteadOfHoldingTheQueueForever() throws Exception {
        var db=mock(JdbcTemplate.class);var runtime=mock(KubernetesRuntime.class);var batches=mock(PublicationBatches.class);
        var batch=batch();var build=new HashMap<String,Object>();build.put("id","build");build.put("artifact",temp.toString());build.put("built_at",Timestamp.from(Instant.now()));
        when(batches.next(0)).thenReturn(batch);
        when(db.queryForMap("SELECT * FROM publication_batch WHERE id=?","batch")).thenReturn(batch);
        when(db.queryForMap("SELECT * FROM routing_build WHERE id=?","build")).thenReturn(build);
        when(runtime.start("build",temp.toString())).thenReturn("http://candidate");
        when(db.queryForObject("SELECT candidate_since FROM publication_batch WHERE id=?",Timestamp.class,"batch")).thenReturn(Timestamp.from(Instant.now().minusSeconds(20)));
        new PublicationCoordinator(db,runtime,mock(PlatformTransactionManager.class),batches,temp.toString(),0,10,30).tick();
        verify(batches).fail(eq("batch"),contains("dentro do prazo"));
        verify(db,never()).update(startsWith("UPDATE publication_head"),any(Object[].class));
    }
    private Map<String,Object> batch(){return Map.of("id","batch","build_id","build","dataset_id","dataset","state","BUILDING","frozen_at",Timestamp.from(Instant.now()));}
}
