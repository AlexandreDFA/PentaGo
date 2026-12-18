package pt.uminho.pentago.ingestion;

import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import org.apache.camel.ProducerTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import pt.uminho.pentago.ingestion.acquisition.FeedAcquisitionService;
import pt.uminho.pentago.ingestion.acquisition.GtfsFetcher;
import pt.uminho.pentago.ingestion.canonical.CanonicalGtfs;
import pt.uminho.pentago.ingestion.comparison.ChangeSetBuilder;
import pt.uminho.pentago.ingestion.messaging.Outbox;
import pt.uminho.pentago.ingestion.messaging.PipelineMessage;
import pt.uminho.pentago.ingestion.proposal.ProposalService;
import pt.uminho.pentago.ingestion.support.Errors;
import pt.uminho.pentago.ingestion.support.IngestionSettings;
import pt.uminho.pentago.ingestion.support.PipelineStates;
import pt.uminho.pentago.ingestion.validation.CandidateVerifier;
import pt.uminho.pentago.ingestion.validation.CanonicalValidator;
import pt.uminho.pentago.ingestion.validation.LocalValidationExecutor;
import pt.uminho.pentago.ingestion.validation.ValidationClassifier;
import pt.uminho.pentago.ingestion.validation.ValidationExecutor;
import pt.uminho.pentago.ingestion.validation.ValidationIssues;

/**
 * Pipes and Filters orchestrator: Camel owns ordered Kafka channels and HTTP
 * acquisition, while each business filter has one explicit input, output and
 * persisted state. This class only dispatches; functional work lives in the
 * acquisition, comparison, validation and proposal packages.
 */
public final class ProgrammedPipeline {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ProgrammedPipeline.class);

    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final Outbox outbox;
    private final FeedAcquisitionService acquisition;
    private final ChangeSetBuilder changeSets;
    private final CandidateVerifier verifier;
    private final ValidationClassifier classifier;
    private final ProposalService proposals;
    private final Path artifacts;
    private final Semaphore backgroundSlots;
    private final Semaphore downloadSlots;
    private final pt.uminho.pentago.ingestion.messaging.ArtifactChannel channel;
    private final ObjectMapper json = new ObjectMapper();

    public ProgrammedPipeline(JdbcTemplate db, TransactionTemplate tx, ProducerTemplate camel, Path artifacts) {
        this(db, tx, camel, artifacts, 4);
    }

    public ProgrammedPipeline(JdbcTemplate db, TransactionTemplate tx, ProducerTemplate camel, Path artifacts,
                              int maxConcurrentBackground) {
        this(db, tx, camel, artifacts, maxConcurrentBackground,
            new LocalValidationExecutor(artifacts.resolve("validation")));
    }

    public ProgrammedPipeline(JdbcTemplate db, TransactionTemplate tx, ProducerTemplate camel, Path artifacts,
                              int maxConcurrentBackground, ValidationExecutor validationExecutor) {
        this(db, tx, camel, artifacts, maxConcurrentBackground, validationExecutor, new GtfsFetcher(camel));
    }

    public ProgrammedPipeline(JdbcTemplate db, TransactionTemplate tx, ProducerTemplate camel, Path artifacts,
                              int maxConcurrentBackground, ValidationExecutor validationExecutor,
                              GtfsFetcher fetcher) {
        this(db, tx, camel, artifacts, maxConcurrentBackground, validationExecutor, fetcher,
            IngestionSettings.defaults());
    }

    public ProgrammedPipeline(JdbcTemplate db, TransactionTemplate tx, ProducerTemplate camel, Path artifacts,
                              int maxConcurrentBackground, ValidationExecutor validationExecutor,
                              GtfsFetcher fetcher, IngestionSettings settings) {
        this(db,tx,camel,artifacts,maxConcurrentBackground,validationExecutor,fetcher,settings,
            new pt.uminho.pentago.ingestion.messaging.PipelineChannels(),131072);
    }
    public ProgrammedPipeline(JdbcTemplate db, TransactionTemplate tx, ProducerTemplate camel, Path artifacts,
                              int maxConcurrentBackground, ValidationExecutor validationExecutor,
                              GtfsFetcher fetcher, IngestionSettings settings,
                              pt.uminho.pentago.ingestion.messaging.PipelineChannels channels,int blockBytes) {
        this.db = db;
        this.tx = tx;
        this.artifacts = artifacts;
        this.backgroundSlots = new Semaphore(Math.max(1, maxConcurrentBackground));
        this.downloadSlots = new Semaphore(settings.downloads());
        this.outbox = new Outbox(db,channels);
        this.channel = new pt.uminho.pentago.ingestion.messaging.ArtifactChannel(db,outbox,blockBytes);
        CanonicalGtfs gtfs = new CanonicalGtfs(db);
        CanonicalValidator validator = new CanonicalValidator(artifacts.resolve("validation"));
        ValidationIssues issues = new ValidationIssues(db);
        this.acquisition = new FeedAcquisitionService(db, tx, Objects.requireNonNull(fetcher, "fetcher"), artifacts,channel);
        this.changeSets = new ChangeSetBuilder(db, tx, gtfs, validator, validationExecutor, issues,
            settings.changePageSize(), settings.geographyEnabled()
                ? new pt.uminho.pentago.ingestion.preparation.GeographicPreparation(db,tx,camel,artifacts,
                    new pt.uminho.pentago.ingestion.preparation.OsmSource(camel,artifacts,settings.osmPath(),settings.automaticOsm())) : null,channel);
        this.verifier = new CandidateVerifier(db, tx, validator, validationExecutor, outbox);
        this.classifier = new ValidationClassifier(outbox);
        this.proposals = new ProposalService(db, tx, outbox);
        db.setFetchSize(500);
    }

    private void withBackgroundSlot(Runnable task) {
        withSlot(backgroundSlots,task);
    }

    private void withSlot(Semaphore slots,Runnable task) {
        try {
            slots.acquire();
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Operação interrompida", error);
        }
        try {
            task.run();
        } catch (Error failure) {
            // Executor futures can otherwise retain fatal errors silently while
            // Kafka heartbeats continue and the operation remains in progress.
            log.error("Falha fatal no filtro P7; o offset não deve ser confirmado", failure);
            throw failure;
        } finally {
            slots.release();
        }
    }

    public String request(String feed, String actor) {
        return request(feed,actor,"");
    }

    /** Explicit administrative demonstration: one normal operation, no supplier traffic. */
    public String simulateSupplierUnavailable(String feed, String actor) {
        return request(feed,actor,"",true);
    }

    private String request(String feed,String actor,String replacingOperation) {
        return request(feed,actor,replacingOperation,false);
    }

    private String request(String feed,String actor,String replacingOperation,boolean simulateSupplier) {
        return tx.execute(status -> {
            String operationId = UUID.randomUUID().toString();
            if (db.update("UPDATE feed SET active_operation=?"
                    + (simulateSupplier?"":",next_due_at=TIMESTAMPADD(MINUTE,schedule_minutes,CURRENT_TIMESTAMP(6))")
                    + " WHERE id=? AND enabled=TRUE AND active_operation IS NULL",
                operationId, feed) != 1)
                throw new IllegalStateException("Fonte inexistente, desativada ou importação em curso");
            // The feed row is locked by the update above. Apply the same admission
            // rule to manual requests as to the scheduler; only explicit reprocessing
            // may replace the particular pending proposal already locked by its caller.
            if(db.queryForObject("SELECT COUNT(*) FROM import_operation WHERE feed_id=? AND id<>? AND state IN ('PENDING','APPROVED','CONSOLIDATING','BUILDING','CANDIDATE','BUILD_FAILED')",Long.class,feed,replacingOperation)>0)
                throw new IllegalStateException("Já existe uma proposta ou publicação pendente para esta fonte; concluir a decisão existente antes de adquirir");
            Long base = db.queryForObject("SELECT publication_id FROM publication_head WHERE id=1", Long.class);
            db.update("INSERT INTO import_operation(id,feed_id,base_publication,state,requested_by,deadline) "
                    + "VALUES (?,?,?,'REQUESTED',?,?)", operationId, feed, base, actor,
                java.sql.Timestamp.from(Instant.now().plusSeconds(1800)));
            var request = new LinkedHashMap<String, Object>();
            request.put("id_pedido", operationId);
            if (simulateSupplier) request.put("simulacao",pt.uminho.pentago.ingestion.acquisition.SupplierFailures.SIMULATION);
            if (base != null) request.put("publicacao_base",base);
            var previous = base == null ? List.<String>of() : db.queryForList("SELECT df.version_id FROM publication p JOIN dataset_feed df ON df.dataset_id=p.dataset_id WHERE p.id=? AND df.feed_id=?",String.class,base,feed);
            request.put("versao_base",previous.isEmpty()?"":previous.getFirst());
            request.put("origem", actor.equals("Agendado") ? "Agendado" : "Gestor");
            if (!actor.equals("Agendado")) request.put("pedido_por", actor);
            outbox.enqueue("pedidos", operationId, feed, "PEDIDO", request);
            return operationId;
        });
    }

    /** Explicit Gestor action: a new operation revalidates the preserved original under today's profile. */
    public String reprocess(String original, String actor, String reason) {
        if(reason==null||reason.isBlank()||reason.length()>900)throw new IllegalArgumentException("Justificação obrigatória (até 900 caracteres)");
        return tx.execute(status->{
            var old=db.queryForMap("SELECT o.feed_id,o.state,v.* FROM import_operation o LEFT JOIN update_proposal p ON p.operation_id=o.id JOIN feed_version v ON v.id=o.feed_version WHERE o.id=? AND (o.state IN ('FAILED','REPROCESS_REQUIRED','OBSOLETE') OR (o.state='PENDING' AND p.state='PENDING')) FOR UPDATE",original);
            String feed=old.get("feed_id").toString();
            if(!"PENDING".equals(old.get("state"))) {
                db.queryForObject("SELECT id FROM feed WHERE id=? FOR UPDATE",String.class,feed);
                if(db.queryForObject("SELECT COUNT(*) FROM import_operation WHERE feed_id=? AND state IN ('PENDING','APPROVED','CONSOLIDATING','BUILDING','CANDIDATE','BUILD_FAILED')",Long.class,feed)>0)
                    throw new IllegalStateException("Já existe uma proposta ou publicação pendente para esta fonte; concluir a decisão existente antes de repetir");
            }
            Path source=Path.of(Objects.toString(old.get("artifact"),""));
            try {
                if(!java.nio.file.Files.isRegularFile(source)||!Objects.equals(old.get("raw_hash"),CanonicalGtfs.fileHash(source)))throw new IllegalStateException("Original indisponível ou checksum divergente; reprocessamento recusado");
                String next=request(feed,actor,original),version=UUID.nameUUIDFromBytes(next.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
                Path dir=artifacts.resolve("originals").resolve(feed);java.nio.file.Files.createDirectories(dir);
                Path target=dir.resolve(version+".zip"),partial=dir.resolve(version+".part");
                java.nio.file.Files.copy(source,partial);
                if(!Objects.equals(old.get("raw_hash"),CanonicalGtfs.fileHash(partial)))throw new IllegalStateException("Checksum da cópia divergente");
                java.nio.file.Files.move(partial,target,java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                db.update("INSERT INTO acquisition_snapshot(version_id,feed_id,source_id,raw_hash,artifact,source_revision,source_url) VALUES (?,?,?,?,?,?,?)",version,feed,old.get("source_id"),old.get("raw_hash"),target.toString(),old.get("source_revision"),old.get("source_url"));
                db.update("INSERT INTO preparation_audit(operation_id,kind,details) VALUES (?,'REPROCESSING',?)",next,
                    json.writeValueAsString(Map.of("original_operation",original,"requested_by",actor,"reason",reason,"raw_sha256",old.get("raw_hash"))));
                db.update("UPDATE update_proposal SET state='SUPERSEDED',decision_by=?,decision_reason=?,decided_at=CURRENT_TIMESTAMP(6) WHERE operation_id=? AND state='PENDING'",actor,"Reprocessamento explícito para operação "+next+": "+reason,original);
                if(java.util.Set.of("REPROCESS_REQUIRED","OBSOLETE").contains(old.get("state")))
                    // Keep the original approval's author, reason and date as historical evidence.
                    db.update("UPDATE update_proposal SET state='SUPERSEDED' WHERE operation_id=? AND state='APPROVED'",original);
                if(!"FAILED".equals(old.get("state")))PipelineStates.setState(db,original,"SUPERSEDED");
                return next;
            }catch(java.io.IOException failure){throw new IllegalStateException("Não foi possível preservar o original para reprocessamento",failure);}
        });
    }

    public Map<String, Object> parse(String value) {
        return json.readValue(value, new TypeReference<Map<String, Object>>() {});
    }

    public void consume(String stage, String payload) {
        if("receber-map".equals(stage))withSlot(downloadSlots,()->consumeInternal(stage,payload));
        else if("comparar-dados".equals(stage))withBackgroundSlot(()->consumeInternal(stage,payload));
        else consumeInternal(stage,payload); // ValidationExecutor has its own limit; lightweight filters do not hold a heavy slot.
    }

    private void consumeInternal(String stage, String payload) {
        var message = PipelineMessage.from(parse(payload));
        log.info("P7 receive stage={} message={} correlation={} schema={}",stage,message.id(),message.operationId(),message.schemaVersion());
        message.requireV4();
        if(stage.equals("recordar-validacao")){changeSets.rememberValidation(message);return;}
        if(stage.equals("registar-rejeicao")) {
            var rejected=message;
            if(rejected.operationId()!=null)tx.executeWithoutResult(status -> {
                db.update("UPDATE import_operation SET state='FAILED',error_message=? WHERE id=? AND state IN ('REQUESTED','RECEIVED','VALIDATING')",
                    Errors.truncate(Objects.toString(rejected.get("motivo"),Objects.toString(rejected.get("descricao"),"Mensagem rejeitada")),950),rejected.operationId());
                db.update("UPDATE feed SET active_operation=NULL,next_due_at=TIMESTAMPADD(MINUTE,60,CURRENT_TIMESTAMP(6)) WHERE active_operation=?",rejected.operationId());
            });
            return;
        }
        {
            // Runtime-owned operation state is technical, never business input
            // read by another filter to discover its predecessor's result.
            String state=db.queryForObject("SELECT state FROM import_operation WHERE id=?",String.class,message.operationId());
            if(PipelineStates.terminal(state))return;
            if(stage.equals("receber-map")&&!"REQUESTED".equals(state))return;
            PipelineStates.requireWithinDeadline(db,message.operationId());
            if(java.util.Set.of("comparar-dados","verificar-dados").contains(stage)) {
                String receiver=stage.equals("comparar-dados")?"comparison":"verification";
                String expectedType=stage.equals("comparar-dados")?pt.uminho.pentago.ingestion.messaging.ArtifactChannel.RECEIVED:pt.uminho.pentago.ingestion.messaging.ArtifactChannel.DIFFERENCES;
                String transport=pt.uminho.pentago.ingestion.messaging.ArtifactChannel.transportType(message,expectedType);
                if(pt.uminho.pentago.ingestion.messaging.ArtifactChannel.BLOCK.equals(transport)) {
                    channel.receive(receiver,message); return;
                }
                if(Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM pipeline_inbox WHERE consumer=? AND message_id=?)",Boolean.class,stage,message.id())))return;
                try {
                    var fields=new LinkedHashMap<String,Object>(parse(payload));
                    fields.put(stage.equals("comparar-dados")?"ref_staging":"ref_candidato",channel.assemble(receiver,message,artifacts).toString());
                    message=PipelineMessage.from(fields);
                } catch(java.io.IOException error){throw new java.io.UncheckedIOException(error);}
            }
        }
        final PipelineMessage input = message;
        if(stage.equals("preparar-propostas"))
            db.update("UPDATE import_operation SET feed_version=? WHERE id=? AND feed_version IS NULL",input.string("versao_map"),input.operationId());
        switch (stage) {
            case "receber-map" -> acquisition.acquire(message);
            case "comparar-dados" -> changeSets.build(message);
            case "verificar-dados" -> verifier.verify(message);
            case "classificar-validacao" ->
                processInTransaction(input, stage, () -> classifier.classify(input));
            case "preparar-propostas" ->
                processInTransaction(input, stage, () -> proposals.prepare(input));
            default -> throw new IllegalArgumentException(stage);
        }
        if(java.util.Set.of("receber-map","comparar-dados").contains(stage)) {
            tx.executeWithoutResult(status -> {
                db.update("INSERT IGNORE INTO pipeline_inbox(consumer,message_id,operation_id) VALUES (?,?,?)",stage,input.id(),input.operationId());
                if(stage.equals("receber-map"))db.update("UPDATE import_operation SET state='RECEIVED' WHERE id=? AND state='REQUESTED'",input.operationId());
                if(stage.equals("comparar-dados")) {
                    db.update("UPDATE import_operation SET feed_version=? WHERE id=? AND feed_version IS NULL",input.string("versao_map"),input.operationId());
                    db.update("UPDATE import_operation SET state='VALIDATING' WHERE id=? AND state IN ('REQUESTED','RECEIVED')",input.operationId());
                }
            });
        }
    }

    private void processInTransaction(PipelineMessage message, String consumer, Runnable work) {
        tx.executeWithoutResult(status -> {
            if (db.update("INSERT IGNORE INTO pipeline_inbox(consumer,message_id,operation_id) VALUES (?,?,?)",
                    consumer, message.id(),message.operationId()) == 0) return;
            String state = db.queryForObject(
                "SELECT state FROM import_operation WHERE id=?", String.class, message.operationId());
            if (PipelineStates.terminal(state)) return;
            PipelineStates.requireWithinDeadline(db, message.operationId());
            work.run();
            if(consumer.equals("preparar-propostas")) {
                long total=pt.uminho.pentago.ingestion.messaging.ArtifactChannel.requiredNumber(message,"total_registos");
                boolean apt="Apto".equals(message.string("resultado"));
                db.update("UPDATE import_operation SET state=? WHERE id=? AND state IN ('REQUESTED','RECEIVED','VALIDATING')",
                    apt?(total==0?"UNCHANGED":"PENDING"):"BLOCKED",message.operationId());
                db.update("UPDATE feed SET active_operation=NULL WHERE active_operation=?",message.operationId());
            }
        });
    }

    public void decide(String operationId, boolean approve, String actor, String reason) {
        proposals.decide(operationId, approve, actor, reason);
    }

    public void fail(String operationId, Throwable error) {
        fail(operationId,error,"","","","");
    }

    public void fail(String operationId,Throwable error,String originalMessage,String originalTopic,String component,String originalPayload) {
        tx.executeWithoutResult(status -> {
            if (db.update("UPDATE import_operation SET state='FAILED' WHERE id=? AND state IN ('REQUESTED','RECEIVED','VALIDATING')",
                    operationId) == 0) {
                rejectMalformed(originalPayload,error,originalTopic,component);
                return;
            }
            db.update("UPDATE import_operation SET error_message=? WHERE id=?",
                Errors.brief(error), operationId);
            // An interrupted build leaves no usable set; a READY set is preserved
            // because it is the audit record of a completed comparison.
            db.update("DELETE c FROM change_record c JOIN change_set s ON s.operation_id=c.operation_id "
                + "WHERE c.operation_id=? AND s.state='BUILDING'", operationId);
            db.update("DELETE FROM change_set WHERE operation_id=? AND state='BUILDING'", operationId);
            // A permanent failure must not wait a full schedule period for the next attempt.
            boolean simulation=false;
            for(Throwable cause=error;cause!=null&&cause!=cause.getCause();cause=cause.getCause())
                if(cause instanceof pt.uminho.pentago.ingestion.acquisition.SupplierFailures.SimulatedUnavailable)simulation=true;
            db.update("UPDATE feed SET active_operation=NULL"
                +(simulation?"":",next_due_at=TIMESTAMPADD(MINUTE,60,CURRENT_TIMESTAMP(6))")
                +" WHERE active_operation=?", operationId);
            String feed = db.queryForObject(
                "SELECT feed_id FROM import_operation WHERE id=?", String.class, operationId);
            outbox.enqueue("rejeitados", operationId, feed, "ERRO_PROCESSAMENTO",
                rejection(error,originalMessage,originalTopic,component,originalPayload));
        });
    }

    public void rejectMalformed(String original,Throwable error,String topic,String stage) {
        String originalId=null;
        try { originalId=Objects.toString(parse(original).get("id_mensagem"),null); }
        catch(RuntimeException malformed) { /* Unreadable envelopes have no recoverable message ID. */ }
        outbox.enqueue("rejeitados",UUID.randomUUID().toString(),"desconhecido","ERRO_PROCESSAMENTO",
            rejection(error,originalId,topic,stage,original));
    }

    private static Map<String,Object> rejection(Throwable error,String originalId,String topic,String stage,String original){
        var rejected=new LinkedHashMap<String,Object>();
        rejected.put("id_mensagem_original",originalId==null||originalId.isBlank()?null:originalId);
        rejected.put("mensagem_original",Objects.toString(original,""));
        rejected.put("codigo",errorCode(error));rejected.put("tentativas",4);
        rejected.put("descricao",Errors.brief(error));rejected.put("componente",Objects.toString(stage,""));
        rejected.put("topico_original",Objects.toString(topic,""));
        return rejected;
    }

    private static String errorCode(Throwable error) {
        return Errors.brief(error).contains("LOTE_EXPIRADO")?"LOTE_EXPIRADO":
            pt.uminho.pentago.ingestion.acquisition.SupplierFailures.unavailable(error)?"FORNECEDOR_INDISPONIVEL":"ERRO_INTERNO";
    }

    public static String brief(Throwable error) {
        return Errors.brief(error);
    }
}
