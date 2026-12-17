package pt.uminho.pentago.ingestion.comparison;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import pt.uminho.pentago.ingestion.canonical.CanonicalGtfs;
import pt.uminho.pentago.ingestion.canonical.GtfsFormatException;
import pt.uminho.pentago.ingestion.correction.CorrectionOverlay;
import pt.uminho.pentago.ingestion.messaging.PipelineMessage;
import pt.uminho.pentago.ingestion.support.Errors;
import pt.uminho.pentago.ingestion.validation.CanonicalValidator;
import pt.uminho.pentago.ingestion.validation.ValidationExecutor;
import pt.uminho.pentago.ingestion.validation.ValidationIssues;

/**
 * F2 — compares the received snapshot with the published base. Differences are
 * persisted once in change_record for audit. The prepared snapshot and complete
 * comparison metadata travel in bounded Kafka blocks to the independent F3.
 */
public final class ChangeSetBuilder {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ChangeSetBuilder.class);

    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final CanonicalGtfs gtfs;
    private final CanonicalValidator validator;
    private final ValidationExecutor validationExecutor;
    private final ValidationIssues issues;
    private final int pageSize;
    private final pt.uminho.pentago.ingestion.preparation.GeographicPreparation geography;
    private final pt.uminho.pentago.ingestion.messaging.ArtifactChannel channel;

    public ChangeSetBuilder(JdbcTemplate db, TransactionTemplate tx, CanonicalGtfs gtfs,
                            CanonicalValidator validator, ValidationExecutor validationExecutor,
                            ValidationIssues issues, int pageSize,
                            pt.uminho.pentago.ingestion.preparation.GeographicPreparation geography,
                            pt.uminho.pentago.ingestion.messaging.ArtifactChannel channel) {
        this.db = db;
        this.tx = tx;
        this.gtfs = gtfs;
        this.validator = validator;
        this.validationExecutor = validationExecutor;
        this.issues = issues;
        this.pageSize = pageSize;
        this.geography = geography;
        this.channel = channel;
    }

    public void build(PipelineMessage message) {
        String operationId = message.operationId(), feed = message.feed();
        message.requireV4();
        long started = System.nanoTime();
        String version = message.string("versao_map");
        java.util.UUID.fromString(version);
        String selectedBase = message.string("versao_base");
        final String base = selectedBase == null || selectedBase.isBlank() ? null : selectedBase;
        db.update("INSERT IGNORE INTO feed_version(id,feed_id,source_id,raw_hash,artifact,status,validation_profile,preparation_profile,source_revision,source_url) VALUES (?,?,?,?,?,'RECEIVED',?,?,?,?)",
            version, feed, message.string("source_id"), message.string("checksum_sha256"), message.string("ref_original"),
            CanonicalValidator.VALIDATION_PROFILE, CanonicalGtfs.CANONICAL_PREPARATION_PROFILE,
            message.string("revisao_fonte"), message.string("source_url"));
        if (base!=null && db.queryForObject("SELECT COUNT(*) FROM correction_revision WHERE feed_id=? AND state IN ('PROPOSED','APPROVED')",Long.class,feed)==0
            && db.queryForObject("SELECT COUNT(*) FROM preparation_audit WHERE operation_id=? AND kind='REPROCESSING'",Long.class,operationId)==0) {
            // The request captures a published base. Reuse its certified profiles;
            // never read the verifier's private reports to discover its result.
            var certified=db.queryForList("SELECT c.version_id AS certified_version,c.semantic_hash,COALESCE(v.equivalent_to,v.id) AS materialized FROM preparation_certificate c JOIN feed_version v ON v.id=c.version_id WHERE v.feed_id=? AND c.raw_hash=? AND c.validation_profile=? AND c.preparation_profile=? AND v.validation_profile=c.validation_profile AND v.preparation_profile=c.preparation_profile AND c.semantic_hash=(SELECT semantic_hash FROM feed_version WHERE id=?) ORDER BY v.created_at DESC LIMIT 1",
                feed,message.string("checksum_sha256"),CanonicalValidator.VALIDATION_PROFILE,CanonicalGtfs.CANONICAL_PREPARATION_PROFILE,base);
            if(!certified.isEmpty() && matchesGeography(certified.getFirst().get("materialized").toString())) {
                var previous=certified.getFirst();
                tx.executeWithoutResult(status->{
                    db.update("UPDATE feed_version SET equivalent_to=?,semantic_hash=?,status='UNCHANGED' WHERE id=?",previous.get("materialized"),previous.get("semantic_hash"),version);
                    db.update("DELETE FROM change_record WHERE operation_id=?",operationId);
                    db.update("INSERT INTO change_set(operation_id,feed_version,base_version,state,completed_at) VALUES (?,?,?,'READY',CURRENT_TIMESTAMP(6)) ON DUPLICATE KEY UPDATE state='READY',total=0,inserted=0,changed=0,removed=0,completed_at=CURRENT_TIMESTAMP(6)",operationId,version,base);
                    db.update("INSERT INTO preparation_audit(operation_id,kind,details) VALUES (?,'CERTIFIED_REUSE',?) ON DUPLICATE KEY UPDATE details=VALUES(details)",operationId,
                        new tools.jackson.databind.ObjectMapper().writeValueAsString(Map.of("certified_version",previous.get("certified_version"),"materialized_version",previous.get("materialized"),"raw_sha256",message.string("checksum_sha256"),"validation_profile",CanonicalValidator.VALIDATION_PROFILE,"preparation_profile",CanonicalGtfs.CANONICAL_PREPARATION_PROFILE,"geographic_dependencies_verified",geography!=null)));
                });
                sendCandidate(message,previous.get("materialized").toString(),base,new long[4],true);
                log.info("P7 F2 {}: total=0 inserir=0 modificar=0 eliminar=0 em {} ms reutilizacao_certificada=true",feed,(System.nanoTime()-started)/1_000_000);
                return;
            }
        }
        // Recreate staging after a failed attempt; never touch a published/approved version.
        db.update("DELETE FROM canonical_record WHERE version_id=?", version);
        db.update("DELETE FROM preparation_record WHERE operation_id=?", operationId);
        db.update("DELETE FROM preparation_audit WHERE operation_id=? AND kind<>'REPROCESSING'", operationId);
        db.update("DELETE FROM validation_issue WHERE operation_id=?", operationId);
        db.update("DELETE FROM validation_report WHERE operation_id=?", operationId);
        try {
            Path stagingZip = Path.of((String) message.get("ref_staging"));
            Path report = validationExecutor.validate(operationId, "ORIGINAL", stagingZip);
            validator.persist(db, operationId, validator.parse(report, "ORIGINAL"));
            gtfs.load(version, stagingZip);
            new CorrectionOverlay(db).apply(operationId, feed, version);
            try {
                if(geography!=null)geography.prepare(operationId,feed,version);
                new pt.uminho.pentago.ingestion.preparation.PreparedDataset(db,tx).prepare(operationId,version);
            } catch (IllegalArgumentException preparationError) {
                issues.insert(operationId,"dataset","ERROR","PREPARATION_UNSUPPORTED",Errors.brief(preparationError),"PREPARED",true);
            }
            db.update("UPDATE feed_version SET semantic_hash=? WHERE id=?", gtfs.semanticHash(version), version);
        } catch (GtfsFormatException | IllegalArgumentException error) {
            db.update("DELETE FROM validation_issue WHERE operation_id=?", operationId);
            db.update("DELETE FROM validation_report WHERE operation_id=?", operationId);
            issues.insert(operationId, "dataset", "ERROR", "GTFS_INVALID", Errors.brief(error), "ORIGINAL", true);
        } catch (RuntimeException error) {
            throw error;
        } catch (Exception error) {
            throw new IllegalStateException("Falha de infraestrutura na comparação GTFS", error);
        }
        // Persist every individual difference for the Gestor; transmit the candidate itself.
        db.update("DELETE FROM change_record WHERE operation_id=?", operationId);
        db.update("INSERT INTO change_set(operation_id,feed_version,base_version,state) "
                + "VALUES (?,?,?,'BUILDING') ON DUPLICATE KEY UPDATE feed_version=VALUES(feed_version),"
                + "base_version=VALUES(base_version),state='BUILDING',total=0,inserted=0,changed=0,"
                + "removed=0,completed_at=NULL", operationId, version, base);
        long[] counts = new long[4]; // total, inserted, changed, removed
        long[] sequence = {0}; // change_record.seq is unique per operation, not per entity
        for (String entity : db.queryForList(
                "SELECT entity FROM (SELECT DISTINCT entity FROM canonical_record WHERE version_id=? "
                    + "UNION SELECT DISTINCT entity FROM canonical_record WHERE version_id=?) e ORDER BY entity",
                String.class, version, base == null ? "" : base)) {
            persistChanges(operationId, version, base, entity, counts, sequence);
            counts[0] = sequence[0];
        }
        tx.executeWithoutResult(status -> {
            db.update("UPDATE change_set SET total=?,inserted=?,changed=?,removed=?,state='READY',"
                    + "completed_at=CURRENT_TIMESTAMP(6) WHERE operation_id=?",
                counts[0], counts[1], counts[2], counts[3], operationId);
        });
        sendCandidate(message,version,base,counts,false);
        log.info("P7 F2 {}: total={} inserir={} modificar={} eliminar={} em {} ms", feed, counts[0],
            counts[1], counts[2], counts[3], (System.nanoTime() - started) / 1_000_000);
    }

    private boolean matchesGeography(String version) {
        if(geography==null)return db.queryForObject("SELECT COUNT(*) FROM canonical_record WHERE version_id=? AND entity IN ('pentago_source_asset','pentago_stop_municipality')",Long.class,version)==0;
        try { return geography.matchesSnapshot(version); }
        catch(java.io.IOException failure) { throw new java.io.UncheckedIOException("Falha na verificação das dependências geográficas",failure); }
    }

    private void sendCandidate(PipelineMessage message,String version,String base,long[] counts,boolean equivalent) {
            String operationId=message.operationId();
            var metadata = new LinkedHashMap<String, Object>(message.content());
            metadata.remove("ref_staging"); metadata.remove("ref_candidato");
            metadata.remove("sha256"); metadata.remove("blocos"); metadata.remove("bytes");
            metadata.put("versao_base", base == null ? "" : base);
            metadata.put("total_registos", counts[0]); metadata.put("inserir", counts[1]);
            metadata.put("modificar", counts[2]); metadata.put("eliminar", counts[3]);
            metadata.put("id_conjunto",operationId); metadata.put("equivalente",equivalent);
            String semantic=db.queryForObject("SELECT semantic_hash FROM feed_version WHERE id=?",String.class,version);
            metadata.put("semantic_hash",semantic==null?"":semantic);
            metadata.put("perfil_validacao",CanonicalValidator.VALIDATION_PROFILE);
            metadata.put("perfil_preparacao",CanonicalGtfs.CANONICAL_PREPARATION_PROFILE);
            metadata.put("bloqueios_preparacao", issues.blockingCount(operationId));
            metadata.put("original_invalido", db.queryForObject("SELECT COUNT(*) FROM validation_issue WHERE operation_id=? AND stage='ORIGINAL' AND code='GTFS_INVALID'", Long.class, operationId) > 0);
            Path candidate = artifactsPath(message).resolve("candidate.zip");
            try {
                gtfs.export(version, candidate, CanonicalGtfs.ExportProfile.CANONICAL);
                // Every output block and the closing manifest commit together.
                tx.executeWithoutResult(status -> {
                    try { channel.send("diferencas",message,candidate,metadata); }
                    catch (java.io.IOException error) { throw new java.io.UncheckedIOException(error); }
                });
            } catch (java.io.IOException error) { throw new java.io.UncheckedIOException(error); }
            finally {
                try { java.nio.file.Files.deleteIfExists(candidate); }
                catch (java.io.IOException cleanup) { log.warn("Limpeza do candidato adiada: {}",candidate); }
            }
    }

    public void rememberValidation(PipelineMessage message) {
        message.requireV4();
        if(!"VERIFICACAO_CONCLUIDA".equals(message.type()))throw new IllegalArgumentException("Certificado de verificação esperado");
        if(pt.uminho.pentago.ingestion.messaging.ArtifactChannel.requiredNumber(message,"n_criticos")!=0)return;
        String version=message.string("versao_map"),raw=message.string("checksum_sha256"),semantic=message.string("semantic_hash");
        java.util.UUID.fromString(version);
        if(raw==null||semantic==null||!raw.matches("[a-f0-9]{64}")||!semantic.matches("[a-f0-9]{64}"))
            throw new IllegalArgumentException("Certificado de validação inválido");
        db.update("INSERT INTO preparation_certificate VALUES (?,?,?,?,?) ON DUPLICATE KEY UPDATE raw_hash=VALUES(raw_hash),semantic_hash=VALUES(semantic_hash),validation_profile=VALUES(validation_profile),preparation_profile=VALUES(preparation_profile)",
            version,raw,semantic,message.string("perfil_validacao"),message.string("perfil_preparacao"));
    }

    private Path artifactsPath(PipelineMessage message) {
        // ref_staging is the receiver-owned, checksum-verified Kafka assembly.
        return Path.of(message.string("ref_staging")).getParent();
    }

    /**
     * Copies one page of differences for an entity into change_record. Each page is
     * its own transaction, so the outbox sender can work while the set is built.
     * An interrupted set is rebuilt on retry; READY sets are immutable.
     */
    private void persistChanges(String operationId, String version, String base, String entity,
                                long[] counts, long[] sequence) {
        String last = null;
        while (true) {
            final List<Map<String, Object>> page = last == null
                ? db.queryForList("SELECT n.record_key AS k,(o.record_key IS NULL) AS novo "
                    + "FROM canonical_record n LEFT JOIN canonical_record o ON o.version_id=? "
                    + "AND o.entity=n.entity AND o.record_key=n.record_key WHERE n.version_id=? "
                    + "AND n.entity=? AND (o.record_hash IS NULL OR n.record_hash<>o.record_hash) "
                    + "ORDER BY n.record_key LIMIT " + pageSize,
                    base == null ? "" : base, version, entity)
                : db.queryForList("SELECT n.record_key AS k,(o.record_key IS NULL) AS novo "
                    + "FROM canonical_record n LEFT JOIN canonical_record o ON o.version_id=? "
                    + "AND o.entity=n.entity AND o.record_key=n.record_key WHERE n.version_id=? "
                    + "AND n.entity=? AND n.record_key>? AND (o.record_hash IS NULL OR n.record_hash<>o.record_hash) "
                    + "ORDER BY n.record_key LIMIT " + pageSize,
                    base == null ? "" : base, version, entity, last);
            if (page.isEmpty()) break;
            var batch = new ArrayList<Object[]>(page.size());
            for (var row : page) {
                boolean insert = Boolean.TRUE.equals(row.get("novo")) || row.get("novo") instanceof Number n && n.intValue() != 0;
                if (insert) counts[1]++;
                else counts[2]++;
                batch.add(new Object[]{operationId, ++sequence[0], entity, row.get("k"),
                    insert ? "inserir" : "modificar"});
            }
            tx.executeWithoutResult(status -> db.batchUpdate(
                "INSERT INTO change_record(operation_id,seq,entity,record_key,operation) VALUES (?,?,?,?,?)", batch));
            last = (String) page.getLast().get("k");
            if (page.size() < pageSize) break;
        }
        if (base != null && !base.isBlank()) {
            last = null;
            while (true) {
                final List<Map<String, Object>> page = last == null
                    ? db.queryForList("SELECT o.record_key AS k FROM canonical_record o WHERE o.version_id=? "
                        + "AND o.entity=? AND NOT EXISTS(SELECT 1 FROM canonical_record n WHERE n.version_id=? "
                        + "AND n.entity=o.entity AND n.record_key=o.record_key) ORDER BY o.record_key LIMIT " + pageSize,
                        base, entity, version)
                    : db.queryForList("SELECT o.record_key AS k FROM canonical_record o WHERE o.version_id=? "
                        + "AND o.entity=? AND o.record_key>? AND NOT EXISTS(SELECT 1 FROM canonical_record n "
                        + "WHERE n.version_id=? AND n.entity=o.entity AND n.record_key=o.record_key) "
                        + "ORDER BY o.record_key LIMIT " + pageSize,
                        base, entity, last, version);
                if (page.isEmpty()) break;
                var batch = new ArrayList<Object[]>(page.size());
                for (var row : page) {
                    counts[3]++;
                    batch.add(new Object[]{operationId, ++sequence[0], entity, row.get("k"), "eliminar"});
                }
                tx.executeWithoutResult(status -> db.batchUpdate(
                    "INSERT INTO change_record(operation_id,seq,entity,record_key,operation) VALUES (?,?,?,?,?)", batch));
                last = (String) page.getLast().get("k");
                if (page.size() < pageSize) break;
            }
        }
    }
}
