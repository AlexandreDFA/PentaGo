package pt.uminho.pentago.ingestion.validation;

import java.util.Map;
import pt.uminho.pentago.ingestion.messaging.Outbox;
import pt.uminho.pentago.ingestion.messaging.PipelineMessage;

/**
 * F4 — classifies validation findings. MobilityData severity is preserved; only
 * PentaGo blocking decisions determine whether the candidate may proceed.
 */
public final class ValidationClassifier {
    private final Outbox outbox;

    public ValidationClassifier(Outbox outbox) {
        this.outbox = outbox;
    }

    public void classify(PipelineMessage message) {
        for (var output:outputs(message)) outbox.enqueue(output.channel(),message.operationId(),message.feed(),output.type(),output.data());
    }

    public record Output(String channel, String type, Map<String,Object> data) {}

    /** Same pure transformation in the embedded route and standalone replicas. */
    public static java.util.List<Output> outputs(PipelineMessage message) {
        message.requireV4();
        if (!"VERIFICACAO_CONCLUIDA".equals(message.type()))
            throw new IllegalArgumentException("Tipo de verificação desconhecido");
        long critical = pt.uminho.pentago.ingestion.messaging.ArtifactChannel.requiredNumber(message,"n_criticos");
        var data = message.selectContent("id_conjunto","versao_base","total_registos","inserir","modificar","eliminar",
            "versao_map","publicacao_base","n_criticos");
        long total = pt.uminho.pentago.ingestion.messaging.ArtifactChannel.requiredNumber(message,"total_registos");
        data.put("sem_alteracoes",message.unchanged(total));
        data.put("resultado", critical == 0 ? "Apto" : "Bloqueado");
        if (critical == 0) return java.util.List.of(new Output("aptos","VEREDITO_LOTE",data));
        return java.util.List.of(new Output("aptos","VEREDITO_LOTE",data),
            new Output("erros-validacao","ERROS_VALIDACAO",Map.of("n_criticos",critical,
                "resultado_lote","bloqueado","ref_validacao","/api/admin/importacoes/"+message.operationId()+"/erros")));
    }
}
