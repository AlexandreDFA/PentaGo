package pt.uminho.pentago.accounts;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.assertj.core.api.Assertions.*;
class AccountErasureTest {
    @Test void invalidSemanticEnvelopeIsRejectedDurablyInsteadOfSilentlyDiscarded() throws Exception {
        for(String body:java.util.List.of("{}","{\"versao_esquema\":1.5,\"tipo\":\"RESULTADO_ELIMINACAO\"}")) {
            var db=mock(JdbcTemplate.class);
            var service=new AccountErasure(db,mock(PassengerAccounts.class),mock(org.springframework.security.crypto.password.PasswordEncoder.class),
                mock(PlatformTransactionManager.class),mock(org.apache.camel.ProducerTemplate.class),"unused",false);
            service.acceptResult(body);
            var payload=org.mockito.ArgumentCaptor.forClass(String.class);
            verify(db).update(startsWith("INSERT INTO account_outbox"),any(),eq("pentago.contas.rejeitados"),eq("p6"),payload.capture());
            var error=new tools.jackson.databind.ObjectMapper().readValue(payload.getValue(),java.util.Map.class);
            assertThat(error).containsEntry("versao_esquema",1).containsEntry("codigo","MENSAGEM_MALFORMADA");
            assertThat(error).containsKeys("descricao_sanitizada").doesNotContainKeys("descricao","mensagem_original");
            verify(db,never()).queryForList(anyString(),any(Object[].class));
        }
    }
    @Test void failureToPersistAnInvalidEnvelopePropagatesForKafkaReplay() {
        var db=mock(JdbcTemplate.class);
        doThrow(new org.springframework.dao.TransientDataAccessResourceException("fixture outage"))
            .when(db).update(startsWith("INSERT INTO account_outbox"),any(),any(),any(),any());
        var service=new AccountErasure(db,mock(PassengerAccounts.class),mock(org.springframework.security.crypto.password.PasswordEncoder.class),
            mock(PlatformTransactionManager.class),mock(org.apache.camel.ProducerTemplate.class),"unused",false);
        assertThatThrownBy(()->service.acceptResult("{}"))
            .isInstanceOf(org.springframework.dao.TransientDataAccessResourceException.class);
    }
    @Test void databaseFailurePropagatesSoKafkaCanReplay(){
        var db=mock(JdbcTemplate.class);var manager=mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(db.queryForList(contains("FOR UPDATE"),anyString())).thenThrow(new org.springframework.dao.TransientDataAccessResourceException("fixture outage"));
        var service=new AccountErasure(db,mock(PassengerAccounts.class),mock(org.springframework.security.crypto.password.PasswordEncoder.class),manager,mock(org.apache.camel.ProducerTemplate.class),"unused",false);
        String message="""
            {"versao_esquema":1,"tipo":"RESULTADO_ELIMINACAO","origem":"P8","id_operacao":"operation","id_comando":"command","id_conta":"account","estado":"CONCLUIDO","resultado":"ANONIMIZADO"}
            """;
        assertThatThrownBy(()->service.acceptResult(message))
            .isInstanceOf(org.springframework.dao.TransientDataAccessResourceException.class);
        verify(manager).rollback(any());
    }
}
