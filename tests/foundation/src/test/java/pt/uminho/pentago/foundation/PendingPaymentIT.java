package pt.uminho.pentago.foundation;

import java.nio.file.Path;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.testcontainers.mysql.MySQLContainer;
import pt.uminho.pentago.ticketing.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class PendingPaymentIT {
 @Test void reconcilesKnownOutcomesOnceWithoutAuthorizationOrP1() throws Exception {
  try(var mysql=new MySQLContainer("mysql@sha256:32e5836cf9530d670b55a27114f647c7d6bca27efacb87b47f83b41e7362c378").withDatabaseName("personal")){
   mysql.start();var source=new DriverManagerDataSource(mysql.getJdbcUrl(),mysql.getUsername(),mysql.getPassword());var db=new JdbcTemplate(source);
   Flyway.configure().dataSource(source).locations("filesystem:"+Path.of(System.getProperty("pentago.root")).resolve("apps/ticketing-api/src/main/resources/db/migration/ticketing")).load().migrate();
   var gateway=mock(PaymentGateway.class);var confirmation=mock(JourneyConfirmation.class);
   when(gateway.status(anyString(),any(),anyString())).thenReturn(Optional.empty());
   when(gateway.status(eq("approved"),any(),eq("EUR"))).thenReturn(Optional.of(new PaymentGateway.Payment(true,"transaction-original")));
   when(gateway.status(eq("refused"),any(),eq("EUR"))).thenReturn(Optional.of(new PaymentGateway.Payment(false,null)));
   for(String id:List.of("approved","refused","unknown"))db.update("INSERT INTO purchase(id_compra,id_conta,valor,moeda,estado,percurso,preco_tipo,preco_mensagem) VALUES (?,? ,1.55,'EUR','PENDENTE','{\"segmentos\":[]}','INDICATIVO','Fixture')",id,id+"-account");
   var service=new TicketingService(db,new DataSourceTransactionManager(source),gateway,mock(AccountClient.class),mock(org.apache.camel.ProducerTemplate.class),mock(TicketPdf.class),mock(TicketMailer.class),confirmation,"unused","60,240,300",15);
   try(var tasks=Executors.newFixedThreadPool(2)){
    var a=tasks.submit(service::reconcilePending);var b=tasks.submit(service::reconcilePending);a.get(15,TimeUnit.SECONDS);b.get(15,TimeUnit.SECONDS);
   }
   service.reconcilePending();
   assertThat(db.queryForObject("SELECT estado FROM purchase WHERE id_compra='approved'",String.class)).isEqualTo("APROVADO");
   assertThat(db.queryForObject("SELECT id_transacao FROM purchase WHERE id_compra='approved'",String.class)).isEqualTo("transaction-original");
   assertThat(db.queryForObject("SELECT estado FROM purchase WHERE id_compra='refused'",String.class)).isEqualTo("RECUSADO");
   assertThat(db.queryForObject("SELECT estado FROM purchase WHERE id_compra='unknown'",String.class)).isEqualTo("PENDENTE");
   assertThat(db.queryForObject("SELECT COUNT(*) FROM ticketing_outbox WHERE topic=?",Integer.class,TicketingService.EMISSION)).isEqualTo(1);
   verify(gateway,never()).authorize(anyString(),any(),anyString());verifyNoInteractions(confirmation);
   var command="{\"tipo\":\"TRATAR_DADOS_CONTA\",\"versao_esquema\":1,\"destino\":\"P8\",\"id_mensagem\":\"erase\",\"id_operacao\":\"operation\",\"id_conta\":\"refused-account\"}";
   service.erase(command);
   assertThat(db.queryForObject("SELECT id_conta FROM purchase WHERE id_compra='refused'",String.class)).isNull();
   assertThat(db.queryForObject("SELECT COUNT(*) FROM ticketing_outbox WHERE topic=?",Integer.class,TicketingService.RESULTS)).isEqualTo(1);
   var simulator=new SimulatedPaymentGateway(new BigDecimal("100"));
   assertThat(simulator.status("approved",new BigDecimal("1.55"),"EUR")).contains(simulator.authorize("approved",new BigDecimal("1.55"),"EUR"));
  }
 }
}
