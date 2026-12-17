package pt.uminho.pentago.foundation;

import java.nio.file.Path;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.mysql.MySQLContainer;
import pt.uminho.pentago.ingestion.canonical.CanonicalGtfs;
import pt.uminho.pentago.ingestion.publication.PublicationBatches;
import pt.uminho.pentago.ingestion.validation.CanonicalValidator;
import static org.assertj.core.api.Assertions.*;

/** Decisions here belong only to isolated fixtures, never to the operational Gestor. */
class PublicationBatchesIT {
    @Test void freezesIndependentApprovalsAndRetriesWithoutAcquiringAgain() {
        try(var mysql=new MySQLContainer("mysql@sha256:32e5836cf9530d670b55a27114f647c7d6bca27efacb87b47f83b41e7362c378").withDatabaseName("mobility")) {
            mysql.start();var source=new DriverManagerDataSource(mysql.getJdbcUrl(),mysql.getUsername(),mysql.getPassword());var db=new JdbcTemplate(source);
            Flyway.configure().dataSource(source).locations("filesystem:"+Path.of(System.getProperty("pentago.root")).resolve("apps/ingestion/src/main/resources/db/migration/mobility")).load().migrate();
            var batches=new PublicationBatches(db,new TransactionTemplate(new DataSourceTransactionManager(source)));
            // Administrative approval is separate. A pending proposal cannot enter the batch.
            String pending=proposal(db,"cp","PENDING",null,null);
            assertThat(batches.next(0)).isEmpty();assertThat(batches.queue()).isEmpty();
            String tub=proposal(db,"tub","APPROVED",null,null);
            String gmr=proposal(db,"gmr","APPROVED",null,null);
            String stale=proposal(db,"fml","APPROVED",null,"legacy");
            String id=batches.request("fixture-gestor","Publicar fontes verificadas");
            var batch=batches.next(60);assertThat(batch.get("id")).isEqualTo(id);assertThat(batch.get("state")).isEqualTo("PREPARING");
            assertThat(db.queryForList("SELECT operation_id FROM publication_batch_item WHERE batch_id=?",String.class,id)).containsExactlyInAnyOrder(tub,gmr);
            assertThat(db.queryForObject("SELECT state FROM import_operation WHERE id=?",String.class,stale)).isEqualTo("REPROCESS_REQUIRED");
            assertThat(db.queryForObject("SELECT state FROM import_operation WHERE id=?",String.class,pending)).isEqualTo("PENDING");
            assertThat(db.queryForObject("SELECT COUNT(*) FROM dataset_feed WHERE dataset_id=?",Integer.class,batch.get("dataset_id"))).isEqualTo(2);
            assertThat(db.queryForObject("SELECT publication_id FROM publication_head",Long.class)).isNull();
            // Another approval stays queued; restarting the worker returns the same frozen batch.
            String ave=proposal(db,"ave","APPROVED",null,null);
            assertThat(new PublicationBatches(db,new TransactionTemplate(new DataSourceTransactionManager(source))).next(0).get("id")).isEqualTo(id);
            assertThat(batches.queue()).extracting(row->row.get("id")).containsExactly(ave);
            batches.fail(id,"MOTIS fixture failure");
            assertThat(db.queryForObject("SELECT state FROM import_operation WHERE id=?",String.class,tub)).isEqualTo("BUILD_FAILED");
            batches.retry(id,"fixture-gestor","Repetir com os mesmos dados validados");
            var retry=batches.next(0);
            assertThat(retry.get("dataset_id")).isEqualTo(batch.get("dataset_id"));
            assertThat(retry.get("attempt")).isEqualTo(2);
            assertThat(db.queryForObject("SELECT COUNT(*) FROM publication_batch_attempt WHERE batch_id=?",Integer.class,id)).isEqualTo(2);
            assertThat(db.queryForObject("SELECT COUNT(*) FROM feed_version",Integer.class)).isEqualTo(5);
            assertThat(db.queryForObject("SELECT COUNT(*) FROM routing_build",Integer.class)).isZero();
            batches.fail(id,"Fim do ensaio isolado");
            assertThat(batches.next(0).get("id")).isNotEqualTo(id);
            assertThat(db.queryForObject("SELECT COUNT(*) FROM publication",Integer.class)).isZero();
        }
    }
    @Test void skipsIdenticalContentRebasesOtherFeedsAndSupersedesOlderApprovals() {
        try(var mysql=new MySQLContainer("mysql@sha256:32e5836cf9530d670b55a27114f647c7d6bca27efacb87b47f83b41e7362c378").withDatabaseName("mobility")) {
            mysql.start();var source=new DriverManagerDataSource(mysql.getJdbcUrl(),mysql.getUsername(),mysql.getPassword());var db=new JdbcTemplate(source);
            Flyway.configure().dataSource(source).locations("filesystem:"+Path.of(System.getProperty("pentago.root")).resolve("apps/ingestion/src/main/resources/db/migration/mobility")).load().migrate();
            var batches=new PublicationBatches(db,new TransactionTemplate(new DataSourceTransactionManager(source)));
            String original=proposal(db,"tub","PUBLISHED",null,null),version=version(db,original),dataset=UUID.randomUUID().toString(),build=UUID.randomUUID().toString();
            db.update("INSERT INTO dataset_version(id,content_hash) VALUES (?,?)",dataset,"0".repeat(64));
            db.update("INSERT INTO dataset_feed VALUES (?,'tub',?)",dataset,version);
            db.update("INSERT INTO routing_build(id,operation_id,dataset_id,state,artifact) VALUES (?,?,?,'PUBLISHED','fixture')",build,original,dataset);
            db.update("INSERT INTO publication(dataset_id,build_id) VALUES (?,?)",dataset,build);db.update("UPDATE publication_head SET publication_id=1");
            String unchanged=proposal(db,"tub","APPROVED",1L,null);
            db.update("UPDATE feed_version SET semantic_hash=(SELECT h FROM (SELECT semantic_hash h FROM feed_version WHERE id=?) source) WHERE id=?",version,version(db,unchanged));
            assertThat(batches.next(0)).isEmpty();
            assertThat(db.queryForObject("SELECT state FROM import_operation WHERE id=?",String.class,unchanged)).isEqualTo("UNCHANGED");
            assertThat(db.queryForObject("SELECT COUNT(*) FROM routing_build",Integer.class)).isEqualTo(1);
            // CP was absent at its base and remains absent after the independent TUB publication.
            String older=proposal(db,"cp","APPROVED",null,null),newer=proposal(db,"cp","APPROVED",null,null);
            db.update("UPDATE update_proposal SET decided_at=TIMESTAMPADD(SECOND,-10,CURRENT_TIMESTAMP(6)) WHERE operation_id=?",older);
            var next=batches.next(0);
            assertThat(db.queryForList("SELECT feed_id FROM dataset_feed WHERE dataset_id=?",String.class,next.get("dataset_id"))).containsExactlyInAnyOrder("tub","cp");
            assertThat(db.queryForObject("SELECT superseded_by FROM import_operation WHERE id=?",String.class,older)).isEqualTo(newer);
            assertThat(db.queryForObject("SELECT publication_id FROM publication_head",Long.class)).isEqualTo(1L);
        }
    }
    private static String version(JdbcTemplate db,String operation) {
        return db.queryForObject("SELECT feed_version FROM import_operation WHERE id=?",String.class,operation);
    }
    private static String proposal(JdbcTemplate db,String feed,String state,Long base,String profile) {
        String version=UUID.randomUUID().toString(),operation=UUID.randomUUID().toString();
        String source=db.queryForObject("SELECT id FROM feed_source WHERE feed_id=? ORDER BY priority LIMIT 1",String.class,feed);
        db.update("INSERT INTO feed_version(id,feed_id,source_id,semantic_hash,status,preparation_profile,validation_profile) VALUES (?,?,?,?,'VALIDATED',?,?)",version,feed,source,CanonicalGtfs.hash(version.getBytes()),profile==null?CanonicalGtfs.CANONICAL_PREPARATION_PROFILE:profile,CanonicalValidator.VALIDATION_PROFILE);
        new CanonicalGtfs(db).replace(version,"pentago_source_asset",List.of(Map.of("source_id","osm","sha256","a".repeat(64),"profile","provided-osm-v1","bounds","-9,40,-7,43")));
        db.update("INSERT INTO import_operation(id,feed_id,feed_version,base_publication,state,requested_by,deadline) VALUES (?,?,?,?,?,'fixture-gestor',TIMESTAMPADD(HOUR,1,CURRENT_TIMESTAMP))",operation,feed,version,base,state);
        db.update("INSERT INTO update_proposal(operation_id,base_publication,state,decision_by,decision_reason,decided_at) VALUES (?,?,?,'fixture-gestor','Ensaio isolado',CURRENT_TIMESTAMP(6))",operation,base,state);
        return operation;
    }
}
