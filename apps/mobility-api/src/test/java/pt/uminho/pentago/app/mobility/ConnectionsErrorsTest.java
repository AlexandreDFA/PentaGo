package pt.uminho.pentago.app.mobility;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
class ConnectionsErrorsTest {
 @Test void databaseOutageIsNotAnInvalidPassengerRequest() {
  var controller=new ConnectionsController(null);
  assertThat(controller.failed(new org.springframework.jdbc.CannotGetJdbcConnectionException("fixture")).getStatusCode().value()).isEqualTo(503);
  assertThat(controller.failed(new IllegalArgumentException("fixture")).getStatusCode().value()).isEqualTo(400);
 }
}
