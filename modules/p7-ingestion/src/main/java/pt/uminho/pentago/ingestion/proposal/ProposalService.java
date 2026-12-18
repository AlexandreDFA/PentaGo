package pt.uminho.pentago.ingestion.proposal;

import java.util.Map;
import java.util.Objects;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import pt.uminho.pentago.ingestion.messaging.Outbox;
import pt.uminho.pentago.ingestion.messaging.PipelineMessage;
import pt.uminho.pentago.ingestion.support.PipelineStates;

/**
 * F5 and administrative decision. A proposal waiting for the Gestor releases the
 * feed worker: active_operation is cleared as soon as the proposal is durable.
 */
public final class ProposalService {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final Outbox outbox;

    public ProposalService(JdbcTemplate db, TransactionTemplate tx, Outbox outbox) {
        this.db = db;
        this.tx = tx;
        this.outbox = outbox;
    }

    public void prepare(PipelineMessage message) {
        message.requireV4();
        if (!"VEREDITO_LOTE".equals(message.type())) throw new IllegalArgumentException("Veredito esperado");
        long total=pt.uminho.pentago.ingestion.messaging.ArtifactChannel.requiredNumber(message,"total_registos");
        long inserted=pt.uminho.pentago.ingestion.messaging.ArtifactChannel.requiredNumber(message,"inserir");
        long changed=pt.uminho.pentago.ingestion.messaging.ArtifactChannel.requiredNumber(message,"modificar");
        long removed=pt.uminho.pentago.ingestion.messaging.ArtifactChannel.requiredNumber(message,"eliminar");
        if (Math.addExact(Math.addExact(inserted,changed),removed)!=total) throw new IllegalArgumentException("Totais do lote inconsistentes");
        boolean unchanged=message.unchanged(total);
        java.util.UUID.fromString(message.string("versao_map"));
        Object base=message.get("publicacao_base");
        Long publication=base==null?null:pt.uminho.pentago.ingestion.messaging.ArtifactChannel.requiredNumber(message,"publicacao_base");
        if(publication!=null&&publication<1)throw new IllegalArgumentException("Publicação base inválida");
        long critical=pt.uminho.pentago.ingestion.messaging.ArtifactChannel.requiredNumber(message,"n_criticos");
        boolean apt=critical==0;
        if (!Objects.equals(message.string("resultado"),apt?"Apto":"Bloqueado"))
            throw new IllegalArgumentException("Veredito incompatível com a validação");
        String state=apt?(unchanged?"UNCHANGED":"PENDING"):"BLOCKED";
        db.update("INSERT INTO update_proposal(operation_id,base_publication,state) VALUES (?,?,?)",message.operationId(),publication,state);
        if (apt && total>0) {
            var proposal=message.selectContent("total_registos","versao_map","publicacao_base");
            proposal.put("publicacao_base",publication);
            proposal.put("estado","pendente_confirmacao");
            proposal.put("ref_alteracoes","/api/admin/importacoes/"+message.operationId()+"/diferencas");
            proposal.put("ref_validacao","/api/admin/importacoes/"+message.operationId()+"/erros");
            proposal.put("ref_transformacoes","/api/admin/importacoes/"+message.operationId()+"/transformacoes");
            proposal.put("resumo",Map.of("inserir",inserted,"modificar",changed,"eliminar",removed));
            outbox.enqueue("propostas",message.operationId(),message.feed(),"PROPOSTA",proposal);
        }
    }

    public void decide(String operationId, boolean approve, String actor, String reason) {
        tx.executeWithoutResult(status -> {
            var rows = db.queryForList("SELECT p.*,o.feed_version,o.feed_id FROM update_proposal p "
                + "JOIN import_operation o ON o.id=p.operation_id WHERE p.operation_id=? FOR UPDATE", operationId);
            if (rows.isEmpty() || !"PENDING".equals(rows.getFirst().get("state")))
                throw new IllegalStateException("Proposta não está pendente");
            var proposal = rows.getFirst();
            if(approve) {
                var version=db.queryForMap("SELECT preparation_profile,validation_profile FROM feed_version WHERE id=?",proposal.get("feed_version"));
                if(!pt.uminho.pentago.ingestion.canonical.CanonicalGtfs.CANONICAL_PREPARATION_PROFILE.equals(version.get("preparation_profile"))
                    ||!pt.uminho.pentago.ingestion.validation.CanonicalValidator.VALIDATION_PROFILE.equals(version.get("validation_profile")))
                    throw new IllegalStateException("Proposta de perfil anterior; reprocessar antes da aprovação");
            }
            Long head = db.queryForObject(
                "SELECT publication_id FROM publication_head WHERE id=1 FOR UPDATE", Long.class);
            if (!PublicationBase.sameFeed(db, proposal.get("base_publication"), head, proposal.get("feed_id").toString()))
                throw new IllegalStateException("Proposta obsoleta; repetir importação");
            db.update("UPDATE import_operation SET base_publication=? WHERE id=?",head,operationId);
            db.update("UPDATE update_proposal SET base_publication=? WHERE operation_id=?",head,operationId);
            db.update("UPDATE update_proposal SET state=?,decision_by=?,decision_reason=?,"
                    + "decided_at=CURRENT_TIMESTAMP WHERE operation_id=?",
                approve ? "APPROVED" : "REJECTED", actor, reason, operationId);
            db.update("UPDATE correction_revision SET state=? WHERE id IN "
                    + "(SELECT correction_id FROM correction_application WHERE operation_id=?) "
                    + "AND state='PROPOSED'", approve ? "APPROVED" : "REJECTED", operationId);
            PipelineStates.setState(db, operationId, approve ? "APPROVED" : "REJECTED");
        });
    }
}
