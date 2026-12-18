package pt.uminho.pentago.ingestion.messaging;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import pt.uminho.pentago.ingestion.canonical.CanonicalGtfs;

/** Bounded binary blocks over Kafka. Each receiver owns its durable block store. */
public final class ArtifactChannel {
    public static final String RECEIVED = "LOTE_RECEBIDO";
    public static final String DIFFERENCES = "CONJUNTO_DIFERENCAS";
    public static final String BLOCK = "BLOCO_ARTEFACTO";
    public static final String END = "ARTEFACTO_COMPLETO";
    private static final long MAX_BYTES = 1024L * 1024 * 1024;
    private final JdbcTemplate db;
    private final Outbox outbox;
    private final int blockBytes;

    public ArtifactChannel(JdbcTemplate db, Outbox outbox, int blockBytes) {
        if (blockBytes < 1024 || blockBytes > 262144) throw new IllegalArgumentException("Bloco Kafka: 1024..262144 bytes");
        this.db = db; this.outbox = outbox; this.blockBytes = blockBytes;
    }

    public void send(String topic, PipelineMessage input, Path file, Map<String, Object> metadata) throws IOException {
        String type = switch (topic) {
            case "recebidos" -> RECEIVED;
            case "diferencas" -> DIFFERENCES;
            default -> throw new IllegalArgumentException("Canal de artefacto desconhecido");
        };
        long size = Files.size(file);
        if (size < 1 || size > MAX_BYTES) throw new IllegalArgumentException("Tamanho do artefacto inválido");
        String hash = CanonicalGtfs.fileHash(file);
        int index = 0;
        try (InputStream stream = Files.newInputStream(file)) {
            byte[] bytes;
            while ((bytes = stream.readNBytes(blockBytes)).length > 0) {
                outbox.enqueue(topic, input.operationId(), input.feed(), type, Map.of(
                    "tipo_transporte", BLOCK, "sha256", hash, "indice", index++,
                    "dados", Base64.getEncoder().encodeToString(bytes)));
            }
        }
        var end = new LinkedHashMap<String, Object>(metadata);
        end.put("tipo_transporte", END);
        end.put("sha256", hash); end.put("blocos", index); end.put("bytes", size);
        outbox.enqueue(topic, input.operationId(), input.feed(), type, end);
    }

    /** Read pending v4 messages with their previous transport-only type, without accepting v3. */
    public static String transportType(PipelineMessage message, String expectedType) {
        message.requireV4();
        String type = message.type();
        if (expectedType.equals(type)) {
            String transport = message.string("tipo_transporte");
            if (BLOCK.equals(transport) || END.equals(transport)) return transport;
        } else if (message.get("tipo_transporte") == null && (BLOCK.equals(type) || END.equals(type))) {
            return type;
        }
        throw new IllegalArgumentException("Tipo de mensagem ou transporte incompatível com " + expectedType);
    }

    /** A redelivery must contain the same bytes, not merely the same block number. */
    public void receive(String receiver, PipelineMessage message) {
        String table = table(receiver), hash = hash(message);
        long index = requiredNumber(message, "indice");
        if (index > MAX_BYTES / 1024) throw new IllegalArgumentException("Índice de bloco excessivo");
        String encoded = message.string("dados");
        if (encoded == null || encoded.length() > 349528) throw new IllegalArgumentException("Bloco Kafka excessivo");
        byte[] bytes = Base64.getDecoder().decode(encoded);
        if (bytes.length == 0 || bytes.length > 262144) throw new IllegalArgumentException("Bloco vazio ou excessivo");
        db.update("INSERT IGNORE INTO " + table + "(operation_id,artifact_hash,block_index,payload) VALUES (?,?,?,?)",
            message.operationId(), hash, index, bytes);
        byte[] stored = db.queryForObject("SELECT payload FROM " + table
            + " WHERE operation_id=? AND artifact_hash=? AND block_index=?", byte[].class, message.operationId(), hash, index);
        if (!java.util.Arrays.equals(bytes, stored)) throw new IllegalArgumentException("Bloco repetido com conteúdo divergente");
    }

    public Path assemble(String receiver, PipelineMessage message, Path artifacts) throws IOException {
        String table = table(receiver), hash = hash(message);
        long count = requiredNumber(message, "blocos"), size = requiredNumber(message, "bytes");
        if (count < 1 || count > MAX_BYTES / 1024 || size < 1 || size > MAX_BYTES)
            throw new IllegalArgumentException("Manifesto de artefacto inválido");
        Path directory = artifacts.resolve("transport").resolve(receiver).resolve(message.operationId());
        Files.createDirectories(directory);
        Path target = directory.resolve(hash + ".zip"), partial = Files.createTempFile(directory, "receive-", ".part");
        try {
            long[] sequence = {0}, received = {0};
            try (var output = Files.newOutputStream(partial)) {
                while (true) {
                    // Bound memory independently of JDBC driver's cursor settings.
                    var page=db.queryForList("SELECT block_index,payload FROM "+table
                        +" WHERE operation_id=? AND artifact_hash=? AND block_index>=? ORDER BY block_index LIMIT 16",
                        message.operationId(),hash,sequence[0]);
                    if(page.isEmpty())break;
                    for(var row:page) {
                        if (((Number)row.get("block_index")).longValue() != sequence[0]++) throw new IllegalArgumentException("Bloco em falta ou fora de sequência");
                        byte[] bytes = (byte[])row.get("payload"); received[0] += bytes.length;
                        if (received[0] > size || sequence[0] > count) throw new IllegalArgumentException("Artefacto excede o manifesto");
                        output.write(bytes);
                    }
                }
            }
            if (sequence[0] != count || received[0] != size || !CanonicalGtfs.fileHash(partial).equals(hash))
                throw new IllegalArgumentException("Artefacto incompleto ou checksum divergente");
            Files.move(partial, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            return target;
        } finally { Files.deleteIfExists(partial); }
    }

    public static long requiredNumber(PipelineMessage message, String field) {
        Object value = message.get(field);
        if (!(value instanceof Number number) || number.longValue() < 0 || number.doubleValue() != number.longValue())
            throw new IllegalArgumentException("Campo numérico inválido: " + field);
        return number.longValue();
    }

    private static String hash(PipelineMessage message) {
        String value = message.string("sha256");
        if (value == null || !value.matches("[a-f0-9]{64}")) throw new IllegalArgumentException("SHA-256 inválido");
        // IDs also become local directory names; do not trust a Kafka payload path.
        java.util.UUID.fromString(message.operationId());
        return value;
    }

    private static String table(String receiver) {
        return switch (receiver) {
            case "comparison" -> "comparison_transfer_block";
            case "verification" -> "verification_transfer_block";
            default -> throw new IllegalArgumentException("Destinatário de artefacto inválido");
        };
    }
}
