package pt.uminho.pentago.foundation;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.mysql.MySQLContainer;
import pt.uminho.pentago.ingestion.canonical.CanonicalGtfs;
import pt.uminho.pentago.ingestion.messaging.ArtifactChannel;
import pt.uminho.pentago.ingestion.messaging.Outbox;
import pt.uminho.pentago.ingestion.messaging.PipelineMessage;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;

class ArtifactChannelIT {
    @TempDir Path temp;
    @Test void resumesChecksummedBlocksAndRefusesIncompleteOrConflictingInput() throws Exception {
        try(var mysql=new MySQLContainer("mysql@sha256:32e5836cf9530d670b55a27114f647c7d6bca27efacb87b47f83b41e7362c378").withDatabaseName("mobility")) {
            mysql.start();
            Flyway.configure().dataSource(mysql.getJdbcUrl(),mysql.getUsername(),mysql.getPassword()).locations("classpath:db/migration/mobility").table("flyway_mobility_history").load().migrate();
            var db=new JdbcTemplate(new DriverManagerDataSource(mysql.getJdbcUrl(),mysql.getUsername(),mysql.getPassword()));
            byte[] data=new byte[4097];new java.util.Random(7).nextBytes(data);
            Path original=temp.resolve("original.zip");Files.write(original,data);
            var input=PipelineMessage.from(Map.of("id_lote",UUID.randomUUID().toString(),"id_conjunto_dados","tub"));
            var channel=new ArtifactChannel(db,new Outbox(db),1024);
            channel.send("recebidos",input,original,Map.of());
            var packets=new ArrayList<PipelineMessage>();var json=new ObjectMapper();
            for(String payload:db.queryForList("SELECT payload FROM pipeline_outbox ORDER BY sequence_id",String.class))
                packets.add(PipelineMessage.from(json.readValue(payload,new TypeReference<Map<String,Object>>(){})));
            var end=packets.removeLast();
            channel.receive("comparison",packets.getFirst());
            assertThatThrownBy(()->channel.assemble("comparison",end,temp)).isInstanceOf(IllegalArgumentException.class);
            for(var packet:packets)channel.receive("comparison",packet);
            // New receiver object reads only its durable blocks, as after restart.
            var resumed=new ArtifactChannel(db,new Outbox(db),1024);
            Path received=resumed.assemble("comparison",end,temp);
            assertThat(Files.readAllBytes(received)).isEqualTo(data);
            var conflict=new LinkedHashMap<String,Object>(packets.getFirst().content());
            conflict.put("id_lote",input.operationId());conflict.put("dados",java.util.Base64.getEncoder().encodeToString(new byte[1024]));
            assertThatThrownBy(()->resumed.receive("comparison",PipelineMessage.from(conflict))).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("divergente");
            var wrongSize=new LinkedHashMap<String,Object>(end.content());wrongSize.put("id_lote",input.operationId());wrongSize.put("bytes",data.length+1);
            assertThatThrownBy(()->resumed.assemble("comparison",PipelineMessage.from(wrongSize),temp)).isInstanceOf(IllegalArgumentException.class);
            assertThat(CanonicalGtfs.fileHash(received)).isEqualTo(CanonicalGtfs.fileHash(original));
            assertThat(db.queryForObject("SELECT COUNT(*) FROM comparison_transfer_block",Integer.class)).isEqualTo(packets.size());

            var retention=new pt.uminho.pentago.ingestion.messaging.TransportRetention(db,temp,86400,777600,3600,604800);
            retention.acknowledged("comparar-dados",end); // A commit without durable completion cannot clean.
            retention.clean();
            assertThat(Files.exists(received)).isTrue();
            assertThat(db.queryForObject("SELECT COUNT(*) FROM transfer_receipt",Integer.class)).isZero();
            db.update("INSERT INTO pipeline_inbox(consumer,message_id,operation_id) VALUES ('comparar-dados',?,?)",end.id(),end.operationId());
            retention.acknowledged("comparar-dados",end);
            retention.clean(); // Output still unsent: recovery data must remain.
            assertThat(db.queryForObject("SELECT COUNT(*) FROM comparison_transfer_block",Integer.class)).isEqualTo(packets.size());
            db.update("UPDATE pipeline_outbox SET sent=TRUE");
            retention.clean();
            assertThat(db.queryForObject("SELECT COUNT(*) FROM comparison_transfer_block",Integer.class)).isZero();
            assertThat(Files.exists(received)).isFalse();
            assertThat(Files.readAllBytes(original)).isEqualTo(data);
            assertThat(db.queryForObject("SELECT COUNT(*) FROM pipeline_inbox",Integer.class)).isOne();
            // Repeat/restart after cleanup is safe; the dedup marker remains.
            new pt.uminho.pentago.ingestion.messaging.TransportRetention(db,temp,86400,777600,3600,604800).clean();
            assertThat(db.queryForObject("SELECT COUNT(*) FROM pipeline_inbox",Integer.class)).isOne();

            // Even expired dedup markers survive while any output is unsent.
            db.update("INSERT INTO import_operation(id,feed_id,state,requested_by,deadline) VALUES (?,'tub','PENDING','fixture',TIMESTAMPADD(HOUR,1,CURRENT_TIMESTAMP))",end.operationId());
            db.update("UPDATE pipeline_inbox SET processed_at=TIMESTAMPADD(DAY,-10,CURRENT_TIMESTAMP)");
            db.update("UPDATE pipeline_outbox SET created_at=TIMESTAMPADD(DAY,-10,CURRENT_TIMESTAMP)");
            db.update("UPDATE pipeline_outbox SET sent=FALSE WHERE id=?",packets.getFirst().id());
            retention.clean();
            assertThat(db.queryForObject("SELECT COUNT(*) FROM pipeline_inbox",Integer.class)).isOne();
            assertThat(db.queryForObject("SELECT COUNT(*) FROM pipeline_outbox WHERE sent=FALSE",Integer.class)).isOne();
            db.update("UPDATE pipeline_outbox SET sent=TRUE");
            retention.clean();
            assertThat(db.queryForObject("SELECT COUNT(*) FROM pipeline_inbox",Integer.class)).isZero();
            assertThat(db.queryForObject("SELECT COUNT(*) FROM pipeline_outbox",Integer.class)).isZero();
            assertThatThrownBy(()->new pt.uminho.pentago.ingestion.messaging.TransportRetention(db,temp,86400,604800,3600,604800))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Retenção");

            String abandoned=UUID.randomUUID().toString();
            db.update("INSERT INTO import_operation(id,feed_id,state,requested_by,deadline) VALUES (?,'tub','REQUESTED','fixture',TIMESTAMPADD(DAY,-2,CURRENT_TIMESTAMP))",abandoned);
            var block=new LinkedHashMap<String,Object>(packets.getFirst().content());block.put("id_lote",abandoned);
            channel.receive("verification",PipelineMessage.from(block));
            Path partial=temp.resolve("transport/verification").resolve(abandoned).resolve("receive.part");
            Files.createDirectories(partial.getParent());Files.writeString(partial,"partial");
            retention.clean();
            assertThat(Files.exists(partial)).isTrue(); // Never touch an active operation.
            db.update("UPDATE import_operation SET state='FAILED' WHERE id=?",abandoned);
            retention.clean();
            assertThat(db.queryForObject("SELECT COUNT(*) FROM verification_transfer_block",Integer.class)).isZero();
            assertThat(Files.exists(partial)).isFalse();
            assertThat(Files.exists(original)).isTrue();
        }
    }
}
