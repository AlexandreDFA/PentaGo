package pt.uminho.pentago.ingestion.messaging;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/** Technical transport lifecycle only; never deletes originals or business audit records. */
public final class TransportRetention {
    private final JdbcTemplate db;
    private final Path artifacts;
    private final long abandonedSeconds, inboxSeconds, outboxSeconds;

    public TransportRetention(JdbcTemplate db, Path artifacts, long abandonedSeconds,
                              long inboxSeconds, long outboxSeconds, long kafkaSeconds) {
        if (abandonedSeconds < 3600 || kafkaSeconds < 3600 || inboxSeconds < kafkaSeconds + 86400
                || outboxSeconds < 60) throw new IllegalArgumentException("Retenção P7 incompatível com a janela de recuperação Kafka");
        this.db=db; this.artifacts=artifacts; this.abandonedSeconds=abandonedSeconds;
        this.inboxSeconds=inboxSeconds; this.outboxSeconds=outboxSeconds;
    }

    /** Called only after Kafka manual commit, and only for a durably completed input. */
    public void acknowledged(String stage, PipelineMessage message) {
        String receiver=switch(stage) {
            case "comparar-dados" -> "comparison";
            case "verificar-dados" -> "verification";
            default -> null;
        };
        if(receiver==null)return;
        String expected=stage.equals("comparar-dados")?ArtifactChannel.RECEIVED:ArtifactChannel.DIFFERENCES;
        if (!ArtifactChannel.END.equals(ArtifactChannel.transportType(message,expected))) return;
        db.update("INSERT IGNORE INTO transfer_receipt(receiver,operation_id,artifact_hash,message_id) "
            +"SELECT ?,?,?,? WHERE EXISTS(SELECT 1 FROM pipeline_inbox WHERE consumer=? AND message_id=?)",
            receiver,message.operationId(),message.string("sha256"),message.id(),stage,message.id());
    }

    public void clean() throws IOException {
        // A durable inbox proves completion; the receipt proves Kafka commit.
        // Pending output blocks/manifests prevent cleanup even after input commit.
        for(var receipt:db.queryForList("SELECT r.* FROM transfer_receipt r WHERE r.cleaned_at IS NULL "
                +"AND NOT EXISTS(SELECT 1 FROM pipeline_outbox o WHERE o.message_key=r.operation_id AND o.sent=FALSE) LIMIT 100")) {
            String receiver=receipt.get("receiver").toString(),operation=receipt.get("operation_id").toString();
            clearBlocks(receiver,operation);
            clearFiles(receiver,operation);
            db.update("UPDATE transfer_receipt SET cleaned_at=CURRENT_TIMESTAMP(6) WHERE receiver=? AND operation_id=? AND artifact_hash=?",
                receiver,operation,receipt.get("artifact_hash"));
        }
        // Abandonment is explicit: runtime has failed/finished the operation and
        // a full retention grace period has passed. Active filters are excluded.
        for(String operation:db.queryForList("SELECT id FROM import_operation o WHERE "
                +"state NOT IN ('REQUESTED','RECEIVED','VALIDATING') AND deadline<TIMESTAMPADD(SECOND,-?,CURRENT_TIMESTAMP(6)) "
                +"AND NOT EXISTS(SELECT 1 FROM pipeline_outbox b WHERE b.message_key=o.id AND b.sent=FALSE) "
                +"AND (EXISTS(SELECT 1 FROM comparison_transfer_block c WHERE c.operation_id=o.id) "
                +"OR EXISTS(SELECT 1 FROM verification_transfer_block v WHERE v.operation_id=o.id)) LIMIT 100",String.class,abandonedSeconds)) {
            for(String receiver:java.util.List.of("comparison","verification")) {
                clearBlocks(receiver,operation); clearFiles(receiver,operation);
            }
        }
        // Filesystem sweep also handles a crash after block deletion, before file
        // deletion/receipt update, and partial assemblies with no remaining blocks.
        for(String receiver:java.util.List.of("comparison","verification")) {
            Path root=artifacts.resolve("transport").resolve(receiver);
            if(!Files.isDirectory(root)||Files.isSymbolicLink(root))continue;
            try(var directories=Files.list(root)) {
                for(Path directory:directories.toList()) {
                    String operation=directory.getFileName().toString();
                    try{UUID.fromString(operation);}catch(IllegalArgumentException ignored){continue;}
                    if(Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM import_operation o WHERE id=? "
                            +"AND state NOT IN ('REQUESTED','RECEIVED','VALIDATING') AND deadline<TIMESTAMPADD(SECOND,-?,CURRENT_TIMESTAMP(6)) "
                            +"AND NOT EXISTS(SELECT 1 FROM pipeline_outbox b WHERE b.message_key=o.id AND b.sent=FALSE))",Boolean.class,operation,abandonedSeconds)))
                        clearFiles(receiver,operation);
                }
            }
        }
        // Only confirmed sends, with bounded batches. Inbox lasts longer than
        // Kafka retention + one day; unfinished operations retain dedup markers.
        db.update("DELETE FROM pipeline_outbox WHERE sent=TRUE AND created_at<TIMESTAMPADD(SECOND,-?,CURRENT_TIMESTAMP(6)) LIMIT 5000",outboxSeconds);
        db.update("DELETE FROM pipeline_inbox WHERE processed_at<TIMESTAMPADD(SECOND,-?,CURRENT_TIMESTAMP(6)) "
            +"AND operation_id IN (SELECT id FROM import_operation WHERE state NOT IN ('REQUESTED','RECEIVED','VALIDATING')) "
            +"AND NOT EXISTS(SELECT 1 FROM pipeline_outbox o WHERE o.message_key=pipeline_inbox.operation_id AND o.sent=FALSE) LIMIT 5000",inboxSeconds);
        db.update("DELETE FROM transfer_receipt WHERE cleaned_at IS NOT NULL AND acknowledged_at<TIMESTAMPADD(SECOND,-?,CURRENT_TIMESTAMP(6)) LIMIT 5000",inboxSeconds);
    }

    private void clearBlocks(String receiver,String operation) {
        String table=switch(receiver) {
            case "comparison" -> "comparison_transfer_block";
            case "verification" -> "verification_transfer_block";
            default -> throw new IllegalArgumentException("Destinatário inválido");
        };
        while(db.update("DELETE FROM "+table+" WHERE operation_id=? LIMIT 5000",operation)==5000) { /* bounded SQL batches */ }
    }

    private void clearFiles(String receiver,String operation) throws IOException {
        UUID.fromString(operation);
        Path directory=artifacts.resolve("transport").resolve(receiver).resolve(operation);
        if(!Files.exists(directory))return;
        if(Files.isSymbolicLink(directory))throw new IOException("Diretório de transporte não pode ser symlink");
        try(var files=Files.walk(directory)) {
            for(Path file:files.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(file);
        }
    }
}
