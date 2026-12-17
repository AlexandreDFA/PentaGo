package pt.uminho.pentago.foundation;

import java.nio.file.*;
import java.net.*;
import java.net.http.*;
import java.security.*;
import java.time.Duration;
import java.util.*;
import javax.net.ssl.*;
import com.sun.net.httpserver.*;
import org.junit.jupiter.api.Test;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.builder.RouteBuilder;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.MountableFile;
import org.testcontainers.mysql.MySQLContainer;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import pt.uminho.pentago.contracts.TransportSecurity;
import static org.assertj.core.api.Assertions.*;

/** Real encrypted transports in disposable containers. No PentaGo cluster/providers/data. */
class EncryptedTransportIT {
    private final Path tls=Path.of(System.getProperty("pentago.root"),".local/validation/rnf-current/tls");
    private MountableFile file(String name){return MountableFile.forHostPath(tls.resolve(name).toString(),0444);}
    @Test void verifiedHttpsJdbcKafkaAndSmtpRejectUntrustedOrPlaintextClients() throws Exception {
        assertThat(tls.resolve("ca.crt")).exists();
        String pass=Files.readString(tls.resolve("password")).strip();
        TransportSecurity.configure(tls.resolve("ca.crt"));
        // HTTPS: real handshake, hostname checking and an untrusted CA rejection.
        var keys=KeyStore.getInstance("PKCS12");try(var in=Files.newInputStream(tls.resolve("account-api/server.p12"))){keys.load(in,pass.toCharArray());}
        var km=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());km.init(keys,pass.toCharArray());
        var serverContext=SSLContext.getInstance("TLS");serverContext.init(km.getKeyManagers(),null,null);
        var server=HttpsServer.create(new InetSocketAddress("127.0.0.1",0),0);server.setHttpsConfigurator(new HttpsConfigurator(serverContext));
        server.createContext("/session",e->{byte[] body="verified-session-fixture".getBytes();e.sendResponseHeaders(200,body.length);e.getResponseBody().write(body);e.close();});server.start();
        try {
            String base="https://localhost:"+server.getAddress().getPort();
            var client=HttpClient.newHttpClient();
            assertThat(client.send(HttpRequest.newBuilder(URI.create(base+"/session")).timeout(Duration.ofSeconds(3)).build(),HttpResponse.BodyHandlers.ofString()).body()).isEqualTo("verified-session-fixture");
            var untrusted=SSLContext.getInstance("TLS");var empty=KeyStore.getInstance("JKS");empty.load(null,null);var tm=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());tm.init(empty);untrusted.init(null,tm.getTrustManagers(),null);
            assertThatThrownBy(()->HttpClient.newBuilder().sslContext(untrusted).build().send(HttpRequest.newBuilder(URI.create(base+"/session")).timeout(Duration.ofSeconds(3)).build(),HttpResponse.BodyHandlers.ofString())).isInstanceOf(java.io.IOException.class);
            System.out.println("TLS evidence: HTTPS verified CA/hostname accepted; untrusted CA refused");
        }finally{server.stop(0);}
        try(var mysql=new MySQLContainer("mysql@sha256:32e5836cf9530d670b55a27114f647c7d6bca27efacb87b47f83b41e7362c378")
                .withCopyFileToContainer(file("mysql/tls.crt"),"/tls/tls.crt").withCopyFileToContainer(file("mysql/tls.key"),"/tls/tls.key").withCopyFileToContainer(file("ca.crt"),"/tls/ca.crt")
                .withUrlParam("sslMode","VERIFY_IDENTITY")
                .withCommand("--require-secure-transport=ON","--ssl-ca=/tls/ca.crt","--ssl-cert=/tls/tls.crt","--ssl-key=/tls/tls.key")) {
            mysql.start();String url="jdbc:mysql://localhost:"+mysql.getMappedPort(3306)+"/"+mysql.getDatabaseName();
            try(var connection=java.sql.DriverManager.getConnection(url+"?sslMode=VERIFY_IDENTITY",mysql.getUsername(),mysql.getPassword());var query=connection.createStatement();var result=query.executeQuery("SHOW SESSION STATUS LIKE 'Ssl_cipher'")) {
                assertThat(result.next()).isTrue();assertThat(result.getString(2)).isNotBlank();
            }
            assertThatThrownBy(()->java.sql.DriverManager.getConnection(url+"?sslMode=DISABLED&allowPublicKeyRetrieval=true",mysql.getUsername(),mysql.getPassword())).isInstanceOf(java.sql.SQLException.class);
            System.out.println("TLS evidence: MySQL VERIFY_IDENTITY negotiated a cipher; plaintext refused");
        }
        int kafkaPort;try(var port=new java.net.ServerSocket(0)){kafkaPort=port.getLocalPort();}
        try(var kafka=new GenericContainer<>("apache/kafka@sha256:852a0d49fc4e656b022e7f23785411802c9a088c78a7c5e39f33969de9c227a7")
            .withCopyFileToContainer(file("kafka/server.pem"),"/tls/server.pem").withCopyFileToContainer(file("ca.crt"),"/tls/ca.crt")
            .withExposedPorts(19092).withCreateContainerCmdModifier(cmd->cmd.getHostConfig().withPortBindings(new com.github.dockerjava.api.model.PortBinding(com.github.dockerjava.api.model.Ports.Binding.bindIpAndPort("127.0.0.1",kafkaPort),new com.github.dockerjava.api.model.ExposedPort(19092))))
            .withEnv("CLUSTER_ID","MkU3OEVBNTcwNTJENDM2Qk").withEnv("KAFKA_NODE_ID","1").withEnv("KAFKA_PROCESS_ROLES","broker,controller")
            .withEnv("KAFKA_LISTENERS","INTERNAL://:19092,CONTROLLER://:9093").withEnv("KAFKA_ADVERTISED_LISTENERS","INTERNAL://localhost:"+kafkaPort)
            .withEnv("KAFKA_LISTENER_SECURITY_PROTOCOL_MAP","INTERNAL:SSL,CONTROLLER:SSL").withEnv("KAFKA_INTER_BROKER_LISTENER_NAME","INTERNAL").withEnv("KAFKA_CONTROLLER_LISTENER_NAMES","CONTROLLER")
            .withEnv("KAFKA_CONTROLLER_QUORUM_VOTERS","1@localhost:9093").withEnv("KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR","1")
            .withEnv("KAFKA_SSL_KEYSTORE_TYPE","PEM").withEnv("KAFKA_SSL_KEYSTORE_LOCATION","/tls/server.pem").withEnv("KAFKA_SSL_TRUSTSTORE_TYPE","PEM").withEnv("KAFKA_SSL_TRUSTSTORE_LOCATION","/tls/ca.crt")
            .waitingFor(Wait.forLogMessage(".*Kafka Server started.*",1))) {
            kafka.start();
            String broker="localhost:"+kafka.getMappedPort(19092);
            var props=new HashMap<String,Object>();props.put("bootstrap.servers",broker);props.put("security.protocol","SSL");props.put("ssl.truststore.type","PEM");props.put("ssl.truststore.location",tls.resolve("ca.crt").toString());props.put("default.api.timeout.ms","10000");props.put("request.timeout.ms","1000");
            try(var admin=Admin.create(props)){admin.createTopics(List.of(new NewTopic("tls-fixture",1,(short)1))).all().get(15,java.util.concurrent.TimeUnit.SECONDS);assertThat(admin.listTopics().names().get()).contains("tls-fixture");}
            try(var context=new DefaultCamelContext()) {
                var component=context.getComponent("kafka",org.apache.camel.component.kafka.KafkaComponent.class);component.getConfiguration().setSecurityProtocol("SSL");component.getConfiguration().setSslTruststoreType("PEM");component.getConfiguration().setSslTruststoreLocation(tls.resolve("ca.crt").toString());
                context.addRoutes(new RouteBuilder(){public void configure(){from("kafka:tls-fixture?brokers="+broker+"&groupId=tls-test&autoOffsetReset=earliest").to("seda:received");}});context.start();
                try(var producer=context.createProducerTemplate();var consumer=context.createConsumerTemplate()) {
                    producer.sendBody("kafka:tls-fixture?brokers="+broker+"&requestRequiredAcks=all","encrypted-event");
                    assertThat(consumer.receiveBody("seda:received",15000,String.class)).isEqualTo("encrypted-event");
                }
            }
            var plain=new HashMap<String,Object>(props);plain.put("security.protocol","PLAINTEXT");plain.put("default.api.timeout.ms","2000");
            try(var admin=Admin.create(plain)){assertThatThrownBy(()->admin.listTopics().names().get(4,java.util.concurrent.TimeUnit.SECONDS)).isInstanceOf(Exception.class);}
            System.out.println("TLS evidence: Kafka Admin and Camel producer/consumer over SSL; plaintext refused");
        }
        try(var mail=new GenericContainer<>("axllent/mailpit@sha256:1c0beb8db617aa61841cfcbb166529a6c246f606059038e3b0bf08d609fbfb3d")
            .withCopyFileToContainer(file("mailpit/tls.crt"),"/tls/tls.crt").withCopyFileToContainer(file("mailpit/tls.key"),"/tls/tls.key")
            .withEnv("MP_SMTP_TLS_CERT","/tls/tls.crt").withEnv("MP_SMTP_TLS_KEY","/tls/tls.key").withEnv("MP_SMTP_REQUIRE_STARTTLS","true")
            .withExposedPorts(1025,8025).waitingFor(Wait.forHttp("/livez").forPort(8025))) {
            mail.start();var sender=new JavaMailSenderImpl();sender.setHost("localhost");sender.setPort(mail.getMappedPort(1025));
            sender.getJavaMailProperties().put("mail.smtp.starttls.enable","true");sender.getJavaMailProperties().put("mail.smtp.starttls.required","true");sender.getJavaMailProperties().put("mail.smtp.ssl.checkserveridentity","true");
            var message=sender.createMimeMessage();message.setFrom("fixture@pentago.local");message.setRecipients(jakarta.mail.Message.RecipientType.TO,"fixture@example.test");message.setSubject("TLS fixture");message.setText("Synthetic test only");sender.send(message);
            String messages=HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://localhost:"+mail.getMappedPort(8025)+"/api/v1/messages")).build(),HttpResponse.BodyHandlers.ofString()).body();assertThat(messages).contains("TLS fixture");
            sender.getJavaMailProperties().put("mail.smtp.starttls.enable","false");sender.getJavaMailProperties().put("mail.smtp.starttls.required","false");assertThatThrownBy(()->sender.send(message)).isInstanceOf(org.springframework.mail.MailException.class);
            System.out.println("TLS evidence: SMTP STARTTLS verified, message received; plaintext submission refused");
        }
    }
}
