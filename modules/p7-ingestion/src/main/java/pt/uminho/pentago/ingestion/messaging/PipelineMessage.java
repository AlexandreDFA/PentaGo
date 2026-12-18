package pt.uminho.pentago.ingestion.messaging;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Typed view over the academic envelope carried between Camel/Kafka filters. */
public final class PipelineMessage {
    private static final List<String> ENVELOPE_KEYS = List.of(
        "id_mensagem", "id_lote", "id_conjunto_dados", "id_correlacao",
        "tipo", "versao_esquema", "produtor", "emitido_em");

    private final Map<String, Object> fields;

    private PipelineMessage(Map<String, Object> fields) {
        this.fields = fields;
    }

    public static PipelineMessage from(Map<String, Object> fields) {
        return new PipelineMessage(Objects.requireNonNull(fields, "fields"));
    }

    public Object get(String key) {
        return fields.get(key);
    }

    public String string(String key) {
        Object value = fields.get(key);
        return value == null ? null : value.toString();
    }

    public String id() {
        return string("id_mensagem");
    }

    public String operationId() {
        return string("id_lote");
    }

    public String feed() {
        return string("id_conjunto_dados");
    }

    public String type() {
        return string("tipo");
    }

    public void requireV4() {
        Object version = fields.get("versao_esquema");
        if (!(version instanceof Number number) || number.doubleValue() != 4)
            throw new IllegalArgumentException("ESQUEMA_NAO_SUPORTADO: apenas P7 v4");
        if (id() == null || id().isBlank() || feed() == null || feed().isBlank())
            throw new IllegalArgumentException("Envelope P7 incompleto");
        java.util.UUID.fromString(operationId());
    }

    public int schemaVersion() {
        Object value = fields.get("versao_esquema");
        return value instanceof Number number ? number.intValue() : -1;
    }

    /** Business fields without the transport envelope, preserving insertion order. */
    public Map<String, Object> content() {
        var result = new LinkedHashMap<>(fields);
        for (String key : ENVELOPE_KEYS) result.remove(key);
        result.remove("protocolo"); // Redundant legacy copy of versao_esquema; still readable on input.
        return result;
    }

    /** Forward only the business context required by the next filter. */
    public Map<String, Object> selectContent(String... keys) {
        var result = new LinkedHashMap<String,Object>();
        for (String key : keys) if (fields.get(key) != null) result.put(key, fields.get(key));
        return result;
    }

    /** Older v4 messages omitted this flag; their authoritative total remains sufficient. */
    public boolean unchanged(long total) {
        if (fields.containsKey("sem_alteracoes") &&
                (!(fields.get("sem_alteracoes") instanceof Boolean flag) || flag != (total == 0)))
            throw new IllegalArgumentException("sem_alteracoes incompatível com total_registos");
        return total == 0;
    }
}
