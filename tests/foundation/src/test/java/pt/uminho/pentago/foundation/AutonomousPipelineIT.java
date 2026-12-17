package pt.uminho.pentago.foundation;

import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.apache.kafka.clients.admin.Admin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.mysql.MySQLContainer;
import pt.uminho.pentago.app.ingestion.IngestionApplication;
import pt.uminho.pentago.ingestion.ProgrammedPipeline;
import pt.uminho.pentago.ingestion.validation.ValidationReadModel;
import static org.assertj.core.api.Assertions.*;

/** Technical integration, not the final M3 RNF/elasticity evidence campaign. */
class AutonomousPipelineIT {
    @TempDir Path temp;

    @Test void streamsTheCandidateWithOneCoordinatorTwoGroupedWorkersAndAcquisitionRecovery() throws Exception {
        byte[] fixture=fixture();
        var requests=new java.util.concurrent.atomic.AtomicInteger();
        var missingRequests=new java.util.concurrent.atomic.AtomicInteger();
        var http=com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        http.createContext("/feed.zip",response->{
            if(requests.incrementAndGet()==1)response.sendResponseHeaders(503,-1);
            else {response.sendResponseHeaders(200,fixture.length);response.getResponseBody().write(fixture);}
            response.close();
        });
        http.createContext("/missing.zip",response->{missingRequests.incrementAndGet();response.sendResponseHeaders(404,-1);response.close();});
        http.start();
        var workers=new ArrayList<Process>();
        try(var mysql=new MySQLContainer("mysql@sha256:32e5836cf9530d670b55a27114f647c7d6bca27efacb87b47f83b41e7362c378").withDatabaseName("mobility");
            var kafka=new KafkaContainer("apache/kafka@sha256:852a0d49fc4e656b022e7f23785411802c9a088c78a7c5e39f33969de9c227a7").withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE","false")) {
            mysql.start();kafka.start();
            String[] args={"--spring.profiles.active=modules","--server.port=0","--server.address=127.0.0.1",
                "--spring.datasource.url="+mysql.getJdbcUrl(),"--spring.datasource.username="+mysql.getUsername(),"--spring.datasource.password="+mysql.getPassword(),
                "--spring.datasource.hikari.read-only=false","--spring.flyway.locations=classpath:db/migration/mobility","--spring.flyway.table=flyway_mobility_history",
                "--spring.application.name=ingestion-autonomy-it","--spring.session.jdbc.cleanup-cron=-",
                "--pentago.kubernetes.api=http://127.0.0.1:9","--pentago.geography.enabled=false","--pentago.realtime.enabled=false","--pentago.schedule.enabled=false",
                "--pentago.integration.kafka.brokers="+kafka.getBootstrapServers(),"--pentago.artifacts="+temp,
                "--pentago.ingestion.role=coordinator","--pentago.pipeline.artifact-block-bytes=1024","--PENTAGO_DB_PASSWORD=unused"};
            try(var app=new SpringApplicationBuilder(IngestionApplication.class).run(args)) {
                assertThat(app.getBean(org.apache.camel.CamelContext.class).getRoutes()).noneMatch(route->route.getId().startsWith("p7-consume-"));
                Path jar=Path.of(System.getProperty("pentago.root"),"apps/ingestion/target/ingestion-0.1.0-SNAPSHOT-exec.jar");
                assertThat(jar).isRegularFile();
                for(int index=0;index<2;index++) {
                    var command=new ArrayList<String>(java.util.List.of(Path.of(System.getProperty("java.home"),"bin/java").toString(),
                        "-Xmx384m","-XX:MaxMetaspaceSize=192m","-jar",jar.toString()));
                    command.addAll(java.util.Arrays.asList(args));
                    command.remove("--pentago.ingestion.role=coordinator");
                    command.remove("--pentago.realtime.enabled=false");
                    command.addAll(java.util.List.of("--pentago.ingestion.role=worker","--spring.flyway.enabled=false",
                        "--pentago.pipeline.consumers=1","--pentago.pipeline.retry-delay-ms=100","--pentago.pipeline.retry-max-delay-ms=1000"));
                    var builder=new ProcessBuilder(command);
                    builder.environment().put("PENTAGO_RT_SOURCES","");
                    builder.environment().put("HOSTNAME","worker-test-"+index);
                    builder.redirectErrorStream(true).redirectOutput(temp.resolve("worker-"+index+".log").toFile());
                    workers.add(builder.start());
                }
                try(var admin=Admin.create(Map.of("bootstrap.servers",kafka.getBootstrapServers()))) {
                    long until=System.nanoTime()+Duration.ofSeconds(90).toNanos();boolean assigned=false;
                    while(System.nanoTime()<until && !assigned) {
                        assertThat(workers).allMatch(Process::isAlive);
                        try {
                            var group=admin.describeConsumerGroups(Set.of("pentago-p7-classificar-validacao-v4")).all().get().get("pentago-p7-classificar-validacao-v4");
                            assigned=group.members().size()==2 && group.members().stream().allMatch(member->!member.assignment().topicPartitions().isEmpty());
                        } catch(Exception notReady) { /* Group formation is asynchronous. */ }
                        if(!assigned)Thread.sleep(200);
                    }
                    assertThat(assigned).as("F4 integrado em dois trabalhadores independentes com partições atribuídas").isTrue();
                    System.out.println("P7 evidence: dois processos independentes, F4 no mesmo grupo e com partições atribuídas");
                    for(String stage:java.util.List.of("receber-map","comparar-dados","verificar-dados","preparar-propostas")) {
                        var group=admin.describeConsumerGroups(Set.of("pentago-p7-"+stage+"-v4")).all().get().get("pentago-p7-"+stage+"-v4");
                        assertThat(group.members()).hasSize(2).allMatch(member->!member.assignment().topicPartitions().isEmpty());
                    }
                }
                var db=app.getBean(JdbcTemplate.class);
                db.update("UPDATE feed_source SET url=? WHERE id='tub-direct'","http://127.0.0.1:"+http.getAddress().getPort()+"/feed.zip");
                db.update("UPDATE feed_source SET enabled=FALSE WHERE feed_id='tub' AND id<>'tub-direct'");
                String operation=app.getBean(ProgrammedPipeline.class).request("tub","gestor-fixture");
                long until=System.nanoTime()+Duration.ofSeconds(90).toNanos();String state="";
                while(System.nanoTime()<until) {
                    state=db.queryForObject("SELECT state FROM import_operation WHERE id=?",String.class,operation);
                    if(Set.of("PENDING","BLOCKED","FAILED").contains(state))break;
                    Thread.sleep(100);
                }
                if(!state.equals("PENDING"))for(int index=0;index<2;index++) {
                    Path log=temp.resolve("worker-"+index+".log");
                    if(Files.exists(log))Files.readAllLines(log).stream().filter(line->line.contains("ERROR")||line.contains("Exception")||line.contains("P7 ")).forEach(System.err::println);
                }
                assertThat(state).isEqualTo("PENDING");
                assertThat(requests.get()).as("aquisição recuperou de HTTP 503 sem fallback externo").isEqualTo(2);
                for(int index=0;index<2;index++)assertThat(Files.readString(temp.resolve("worker-"+index+".log")))
                    .doesNotContain("Started p7-schedule", "Started p7-publication", "p7-rt-fetch-", "p7-rt-state-");
                System.out.println("P7 evidence: HTTP 503 recuperado; proposta PENDING; nenhum RT, agendamento ou publicador nos trabalhadores");
                assertThat(db.queryForObject("SELECT COUNT(*) FROM candidate_validation_report WHERE operation_id=?",Integer.class,operation)).isEqualTo(1);
                assertThat(db.queryForObject("SELECT COUNT(*) FROM "+ValidationReadModel.REPORTS+" WHERE operation_id=?",Integer.class,operation)).isEqualTo(2);
                assertThat(db.queryForObject("SELECT COUNT(*) FROM verification_transfer_block WHERE operation_id=?",Integer.class,operation)).isPositive();
                assertThat(db.queryForObject("SELECT COUNT(*) FROM comparison_transfer_block WHERE operation_id=?",Integer.class,operation)).isPositive();
                assertThat(db.queryForObject("SELECT COUNT(*) FROM update_proposal WHERE operation_id=?",Integer.class,operation)).isEqualTo(1);
                assertThat(db.queryForObject("SELECT COUNT(*) FROM stop_time_version",Integer.class)).isZero();
                assertThat(db.queryForObject("SELECT publication_id FROM publication_head WHERE id=1",Long.class)).isNull();
                db.update("UPDATE import_operation SET state='FAILED',error_message='LOTE_EXPIRADO' WHERE id=?",operation);
                db.update("DELETE FROM update_proposal WHERE operation_id=?",operation);
                String repeated=app.getBean(ProgrammedPipeline.class).reprocess(operation,"gestor-fixture","Recuperação explícita do original");
                until=System.nanoTime()+Duration.ofSeconds(90).toNanos();
                while(System.nanoTime()<until && !"PENDING".equals(db.queryForObject("SELECT state FROM import_operation WHERE id=?",String.class,repeated)))Thread.sleep(100);
                assertThat(db.queryForObject("SELECT state FROM import_operation WHERE id=?",String.class,repeated)).isEqualTo("PENDING");
                assertThat(db.queryForObject("SELECT state FROM import_operation WHERE id=?",String.class,operation)).isEqualTo("FAILED");
                assertThat(requests.get()).as("recuperação reutiliza original, sem novo download").isEqualTo(2);
                assertThat(db.queryForObject("SELECT JSON_UNQUOTE(JSON_EXTRACT(details,'$.original_operation')) FROM preparation_audit WHERE operation_id=? AND kind='REPROCESSING'",String.class,repeated)).isEqualTo(operation);
                System.out.println("P7 evidence: repetição explícita reutilizou original; falha anterior preservada; publicação não alterada");
                db.update("UPDATE feed_source SET kind='DIRECT',url=? WHERE id='cp-direct'", "http://127.0.0.1:"+http.getAddress().getPort()+"/missing.zip");
                String failed=app.getBean(ProgrammedPipeline.class).request("cp","gestor-fixture");
                until=System.nanoTime()+Duration.ofSeconds(30).toNanos();
                while(System.nanoTime()<until && !"FAILED".equals(db.queryForObject("SELECT state FROM import_operation WHERE id=?",String.class,failed)))Thread.sleep(100);
                assertThat(db.queryForObject("SELECT state FROM import_operation WHERE id=?",String.class,failed)).isEqualTo("FAILED");
                assertThat(missingRequests.get()).as("tentativa inicial e três repetições limitadas").isEqualTo(4);
                assertThat(db.queryForObject("SELECT COUNT(*) FROM pipeline_outbox WHERE topic='pentago.programados.rejeitados' AND JSON_UNQUOTE(JSON_EXTRACT(payload,'$.id_lote'))=?",Integer.class,failed)).isPositive();
                assertThat(db.queryForObject("SELECT COUNT(*) FROM update_proposal WHERE operation_id=?",Integer.class,failed)).isZero();
                assertThat(db.queryForObject("SELECT publication_id FROM publication_head WHERE id=1",Long.class)).isNull();
                System.out.println("P7 evidence: HTTP 404 persistente terminou FAILED após quatro tentativas; erro em rejeitados; sem proposta nem publicação indevida");
                assertThat(workers).allMatch(Process::isAlive);
                until=System.nanoTime()+Duration.ofSeconds(15).toNanos();
                while(System.nanoTime()<until && (db.queryForObject("SELECT COUNT(*) FROM transfer_receipt WHERE operation_id=?",Integer.class,operation)<2
                        || db.queryForObject("SELECT COUNT(*) FROM pipeline_outbox WHERE sent=FALSE",Integer.class)>0))Thread.sleep(100);
                app.getBean(pt.uminho.pentago.ingestion.messaging.TransportRetention.class).clean();
                assertThat(db.queryForObject("SELECT COUNT(*) FROM comparison_transfer_block",Integer.class)).isZero();
                assertThat(db.queryForObject("SELECT COUNT(*) FROM verification_transfer_block",Integer.class)).isZero();
                assertThat(db.queryForObject("SELECT COUNT(*) FROM update_proposal WHERE operation_id=?",Integer.class,repeated)).isOne();
            }
        } finally {
            for(var process:workers) { process.destroy();if(!process.waitFor(10,java.util.concurrent.TimeUnit.SECONDS))process.destroyForcibly(); }
            http.stop(0);
        }
    }

    private byte[] fixture() throws Exception {
        var files=Map.of("agency","agency_id,agency_name,agency_url,agency_timezone\na,TUB fixture,https://www.tub.pt,Europe/Lisbon\n",
            "routes","route_id,agency_id,route_short_name,route_type\nr,a,1,3\n",
            "stops","stop_id,stop_name,stop_lat,stop_lon\na,Origem,41.55,-8.42\nb,Destino,41.56,-8.43\n",
            "trips","route_id,service_id,trip_id\nr,s,t\n",
            "stop_times","trip_id,arrival_time,departure_time,stop_id,stop_sequence\nt,25:00:00,25:00:00,a,1\nt,25:10:00,25:10:00,b,2\n",
            "calendar","service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\ns,1,1,1,1,1,1,1,20260101,20271231\n");
        var bytes=new java.io.ByteArrayOutputStream();
        try(var zip=new ZipOutputStream(bytes)) { for(var file:files.entrySet()) {
            zip.putNextEntry(new ZipEntry(file.getKey()+".txt"));zip.write(file.getValue().getBytes(java.nio.charset.StandardCharsets.UTF_8));zip.closeEntry();
        }}
        return bytes.toByteArray();
    }
}
