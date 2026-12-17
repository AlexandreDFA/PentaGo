package pt.uminho.pentago.foundation;

import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.annotation.*;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.MountableFile;
import pt.uminho.pentago.app.account.AccountApplication;
import pt.uminho.pentago.app.ticketing.TicketingApplication;
import pt.uminho.pentago.contracts.TransportSecurity;
import pt.uminho.pentago.ticketing.*;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;

/** Additional measurements only: real TLS HTTP/JDBC/Kafka/SMTP; synthetic identities and P1 fixture. */
class RnfTimingIT {
    static final Map<String,Long> paid=new ConcurrentHashMap<>(),sent=new ConcurrentHashMap<>();
    static final Path root=Path.of(System.getProperty("pentago.root")),tls=root.resolve(".local/validation/rnf-current/tls");
    static MountableFile file(String name){return MountableFile.forHostPath(tls.resolve(name).toString(),0444);}
    @Configuration(proxyBeanMethods=false) static class Measurements {
        @Bean @Primary PaymentGateway measuredPayment(){return (id,amount,currency)->{
            var result=new SimulatedPaymentGateway(new BigDecimal("100")).authorize(id,amount,currency);
            if(result.approved())paid.put(id,System.nanoTime());return result;
        };}
        @Bean @Primary TicketMailer measuredMail(JavaMailSender mail){return (email,id,pdf)->{
            new SmtpTicketMailer(mail,"bilhetes@example.invalid").send(email,id,pdf);sent.put(id,System.nanoTime());
        };}
    }
    @Test void measuresThirtyAsynchronousPurchasesAndPersistentRestart()throws Exception {
        assertThat(System.getenv("PENTAGO_TLS_ENABLED")).isEqualTo("true");
        TransportSecurity.configure(tls.resolve("ca.crt"));paid.clear();sent.clear();
        int port;try(var socket=new java.net.ServerSocket(0)){port=socket.getLocalPort();}
        try(var planning=new TicketingFlowIT.PlanningFixture();
            var mysql=new MySQLContainer("mysql@sha256:32e5836cf9530d670b55a27114f647c7d6bca27efacb87b47f83b41e7362c378").withDatabaseName("personal")
                .withCopyFileToContainer(file("mysql/tls.crt"),"/tls/tls.crt").withCopyFileToContainer(file("mysql/tls.key"),"/tls/tls.key").withCopyFileToContainer(file("ca.crt"),"/tls/ca.crt")
                .withUrlParam("sslMode","VERIFY_IDENTITY").withCommand("--require-secure-transport=ON","--ssl-ca=/tls/ca.crt","--ssl-cert=/tls/tls.crt","--ssl-key=/tls/tls.key");
            var kafka=new GenericContainer<>("apache/kafka@sha256:852a0d49fc4e656b022e7f23785411802c9a088c78a7c5e39f33969de9c227a7")
                .withCopyFileToContainer(file("kafka/server.pem"),"/tls/server.pem").withCopyFileToContainer(file("ca.crt"),"/tls/ca.crt")
                .withExposedPorts(19092).withCreateContainerCmdModifier(cmd->cmd.getHostConfig().withPortBindings(new com.github.dockerjava.api.model.PortBinding(com.github.dockerjava.api.model.Ports.Binding.bindIpAndPort("127.0.0.1",port),new com.github.dockerjava.api.model.ExposedPort(19092))))
                .withEnv("CLUSTER_ID","MkU3OEVBNTcwNTJENDM2Qk").withEnv("KAFKA_NODE_ID","1").withEnv("KAFKA_PROCESS_ROLES","broker,controller")
                .withEnv("KAFKA_LISTENERS","INTERNAL://:19092,CONTROLLER://:9093").withEnv("KAFKA_ADVERTISED_LISTENERS","INTERNAL://localhost:"+port)
                .withEnv("KAFKA_LISTENER_SECURITY_PROTOCOL_MAP","INTERNAL:SSL,CONTROLLER:SSL").withEnv("KAFKA_INTER_BROKER_LISTENER_NAME","INTERNAL").withEnv("KAFKA_CONTROLLER_LISTENER_NAMES","CONTROLLER")
                .withEnv("KAFKA_CONTROLLER_QUORUM_VOTERS","1@localhost:9093").withEnv("KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR","1")
                .withEnv("KAFKA_SSL_KEYSTORE_TYPE","PEM").withEnv("KAFKA_SSL_KEYSTORE_LOCATION","/tls/server.pem").withEnv("KAFKA_SSL_TRUSTSTORE_TYPE","PEM").withEnv("KAFKA_SSL_TRUSTSTORE_LOCATION","/tls/ca.crt").waitingFor(Wait.forLogMessage(".*Kafka Server started.*",1));
            var mailpit=new GenericContainer<>("axllent/mailpit@sha256:1c0beb8db617aa61841cfcbb166529a6c246f606059038e3b0bf08d609fbfb3d")
                .withCopyFileToContainer(file("mailpit/tls.crt"),"/tls/tls.crt").withCopyFileToContainer(file("mailpit/tls.key"),"/tls/tls.key")
                .withEnv("MP_SMTP_TLS_CERT","/tls/tls.crt").withEnv("MP_SMTP_TLS_KEY","/tls/tls.key").withEnv("MP_SMTP_REQUIRE_STARTTLS","true")
                .withExposedPorts(1025,8025).waitingFor(Wait.forHttp("/livez").forPort(8025))) {
            mysql.start();kafka.start();mailpit.start();
            // P1 is an excluded external dependency here. Its TLS proxy forwards only this synthetic fixture.
            var keys=java.security.KeyStore.getInstance("PKCS12");char[] password=Files.readString(tls.resolve("password")).strip().toCharArray();
            try(var in=Files.newInputStream(tls.resolve("mobility-api/server.p12"))){keys.load(in,password);}
            var km=javax.net.ssl.KeyManagerFactory.getInstance(javax.net.ssl.KeyManagerFactory.getDefaultAlgorithm());km.init(keys,password);
            var ssl=javax.net.ssl.SSLContext.getInstance("TLS");ssl.init(km.getKeyManagers(),null,null);
            var p1=com.sun.net.httpserver.HttpsServer.create(new InetSocketAddress("127.0.0.1",0),0);p1.setHttpsConfigurator(new com.sun.net.httpserver.HttpsConfigurator(ssl));
            p1.createContext("/internal/p1/reconfirmar",e->{
                var request=HttpRequest.newBuilder(URI.create(planning.base()+"/internal/p1/reconfirmar")).header("X-PentaGo-Planning-Token","fixture-planning-token-12345678901234567890").header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofByteArray(e.getRequestBody().readAllBytes())).build();
                try{var response=HttpClient.newHttpClient().send(request,HttpResponse.BodyHandlers.ofByteArray());e.sendResponseHeaders(response.statusCode(),response.body().length);e.getResponseBody().write(response.body());}catch(Exception error){e.sendResponseHeaders(503,-1);}finally{e.close();}
            });p1.start();
            var api=new TicketingFlowIT();var samples=new ArrayList<Map<String,Object>>();
            var accountArgs=args("account-api",mysql,List.of("--spring.flyway.locations=classpath:db/migration/account","--spring.flyway.table=flyway_account_history","--pentago.accounts.kafka.enabled=false","--PENTAGO_SERVICE_TOKEN=fixture-service-token"));
            var ticketArgs=args("ticketing-api",mysql,List.of("--spring.flyway.locations=classpath:db/migration/ticketing","--spring.flyway.table=flyway_ticketing_history","--spring.flyway.baseline-on-migrate=true","--spring.flyway.baseline-version=0","--pentago.integration.kafka.brokers=localhost:"+port,
                "--camel.component.kafka.security-protocol=SSL","--camel.component.kafka.ssl-truststore-location="+tls.resolve("ca.crt"),"--camel.component.kafka.ssl-truststore-type=PEM",
                "--pentago.planning.base-url=https://localhost:"+p1.getAddress().getPort(),"--PENTAGO_PLANNING_SERVICE_TOKEN=fixture-planning-token-12345678901234567890","--pentago.ticketing.csrf.secret=fixture-csrf-secret","--PENTAGO_SERVICE_TOKEN=fixture-service-token",
                "--spring.mail.host=localhost","--spring.mail.port="+mailpit.getMappedPort(1025),"--spring.mail.properties.mail.smtp.starttls.enable=true","--spring.mail.properties.mail.smtp.starttls.required=true","--spring.mail.properties.mail.smtp.ssl.checkserveridentity=true"));
            try(var account=new SpringApplicationBuilder(AccountApplication.class).run(accountArgs)){
                String accountBase=base(account);var browser=HttpClient.newBuilder().cookieHandler(new CookieManager(null,CookiePolicy.ACCEPT_ALL)).build();
                String email="timing@example.invalid",secret="fixture-password";
                assertThat(api.send(browser,accountBase,"/api/p6/registo","POST",Map.of("email",email,"palavra_passe",secret,"consentimento",true,"versao_aviso_privacidade","1"),api.csrf(browser,accountBase)).statusCode()).isEqualTo(200);
                api.login(browser,accountBase,email,secret);
                ticketArgs=Arrays.copyOf(ticketArgs,ticketArgs.length+1);ticketArgs[ticketArgs.length-1]="--pentago.account.base-url="+accountBase;
                try(var app=new SpringApplicationBuilder(TicketingApplication.class,Measurements.class).run(ticketArgs)){
                    var db=app.getBean(JdbcTemplate.class);String endpoint=base(app);
                    for(int i=0;i<30;i++){
                        String id="RNF-TIMING-"+i;var csrf=api.ticketCsrf(browser,endpoint);long requestAt=System.nanoTime();
                        var response=api.send(browser,endpoint,"/bilhetes","POST",Map.of("id_compra",id,"id_pedido",id,"percurso",TicketingFlowIT.journey(1.55),"preco_estimado",1.55,"pagamento_confirmado",true),csrf);
                        long accepted=System.nanoTime();assertThat(response.statusCode()).isEqualTo(200);assertThat(response.body()).contains("ACEITE");
                        String ticket=null;long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(20);
                        while(System.nanoTime()<until){var rows=db.queryForList("SELECT id_bilhete,estado FROM ticket WHERE id_compra=?",id);if(!rows.isEmpty()&&"ENVIADO".equals(rows.getFirst().get("estado"))){ticket=rows.getFirst().get("id_bilhete").toString();break;}Thread.sleep(25);}
                        assertThat(ticket).isNotNull();assertThat(paid).containsKey(id);assertThat(sent).containsKey(ticket);
                        samples.add(Map.of("sample",i,"confirmationMs",(accepted-paid.get(id))/1e6,"emissionAndSendMs",(sent.get(ticket)-paid.get(id))/1e6,"fullPostMs",(accepted-requestAt)/1e6));
                    }
                    assertThat(db.queryForObject("SELECT COUNT(*) FROM ticket",Integer.class)).isEqualTo(30);
                    assertThat(db.queryForObject("SELECT COUNT(*) FROM ticket t JOIN purchase p ON p.id_compra=t.id_compra WHERE p.estado<>'APROVADO'",Integer.class)).isZero();
                }
                // Recover the same application/configuration against the preserved DB, with P1 now unavailable.
                p1.stop(0);long restartAt=System.nanoTime();
                try(var restored=new SpringApplicationBuilder(TicketingApplication.class,Measurements.class).run(ticketArgs)){
                    var response=api.send(browser,base(restored),"/bilhetes","GET",null,null);
                    assertThat(response.statusCode()).isEqualTo(200);assertThat(response.body()).contains("RNF-TIMING-0","RNF-TIMING-29");
                    double recoveryMs=(System.nanoTime()-restartAt)/1e6;
                    var confirm=samples.stream().mapToDouble(s->((Number)s.get("confirmationMs")).doubleValue()).sorted().toArray();
                    var emission=samples.stream().mapToDouble(s->((Number)s.get("emissionAndSendMs")).doubleValue()).sorted().toArray();
                    var evidence=Map.of("schema",1,"scope","Local isolated TLS P6/P8/MySQL/Kafka/SMTP; synthetic P1; 30 sequential purchases; P8 restart with preserved SQL and unavailable P1. Not a GCP/Kubernetes disaster recovery test.","samples",samples,"confirmationMaxMs",confirm[29],"emissionP95Ms",emission[28],"recoveryMs",recoveryMs);
                    Path out=Path.of(System.getProperty("pentago.rnf.output",root.resolve(".local/validation/rnf-completion").toString()));Files.createDirectories(out);Files.writeString(out.resolve("ticketing-timing.json"),new ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(evidence));
                    assertThat(confirm[29]).isLessThanOrEqualTo(4000);assertThat(emission[28]).isLessThanOrEqualTo(15000);assertThat(recoveryMs).isLessThanOrEqualTo(3_600_000);
                }
            }finally{p1.stop(0);}
        }
    }
    static String base(org.springframework.context.ConfigurableApplicationContext app){return "https://localhost:"+((WebServerApplicationContext)app).getWebServer().getPort();}
    static String[] args(String service,MySQLContainer mysql,List<String> extra)throws Exception{
        var result=new ArrayList<>(List.of("--spring.profiles.active=modules","--server.port=0","--server.address=127.0.0.1","--spring.datasource.url="+mysql.getJdbcUrl(),"--spring.datasource.username="+mysql.getUsername(),"--spring.datasource.password="+mysql.getPassword(),"--spring.datasource.hikari.read-only=false","--pentago.session.secure=true","--server.ssl.enabled=true","--server.ssl.key-store="+tls.resolve(service+"/server.p12").toUri(),"--server.ssl.key-store-type=PKCS12","--server.ssl.key-store-password="+Files.readString(tls.resolve("password")).strip()));result.addAll(extra);return result.toArray(String[]::new);
    }
}
