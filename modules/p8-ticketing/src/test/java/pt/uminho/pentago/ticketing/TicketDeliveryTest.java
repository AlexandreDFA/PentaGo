package pt.uminho.pentago.ticketing;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.*;

class TicketDeliveryTest {
 @Test void performsInitialSendAndThreeRetriesWithoutAnotherTicket(){
  var db=mock(JdbcTemplate.class);var accounts=mock(AccountClient.class);var pdf=mock(TicketPdf.class);var mail=mock(TicketMailer.class);
  var row=Map.<String,Object>of("id_bilhete","ticket","id_compra","purchase","id_conta","account","estado","EMITIDO","percurso",Map.of());
  when(db.queryForList(startsWith("SELECT t.id_bilhete"),eq("ticket"))).thenReturn(List.of(row));
  when(accounts.email("account")).thenReturn("passenger@example.invalid");when(pdf.render(anyMap())).thenReturn(new byte[]{1});
  doThrow(new IllegalStateException("SMTP unavailable")).when(mail).send(anyString(),anyString(),any());
  var service=new TicketingService(db,mock(org.springframework.transaction.PlatformTransactionManager.class),mock(PaymentGateway.class),accounts,mock(org.apache.camel.ProducerTemplate.class),pdf,mail,mock(JourneyConfirmation.class),"unused","60,240,300",15);
  for(int n=0;n<4;n++)service.send("{\"tipo\":\"PEDIDO_ENVIO\",\"versao_esquema\":1,\"id_bilhete\":\"ticket\",\"id_conta\":\"account\",\"tentativa\":"+n+"}");
  verify(mail,times(4)).send(eq("passenger@example.invalid"),eq("ticket"),any());
  verify(db,times(3)).update(startsWith("INSERT INTO ticketing_outbox"),any(),eq(TicketingService.SEND),eq("ticket"),any(),any());
  verify(db).update(startsWith("UPDATE ticket SET estado='ENVIO_FALHADO'"),eq("ticket"));
  verify(db,never()).update(startsWith("INSERT INTO ticket("),any(Object[].class));
 }
 @Test void preservesRetryDeadlineAndDoesNotSendExpiredMessages(){
  var db=mock(JdbcTemplate.class);var accounts=mock(AccountClient.class);var pdf=mock(TicketPdf.class);var mail=mock(TicketMailer.class);
  when(db.queryForList(startsWith("SELECT t.id_bilhete"),eq("ticket"))).thenReturn(List.of(Map.of("id_compra","purchase","id_conta","account","estado","EMITIDO","percurso",Map.of())));
  when(accounts.email("account")).thenReturn("passenger@example.invalid");when(pdf.render(anyMap())).thenReturn(new byte[]{1});
  doThrow(new IllegalStateException("SMTP unavailable")).when(mail).send(anyString(),anyString(),any());
  var service=new TicketingService(db,mock(org.springframework.transaction.PlatformTransactionManager.class),mock(PaymentGateway.class),accounts,mock(org.apache.camel.ProducerTemplate.class),pdf,mail,mock(JourneyConfirmation.class),"unused","60,240,300",15);
  String deadline=java.time.Instant.now().plusSeconds(120).toString();
  service.send("{\"tipo\":\"PEDIDO_ENVIO\",\"versao_esquema\":1,\"id_bilhete\":\"ticket\",\"id_conta\":\"account\",\"prazo_envio\":\""+deadline+"\"}");
  var payload=org.mockito.ArgumentCaptor.forClass(String.class);verify(db).update(startsWith("INSERT INTO ticketing_outbox"),any(),eq(TicketingService.SEND),eq("ticket"),payload.capture(),any());
  assertThat(new tools.jackson.databind.ObjectMapper().readValue(payload.getValue(),Map.class).get("prazo_envio")).isEqualTo(deadline);
  service.send("{\"tipo\":\"PEDIDO_ENVIO\",\"versao_esquema\":1,\"id_bilhete\":\"ticket\",\"id_conta\":\"account\",\"prazo_envio\":\"2000-01-01T00:00:00Z\"}");
  verify(mail,times(1)).send(anyString(),anyString(),any());
  verify(db).update(startsWith("UPDATE ticket SET estado='ENVIO_FALHADO'"),eq("ticket"));
 }
}
