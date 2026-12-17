package pt.uminho.pentago.ingestion.messaging;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

/**
 * Durable transactional outbox. It is transport only: business differences are
 * stored in change_record and must survive outbox retention.
 */
public final class Outbox {
    private final PipelineChannels channels;

    private final JdbcTemplate db;
    private final ObjectMapper json = new ObjectMapper();

    public Outbox(JdbcTemplate db) {
        this(db,new PipelineChannels());
    }
    public Outbox(JdbcTemplate db, PipelineChannels channels) {
        this.db = db;
        this.channels = channels;
    }

    public void enqueue(String topic, String operationId, String feed, String type, Map<String, ?> data) {
        db.update("INSERT INTO pipeline_outbox(id,topic,message_key,payload) VALUES (?,?,?,?)",
            envelope(topic, operationId, feed, type, data));
    }

    private Object[] envelope(String topic, String operationId, String feed, String type, Map<String, ?> data) {
        String id = MessageId.next();
        var event = new LinkedHashMap<String, Object>();
        event.putAll(data);
        event.put("id_mensagem", id);
        event.put("id_lote", operationId);
        event.put("id_correlacao", operationId);
        event.put("id_conjunto_dados", feed);
        event.put("tipo", type);
        event.put("versao_esquema", 4);
        event.put("produtor", "p7");
        event.put("emitido_em", Instant.now().toString());
        return new Object[]{id, channels.topic(topic), operationId, json.writeValueAsString(event)};
    }

}
