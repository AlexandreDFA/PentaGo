package pt.uminho.pentago.favorites;
import org.junit.jupiter.api.Test;
import org.apache.camel.support.DefaultExchange;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.component.kafka.KafkaConstants;
import org.apache.camel.component.kafka.consumer.KafkaManualCommit;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.*;
class FavoriteRejectionTest {
 @Test void validErasureCommitsItsResultBeforeAcknowledgingKafka(){
  var db=mock(JdbcTemplate.class);var commit=mock(KafkaManualCommit.class);var manager=mock(PlatformTransactionManager.class);
  var service=new FavoriteRoutes(db,manager,"unused",false);
  var exchange=new DefaultExchange(new DefaultCamelContext());
  exchange.getMessage().setBody("{\"tipo\":\"TRATAR_DADOS_CONTA\",\"destino\":\"P4\",\"id_conta\":\"account\",\"id_mensagem\":\"command\",\"id_operacao\":\"operation\",\"versao_esquema\":1}");
  exchange.getMessage().setHeader(KafkaConstants.MANUAL_COMMIT,commit);
  service.erase(exchange);
  var ordered=inOrder(db,manager,commit);
  ordered.verify(db).update("DELETE FROM favorite WHERE account_id=?","account");
  ordered.verify(db).update(startsWith("INSERT INTO account_outbox"),any(),eq("pentago.contas.eliminacao.resultados"),eq("account"),any());
  ordered.verify(manager).commit(any());
  ordered.verify(commit).commit();
 }
 @Test void rejectsUnsupportedIncompleteAndUnreadableCommandsWithoutDeletingFavorites() throws Exception {
  for(String body:java.util.List.of("not-json","null","[]","{}",
    "{\"tipo\":\"TRATAR_DADOS_CONTA\",\"destino\":\"P4\",\"id_conta\":\"account\",\"id_mensagem\":\"command\",\"id_operacao\":\"operation\",\"versao_esquema\":2}",
    "{\"tipo\":\"TRATAR_DADOS_CONTA\",\"destino\":\"P4\",\"id_conta\":\"account\",\"id_mensagem\":\"command\",\"id_operacao\":\"operation\",\"versao_esquema\":1.5}",
    "{\"tipo\":\"TRATAR_DADOS_CONTA\",\"destino\":\"P4\",\"id_conta\":\"account\",\"id_mensagem\":\"command\",\"versao_esquema\":1}")){
   var db=mock(JdbcTemplate.class);var commit=mock(KafkaManualCommit.class);
   var service=new FavoriteRoutes(db,mock(PlatformTransactionManager.class),"unused",false);
   var exchange=new DefaultExchange(new DefaultCamelContext());exchange.getMessage().setBody(body);exchange.getMessage().setHeader(KafkaConstants.MANUAL_COMMIT,commit);
   service.erase(exchange);
   var ordered=inOrder(db,commit);
   ordered.verify(db).update(startsWith("INSERT INTO account_outbox"),any(),eq("pentago.contas.rejeitados"),eq("p4"),any());
   ordered.verify(commit).commit();
   var payload=org.mockito.ArgumentCaptor.forClass(String.class);
   verify(db).update(startsWith("INSERT INTO account_outbox"),any(),eq("pentago.contas.rejeitados"),eq("p4"),payload.capture());
   var rejected=new tools.jackson.databind.ObjectMapper().readValue(payload.getValue(),java.util.Map.class);
   assertThat(rejected).containsKeys("descricao_sanitizada").doesNotContainKeys("descricao");
   verify(db,never()).update(startsWith("DELETE FROM favorite"),any(Object[].class));
  }
 }
 @Test void commitsOnlyAfterRejectionIsDurable(){
  var db=mock(JdbcTemplate.class);var commit=mock(KafkaManualCommit.class);
  var service=new FavoriteRoutes(db,mock(PlatformTransactionManager.class),"unused",false);
  var exchange=new DefaultExchange(new DefaultCamelContext());exchange.getMessage().setBody("{}");exchange.getMessage().setHeader(KafkaConstants.MANUAL_COMMIT,commit);
  doThrow(new IllegalStateException("database unavailable")).when(db).update(startsWith("INSERT INTO account_outbox"),any(),any(),any(),any());
  assertThatThrownBy(()->service.erase(exchange)).isInstanceOf(IllegalStateException.class);verifyNoInteractions(commit);
  reset(db);service.erase(exchange);verify(commit).commit();
 }
}
