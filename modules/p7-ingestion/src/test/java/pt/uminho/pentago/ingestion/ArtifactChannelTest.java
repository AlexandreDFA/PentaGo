package pt.uminho.pentago.ingestion;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import pt.uminho.pentago.ingestion.messaging.ArtifactChannel;
import pt.uminho.pentago.ingestion.messaging.Outbox;
import pt.uminho.pentago.ingestion.messaging.PipelineMessage;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ArtifactChannelTest {
    @TempDir Path temp;
    private PipelineMessage message(String type, String transport, Number version) {
        var fields=new LinkedHashMap<String,Object>();
        fields.put("id_mensagem",UUID.randomUUID().toString());
        fields.put("id_lote",UUID.randomUUID().toString());fields.put("id_conjunto_dados","tub");
        fields.put("versao_esquema",version);fields.put("tipo",type);
        if(transport!=null)fields.put("tipo_transporte",transport);
        return PipelineMessage.from(fields);
    }

    @Test void academicTypesCarryEveryByteAndDistinguishTheClosingManifest() throws Exception {
        byte[] bytes=new byte[2500];new java.util.Random(7).nextBytes(bytes);
        Path file=temp.resolve("fixture.zip");Files.write(file,bytes);
        for(var expected:Map.of("recebidos",ArtifactChannel.RECEIVED,"diferencas",ArtifactChannel.DIFFERENCES).entrySet()) {
            var outbox=mock(Outbox.class);var sent=new ArrayList<Map<String,?>>();
            doAnswer(call->{
                assertThat(call.<String>getArgument(0)).isEqualTo(expected.getKey());
                assertThat(call.<String>getArgument(3)).isEqualTo(expected.getValue());
                sent.add(call.getArgument(4));return null;
            }).when(outbox).enqueue(anyString(),anyString(),anyString(),anyString(),anyMap());
            new ArtifactChannel(mock(JdbcTemplate.class),outbox,1024).send(expected.getKey(),
                message("PEDIDO",null,4),file,Map.of("total_registos",12));
            assertThat(sent).hasSize(4);
            var reconstructed=new java.io.ByteArrayOutputStream();
            for(int i=0;i<3;i++) {
                var block=sent.get(i);
                assertThat(block.get("tipo_transporte")).isEqualTo(ArtifactChannel.BLOCK);
                assertThat(block.get("indice")).isEqualTo(i);
                reconstructed.write(Base64.getDecoder().decode(block.get("dados").toString()));
            }
            assertThat(reconstructed.toByteArray()).isEqualTo(bytes);
            var end=sent.getLast();
            assertThat(end.get("tipo_transporte")).isEqualTo(ArtifactChannel.END);
            assertThat(end.get("blocos")).isEqualTo(3);assertThat(end.get("bytes")).isEqualTo(2500L);
            assertThat(end.get("total_registos")).isEqualTo(12);
            assertThat(sent).allSatisfy(part->assertThat(part.get("sha256")).isEqualTo(end.get("sha256")));
        }
    }

    @Test void pendingV4MessagesRemainReadableAlongsideAcademicNames() {
        for(String expected:List.of(ArtifactChannel.RECEIVED,ArtifactChannel.DIFFERENCES))
            for(String transport:List.of(ArtifactChannel.BLOCK,ArtifactChannel.END)) {
                assertThat(ArtifactChannel.transportType(message(expected,transport,4),expected)).isEqualTo(transport);
                assertThat(ArtifactChannel.transportType(message(transport,null,4),expected)).isEqualTo(transport);
            }
    }

    @Test void wrongStageMissingTransportAndOldSchemasCannotBypassTheContract() {
        for(var invalid:List.of(
            message(ArtifactChannel.DIFFERENCES,ArtifactChannel.END,4),
            message(ArtifactChannel.RECEIVED,null,4),message(ArtifactChannel.RECEIVED,"OUTRO",4),
            message(ArtifactChannel.END,ArtifactChannel.BLOCK,4),
            message(ArtifactChannel.RECEIVED,ArtifactChannel.END,3),message(ArtifactChannel.BLOCK,null,3)))
            assertThatThrownBy(()->ArtifactChannel.transportType(invalid,ArtifactChannel.RECEIVED))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
