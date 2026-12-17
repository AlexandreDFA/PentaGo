package pt.uminho.pentago.foundation;

import java.nio.file.*;
import java.net.*;
import java.net.http.*;
import java.security.KeyStore;
import javax.net.ssl.*;
import com.sun.net.httpserver.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.MountableFile;
import pt.uminho.pentago.contracts.TransportSecurity;
import static org.assertj.core.api.Assertions.*;

/** Actual existing nginx image/config, fake local engine/RT. No MOTIS import or new graph. */
class MotisTlsProxyIT {
 @TempDir Path temp;
 @Test void encryptsEngineRequestsAndVerifiesRtRelayWithoutNewProviderRequests()throws Exception {
  Path root=Path.of(System.getProperty("pentago.root")),tls=root.resolve(".local/validation/rnf-current/tls");
  TransportSecurity.configure(tls.resolve("ca.crt"));
  var engine=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);engine.createContext("/api/v1/health",e->{byte[] body="engine-fixture".getBytes();e.sendResponseHeaders(200,body.length);e.getResponseBody().write(body);e.close();});engine.start();
  var keys=KeyStore.getInstance("PKCS12");char[] pass=Files.readString(tls.resolve("password")).strip().toCharArray();try(var in=Files.newInputStream(tls.resolve("ingestion/server.p12"))){keys.load(in,pass);}
  var km=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());km.init(keys,pass);var context=SSLContext.getInstance("TLS");context.init(km.getKeyManagers(),null,null);
  var rt=HttpsServer.create(new InetSocketAddress("127.0.0.1",0),0);rt.setHttpsConfigurator(new HttpsConfigurator(context));rt.createContext("/internal/gtfsrt/fixture",e->{byte[] body="rt-fixture".getBytes();e.sendResponseHeaders(200,body.length);e.getResponseBody().write(body);e.close();});rt.start();
  int httpsPort,relayPort;try(var a=new java.net.ServerSocket(0);var b=new java.net.ServerSocket(0)){httpsPort=a.getLocalPort();relayPort=b.getLocalPort();}
  var yaml=Files.readString(root.resolve("infrastructure/kubernetes/base/resources.yaml"));
  var json=new tools.jackson.databind.ObjectMapper();String config=null;
  for(String document:yaml.split("(?m)^---\\s*$")){var item=json.readTree(document);if("pentago-motis-tls".equals(item.path("metadata").path("name").asString()))config=item.path("data").path("nginx.conf").asString();}
  assertThat(config).isNotBlank();
  config=config.replace("listen 8443 ssl;","listen 127.0.0.1:"+httpsPort+" ssl;").replace("listen 127.0.0.1:8081;","listen 127.0.0.1:"+relayPort+";")
    .replace("http://127.0.0.1:8080","http://127.0.0.1:"+engine.getAddress().getPort()).replace("https://ingestion:8080","https://127.0.0.1:"+rt.getAddress().getPort());
  Files.writeString(temp.resolve("nginx.conf"),config);
  try(var proxy=new GenericContainer<>("nginx@sha256:a3554c0d0b48177b1413c26e01f695334428020d9df01243fbae3e11cfd17417")
   .withNetworkMode("host").withCreateContainerCmdModifier(cmd->cmd.withEntrypoint("nginx").withUser("10001:10001"))
   .withCopyFileToContainer(MountableFile.forHostPath(temp.resolve("nginx.conf").toString(),0444),"/etc/pentago/nginx.conf")
   .withCopyFileToContainer(MountableFile.forHostPath(tls.resolve("motis/tls.crt").toString(),0444),"/tls/tls.crt")
   .withCopyFileToContainer(MountableFile.forHostPath(tls.resolve("motis/tls.key").toString(),0444),"/tls/tls.key")
   .withCopyFileToContainer(MountableFile.forHostPath(tls.resolve("ca.crt").toString(),0444),"/tls/ca.crt")
   .withCommand("-c","/etc/pentago/nginx.conf","-g","daemon off;")) {
   proxy.start();var client=HttpClient.newHttpClient();HttpResponse<String> reply=null;String failure="";
   for(int i=0;i<30;i++){try{reply=client.send(HttpRequest.newBuilder(URI.create("https://localhost:"+httpsPort+"/api/v1/health")).build(),HttpResponse.BodyHandlers.ofString());break;}catch(java.io.IOException pending){failure=pending.toString();Thread.sleep(100);}}
   assertThat(reply).withFailMessage(proxy.getLogs()+"\n"+failure).isNotNull();assertThat(reply.statusCode()).isEqualTo(200);assertThat(reply.body()).isEqualTo("engine-fixture");
   var snapshot=client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+relayPort+"/internal/gtfsrt/fixture")).build(),HttpResponse.BodyHandlers.ofString());assertThat(snapshot.statusCode()).isEqualTo(200);assertThat(snapshot.body()).isEqualTo("rt-fixture");
   System.out.println("TLS evidence: nginx engine TLS verified; local relay fetched RT with verified ingestion TLS; no graph/import/provider");
  }finally{engine.stop(0);rt.stop(0);}
 }
}
