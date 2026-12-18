package pt.uminho.pentago.foundation;
import java.net.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.zip.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.kafka.KafkaContainer;
import pt.uminho.pentago.app.ingestion.IngestionApplication;
import pt.uminho.pentago.ingestion.ProgrammedPipeline;
import static org.assertj.core.api.Assertions.*;
/** Complete F1–F5 over real HTTP, MySQL and Kafka, including explicit rejection and recovery. */
class ProgrammedKafkaIT {
 @TempDir Path temp;
 @Test void streamsAndRecoversTheAcademicPipelineOnRealServices()throws Exception{
  byte[] zip=fixture();var http=com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);http.createContext("/tub.zip",r->{r.sendResponseHeaders(200,zip.length);r.getResponseBody().write(zip);r.close();});http.start();
  try(var mysql=new MySQLContainer("mysql@sha256:32e5836cf9530d670b55a27114f647c7d6bca27efacb87b47f83b41e7362c378").withDatabaseName("mobility");var kafka=new KafkaContainer("apache/kafka@sha256:852a0d49fc4e656b022e7f23785411802c9a088c78a7c5e39f33969de9c227a7").withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE","false")){
   mysql.start();kafka.start();String op;
   // Keep the rejection assertion inside its 15 s window: production retries wait 5+10+20 s.
   String[] args={"--spring.profiles.active=modules","--server.port=0","--server.address=127.0.0.1","--spring.application.name=ingestion-it","--spring.datasource.url="+mysql.getJdbcUrl(),"--spring.datasource.username="+mysql.getUsername(),"--spring.datasource.password="+mysql.getPassword(),"--spring.datasource.hikari.read-only=false","--spring.flyway.locations=classpath:db/migration/mobility","--spring.flyway.table=flyway_mobility_history","--pentago.kubernetes.api=http://127.0.0.1:9","--pentago.geography.enabled=false","--pentago.realtime.enabled=false","--pentago.schedule.enabled=false","--pentago.pipeline.retry-delay-ms=100","--pentago.pipeline.retry-max-delay-ms=500","--pentago.integration.kafka.brokers="+kafka.getBootstrapServers(),"--pentago.artifacts="+temp.toString(),"--PENTAGO_DB_PASSWORD=unused"};
   try(var app=new SpringApplicationBuilder(IngestionApplication.class).run(args)){
    var db=app.getBean(JdbcTemplate.class);db.update("UPDATE feed_source SET url=? WHERE id='tub-direct'","http://127.0.0.1:"+http.getAddress().getPort()+"/tub.zip");
    String unsupported=new tools.jackson.databind.ObjectMapper().writeValueAsString(Map.of("versao_esquema",3,"id_mensagem",UUID.randomUUID().toString(),"id_lote",UUID.randomUUID().toString(),"id_conjunto_dados","tub","tipo","FIM_LOTE"));
    app.getBean(org.apache.camel.ProducerTemplate.class).sendBody("kafka:pentago.programados.verificados?brokers="+kafka.getBootstrapServers()+"&requestRequiredAcks=all",unsupported);
    op=app.getBean(ProgrammedPipeline.class).request("tub","gestor-fixture");long end=System.nanoTime()+Duration.ofSeconds(45).toNanos();String state="";
    while(System.nanoTime()<end){state=db.queryForObject("SELECT state FROM import_operation WHERE id=?",String.class,op);if(Set.of("PENDING","BLOCKED","FAILED").contains(state))break;Thread.sleep(100);}
    assertThat(state).isEqualTo("PENDING");
    long rejectedUntil=System.nanoTime()+Duration.ofSeconds(15).toNanos();
    while(System.nanoTime()<rejectedUntil && db.queryForObject("SELECT COUNT(*) FROM pipeline_outbox WHERE topic='pentago.programados.rejeitados' AND JSON_UNQUOTE(JSON_EXTRACT(payload,'$.mensagem_original'))=?",Integer.class,unsupported)==0)Thread.sleep(100);
    assertThat(db.queryForObject("SELECT COUNT(*) FROM pipeline_outbox WHERE topic='pentago.programados.rejeitados' AND JSON_UNQUOTE(JSON_EXTRACT(payload,'$.mensagem_original'))=? AND JSON_EXTRACT(payload,'$.versao_esquema')=4",Integer.class,unsupported)).isPositive();
    assertThat(db.queryForObject("SELECT total FROM change_set WHERE operation_id=?",Long.class,op)).isPositive();
    assertThat(db.queryForObject("SELECT COUNT(*) FROM change_record WHERE operation_id=?",Long.class,op))
        .isEqualTo(db.queryForObject("SELECT total FROM change_set WHERE operation_id=?",Long.class,op));
    for(var entry:Map.of("recebidos","LOTE_RECEBIDO","diferencas","CONJUNTO_DIFERENCAS").entrySet()){
     String topic="pentago.programados."+entry.getKey();
     assertThat(db.queryForObject("SELECT COUNT(*) FROM pipeline_outbox WHERE topic=? AND JSON_UNQUOTE(JSON_EXTRACT(payload,'$.tipo'))=? AND JSON_UNQUOTE(JSON_EXTRACT(payload,'$.tipo_transporte'))='ARTEFACTO_COMPLETO'",Integer.class,topic,entry.getValue())).isEqualTo(1);
     assertThat(db.queryForObject("SELECT COUNT(*) FROM pipeline_outbox WHERE topic=? AND JSON_UNQUOTE(JSON_EXTRACT(payload,'$.tipo'))=? AND JSON_UNQUOTE(JSON_EXTRACT(payload,'$.tipo_transporte'))='BLOCO_ARTEFACTO'",Integer.class,topic,entry.getValue())).isPositive();
     assertThat(db.queryForObject("SELECT COUNT(*) FROM pipeline_outbox WHERE topic=? AND JSON_UNQUOTE(JSON_EXTRACT(payload,'$.tipo'))<>?",Integer.class,topic,entry.getValue())).isZero();
    }
    var json=new tools.jackson.databind.ObjectMapper();
    var proposal=json.readValue(db.queryForObject("SELECT payload FROM pipeline_outbox WHERE message_key=? AND topic='pentago.programados.propostas'",String.class,op),Map.class);
    assertThat(proposal.get("resumo")).isInstanceOf(Map.class);
    assertThat(proposal).containsKeys("publicacao_base");assertThat(proposal.get("publicacao_base")).isNull();
    assertThat(((Map<?,?>)proposal.get("resumo")).keySet().stream().map(Object::toString).toList()).containsExactlyInAnyOrder("inserir","modificar","eliminar");
    assertThat(proposal).doesNotContainKeys("protocolo","sha256","blocos","bytes","tipo_transporte","ref_original","perfil_validacao");
    for(String topic:List.of("diferencas","verificados","aptos")) {
     var payload=json.readValue(db.queryForObject("SELECT payload FROM pipeline_outbox WHERE message_key=? AND topic=? AND JSON_EXTRACT(payload,'$.total_registos') IS NOT NULL LIMIT 1",String.class,op,"pentago.programados."+topic),Map.class);
     assertThat(payload).containsEntry("sem_alteracoes",false).doesNotContainKeys("protocolo","ref_original","source_url","origem");
     if(!topic.equals("diferencas"))assertThat(payload).doesNotContainKeys("sha256","bytes","blocos","tipo_transporte","bloqueios_preparacao","original_invalido");
    }
    // Receipts must follow the renamed manifests so cleanup never retains completed transfers forever.
    long acknowledgedUntil=System.nanoTime()+Duration.ofSeconds(10).toNanos();
    while(System.nanoTime()<acknowledgedUntil && (db.queryForObject("SELECT COUNT(*) FROM transfer_receipt WHERE operation_id=?",Integer.class,op)<2
      ||db.queryForObject("SELECT COUNT(*) FROM pipeline_outbox WHERE message_key=? AND sent=FALSE",Integer.class,op)>0))Thread.sleep(100);
    assertThat(db.queryForObject("SELECT COUNT(*) FROM transfer_receipt WHERE operation_id=?",Integer.class,op)).isEqualTo(2);
    app.getBean(pt.uminho.pentago.ingestion.messaging.TransportRetention.class).clean();
    for(String table:List.of("comparison_transfer_block","verification_transfer_block"))
     assertThat(db.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE operation_id=?",Integer.class,op)).isZero();
    assertThat(Files.isRegularFile(Path.of(db.queryForObject("SELECT artifact FROM feed_version WHERE id=(SELECT feed_version FROM import_operation WHERE id=?)",String.class,op)))).isTrue();
    assertThat(db.queryForObject("SELECT COUNT(*) FROM stop_time_version",Integer.class)).isZero();
   }
   try(var app=new SpringApplicationBuilder(IngestionApplication.class).run(args)){
    var db=app.getBean(JdbcTemplate.class);assertThat(db.queryForObject("SELECT state FROM import_operation WHERE id=?",String.class,op)).isEqualTo("PENDING");assertThat(db.queryForObject("SELECT COUNT(*) FROM update_proposal WHERE operation_id=?",Integer.class,op)).isEqualTo(1);
   }
  }finally{http.stop(0);}
 }
 @Test void replaysUncommittedOffsetsAfterTransientDatabaseFailure()throws Exception{
  byte[] zip=fixture();var http=com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);http.createContext("/tub.zip",r->{r.sendResponseHeaders(200,zip.length);r.getResponseBody().write(zip);r.close();});http.start();
  try(var mysql=new MySQLContainer("mysql@sha256:32e5836cf9530d670b55a27114f647c7d6bca27efacb87b47f83b41e7362c378").withDatabaseName("mobility");var kafka=new KafkaContainer("apache/kafka@sha256:852a0d49fc4e656b022e7f23785411802c9a088c78a7c5e39f33969de9c227a7").withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE","false");var proxy=new TcpProxy()){
   mysql.start();kafka.start();proxy.connectTo(mysql.getHost(),mysql.getMappedPort(3306));
   String url=mysql.getJdbcUrl().replace(":"+mysql.getMappedPort(3306)+"/",":"+proxy.port()+"/");
   String[] args={"--spring.profiles.active=modules","--server.port=0","--server.address=127.0.0.1","--spring.application.name=ingestion-it","--spring.datasource.url="+url,"--spring.datasource.username="+mysql.getUsername(),"--spring.datasource.password="+mysql.getPassword(),"--spring.datasource.hikari.read-only=false","--spring.datasource.hikari.connection-timeout=2000","--spring.flyway.locations=classpath:db/migration/mobility","--spring.flyway.table=flyway_mobility_history","--pentago.kubernetes.api=http://127.0.0.1:9","--pentago.geography.enabled=false","--pentago.realtime.enabled=false","--pentago.schedule.enabled=false","--pentago.integration.kafka.brokers="+kafka.getBootstrapServers(),"--pentago.artifacts="+temp.toString(),"--pentago.kafka.recovery-interval=1000","--PENTAGO_DB_PASSWORD=unused"};
   try(var app=new SpringApplicationBuilder(IngestionApplication.class).run(args)){
    var db=app.getBean(JdbcTemplate.class);db.update("UPDATE feed_source SET url=? WHERE id='tub-direct'","http://127.0.0.1:"+http.getAddress().getPort()+"/tub.zip");
    String op=app.getBean(ProgrammedPipeline.class).request("tub","gestor-falha");
    // Cut the database link while the diferencas consumer is validating the
    // prepared archive, i.e. after the message was consumed but before its
    // result is committed. The route must retain the offset and replay.
    Path received=temp.resolve("transport/verification").resolve(op);
    long ready=System.nanoTime()+Duration.ofSeconds(60).toNanos();
    while(System.nanoTime()<ready && !Files.isDirectory(received))Thread.sleep(10);
    assertThat(Files.isDirectory(received)).as("receção do candidato em curso").isTrue();
    proxy.cut();Thread.sleep(Duration.ofSeconds(11).toMillis());proxy.restore();
    long end=System.nanoTime()+Duration.ofSeconds(180).toNanos();String state="";
    while(System.nanoTime()<end){
     try{state=db.queryForObject("SELECT state FROM import_operation WHERE id=?",String.class,op);}catch(org.springframework.dao.DataAccessException unavailable){Thread.sleep(500);continue;}
     if(Set.of("PENDING","BLOCKED","FAILED").contains(state))break;Thread.sleep(200);
    }
    // Completion after the outage proves the uncommitted offsets were replayed:
    // had they been confirmed, the lost stage messages would stall the operation.
    assertThat(state).as("recuperação após falha transitória de MySQL").isEqualTo("PENDING");
    assertThat(db.queryForObject("SELECT COUNT(*) FROM update_proposal WHERE operation_id=?",Integer.class,op)).isEqualTo(1);
    assertThat(db.queryForObject("SELECT COUNT(*) FROM stop_time_version",Integer.class)).isZero();
    assertThat(db.queryForObject("SELECT COUNT(*) FROM "+pt.uminho.pentago.ingestion.validation.ValidationReadModel.ISSUES+" WHERE operation_id=? AND source='VALIDATOR'",Integer.class,op)).isPositive();
   }
  }finally{http.stop(0);}
 }

 /** TCP relay used to cut the database link without destroying the MySQL container. */
 static final class TcpProxy implements AutoCloseable {
  private final java.net.ServerSocket server;private volatile String targetHost;private volatile int targetPort;
  private volatile boolean up=true;private final Set<java.net.Socket> sockets=java.util.concurrent.ConcurrentHashMap.newKeySet();
  TcpProxy()throws java.io.IOException{this.server=new java.net.ServerSocket(0,50,java.net.InetAddress.getLoopbackAddress());
   var loop=new Thread(this::acceptLoop,"mysql-proxy");loop.setDaemon(true);loop.start();}
  int port(){return server.getLocalPort();}
  void connectTo(String host,int port){targetHost=host;targetPort=port;}
  void cut(){up=false;for(var socket:sockets)closeQuietly(socket);sockets.clear();}
  void restore(){up=true;}
  private void acceptLoop(){while(!server.isClosed()){try{var client=server.accept();if(!up){closeQuietly(client);continue;}var upstream=new java.net.Socket(targetHost,targetPort);sockets.add(client);sockets.add(upstream);relay(client,upstream);relay(upstream,client);}catch(java.io.IOException stopped){return;}}}
  private void relay(java.net.Socket from,java.net.Socket to){var thread=new Thread(()->{try(var in=from.getInputStream();var out=to.getOutputStream()){in.transferTo(out);}catch(java.io.IOException ignored){}finally{closeQuietly(from);closeQuietly(to);sockets.remove(from);sockets.remove(to);}},"mysql-proxy-relay");thread.setDaemon(true);thread.start();}
  private static void closeQuietly(java.net.Socket socket){try{socket.close();}catch(java.io.IOException ignored){}}
  public void close(){cut();try{server.close();}catch(java.io.IOException ignored){}}
 }
 private byte[] fixture()throws Exception{
  var files=Map.of("agency","agency_id,agency_name,agency_url,agency_timezone\na,TUB fixture,https://www.tub.pt,Europe/Lisbon\n","routes","route_id,agency_id,route_short_name,route_type\nr,a,1,3\n","stops","stop_id,stop_name,stop_lat,stop_lon\na,Origem,41.55,-8.42\nb,Destino,41.56,-8.43\n","trips","route_id,service_id,trip_id\nr,s,t\n","stop_times","trip_id,arrival_time,departure_time,stop_id,stop_sequence\nt,25:00:00,25:00:00,a,1\nt,25:10:00,25:10:00,b,2\n","calendar","service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\ns,1,1,1,1,1,1,1,20260101,20271231\n");
  var buffer=new java.io.ByteArrayOutputStream();try(var zip=new ZipOutputStream(buffer)){for(var f:files.entrySet()){zip.putNextEntry(new ZipEntry(f.getKey()+".txt"));zip.write(f.getValue().getBytes(java.nio.charset.StandardCharsets.UTF_8));zip.closeEntry();}}return buffer.toByteArray();
 }
}
