package pt.uminho.pentago.ingestion.validation;

import java.nio.file.Path;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import pt.uminho.pentago.ingestion.canonical.CanonicalGtfs;
import pt.uminho.pentago.ingestion.canonical.GtfsFormatException;
import pt.uminho.pentago.ingestion.messaging.Outbox;
import pt.uminho.pentago.ingestion.messaging.PipelineMessage;
import pt.uminho.pentago.ingestion.support.Errors;

/**
 * F3 — verifies the complete candidate. Validation is expensive I/O and runs
 * outside JDBC transactions; the inbox marker is only committed after the
 * report and the control message are durable.
 */
public final class CandidateVerifier {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final CanonicalValidator validator;
    private final ValidationExecutor validationExecutor;
    private final Outbox outbox;

    public CandidateVerifier(JdbcTemplate db, TransactionTemplate tx, CanonicalValidator validator, ValidationExecutor validationExecutor,
                             Outbox outbox) {
        this.db = db;
        this.tx = tx;
        this.validator = validator;
        this.validationExecutor = validationExecutor;
        this.outbox = outbox;
    }

    public void verify(PipelineMessage message) {
        message.requireV4();
        String operation = message.operationId();
        var findings = new ValidationIssues(db, true);
        Path archive = Path.of(message.string("ref_candidato"));
        // This path is assigned by the receiver after block/size/hash verification.
        try {
            if (!CanonicalGtfs.fileHash(archive).equals(message.string("sha256")))
                throw new IllegalArgumentException("Checksum do candidato divergente");
            db.update("DELETE FROM candidate_validation_issue WHERE operation_id=?", operation);
            db.update("DELETE FROM candidate_validation_report WHERE operation_id=?", operation);
            db.update("DELETE FROM candidate_preparation_audit WHERE operation_id=?", operation);
            if (Boolean.TRUE.equals(message.get("original_invalido"))) {
                findings.insert(operation,"dataset","ERROR","GTFS_INVALID","Original não carregável; candidato bloqueado.","PREPARED",true);
            } else if (!Boolean.TRUE.equals(message.get("equivalente"))) {
                Path report = validationExecutor.validate(operation,"PREPARED",archive);
                validator.persist(db,operation,validator.parse(report,"PREPARED"),true);
                new FareExtensionValidator(db).validateArchive(operation,archive);
            }
        } catch (GtfsFormatException error) {
            findings.insert(operation,"dataset","ERROR","GTFS_INVALID",Errors.brief(error),"PREPARED",true);
        } catch (RuntimeException error) { throw error; }
        catch (Exception error) { throw new IllegalStateException("Falha na validação do candidato recebido por Kafka",error); }
        var result = message.selectContent("id_conjunto","versao_base","total_registos","inserir","modificar","eliminar",
            "versao_map","publicacao_base","checksum_sha256","semantic_hash","perfil_validacao","perfil_preparacao");
        long total = pt.uminho.pentago.ingestion.messaging.ArtifactChannel.requiredNumber(message,"total_registos");
        result.put("sem_alteracoes",message.unchanged(total));
        long preparation = pt.uminho.pentago.ingestion.messaging.ArtifactChannel.requiredNumber(message,"bloqueios_preparacao");
        result.put("n_criticos",Math.addExact(preparation,findings.blockingCount(operation)));
        tx.executeWithoutResult(status -> {
            if (db.update("INSERT IGNORE INTO pipeline_inbox(consumer,message_id,operation_id) VALUES ('verificar-dados',?,?)",message.id(),operation) == 1)
                outbox.enqueue("verificados",operation,message.feed(),"VERIFICACAO_CONCLUIDA",result);
        });
    }
}
