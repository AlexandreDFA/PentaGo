package pt.uminho.pentago.ingestion;

import java.util.LinkedHashMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.TransactionStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import pt.uminho.pentago.ingestion.messaging.Outbox;
import pt.uminho.pentago.ingestion.messaging.PipelineMessage;
import pt.uminho.pentago.ingestion.proposal.ProposalService;
import pt.uminho.pentago.ingestion.validation.ValidationClassifier;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AutonomousFiltersTest {
    @TempDir Path temp;
    private PipelineMessage message(long critical) {
        var fields=new LinkedHashMap<String,Object>();
        fields.put("versao_esquema",4);fields.put("protocolo",4);fields.put("id_lote","00000000-0000-0000-0000-000000000001");
        fields.put("id_mensagem","00000000-0000-0000-0000-000000000002");fields.put("id_conjunto_dados","tub");
        fields.put("tipo","VERIFICACAO_CONCLUIDA");fields.put("n_criticos",critical);
        fields.put("total_registos",5);fields.put("inserir",3);fields.put("modificar",1);fields.put("eliminar",1);
        fields.put("versao_map","00000000-0000-0000-0000-000000000003");fields.put("publicacao_base",3);
        return PipelineMessage.from(fields);
    }

    @Test void classifierUsesOnlyTheReceivedResult() {
        var outbox=mock(Outbox.class);
        new ValidationClassifier(outbox).classify(message(0));
        verify(outbox).enqueue(eq("aptos"),anyString(),eq("tub"),eq("VEREDITO_LOTE"),argThat(body->body.get("resultado").equals("Apto")));
        assertThat(ValidationClassifier.outputs(message(2))).extracting(ValidationClassifier.Output::channel)
            .containsExactly("aptos","erros-validacao");
        assertThatThrownBy(()->ValidationClassifier.outputs(message(-1))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void proposalDoesNotQueryOtherFiltersAndRejectsInconsistentTotals() {
        var db=mock(JdbcTemplate.class,call->{
            if(call.getMethod().getName().startsWith("query"))throw new AssertionError("F5 tentou consultar outro repositório");
            return org.mockito.Answers.RETURNS_DEFAULTS.answer(call);
        });
        var outbox=mock(Outbox.class);var service=new ProposalService(db,null,outbox);
        var fields=new LinkedHashMap<String,Object>(message(0).content());
        fields.put("versao_esquema",4);fields.put("id_lote",message(0).operationId());fields.put("id_conjunto_dados","tub");
        fields.put("id_mensagem",message(0).id());
        fields.put("tipo","VEREDITO_LOTE");fields.put("resultado","Apto");
        service.prepare(PipelineMessage.from(fields));
        verify(outbox).enqueue(eq("propostas"),anyString(),eq("tub"),eq("PROPOSTA"),anyMap());
        clearInvocations(db,outbox);fields.put("total_registos",6);
        assertThatThrownBy(()->service.prepare(PipelineMessage.from(fields))).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(db,outbox);
        fields.put("total_registos",5);fields.put("publicacao_base","3");
        assertThatThrownBy(()->service.prepare(PipelineMessage.from(fields))).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(db,outbox);
    }

    @Test void missingValidationCountCannotBecomeAnApprovedProposal() {
        var fields=new LinkedHashMap<String,Object>(message(0).content());
        fields.put("versao_esquema",4);fields.put("id_lote",message(0).operationId());fields.put("id_conjunto_dados","tub");
        fields.put("id_mensagem",message(0).id());
        fields.put("tipo","VERIFICACAO_CONCLUIDA");fields.remove("n_criticos");
        assertThatThrownBy(()->ValidationClassifier.outputs(PipelineMessage.from(fields))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void oldAndFractionalProtocolsAreExplicitlyRejected() {
        for(Number schema:java.util.List.of(2,3,4.5)) {
            var fields=new LinkedHashMap<String,Object>(message(0).content());
            fields.put("versao_esquema",schema);
            assertThatThrownBy(()->ValidationClassifier.outputs(PipelineMessage.from(fields)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("ESQUEMA_NAO_SUPORTADO");
        }
    }

    @Test void proposalAndVisibleOperationStateCommitInTheSameTransaction() {
        var current=new AtomicInteger();var next=new AtomicInteger();
        var proposalTransaction=new AtomicInteger();var stateTransaction=new AtomicInteger();
        var db=mock(JdbcTemplate.class,call->{
            if(call.getMethod().getName().equals("queryForObject"))
                return call.getArgument(1)==String.class?"VALIDATING":false;
            if(call.getMethod().getName().equals("update")) {
                String sql=call.getArgument(0);
                if(sql.startsWith("INSERT INTO update_proposal"))proposalTransaction.set(current.get());
                if(sql.startsWith("UPDATE import_operation SET state="))stateTransaction.set(current.get());
                return 1;
            }
            return org.mockito.Answers.RETURNS_DEFAULTS.answer(call);
        });
        var tx=mock(TransactionTemplate.class);
        doAnswer(call->{
            current.set(next.incrementAndGet());
            @SuppressWarnings("unchecked") var work=(java.util.function.Consumer<TransactionStatus>)call.getArgument(0);
            try { work.accept(mock(TransactionStatus.class)); } finally {current.set(0);}
            return null;
        }).when(tx).executeWithoutResult(any());
        var pipeline=new ProgrammedPipeline(db,tx,mock(org.apache.camel.ProducerTemplate.class),temp);
        var fields=new LinkedHashMap<String,Object>(message(0).content());
        fields.put("versao_esquema",4);fields.put("id_lote",message(0).operationId());fields.put("id_mensagem",message(0).id());
        fields.put("id_conjunto_dados","tub");fields.put("tipo","VEREDITO_LOTE");fields.put("resultado","Apto");
        pipeline.consume("preparar-propostas",new tools.jackson.databind.ObjectMapper().writeValueAsString(fields));
        assertThat(proposalTransaction.get()).isPositive().isEqualTo(stateTransaction.get());
    }
}
