package pt.uminho.pentago.foundation;

import java.nio.file.*;
import java.util.*;
import org.apache.camel.ProducerTemplate;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.mysql.MySQLContainer;
import pt.uminho.pentago.ingestion.ProgrammedPipeline;
import pt.uminho.pentago.ingestion.canonical.CanonicalGtfs;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;

/** Recovery uses preserved originals and requires a fresh administrative decision. */
class ReprocessRecoveryIT {
    @TempDir Path artifacts;

    @Test void recoversInvalidatedApprovalsWithoutReusingTheDecisionOrBypassingAnotherProposal() throws Exception {
        try(var mysql=new MySQLContainer("mysql@sha256:32e5836cf9530d670b55a27114f647c7d6bca27efacb87b47f83b41e7362c378").withDatabaseName("mobility")) {
            mysql.start();var source=new DriverManagerDataSource(mysql.getJdbcUrl(),mysql.getUsername(),mysql.getPassword());
            var db=new JdbcTemplate(source);
            Flyway.configure().dataSource(source).locations("filesystem:"+Path.of(System.getProperty("pentago.root")).resolve("apps/ingestion/src/main/resources/db/migration/mobility")).load().migrate();
            var pipeline=new ProgrammedPipeline(db,new TransactionTemplate(new DataSourceTransactionManager(source)),mock(ProducerTemplate.class),artifacts);
            var original=artifacts.resolve("original.zip");
            try(var zip=new java.util.zip.ZipOutputStream(Files.newOutputStream(original))){
                zip.putNextEntry(new java.util.zip.ZipEntry("agency.txt"));
                zip.write("agency_id,agency_name,agency_url,agency_timezone\na,Fixture,https://example.invalid,Europe/Lisbon\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                zip.closeEntry();
            }
            String hash=CanonicalGtfs.fileHash(original);
            for(String state:List.of("REPROCESS_REQUIRED","OBSOLETE")) {
                String feed=state.equals("OBSOLETE")?"gmr":"tub",operation=UUID.randomUUID().toString(),version=UUID.randomUUID().toString();
                String sourceId=db.queryForObject("SELECT id FROM feed_source WHERE feed_id=? ORDER BY priority LIMIT 1",String.class,feed);
                db.update("INSERT INTO feed_version(id,feed_id,source_id,raw_hash,artifact,status) VALUES (?,?,?,?,?,'VALIDATED')",version,feed,sourceId,hash,original.toString());
                db.update("INSERT INTO import_operation(id,feed_id,feed_version,state,requested_by,deadline) VALUES (?,?,?,?,'fixture',TIMESTAMPADD(HOUR,1,CURRENT_TIMESTAMP))",operation,feed,version,state);
                db.update("INSERT INTO update_proposal(operation_id,state,decision_by,decision_reason,decided_at) VALUES (?,'APPROVED','original-gestor','Original approval',CURRENT_TIMESTAMP(6))",operation);
                var previous=db.queryForMap("SELECT decision_by,decision_reason,decided_at FROM update_proposal WHERE operation_id=?",operation);
                String next=pipeline.reprocess(operation,"fixture-gestor","Revalidar com perfil atual");
                assertThat(db.queryForObject("SELECT state FROM import_operation WHERE id=?",String.class,next)).isEqualTo("REQUESTED");
                assertThat(db.queryForObject("SELECT state FROM import_operation WHERE id=?",String.class,operation)).isEqualTo("SUPERSEDED");
                assertThat(db.queryForObject("SELECT state FROM update_proposal WHERE operation_id=?",String.class,operation)).isEqualTo("SUPERSEDED");
                assertThat(db.queryForMap("SELECT decision_by,decision_reason,decided_at FROM update_proposal WHERE operation_id=?",operation)).isEqualTo(previous);
                assertThat(db.queryForObject("SELECT COUNT(*) FROM update_proposal WHERE operation_id=?",Integer.class,next)).isZero();
                var snapshot=db.queryForMap("SELECT raw_hash,artifact FROM acquisition_snapshot WHERE version_id=?",UUID.nameUUIDFromBytes(next.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString());
                assertThat(snapshot.get("raw_hash")).isEqualTo(hash);
                assertThat(CanonicalGtfs.fileHash(Path.of(snapshot.get("artifact").toString()))).isEqualTo(hash);
                assertThat(CanonicalGtfs.fileHash(original)).isEqualTo(hash);
                assertThat(db.queryForObject("SELECT COUNT(*) FROM preparation_audit WHERE operation_id=? AND kind='REPROCESSING'",Integer.class,next)).isEqualTo(1);
                // A later operation cannot use an old invalidation to bypass a live proposal.
                db.update("UPDATE import_operation SET state='REPROCESS_REQUIRED' WHERE id=?",operation);
                db.update("UPDATE import_operation SET state='PENDING' WHERE id=?",next);
                db.update("UPDATE feed SET active_operation=NULL WHERE id=?",feed);
                assertThatThrownBy(()->pipeline.reprocess(operation,"fixture-gestor","Não ultrapassar proposta")).hasMessageContaining("Já existe uma proposta");
                assertThatThrownBy(()->pipeline.request(feed,"fixture-gestor")).hasMessageContaining("Já existe uma proposta");
                assertThat(db.queryForObject("SELECT active_operation FROM feed WHERE id=?",String.class,feed)).isNull();
                // Explicit reprocessing remains available for the one pending proposal.
                if(state.equals("OBSOLETE")) {
                    db.update("UPDATE import_operation SET feed_version=? WHERE id=?",version,next);
                    db.update("INSERT INTO update_proposal(operation_id,state) VALUES (?,'PENDING')",next);
                    String replacement=pipeline.reprocess(next,"fixture-gestor","Reprocessar proposta pendente");
                    assertThat(db.queryForObject("SELECT state FROM import_operation WHERE id=?",String.class,replacement)).isEqualTo("REQUESTED");
                    assertThat(db.queryForObject("SELECT state FROM update_proposal WHERE operation_id=?",String.class,next)).isEqualTo("SUPERSEDED");
                }
            }
            assertThat(db.queryForObject("SELECT COUNT(*) FROM publication",Integer.class)).isZero();
            assertThat(db.queryForObject("SELECT COUNT(*) FROM pipeline_outbox",Integer.class)).isEqualTo(3);
        }
    }
}
