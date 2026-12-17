package pt.uminho.pentago.foundation;

import java.nio.file.*;
import java.net.URI;
import java.net.http.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.MountableFile;
import pt.uminho.pentago.app.account.AccountApplication;
import pt.uminho.pentago.contracts.TransportSecurity;
import static org.assertj.core.api.Assertions.*;

class SpringTlsIT {
 @Test void actualApplicationServesHttpsAndReadsMysqlThroughVerifiedTls()throws Exception {
  Path tls=Path.of(System.getProperty("pentago.root"),".local/validation/rnf-current/tls");
  TransportSecurity.configure(tls.resolve("ca.crt"));
  try(var mysql=new MySQLContainer("mysql@sha256:32e5836cf9530d670b55a27114f647c7d6bca27efacb87b47f83b41e7362c378")
    .withCopyFileToContainer(MountableFile.forHostPath(tls.resolve("ca.crt").toString(),0444),"/tls/ca.crt")
    .withCopyFileToContainer(MountableFile.forHostPath(tls.resolve("mysql/tls.crt").toString(),0444),"/tls/tls.crt")
    .withCopyFileToContainer(MountableFile.forHostPath(tls.resolve("mysql/tls.key").toString(),0444),"/tls/tls.key")
    .withUrlParam("sslMode","VERIFY_IDENTITY").withCommand("--require-secure-transport=ON","--ssl-ca=/tls/ca.crt","--ssl-cert=/tls/tls.crt","--ssl-key=/tls/tls.key")) {
   mysql.start();
   try(var app=new SpringApplicationBuilder(AccountApplication.class).run("--server.address=127.0.0.1","--server.port=0",
    "--server.ssl.enabled=true","--server.ssl.key-store="+tls.resolve("account-api/server.p12").toUri(),"--server.ssl.key-store-type=PKCS12","--server.ssl.key-store-password="+Files.readString(tls.resolve("password")).strip(),
    "--spring.datasource.url="+mysql.getJdbcUrl(),"--spring.datasource.username="+mysql.getUsername(),"--spring.datasource.password="+mysql.getPassword(),
    "--spring.flyway.enabled=false","--pentago.modules.enabled=false","--spring.security.user.name=fixture","--spring.security.user.password=synthetic-fixture")) {
    int port=((WebServerApplicationContext)app).getWebServer().getPort();
    var client=HttpClient.newHttpClient();
    var response=client.send(HttpRequest.newBuilder(URI.create("https://localhost:"+port+"/actuator/health")).build(),HttpResponse.BodyHandlers.ofString());
    assertThat(response.statusCode()).isEqualTo(200);assertThat(response.body()).contains("\"status\":\"UP\"");
    assertThat(response.sslSession()).isPresent();
    var connection=app.getBean(javax.sql.DataSource.class).getConnection();
    try(connection;var query=connection.createStatement();var cipher=query.executeQuery("SHOW SESSION STATUS LIKE 'Ssl_cipher'")){assertThat(cipher.next()).isTrue();assertThat(cipher.getString(2)).isNotBlank();}
    System.out.println("TLS evidence: actual Account API HTTPS health UP, verified Hikari/MySQL cipher, no plaintext credential hop");
   }
  }
 }
}
