package pt.uminho.pentago.app.ingestion;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;
import pt.uminho.pentago.ingestion.ProgrammedPipeline;
@RestController
@ConditionalOnProperty(name="pentago.modules.enabled",havingValue="true")
class AdminController {
    private final ProgrammedPipeline pipeline;private final JdbcTemplate db;
    private final pt.uminho.pentago.ingestion.publication.PublicationBatches batches;
    AdminController(ProgrammedPipeline pipeline,JdbcTemplate db,pt.uminho.pentago.ingestion.publication.PublicationBatches batches){this.pipeline=pipeline;this.db=db;this.batches=batches;}
    @GetMapping("/api/admin/publicacoes/fila") Object publicationQueue(){return batches.queue();}
    @GetMapping("/api/admin/publicacoes/lotes") Object publicationBatches(){return db.queryForList("SELECT b.*,(SELECT COUNT(*) FROM publication_batch_item i WHERE i.batch_id=b.id) AS fontes FROM publication_batch b ORDER BY b.requested_at DESC LIMIT 100");}
    @GetMapping("/api/admin/publicacoes/lotes/{id}") Object publicationBatch(@PathVariable("id") String id){return Map.of("lote",db.queryForMap("SELECT * FROM publication_batch WHERE id=?",id),"propostas",db.queryForList("SELECT i.*,p.decision_by,p.decision_reason,p.decided_at FROM publication_batch_item i JOIN update_proposal p ON p.operation_id=i.operation_id WHERE i.batch_id=? ORDER BY i.feed_id",id),"tentativas",db.queryForList("SELECT * FROM publication_batch_attempt WHERE batch_id=? ORDER BY attempt",id));}
    @PostMapping("/api/admin/publicacoes/consolidar") @ResponseStatus(HttpStatus.ACCEPTED)
    Object consolidate(@RequestBody Map<String,String> request,Authentication actor){return Map.of("id_lote_publicacao",batches.request(actor.getName(),request.get("justificacao")));}
    @PostMapping("/api/admin/publicacoes/lotes/{id}/repetir") @ResponseStatus(HttpStatus.ACCEPTED)
    Object retryPublication(@PathVariable("id") String id,@RequestBody Map<String,String> request,Authentication actor){batches.retry(id,actor.getName(),request.get("justificacao"));return Map.of("estado","RETRY_REQUESTED");}
    @GetMapping("/api/admin/csrf") Object csrf(CsrfToken token){return Map.of("token",token.getToken(),"header",token.getHeaderName());}
    @GetMapping("/api/admin/fontes") Object sources(){var rows=db.queryForList("SELECT f.id,f.name,f.enabled,f.schedule_minutes,f.next_due_at,(SELECT MAX(o.created_at) FROM import_operation o WHERE o.feed_id=f.id) AS last_acquisition,(SELECT o.state FROM import_operation o WHERE o.feed_id=f.id ORDER BY o.created_at DESC LIMIT 1) AS last_state,(SELECT o.id FROM import_operation o WHERE o.feed_id=f.id AND o.state IN ('PENDING','APPROVED','CONSOLIDATING','BUILDING','CANDIDATE','BUILD_FAILED') ORDER BY o.created_at DESC LIMIT 1) AS blocked_operation,(SELECT o.state FROM import_operation o WHERE o.feed_id=f.id AND o.state IN ('PENDING','APPROVED','CONSOLIDATING','BUILDING','CANDIDATE','BUILD_FAILED') ORDER BY o.created_at DESC LIMIT 1) AS blocked_state,s.id AS source_id,s.kind,s.url,s.package_id,s.resource_id,s.resource_name FROM feed f JOIN feed_source s ON s.feed_id=f.id WHERE s.enabled=TRUE ORDER BY f.id,s.priority");for(var row:rows)if(row.get("blocked_operation")!=null){var profiles=db.queryForMap("SELECT v.preparation_profile,v.validation_profile FROM import_operation o JOIN feed_version v ON v.id=o.feed_version WHERE o.id=?",row.get("blocked_operation"));row.put("requires_reprocess",oldProfile(profiles));}return rows;}
    private static boolean oldProfile(Map<String,Object> row){return !pt.uminho.pentago.ingestion.canonical.CanonicalGtfs.CANONICAL_PREPARATION_PROFILE.equals(row.get("preparation_profile"))||!pt.uminho.pentago.ingestion.validation.CanonicalValidator.VALIDATION_PROFILE.equals(row.get("validation_profile"));}
    @PostMapping("/api/admin/importacoes/{id}/reprocessar") @ResponseStatus(HttpStatus.ACCEPTED)
    Object reprocess(@PathVariable("id") String id,@RequestBody Map<String,String> request,Authentication actor){return Map.of("id_lote",pipeline.reprocess(id,actor.getName(),request.get("justificacao")));}
    @PostMapping("/api/admin/importacoes/{feed}") @ResponseStatus(HttpStatus.ACCEPTED)
    Object request(@PathVariable("feed") String feed,Authentication actor){return Map.of("id_lote",pipeline.request(feed,actor.getName()));}
    @PostMapping("/api/admin/importacoes/{feed}/simular-indisponibilidade") @ResponseStatus(HttpStatus.ACCEPTED)
    Object simulateUnavailable(@PathVariable("feed") String feed,Authentication actor){return Map.of("id_lote",pipeline.simulateSupplierUnavailable(feed,actor.getName()),"simulacao",true);}
    @GetMapping("/api/admin/importacoes") Object operations(@RequestParam(name="inicio",defaultValue="0") int offset,@RequestParam(name="limite",defaultValue="100") int limit,@RequestParam(name="fonte",defaultValue="") String source,@RequestParam(name="estado",defaultValue="") String state){
        if(offset<0||limit<1)throw new IllegalArgumentException("Paginação inválida");
        var rows=db.queryForList("SELECT o.*,p.state AS proposal_state,v.preparation_profile,v.validation_profile FROM import_operation o LEFT JOIN update_proposal p ON p.operation_id=o.id LEFT JOIN feed_version v ON v.id=o.feed_version WHERE (?='' OR o.feed_id=?) AND (?='' OR o.state=?) ORDER BY o.created_at DESC,o.id DESC LIMIT ? OFFSET ?",source,source,state,state,Math.min(limit,100),offset);for(var row:rows)row.put("requires_reprocess","PENDING".equals(row.get("state"))&&oldProfile(row));return rows;
    }
    @GetMapping("/api/admin/importacoes/{id}/erros") Object issues(@PathVariable("id") String id,@RequestParam(name="inicio",defaultValue="0") int inicio,@RequestParam(name="limite",defaultValue="50") int limite,@RequestParam(name="etapa",required=false) String etapa){
        if(inicio<0 || limite<1)throw new IllegalArgumentException("Paginação inválida");
        int capped=Math.min(limite,200);
        String stage=etapa==null||etapa.isBlank()?null:etapa.toUpperCase(Locale.ROOT);
        if(stage!=null && !Set.of("ORIGINAL","PREPARED","MOTIS_EXT").contains(stage))throw new IllegalArgumentException("Etapa inválida");
        long total=stage==null?db.queryForObject("SELECT COUNT(*) FROM "+pt.uminho.pentago.ingestion.validation.ValidationReadModel.ISSUES+" WHERE operation_id=?",Long.class,id):db.queryForObject("SELECT COUNT(*) FROM "+pt.uminho.pentago.ingestion.validation.ValidationReadModel.ISSUES+" WHERE operation_id=? AND stage=?",Long.class,id,stage);
        var items=stage==null
            ?db.queryForList("SELECT id,entity,record_key,severity,blocking,code,description,stage,source,file_name,field_name,line_number,occurrence_count,sample_details FROM "+pt.uminho.pentago.ingestion.validation.ValidationReadModel.ISSUES+" WHERE operation_id=? ORDER BY blocking DESC,stage,severity DESC,code,id LIMIT ? OFFSET ?",id,capped,inicio)
            :db.queryForList("SELECT id,entity,record_key,severity,blocking,code,description,stage,source,file_name,field_name,line_number,occurrence_count,sample_details FROM "+pt.uminho.pentago.ingestion.validation.ValidationReadModel.ISSUES+" WHERE operation_id=? AND stage=? ORDER BY blocking DESC,severity DESC,code,id LIMIT ? OFFSET ?",id,stage,capped,inicio);
        var summary=db.queryForList("SELECT stage,severity,blocking,source,COUNT(*) AS codigos,COALESCE(SUM(occurrence_count),0) AS ocorrencias FROM "+pt.uminho.pentago.ingestion.validation.ValidationReadModel.ISSUES+" WHERE operation_id=? GROUP BY stage,severity,blocking,source ORDER BY stage,severity,blocking DESC,source",id);
        var reports=db.queryForList("SELECT stage,validator_version,validation_profile,preparation_profile,notice_count,error_count,warning_count,info_count,report_path,created_at FROM "+pt.uminho.pentago.ingestion.validation.ValidationReadModel.REPORTS+" WHERE operation_id=? ORDER BY stage",id);
        return Map.of("items",items,"total",total,"inicio",inicio,"limite",capped,"resumo",summary,"relatorios",reports,"preparacao",db.queryForList("SELECT kind,details,created_at FROM "+pt.uminho.pentago.ingestion.validation.ValidationReadModel.AUDIT+" WHERE operation_id=? ORDER BY kind",id));
    }
    @GetMapping("/api/admin/importacoes/{id}/transformacoes") Object transformations(@PathVariable("id") String id,@RequestParam(name="inicio",defaultValue="0") int inicio,@RequestParam(name="limite",defaultValue="50") int limite){
        if(inicio<0 || limite<1)throw new IllegalArgumentException("Paginação inválida");
        int capped=Math.min(limite,200);
        return Map.of("items",db.queryForList("SELECT entity,record_key,field_name,original_value,reason,created_at FROM preparation_record WHERE operation_id=? ORDER BY id LIMIT ? OFFSET ?",id,capped,inicio),
            "total",db.queryForObject("SELECT COUNT(*) FROM preparation_record WHERE operation_id=?",Long.class,id),"inicio",inicio,"limite",capped);
    }
    @GetMapping("/api/admin/importacoes/{id}/diferencas") Object changes(@PathVariable("id") String id,@RequestParam(name="inicio",defaultValue="0") int inicio,@RequestParam(name="limite",defaultValue="50") int limite,@RequestParam(name="entidade",defaultValue="") String entity,@RequestParam(name="alteracao",defaultValue="") String operation){
        if(inicio<0 || limite<1)throw new IllegalArgumentException("Paginação inválida");
        int capped=Math.min(limite,200);
        // Business differences live in change_record; the Kafka outbox is transport
        // only and can be purged without losing what the Gestor must inspect.
        var set=db.queryForList("SELECT total,inserted,changed,removed,state,feed_version,base_version FROM change_set WHERE operation_id=?",id);
        if (set.isEmpty()) {
            return Map.of("items",List.of(),"total",0,"inicio",inicio,"limite",capped,"conjunto",Map.of());
        }
        String filter=" WHERE c.operation_id=? AND (?='' OR c.entity=?) AND (?='' OR c.operation=?)";
        long total=entity.isBlank()&&operation.isBlank()?((Number)set.getFirst().get("total")).longValue():db.queryForObject("SELECT COUNT(*) FROM change_record c"+filter,Long.class,id,entity,entity,operation,operation);
        var summary=inicio==0?db.queryForList("SELECT entity,operation,COUNT(*) AS total FROM change_record WHERE operation_id=? GROUP BY entity,operation ORDER BY entity,operation",id):List.of();
        var items=db.queryForList("""
            SELECT c.seq,c.entity,c.record_key,c.operation,n.payload AS valor_novo,o.payload AS valor_anterior
            FROM change_record c LEFT JOIN change_set s ON s.operation_id=c.operation_id
            LEFT JOIN canonical_record n ON n.version_id=s.feed_version AND n.entity=c.entity AND n.record_key=c.record_key
            LEFT JOIN canonical_record o ON o.version_id=s.base_version AND o.entity=c.entity AND o.record_key=c.record_key
            """+filter+" ORDER BY c.seq LIMIT ? OFFSET ?",id,entity,entity,operation,operation,capped,inicio);
        return Map.of("items",items,"total",total,"inicio",inicio,"limite",capped,"conjunto",set.getFirst(),"resumo",summary);
    }
    @PostMapping("/api/admin/importacoes/{id}/decisao") Object decide(@PathVariable("id") String id,@RequestBody Map<String,Object> body,Authentication actor){
        String reason=Objects.toString(body.get("justificacao"),"");if(reason.isBlank())throw new IllegalArgumentException("Justificação obrigatória");
        pipeline.decide(id,Boolean.TRUE.equals(body.get("aprovar")),actor.getName(),reason);return Map.of("estado","OK");
    }
    @PostMapping("/api/admin/publicacoes/{id}/rollback") @ResponseStatus(HttpStatus.ACCEPTED)
    Object rollback(@PathVariable("id") long id,@RequestBody Map<String,String> request,Authentication actor) {
        String reason=request.getOrDefault("justificacao","");if(reason.isBlank())throw new IllegalArgumentException("Justificação obrigatória");
        Long base=db.queryForObject("SELECT publication_id FROM publication_head WHERE id=1",Long.class);if(base==null)throw new IllegalStateException("Sem publicação");
        String action=UUID.randomUUID().toString();db.update("INSERT INTO publication_action(id,target_publication,base_publication,actor,reason,state) VALUES (?,?,?,?,?,'REQUESTED')",action,id,base,actor.getName(),reason);return Map.of("id_operacao",action);
    }
    @GetMapping("/api/admin/correcoes") Object corrections(){return db.queryForList("SELECT * FROM correction_revision ORDER BY created_at DESC LIMIT 100");}
    @PostMapping("/api/admin/correcoes") Object correct(@RequestBody Map<String,String> request,Authentication actor){
        var overlay=new pt.uminho.pentago.ingestion.correction.CorrectionOverlay(db);
        String id=overlay.propose(request.get("feed"),request.get("entidade"),request.get("chave_registo"),request.get("campo"),request.get("valor_original"),request.get("valor_proposto"),request.getOrDefault("justificacao",""),request.getOrDefault("evidencia",""),actor.getName());return Map.of("id_correcao",id,"estado","PROPOSED");
    }
    @GetMapping("/api/admin/publicacoes") Object publications(){
        var rows=db.queryForList("SELECT p.*,b.state,b.instance_url,(SELECT GROUP_CONCAT(f.feed_id ORDER BY f.feed_id) FROM dataset_feed f WHERE f.dataset_id=p.dataset_id) AS feed_ids,h.publication_id=p.id AS ativa FROM publication p JOIN routing_build b ON b.id=p.build_id CROSS JOIN publication_head h ORDER BY p.id DESC LIMIT 100");
        for(var row:rows)if(Boolean.TRUE.equals(row.get("ativa"))||row.get("ativa") instanceof Number n&&n.intValue()==1){
            row.put("fontes",db.queryForList("SELECT f.feed_id,f.version_id,(SELECT MIN(d.day) FROM (SELECT c.start_date AS day,c.version_id FROM service_calendar_version c UNION ALL SELECT e.service_date,e.version_id FROM service_exception_version e WHERE e.exception_type=1) d WHERE d.version_id=f.version_id) AS inicio_calendario,(SELECT MAX(d.day) FROM (SELECT c.end_date AS day,c.version_id FROM service_calendar_version c UNION ALL SELECT e.service_date,e.version_id FROM service_exception_version e WHERE e.exception_type=1) d WHERE d.version_id=f.version_id) AS fim_calendario,(SELECT COUNT(*) FROM canonical_record cr WHERE cr.version_id=f.version_id AND cr.entity='fare_products') AS produtos_tarifarios FROM dataset_feed f WHERE f.dataset_id=? ORDER BY f.feed_id",row.get("dataset_id")));
        }
        return rows;
    }
    @ExceptionHandler({IllegalArgumentException.class,IllegalStateException.class}) ResponseEntity<?> invalid(RuntimeException e){return ResponseEntity.status(409).body(Map.of("erro",e.getMessage()));}
    @ExceptionHandler(org.springframework.jdbc.CannotGetJdbcConnectionException.class) ResponseEntity<?> unavailable(Exception e){return ResponseEntity.status(503).body(Map.of("erro","Serviço temporariamente indisponível; a recuperar ligações à base de dados."));}
}
