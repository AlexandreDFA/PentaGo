package pt.uminho.pentago.foundation;

import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.MountableFile;
import pt.uminho.pentago.contracts.TransportSecurity;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;

/** Additional bounded HTTP overload, snapshot and real process recovery measurements. */
class RnfQueryRecoveryIT {
    final Path root=Path.of(System.getProperty("pentago.root")),tls=root.resolve(".local/validation/rnf-current/tls"),out=Path.of(System.getProperty("pentago.rnf.output",root.resolve(".local/validation/rnf-completion").toString()));
    final ObjectMapper json=new ObjectMapper();
    HttpClient client;
    @Test void measuresOverloadAndRecoversKilledMobilityProcessWithSameData()throws Exception{
        TransportSecurity.configure(tls.resolve("ca.crt"));
        client=HttpClient.newHttpClient();
        try(var mysql=new MySQLContainer("mysql@sha256:32e5836cf9530d670b55a27114f647c7d6bca27efacb87b47f83b41e7362c378").withDatabaseName("mobility")
            .withCopyFileToContainer(file("mysql/tls.crt"),"/tls/tls.crt").withCopyFileToContainer(file("mysql/tls.key"),"/tls/tls.key").withCopyFileToContainer(file("ca.crt"),"/tls/ca.crt")
            .withUrlParam("sslMode","VERIFY_IDENTITY").withCommand("--require-secure-transport=ON","--ssl-ca=/tls/ca.crt","--ssl-cert=/tls/tls.crt","--ssl-key=/tls/tls.key")){
            mysql.start();Files.createDirectories(out);
            var source=new DriverManagerDataSource(mysql.getJdbcUrl(),mysql.getUsername(),mysql.getPassword());var db=new JdbcTemplate(source);
            Flyway.configure().dataSource(source).locations("filesystem:"+root.resolve("apps/ingestion/src/main/resources/db/migration/mobility")).load().migrate();
            List<String> datasets=List.of(id("dataset-a"),id("dataset-b"));
            for(int i=0;i<2;i++){
                String version=id("version-"+i),operation=id("operation-"+i),agency=id("agency"),dataset=datasets.get(i);
                db.update("INSERT INTO feed_version(id,feed_id,source_id,status) VALUES (?,'tub','tub-direct','VALIDATED')",version);
                if(i==0)db.update("INSERT INTO transport_identity(id,feed_id,entity,source_key) VALUES (?,'tub','agency','a')",agency);
                db.update("INSERT INTO agency_version VALUES (?,'a',?,?,'Europe/Lisbon')",version,agency,"Fixture "+i);
                db.update("INSERT INTO import_operation(id,feed_id,feed_version,state,requested_by,deadline) VALUES (?,'tub',?,'PUBLISHED','fixture',CURRENT_TIMESTAMP+INTERVAL 1 HOUR)",operation,version);
                db.update("INSERT INTO dataset_version(id,content_hash) VALUES (?,?)",dataset,String.valueOf(i).repeat(64));
                db.update("INSERT INTO dataset_feed VALUES (?,'tub',?)",dataset,version);
                db.update("INSERT INTO routing_build(id,operation_id,dataset_id,state,artifact,instance_url) VALUES (?,?,?,'PUBLISHED','synthetic','https://fixture.invalid')",dataset,operation,dataset);
                db.update("INSERT INTO publication(dataset_id,build_id) VALUES (?,?)",dataset,dataset);
            }
            db.update("UPDATE publication_head SET publication_id=1 WHERE id=1");
            int port;try(var socket=new java.net.ServerSocket(0)){port=socket.getLocalPort();}
            String base="https://localhost:"+port;
            var command=List.of(Path.of(System.getProperty("java.home"),"bin/java").toString(),"-Xmx384m","-jar",root.resolve("apps/mobility-api/target/mobility-api-0.1.0-SNAPSHOT-exec.jar").toString(),
                "--spring.profiles.active=modules","--server.address=127.0.0.1","--server.port="+port,"--spring.flyway.enabled=false","--pentago.modules.enabled=true","--pentago.realtime.enabled=false","--pentago.mobility.max-concurrent=1",
                "--spring.datasource.url="+mysql.getJdbcUrl(),"--spring.datasource.username="+mysql.getUsername(),"--spring.datasource.password="+mysql.getPassword(),"--PENTAGO_DB_PASSWORD=fixture",
                "--server.ssl.enabled=true","--server.ssl.key-store="+tls.resolve("mobility-api/server.p12").toUri(),"--server.ssl.key-store-type=PKCS12","--server.ssl.key-store-password="+Files.readString(tls.resolve("password")).strip());
            Process process=start(command,"query-first.log");
            try{
                awaitBusiness(base,process,datasets.getFirst(),"Fixture 0");
                var rejected=new ArrayList<Double>();
                try(var lock=source.getConnection();var statement=lock.createStatement()){
                    statement.execute("LOCK TABLES publication_head WRITE");
                    CompletableFuture<HttpResponse<String>> held=client.sendAsync(request(base),HttpResponse.BodyHandlers.ofString());
                    try{
                        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);boolean blocked=false;
                        var rootDb=new JdbcTemplate(new DriverManagerDataSource(mysql.getJdbcUrl(),"root",mysql.getPassword()));
                        while(System.nanoTime()<until){if(rootDb.queryForObject("SELECT COUNT(*) FROM information_schema.processlist WHERE INFO LIKE 'SELECT p.id,p.dataset_id%' AND STATE LIKE '%lock%'",Integer.class)>0){blocked=true;break;}Thread.sleep(10);}
                        assertThat(blocked).as("One real request occupies the sole admission slot").isTrue();
                        for(int i=0;i<20;i++){
                            long start=System.nanoTime();var response=client.send(request(base),HttpResponse.BodyHandlers.ofString());double elapsed=(System.nanoTime()-start)/1e6;
                            assertThat(response.statusCode()).isEqualTo(503);assertThat(response.body()).contains("SOBRECARGA");assertThat(response.headers().firstValue("Retry-After")).contains("2");rejected.add(elapsed);
                        }
                    }finally{statement.execute("UNLOCK TABLES");}
                    assertThat(held.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);
                }
                // Prepared immutable snapshots; only the SQL publication head changes here, not a real MOTIS build.
                for(int i=0;i<50;i++){
                    int selected=i%2;db.update("UPDATE publication_head SET publication_id=? WHERE id=1",selected+1);
                    var response=client.send(request(base),HttpResponse.BodyHandlers.ofString());assertThat(response.statusCode()).isEqualTo(200);
                    var data=json.readTree(response.body());assertThat(data.get("versao_dados").asText()).isEqualTo(datasets.get(selected));assertThat(response.body()).contains("Fixture "+selected).doesNotContain("Fixture "+(1-selected));
                }
                db.update("UPDATE publication_head SET publication_id=1 WHERE id=1");
                long killedAt=System.nanoTime();process.destroyForcibly();assertThat(process.waitFor(10,TimeUnit.SECONDS)).isTrue();
                process=start(command,"query-recovered.log");awaitBusiness(base,process,datasets.getFirst(),"Fixture 0");double recoveryMs=(System.nanoTime()-killedAt)/1e6;
                assertThat(db.queryForObject("SELECT COUNT(*) FROM publication",Integer.class)).isEqualTo(2);assertThat(db.queryForObject("SELECT publication_id FROM publication_head",Integer.class)).isEqualTo(1);
                double overloadMax=rejected.stream().mapToDouble(Double::doubleValue).max().orElseThrow();
                var evidence=Map.of("schema",1,"scope","Local isolated real mobility executable JAR, HTTPS/MySQL TLS. 20 controlled overload responses, 50 reads across prepared SQL snapshots, SIGKILL and fresh JVM relaunch with unchanged SQL/configuration. No GCP pods, imports or MOTIS builds changed.","overloadMs",rejected,"overloadMaxMs",overloadMax,"snapshotQueries",50,"recoveryMs",recoveryMs,"publicationPreserved",true);
                Files.writeString(out.resolve("query-recovery.json"),json.writerWithDefaultPrettyPrinter().writeValueAsString(evidence));
                assertThat(overloadMax).isLessThanOrEqualTo(1000);assertThat(recoveryMs).isLessThanOrEqualTo(3_600_000);
            }finally{process.destroyForcibly();process.waitFor(10,TimeUnit.SECONDS);}
        }
    }
    MountableFile file(String name){return MountableFile.forHostPath(tls.resolve(name).toString(),0444);}
    static String id(String value){return UUID.nameUUIDFromBytes(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();}
    Process start(List<String> command,String name)throws Exception{return new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(out.resolve(name).toFile()).start();}
    HttpRequest request(String base){return HttpRequest.newBuilder(URI.create(base+"/api/p2/consultar-operadores")).timeout(java.time.Duration.ofSeconds(15)).build();}
    void awaitBusiness(String base,Process process,String dataset,String name)throws Exception{
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(60);
        while(System.nanoTime()<until){assertThat(process.isAlive()).as("See query process logs").isTrue();try{var r=client.send(request(base),HttpResponse.BodyHandlers.ofString());if(r.statusCode()==200&&r.body().contains(dataset)&&r.body().contains(name))return;}catch(java.io.IOException unavailable){}Thread.sleep(50);}
        fail("Mobility business query did not recover within 60 seconds");
    }
}
