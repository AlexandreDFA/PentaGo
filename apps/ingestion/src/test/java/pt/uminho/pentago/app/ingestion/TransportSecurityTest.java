package pt.uminho.pentago.app.ingestion;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pt.uminho.pentago.contracts.TransportSecurity;
import static org.assertj.core.api.Assertions.*;
class TransportSecurityTest {
 @TempDir Path temp;
 @Test void upgradesOnlyInternalEngineAndRejectsCredentialTransportDowngrade() {
  System.setProperty("pentago.tls.enabled","true");
  try {
   assertThat(TransportSecurity.engineUrl("http://motis-a123.pentago.svc:8080")).isEqualTo("https://motis-a123.pentago.svc:8443");
   assertThatThrownBy(()->TransportSecurity.engineUrl("http://example.test:8080")).isInstanceOf(IllegalArgumentException.class);
   assertThatThrownBy(()->TransportSecurity.serviceUrl("http://account-api:8080")).isInstanceOf(IllegalArgumentException.class);
   assertThat(TransportSecurity.serviceUrl("https://account-api:8080")).isEqualTo("https://account-api:8080");
   assertThat(TransportSecurity.kafkaProperties("kafka:19092")).containsEntry("security.protocol","SSL").containsEntry("ssl.endpoint.identification.algorithm","https");
  }finally{System.clearProperty("pentago.tls.enabled");}
 }
 @Test void runtimeConversionKeepsOriginalAndIsIdempotent()throws Exception {
  Files.createDirectories(temp.resolve("data"));Path config=temp.resolve("data/config.yml");
  String original="server:\n  host: 0.0.0.0\n  port: 8080\ntimetable:\n  datasets:\n    tub:\n      rt:\n        - url: http://ingestion:8080/internal/gtfsrt/dataset/tub/trip_updates.pb\n";
  Files.writeString(config,original);KubernetesRuntime.prepareRuntimeTls(temp);String converted=Files.readString(config);
  assertThat(converted).contains("host: 127.0.0.1","http://127.0.0.1:8081/internal/gtfsrt/");
  assertThat(Files.readString(temp.resolve("data/config.before-tls.yml"))).isEqualTo(original);
  KubernetesRuntime.prepareRuntimeTls(temp);assertThat(Files.readString(config)).isEqualTo(converted);
 }
}
