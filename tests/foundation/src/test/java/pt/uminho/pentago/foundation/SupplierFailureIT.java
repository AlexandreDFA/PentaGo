package pt.uminho.pentago.foundation;

import java.net.*;
import java.net.http.*;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.mysql.MySQLContainer;
import pt.uminho.pentago.app.ingestion.IngestionApplication;
import pt.uminho.pentago.ingestion.ProgrammedPipeline;
import pt.uminho.pentago.ingestion.acquisition.FeedAcquisitionService;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;

/** Only failed acquisitions: no GTFS processing, real providers, MOTIS or deployment. */
class SupplierFailureIT {
    @TempDir Path temp;
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test void supplier503StopsAfterFourAttemptsAndExplicitSimulationIsProtectedAndAudited() throws Exception {
        var calls = new AtomicInteger();
        var http = com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        http.createContext("/feed.zip",response->{ calls.incrementAndGet();response.sendResponseHeaders(503,-1);response.close(); });
        http.createContext("/p6/validate-sessao",response->{
            boolean manager=Objects.toString(response.getRequestHeaders().getFirst("Cookie"),"").contains("ROLE=GESTOR");
            byte[] body=("{\"utilizador\":\"fixture\",\"papeis\":[\"ROLE_"+(manager?"GESTOR":"PASSAGEIRO")+"\"]}").getBytes(java.nio.charset.StandardCharsets.UTF_8);
            response.getResponseHeaders().set("Content-Type","application/json");response.sendResponseHeaders(200,body.length);
            response.getResponseBody().write(body);response.close();
        });
        http.start();
        var logger=(ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(FeedAcquisitionService.class);
        var events=new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        try(var mysql=new MySQLContainer("mysql@sha256:32e5836cf9530d670b55a27114f647c7d6bca27efacb87b47f83b41e7362c378").withDatabaseName("mobility");
            var kafka=new KafkaContainer("apache/kafka@sha256:852a0d49fc4e656b022e7f23785411802c9a088c78a7c5e39f33969de9c227a7").withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE","false")) {
            mysql.start();kafka.start();
            try(var app=new SpringApplicationBuilder(IngestionApplication.class).run(
                "--spring.profiles.active=modules","--server.port=0","--server.address=127.0.0.1",
                "--spring.application.name=ingestion-supplier-it",
                "--spring.datasource.url="+mysql.getJdbcUrl(),"--spring.datasource.username="+mysql.getUsername(),"--spring.datasource.password="+mysql.getPassword(),
                "--spring.datasource.hikari.read-only=false","--spring.flyway.locations=classpath:db/migration/mobility","--spring.flyway.table=flyway_mobility_history",
                "--pentago.kubernetes.api=http://127.0.0.1:9","--pentago.geography.enabled=false","--pentago.realtime.enabled=false","--pentago.schedule.enabled=false",
                "--pentago.integration.kafka.brokers="+kafka.getBootstrapServers(),"--pentago.artifacts="+temp,
                "--pentago.account.url=http://127.0.0.1:"+http.getAddress().getPort(),"--pentago.ingestion.role=combined",
                "--pentago.pipeline.retry-delay-ms=100","--pentago.pipeline.retry-max-delay-ms=1000","--pentago.kafka.recovery-interval=200","--PENTAGO_DB_PASSWORD=unused")) {
                events.start();logger.addAppender(events);
                var db=app.getBean(JdbcTemplate.class);
                var pipeline=app.getBean(ProgrammedPipeline.class);
                String seed=UUID.randomUUID().toString(),dataset=UUID.randomUUID().toString(),build=UUID.randomUUID().toString();
                db.update("INSERT INTO import_operation(id,feed_id,state,requested_by,deadline) VALUES (?,'tub','PUBLISHED','fixture',CURRENT_TIMESTAMP(6))",seed);
                db.update("INSERT INTO dataset_version(id,content_hash) VALUES (?,?)",dataset,"a".repeat(64));
                db.update("INSERT INTO routing_build(id,operation_id,dataset_id,state,artifact) VALUES (?,?,?,'ACTIVE','fixture-only')",build,seed,dataset);
                db.update("INSERT INTO publication(id,dataset_id,build_id) VALUES (1,?,?)",dataset,build);
                db.update("UPDATE publication_head SET publication_id=1 WHERE id=1");
                db.update("UPDATE feed_source SET kind='DIRECT',url=? WHERE id='cp-direct'","http://127.0.0.1:"+http.getAddress().getPort()+"/feed.zip");
                String real=pipeline.request("cp","fixture");
                awaitFailure(db,real);
                assertThat(calls.get()).isEqualTo(4);
                Thread.sleep(1500); // Several recovery ticks must not start another supplier cycle.
                assertThat(calls.get()).isEqualTo(4);
                String base="http://127.0.0.1:"+((WebServerApplicationContext)app).getWebServer().getPort();
                String path="/api/admin/importacoes/tub/simular-indisponibilidade";
                Object dueBefore=db.queryForObject("SELECT next_due_at FROM feed WHERE id='tub'",java.sql.Timestamp.class);
                assertThat(HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(base+"/api/admin/csrf")).build(),HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(401);
                assertThat(HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(base+path)).POST(HttpRequest.BodyPublishers.noBody()).build(),HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(403);
                var passenger=client(base,"PASSAGEIRO");
                assertThat(passenger.send(HttpRequest.newBuilder(URI.create(base+"/api/admin/csrf")).build(),HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(403);
                var manager=client(base,"GESTOR");
                assertThat(manager.send(HttpRequest.newBuilder(URI.create(base+path)).header("X-CSRF-TOKEN","fixture").POST(HttpRequest.BodyPublishers.noBody()).build(),HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(403);
                var csrf=JSON.readTree(manager.send(HttpRequest.newBuilder(URI.create(base+"/api/admin/csrf")).build(),HttpResponse.BodyHandlers.ofString()).body());
                var response=manager.send(HttpRequest.newBuilder(URI.create(base+path)).header("X-CSRF-TOKEN","fixture").header(csrf.get("header").asString(),csrf.get("token").asString()).POST(HttpRequest.BodyPublishers.noBody()).build(),HttpResponse.BodyHandlers.ofString());
                assertThat(response.statusCode()).as(response.body()).isEqualTo(202);
                String simulation=JSON.readTree(response.body()).get("id_lote").asString();
                awaitFailure(db,simulation);
                assertThat(events.list.stream().filter(event->event.getFormattedMessage().contains("simulation operation="+simulation)).count()).isEqualTo(4);
                assertThat(calls.get()).as("simulation never contacts supplier").isEqualTo(4);
                assertThat(db.queryForObject("SELECT next_due_at FROM feed WHERE id='tub'",java.sql.Timestamp.class)).isEqualTo(dueBefore);
                assertThat(db.queryForObject("SELECT error_message FROM import_operation WHERE id=?",String.class,simulation)).contains("SIMULAÇÃO");
                for(String operation:List.of(real,simulation)) {
                    assertThat(db.queryForObject("SELECT COUNT(*) FROM pipeline_outbox WHERE topic='pentago.programados.rejeitados' AND JSON_UNQUOTE(JSON_EXTRACT(payload,'$.id_lote'))=? AND JSON_UNQUOTE(JSON_EXTRACT(payload,'$.codigo'))='FORNECEDOR_INDISPONIVEL'",Integer.class,operation)).isEqualTo(1);
                    assertThat(db.queryForObject("SELECT COUNT(*) FROM update_proposal WHERE operation_id=?",Integer.class,operation)).isZero();
                }
                assertThat(db.queryForObject("SELECT COUNT(*) FROM feed WHERE active_operation IS NOT NULL",Integer.class)).isZero();
                assertThat(db.queryForObject("SELECT publication_id FROM publication_head WHERE id=1",Long.class)).isEqualTo(1L);
                assertThat(db.queryForObject("SELECT COUNT(*) FROM publication",Integer.class)).isEqualTo(1);
                assertThat(db.queryForObject("SELECT COUNT(*) FROM acquisition_snapshot",Integer.class)).isZero();
                System.out.println("P7 evidence: persistent HTTP503 = four calls then FAILED; simulation = four real Camel attempts, zero HTTP; anonymous/passenger/CSRF rejected; active publication preserved");
            }
        } finally {logger.detachAppender(events);events.stop();http.stop(0);}
    }

    private static HttpClient client(String base,String role) {
        var cookies=new CookieManager(null,CookiePolicy.ACCEPT_ALL);
        var cookie=new HttpCookie("ROLE",role);cookie.setPath("/");cookie.setVersion(0);
        cookies.getCookieStore().add(URI.create(base),cookie);
        return HttpClient.newBuilder().cookieHandler(cookies).connectTimeout(Duration.ofSeconds(3)).build();
    }

    private static void awaitFailure(JdbcTemplate db,String operation) throws Exception {
        long until=System.nanoTime()+Duration.ofSeconds(40).toNanos();
        while(System.nanoTime()<until && !"FAILED".equals(db.queryForObject("SELECT state FROM import_operation WHERE id=?",String.class,operation))) Thread.sleep(100);
        assertThat(db.queryForObject("SELECT state FROM import_operation WHERE id=?",String.class,operation)).isEqualTo("FAILED");
    }
}
