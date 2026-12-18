package pt.uminho.pentago.ingestion;

import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import pt.uminho.pentago.ingestion.messaging.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ProgrammedContractsTest {
    @TempDir Path temp;

    @Test void serializedEnvelopeUsesTheAcademicNamesAndVersionFour() {
        var db=mock(JdbcTemplate.class);
        doAnswer(call->{
            var values=(Object[])call.getRawArguments()[1];
            var message=new tools.jackson.databind.ObjectMapper().readValue(values[3].toString(),Map.class);
            assertThat(message.keySet()).containsExactlyInAnyOrder("id_mensagem","tipo","versao_esquema",
                "id_conjunto_dados","id_lote","id_correlacao","produtor","emitido_em","id_pedido","origem");
            assertThat(message).containsEntry("versao_esquema",4).containsEntry("tipo","PEDIDO");
            assertThat(message.get("id_correlacao")).isEqualTo(message.get("id_lote"));
            UUID.fromString(message.get("id_mensagem").toString());
            java.time.Instant.parse(message.get("emitido_em").toString());
            return 1;
        }).when(db).update(anyString(),any(Object[].class));
        new Outbox(db).enqueue("pedidos",UUID.randomUUID().toString(),"tub","PEDIDO",Map.of("id_pedido","request","origem","Gestor"));
        verify(db).update(anyString(),any(Object[].class));
    }

    @Test void unreadableInputStillProducesTheCompleteRejectionContract() {
        var db=mock(JdbcTemplate.class);
        doAnswer(call->{
            var values=(Object[])call.getRawArguments()[1];
            var message=new tools.jackson.databind.ObjectMapper().readValue(values[3].toString(),Map.class);
            assertThat(message).containsEntry("tipo","ERRO_PROCESSAMENTO").containsEntry("codigo","ERRO_INTERNO")
                .containsEntry("tentativas",4).containsEntry("mensagem_original","not-json");
            assertThat(message).containsKeys("id_mensagem_original","componente","topico_original","descricao");
            assertThat(message.get("id_mensagem_original")).isNull();
            assertThat(message).doesNotContainKeys("protocolo");
            return 1;
        }).when(db).update(startsWith("INSERT INTO pipeline_outbox"),any(Object[].class));
        var pipeline=new ProgrammedPipeline(db,mock(org.springframework.transaction.support.TransactionTemplate.class),
            mock(org.apache.camel.ProducerTemplate.class),temp);
        pipeline.rejectMalformed("not-json",new IllegalArgumentException("fixture"),"input-topic","verificar-dados");
        verify(db).update(startsWith("INSERT INTO pipeline_outbox"),any(Object[].class));
    }

    @Test void cleanupReceiptsRecognizeBothNewAndPendingOldV4Manifests() {
        var db=mock(JdbcTemplate.class);var retention=new TransportRetention(db,temp,86400,777600,3600,604800);
        for(String stage:java.util.List.of("comparar-dados","verificar-dados")) {
            String type=stage.equals("comparar-dados")?ArtifactChannel.RECEIVED:ArtifactChannel.DIFFERENCES;
            for(boolean legacy:java.util.List.of(false,true)) {
                var fields=new java.util.LinkedHashMap<String,Object>();
                fields.put("tipo",legacy?ArtifactChannel.END:type);fields.put("versao_esquema",4);
                fields.put("id_lote",UUID.randomUUID().toString());fields.put("id_mensagem",UUID.randomUUID().toString());
                fields.put("id_conjunto_dados","tub");fields.put("sha256","a".repeat(64));
                if(!legacy)fields.put("tipo_transporte",ArtifactChannel.END);
                retention.acknowledged(stage,PipelineMessage.from(fields));
                verify(db).update(startsWith("INSERT IGNORE INTO transfer_receipt"),any(),eq(fields.get("id_lote")),
                    eq(fields.get("sha256")),eq(fields.get("id_mensagem")),eq(stage),eq(fields.get("id_mensagem")));
                clearInvocations(db);
                fields.put("tipo",type);fields.put("tipo_transporte",ArtifactChannel.BLOCK);
                retention.acknowledged(stage,PipelineMessage.from(fields));verifyNoInteractions(db);
            }
        }
    }
}
