package pt.uminho.pentago.foundation;

import java.net.URI;
import java.net.ServerSocket;
import java.net.InetAddress;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.camel.CamelContext;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.component.jackson3.JacksonDataFormat;
import org.apache.camel.component.kafka.KafkaConstants;
import org.apache.camel.component.kafka.consumer.KafkaManualCommit;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.MountableFile;
import pt.uminho.pentago.app.account.AccountApplication;
import pt.uminho.pentago.app.ingestion.IngestionApplication;
import pt.uminho.pentago.app.mobility.MobilityApplication;
import pt.uminho.pentago.app.ticketing.TicketingApplication;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Disposable real services and technical fixtures; not business contracts. */
class FoundationIT {
    private static final String PASSWORD = "foundation_test_only_" + UUID.randomUUID().toString().replace("-", "");
    private static final String MYSQL_IMAGE = "mysql@sha256:32e5836cf9530d670b55a27114f647c7d6bca27efacb87b47f83b41e7362c378";
    private static final String KAFKA_IMAGE = "apache/kafka@sha256:852a0d49fc4e656b022e7f23785411802c9a088c78a7c5e39f33969de9c227a7";
    public record Probe(String eventId, String payload) {}

    @Test
    void validatesDatabaseOwnershipKafkaRecoveryAndHealth() throws Exception {
        Path root = Path.of(System.getProperty("pentago.root"));
        // Pin random available ports: Docker can reallocate unspecified bindings on restart.
        int mysqlPort = availablePort();
        int kafkaPort = availablePort();
        try (var mysql = new MySQLContainer(MYSQL_IMAGE)
                .withCreateContainerCmdModifier(cmd -> cmd.getHostConfig().withPortBindings(
                        new PortBinding(Ports.Binding.bindIpAndPort("127.0.0.1", mysqlPort), new ExposedPort(3306))))
                .withDatabaseName("bootstrap")
                .withUsername("bootstrap")
                .withPassword(PASSWORD)
                .withEnv("MYSQL_ROOT_PASSWORD", PASSWORD)
                .withEnv("INGESTION_DB_PASSWORD", PASSWORD)
                .withEnv("MOBILITY_DB_PASSWORD", PASSWORD)
                .withEnv("ACCOUNT_DB_PASSWORD", PASSWORD)
                .withEnv("TICKETING_DB_PASSWORD", PASSWORD)
                .withCopyFileToContainer(MountableFile.forHostPath(root.resolve("infrastructure/mysql/10-bootstrap.sh")),
                        "/docker-entrypoint-initdb.d/10-bootstrap.sh");
             var kafka = new KafkaContainer(KAFKA_IMAGE)
                     .withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE", "false")
                     .withCreateContainerCmdModifier(cmd -> cmd.getHostConfig().withPortBindings(
                             new PortBinding(Ports.Binding.bindIpAndPort("127.0.0.1", kafkaPort), new ExposedPort(9092))))) {
            mysql.start();
            kafka.start();
            var contexts = new ArrayList<ConfigurableApplicationContext>();
            try {
                // Only one application at a time: selected execution on 16 GB.
                for (var entry : new Object[][]{
                        {AccountApplication.class, "account", "account_owner", "pentago_personal"},
                        {TicketingApplication.class, "ticketing", "ticketing_owner", "pentago_personal"},
                        {IngestionApplication.class, "mobility", "ingestion_owner", "pentago_mobility"},
                        {MobilityApplication.class, "", "mobility_reader", "pentago_mobility"}}) {
                    try (var app = start((Class<?>) entry[0], mysql, (String) entry[2], (String) entry[3], (String) entry[1])) {
                        assertHealth(app, "readiness", 200);
                        assertHealth(app, "liveness", 200);
                        assertThat(app.getBean(CamelContext.class).isStarted()).isTrue();
                        if (!entry[1].equals("")) {
                            var jdbc = app.getBean(JdbcTemplate.class);
                            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM flyway_" + entry[1] + "_history WHERE success=1 AND version='1'", Integer.class)).isEqualTo(1);
                            assertThat(jdbc.queryForObject("SELECT CAST('25:10:00' AS TIME)", String.class)).isEqualTo("25:10:00");
                        }
                    }
                }
                denied(mysql, "mobility_reader", "pentago_mobility", "INSERT INTO foundation_mobility_probe(event_id,payload) VALUES ('forbidden','x')");
                denied(mysql, "ingestion_owner", "pentago_mobility", "SELECT * FROM pentago_personal.foundation_account_probe");
                denied(mysql, "account_owner", "pentago_personal", "SELECT * FROM foundation_ticketing_probe");
                denied(mysql, "ticketing_owner", "pentago_personal", "SELECT * FROM foundation_account_probe");
                denied(mysql, "account_owner", "pentago_personal", "ALTER TABLE foundation_ticketing_probe ADD COLUMN forbidden INT");

                String topic = "pentago.foundation." + UUID.randomUUID().toString().replace("-", "");
                try (var admin = Admin.create(Map.of("bootstrap.servers", kafka.getBootstrapServers()))) {
                    admin.createTopics(java.util.List.of(new NewTopic(topic, 1, (short) 1))).all().get(30, TimeUnit.SECONDS);
                }
                var app = start(IngestionApplication.class, mysql, "ingestion_owner", "pentago_mobility", "mobility");
                contexts.add(app);
                var jdbc = app.getBean(JdbcTemplate.class);
                jdbc.update("INSERT INTO foundation_mobility_probe(event_id,payload) VALUES ('before-restart','persistent')");
                var camel = app.getBean(CamelContext.class);
                camel.addRoutes(new RouteBuilder() {
                    @Override public void configure() {
                        from("direct:foundation-publish").routeId("test-foundation-publish")
                                .marshal(new JacksonDataFormat(Probe.class))
                                .to("kafka:" + topic + "?brokers=" + kafka.getBootstrapServers() + "&requestRequiredAcks=all");
                    }
                });
                try (ProducerTemplate producer = camel.createProducerTemplate()) {
                    producer.sendBodyAndHeader("direct:foundation-publish", new Probe("after-restart", "fundação"), KafkaConstants.KEY, "after-restart");
                }
                // Queued event must survive a broker restart before any consumer runs.
                kafka.getDockerClient().restartContainerCmd(kafka.getContainerId()).exec();
                awaitKafka(kafka);

                mysql.getDockerClient().stopContainerCmd(mysql.getContainerId()).exec();
                assertHealth(app, "liveness", 200);
                assertHealth(app, "readiness", 503);
                mysql.getDockerClient().startContainerCmd(mysql.getContainerId()).exec();
                awaitSql(mysql);
                awaitApplicationDatabase(jdbc);
                assertThat(jdbc.queryForObject("SELECT payload FROM foundation_mobility_probe WHERE event_id='before-restart'", String.class)).isEqualTo("persistent");
                assertHealth(app, "readiness", 200);

                var received = new AtomicInteger();
                camel.addRoutes(new RouteBuilder() {
                    @Override public void configure() {
                        from("kafka:" + topic + "?brokers=" + kafka.getBootstrapServers()
                                + "&groupId=foundation-check&autoOffsetReset=earliest&autoCommitEnable=false&allowManualCommit=true")
                                .routeId("test-foundation-consume")
                                .unmarshal(new JacksonDataFormat(Probe.class))
                                .process(exchange -> {
                                    Probe probe = exchange.getMessage().getBody(Probe.class);
                                    jdbc.update("INSERT IGNORE INTO foundation_mobility_probe(event_id,payload) VALUES (?,?)", probe.eventId(), probe.payload());
                                    exchange.getMessage().getHeader(KafkaConstants.MANUAL_COMMIT, KafkaManualCommit.class).commit();
                                    received.incrementAndGet();
                                });
                    }
                });
                awaitCount(received, 1);
                try (ProducerTemplate producer = camel.createProducerTemplate()) {
                    producer.sendBodyAndHeader("direct:foundation-publish", new Probe("after-restart", "fundação"), KafkaConstants.KEY, "after-restart");
                }
                awaitCount(received, 2);
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM foundation_mobility_probe WHERE event_id='after-restart'", Integer.class)).isEqualTo(1);
                assertThat(jdbc.queryForObject("SELECT payload FROM foundation_mobility_probe WHERE event_id='after-restart'", String.class)).isEqualTo("fundação");
            } finally {
                for (var app : contexts) app.close();
            }
        }
    }

    private ConfigurableApplicationContext start(Class<?> main, MySQLContainer mysql, String user, String schema, String owner) {
        var props = new HashMap<String, Object>();
        props.put("logging.level.org.apache.kafka", "ERROR");
        props.put("spring.config.name", "foundation-integration-no-default-yaml");
        props.put("server.port", "0");
        props.put("server.address", "127.0.0.1");
        props.put("spring.datasource.url", url(mysql, schema));
        props.put("spring.datasource.username", user);
        props.put("spring.datasource.password", PASSWORD);
        props.put("spring.datasource.hikari.maximum-pool-size", "2");
        props.put("spring.datasource.hikari.connection-timeout", "2000");
        props.put("spring.datasource.hikari.validation-timeout", "1000");
        props.put("management.endpoint.health.probes.enabled", "true");
        props.put("management.endpoint.health.show-details", "never");
        props.put("management.endpoint.health.group.readiness.include", "readinessState,db");
        props.put("management.endpoint.health.group.liveness.include", "livenessState");
        if (owner.isEmpty()) props.put("spring.flyway.enabled", "false");
        else {
            props.put("spring.flyway.locations", "classpath:db/migration/" + owner);
            props.put("spring.flyway.table", "flyway_" + owner + "_history");
            props.put("spring.flyway.clean-disabled", "true");
        }
        return new SpringApplicationBuilder(main).properties(props).run();
    }

    private String url(MySQLContainer mysql, String schema) {
        return "jdbc:mysql://" + mysql.getHost() + ":" + mysql.getMappedPort(3306) + "/" + schema
                + "?sslMode=DISABLED&allowPublicKeyRetrieval=true&connectionTimeZone=UTC";
    }

    private void denied(MySQLContainer mysql, String user, String schema, String sql) throws SQLException {
        try (var connection = DriverManager.getConnection(url(mysql, schema), user, PASSWORD)) {
            assertThatThrownBy(() -> { try (var statement = connection.createStatement()) { statement.execute(sql); } })
                    .isInstanceOf(SQLException.class).satisfies(error ->
                            assertThat(((SQLException) error).getErrorCode()).isIn(1044, 1142, 1143));
        }
    }

    private void assertHealth(ConfigurableApplicationContext app, String group, int expected) throws Exception {
        int port = ((WebServerApplicationContext) app).getWebServer().getPort();
        try (var http = HttpClient.newHttpClient()) {
            var response = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/actuator/health/" + group))
                    .timeout(Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(expected);
            assertThat(response.body()).doesNotContain("components", "password");
        }
    }

    private void awaitSql(MySQLContainer mysql) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (System.nanoTime() < deadline) {
            try (var connection = DriverManager.getConnection(url(mysql, "pentago_mobility"), "ingestion_owner", PASSWORD)) {
                if (connection.isValid(1)) return;
            } catch (SQLException ignored) { }
            Thread.sleep(250);
        }
        throw new AssertionError("MySQL did not recover");
    }

    private void awaitApplicationDatabase(JdbcTemplate jdbc) throws InterruptedException {
        long deadline=System.nanoTime()+Duration.ofSeconds(30).toNanos();
        while(System.nanoTime()<deadline){try{if(Integer.valueOf(1).equals(jdbc.queryForObject("SELECT 1",Integer.class)))return;}catch(org.springframework.dao.DataAccessException unavailable){}Thread.sleep(100);}
        throw new AssertionError("Application connection pool did not recover after MySQL restart");
    }

    private void awaitKafka(KafkaContainer kafka) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (System.nanoTime() < deadline) {
            try (var admin = Admin.create(Map.of("bootstrap.servers", kafka.getBootstrapServers(), "request.timeout.ms", "2000", "default.api.timeout.ms", "2000"))) {
                if (!admin.describeCluster().nodes().get(3, TimeUnit.SECONDS).isEmpty()) return;
            } catch (Exception ignored) { }
            Thread.sleep(250);
        }
        throw new AssertionError("Kafka did not recover");
    }

    private static int availablePort() throws Exception {
        try (var socket = new ServerSocket(0, 0, InetAddress.getByName("127.0.0.1"))) {
            return socket.getLocalPort();
        }
    }

    private void awaitCount(AtomicInteger received, int target) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (received.get() < target && System.nanoTime() < deadline) Thread.sleep(100);
        assertThat(received.get()).isGreaterThanOrEqualTo(target);
    }
}
