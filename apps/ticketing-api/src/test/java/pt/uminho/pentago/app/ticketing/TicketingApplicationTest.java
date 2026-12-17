package pt.uminho.pentago.app.ticketing;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.apache.camel.CamelContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import static org.assertj.core.api.Assertions.assertThat;

/** Boots HTTP, security and Camel. Real database checks live in FoundationIT. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration",
        "management.endpoint.health.group.readiness.include=readinessState",
        "pentago.ticketing.kafka.enabled=false",
        "PENTAGO_DB_PASSWORD=unused-test-only"
})
class TicketingApplicationTest {
    @LocalServerPort int port;
    @Autowired CamelContext camel;

    @Test
    void startsCamelAndExposesOnlyHealth() throws Exception {
        assertThat(camel.isStarted()).isTrue();
        try (var client = HttpClient.newHttpClient()) {
            var base = "http://127.0.0.1:" + port;
            var health = client.send(HttpRequest.newBuilder(URI.create(base + "/actuator/health/liveness")).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(health.statusCode()).isEqualTo(200);
            assertThat(health.body()).contains("UP").doesNotContain("components");
            var denied = client.send(HttpRequest.newBuilder(URI.create(base + "/actuator/env")).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(denied.statusCode()).isEqualTo(403);
        }
    }
}
