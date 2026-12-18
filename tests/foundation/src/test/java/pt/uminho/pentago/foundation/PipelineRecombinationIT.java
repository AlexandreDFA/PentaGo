package pt.uminho.pentago.foundation;

import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.BooleanSupplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.apache.camel.CamelContext;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.component.kafka.KafkaConstants;
import org.apache.camel.component.kafka.consumer.KafkaManualCommit;
import org.apache.camel.model.ModelCamelContext;
import org.apache.camel.spring.boot.CamelContextConfiguration;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.mysql.MySQLContainer;
import pt.uminho.pentago.app.ingestion.IngestionApplication;
import pt.uminho.pentago.ingestion.ProgrammedPipeline;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.assertThat;

/** Adds a Kafka filter in the test composition, without modifying production filters. */
class PipelineRecombinationIT {
    private static final String APTOS = "pentago.programados.aptos";
    private static final String AUDITED = "pentago.recombinacao.aptos-auditados";
    private static final String F5 = "p7-consume-preparar-propostas";
    private static final String AUDIT = "p7-test-auditar-veredito";
    private static final String MYSQL = "mysql@sha256:32e5836cf9530d670b55a27114f647c7d6bca27efacb87b47f83b41e7362c378";
    private static final String KAFKA = "apache/kafka@sha256:852a0d49fc4e656b022e7f23785411802c9a088c78a7c5e39f33969de9c227a7";
    private static final ObjectMapper JSON = new ObjectMapper();
    @TempDir Path temp;

    @Test
    void insertsAnAuditFilterWithoutChangingF1ThroughF5() throws Exception {
        byte[] zip = fixture();
        var http = com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/feed.zip", request -> {
            request.sendResponseHeaders(200, zip.length);
            request.getResponseBody().write(zip);
            request.close();
        });
        http.start();
        try {
            var original = runTopology(false, http.getAddress().getPort());
            var recombined = runTopology(true, http.getAddress().getPort());
            assertThat(recombined.get("proposal")).isEqualTo(original.get("proposal"));
            Path evidence = Path.of(System.getProperty("pentago.recombination.evidence-dir",
                "target/recombination-evidence"));
            Files.createDirectories(evidence);
            Files.writeString(evidence.resolve("original.json"), JSON.writerWithDefaultPrettyPrinter().writeValueAsString(original));
            Files.writeString(evidence.resolve("recombined.json"), JSON.writerWithDefaultPrettyPrinter().writeValueAsString(recombined));
            Files.writeString(evidence.resolve("result.json"), JSON.writerWithDefaultPrettyPrinter().writeValueAsString(Map.of(
                "result", "PASS", "topologies", 2, "realServices", List.of("Camel", "Kafka", "MySQL", "HTTP fixture"),
                "unchangedProductionFilters", List.of("F1", "F2", "F3", "F4", "F5"),
                "sameProposalContent", true, "auditGateVerified", true, "invalidMessageRejectedInBoth", true,
                "publishedDataModified", false, "externalProvidersContacted", false)));
            System.out.println("RECOMBINATION PASS: same proposal; Kafka-only audit gate; unchanged payload; invalid v3 rejected in both topologies");
        } finally {
            http.stop(0);
        }
    }

    private Map<String, Object> runTopology(boolean audit, int httpPort) throws Exception {
        String name = audit ? "recombined" : "original";
        long started = System.nanoTime();
        // Each composition has fresh containers: no manual decisions, schema resets or inherited proposals.
        try (var mysql = new MySQLContainer(MYSQL).withDatabaseName("mobility");
             var kafka = new KafkaContainer(KAFKA).withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE", "false")) {
            mysql.start();
            kafka.start();
            String[] args = {
                "--spring.profiles.active=modules", "--server.port=0", "--server.address=127.0.0.1",
                "--spring.application.name=p7-recombination-" + name,
                "--spring.datasource.url=" + mysql.getJdbcUrl(),
                "--spring.datasource.username=" + mysql.getUsername(),
                "--spring.datasource.password=" + mysql.getPassword(),
                "--spring.datasource.hikari.read-only=false",
                "--spring.flyway.locations=classpath:db/migration/mobility",
                "--spring.flyway.table=flyway_mobility_history",
                "--pentago.kubernetes.api=http://127.0.0.1:9", "--pentago.geography.enabled=false",
                "--pentago.realtime.enabled=false", "--pentago.schedule.enabled=false",
                "--pentago.pipeline.consumers=1", "--pentago.pipeline.retry-delay-ms=100",
                "--pentago.pipeline.retry-max-delay-ms=500",
                "--pentago.integration.kafka.brokers=" + kafka.getBootstrapServers(),
                "--pentago.artifacts=" + temp.resolve(name),
                "--pentago.test.audit-enabled=" + audit, "--PENTAGO_DB_PASSWORD=unused"
            };
            try (var app = new SpringApplicationBuilder(IngestionApplication.class, AuditComposition.class).run(args)) {
                var context = app.getBean(CamelContext.class);
                var model = (ModelCamelContext) context;
                var trace = app.getBean(AuditTrace.class);
                var db = app.getBean(JdbcTemplate.class);
                var producer = app.getBean(ProducerTemplate.class);
                String f5Input = model.getRouteDefinition(F5).getInput().getUri();
                assertThat(f5Input).startsWith("kafka:" + (audit ? AUDITED : APTOS) + "?");
                db.update("UPDATE feed_source SET url=? WHERE id='tub-direct'",
                    "http://127.0.0.1:" + httpPort + "/feed.zip");
                if (audit) context.getRouteController().stopRoute(AUDIT);

                String operation = app.getBean(ProgrammedPipeline.class).request("tub", "gestor-fixture");
                if (audit) {
                    await("F4 published its verdict", () -> db.queryForObject(
                        "SELECT COUNT(*) FROM pipeline_outbox WHERE message_key=? AND topic=? AND sent=TRUE",
                        Integer.class, operation, APTOS) == 1);
                    assertThat(db.queryForObject("SELECT COUNT(*) FROM update_proposal WHERE operation_id=?",
                        Integer.class, operation)).isZero();
                    assertThat(trace.events).isEmpty();
                    System.out.println("RECOMBINATION GATE: F4 published; audit stopped; F5 produced zero proposals");
                    context.getRouteController().startRoute(AUDIT);
                }
                await("operation reaches a terminal processing state", () -> List.of("PENDING", "BLOCKED", "FAILED")
                    .contains(db.queryForObject("SELECT state FROM import_operation WHERE id=?", String.class, operation)));
                assertThat(db.queryForObject("SELECT state FROM import_operation WHERE id=?", String.class, operation))
                    .isEqualTo("PENDING");
                assertThat(db.queryForObject("SELECT COUNT(*) FROM update_proposal WHERE operation_id=?", Integer.class, operation))
                    .isEqualTo(1);
                assertThat(db.queryForObject("SELECT COUNT(*) FROM stop_time_version", Integer.class)).isZero();
                long differences = db.queryForObject("SELECT total FROM change_set WHERE operation_id=?", Long.class, operation);
                assertThat(differences).isPositive().isEqualTo(db.queryForObject(
                    "SELECT COUNT(*) FROM change_record WHERE operation_id=?", Long.class, operation));

                String verdict = db.queryForObject("SELECT payload FROM pipeline_outbox WHERE message_key=? AND topic=?",
                    String.class, operation, APTOS);
                if (audit) {
                    assertThat(trace.events).containsExactly(verdict);
                    var message = JSON.readTree(verdict);
                    assertThat(db.queryForObject("SELECT COUNT(*) FROM pipeline_inbox WHERE consumer='preparar-propostas' AND message_id=?",
                        Integer.class, message.get("id_mensagem").asText())).isEqualTo(1);
                }
                // The transparent auditor must not turn an unsupported contract into an accepted proposal.
                String invalid = JSON.writeValueAsString(Map.of("id_mensagem", UUID.randomUUID().toString(),
                    "id_lote", UUID.randomUUID().toString(), "id_conjunto_dados", "tub",
                    "versao_esquema", 3, "tipo", "VEREDITO_LOTE"));
                producer.sendBodyAndHeader("kafka:" + APTOS + "?brokers=" + kafka.getBootstrapServers() + "&requestRequiredAcks=all",
                    invalid, KafkaConstants.KEY, "invalid-contract-fixture");
                await("F5 rejects the unsupported v3 contract", () -> db.queryForObject(
                    "SELECT COUNT(*) FROM pipeline_outbox WHERE topic='pentago.programados.rejeitados' "
                        + "AND JSON_UNQUOTE(JSON_EXTRACT(payload,'$.mensagem_original'))=?",
                    Integer.class, invalid) > 0);
                assertThat(db.queryForObject("SELECT COUNT(*) FROM update_proposal", Integer.class)).isEqualTo(1);
                if (audit) assertThat(trace.events).containsExactly(verdict, invalid);
                else assertThat(trace.events).isEmpty();

                var proposal = JSON.readTree(db.queryForObject("SELECT payload FROM pipeline_outbox "
                    + "WHERE message_key=? AND topic='pentago.programados.propostas'", String.class, operation));
                assertThat(proposal.get("total_registos").asLong()).isEqualTo(differences);
                var signature = Map.of("estado", proposal.get("estado").asText(),
                    "total_registos", differences, "resumo", JSON.convertValue(proposal.get("resumo"), Map.class));
                var result = new LinkedHashMap<String, Object>();
                result.put("topology", audit ? "F4 -> aptos -> Auditoria -> aptos-auditados -> F5" : "F4 -> aptos -> F5");
                result.put("proposal", signature);
                result.put("proposalCount", 1);
                result.put("f4VerdictSha256", sha256(verdict));
                result.put("auditedPayloadSha256", audit ? sha256(trace.events.peek()) : "not applicable");
                result.put("auditMessages", trace.events.size());
                result.put("auditGateVerified", audit);
                result.put("invalidContractRejected", true);
                result.put("durationSeconds", Duration.ofNanos(System.nanoTime() - started).toMillis() / 1000.0);
                System.out.println("RECOMBINATION " + name + ": " + JSON.writeValueAsString(result));
                return result;
            }
        }
    }

    private static void await(String description, BooleanSupplier condition) throws Exception {
        long end = System.nanoTime() + Duration.ofSeconds(120).toNanos();
        while (System.nanoTime() < end) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(100);
        }
        assertThat(condition.getAsBoolean()).as(description).isTrue();
    }

    static final class AuditTrace {
        final ConcurrentLinkedQueue<String> events = new ConcurrentLinkedQueue<>();
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class AuditComposition {
        @Bean AuditTrace auditTrace() { return new AuditTrace(); }

        @Bean CamelContextConfiguration topology(
                @Value("${pentago.test.audit-enabled:false}") boolean enabled,
                @Value("${pentago.integration.kafka.brokers}") String brokers) {
            return new CamelContextConfiguration() {
                public void beforeApplicationStart(CamelContext context) {
                    if (!enabled) return;
                    try (var admin = Admin.create(Map.of("bootstrap.servers", brokers))) {
                        admin.createTopics(List.of(new NewTopic(AUDITED, 2, (short) 1))).all().get();
                        var input = ((ModelCamelContext) context).getRouteDefinition(F5).getInput();
                        String uri = input.getUri();
                        if (!uri.startsWith("kafka:" + APTOS + "?")) throw new IllegalStateException("Unexpected F5 connector");
                        input.setUri(uri.replace("kafka:" + APTOS + "?", "kafka:" + AUDITED + "?"));
                    } catch (Exception error) {
                        throw new IllegalStateException("Cannot compose isolated audit topology", error);
                    }
                }
                public void afterApplicationStart(CamelContext context) { }
            };
        }

        @Bean
        @ConditionalOnProperty(name = "pentago.test.audit-enabled", havingValue = "true")
        RouteBuilder auditRoute(ProducerTemplate producer, AuditTrace trace,
                @Value("${pentago.integration.kafka.brokers}") String brokers) {
            return new RouteBuilder() {
                public void configure() {
                    from("kafka:" + APTOS + "?brokers=" + brokers
                        + "&groupId=pentago-recombination-audit&autoOffsetReset=earliest"
                        + "&autoCommitEnable=false&allowManualCommit=true&maxPollRecords=1")
                        .routeId(AUDIT).process(exchange -> {
                            String payload = exchange.getIn().getBody(String.class);
                            producer.sendBodyAndHeader("kafka:" + AUDITED + "?brokers=" + brokers + "&requestRequiredAcks=all",
                                payload, KafkaConstants.KEY, exchange.getIn().getHeader(KafkaConstants.KEY));
                            trace.events.add(payload);
                            LoggerFactory.getLogger(PipelineRecombinationIT.class)
                                .info("RECOMBINATION AUDIT forwarded sha256={}", sha256(payload));
                            exchange.getIn().getHeader(KafkaConstants.MANUAL_COMMIT, KafkaManualCommit.class).commit();
                        });
                }
            };
        }
    }

    private static String sha256(String value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    private static byte[] fixture() throws Exception {
        var files = Map.of(
            "agency", "agency_id,agency_name,agency_url,agency_timezone\na,TUB fixture,https://www.tub.pt,Europe/Lisbon\n",
            "routes", "route_id,agency_id,route_short_name,route_type\nr,a,1,3\n",
            "stops", "stop_id,stop_name,stop_lat,stop_lon\na,Origem,41.55,-8.42\nb,Destino,41.56,-8.43\n",
            "trips", "route_id,service_id,trip_id\nr,s,t\n",
            "stop_times", "trip_id,arrival_time,departure_time,stop_id,stop_sequence\nt,25:00:00,25:00:00,a,1\nt,25:10:00,25:10:00,b,2\n",
            "calendar", "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\ns,1,1,1,1,1,1,1,20260101,20271231\n");
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            for (var entry : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey() + ".txt"));
                zip.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }
}
