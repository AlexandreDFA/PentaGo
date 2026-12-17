package pt.uminho.pentago.foundation;
import java.net.*;
import java.nio.file.*;
import java.util.Map;
import org.apache.camel.impl.DefaultCamelContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pt.uminho.pentago.ingestion.acquisition.GtfsAcquisitionRoute;
import static org.assertj.core.api.Assertions.*;
class GtfsHttpIT {
 @TempDir Path temp;
 @Test void streamsHttpResponseToDiskBeforeExchangeCloses() throws Exception {
  var server=com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
  byte[] body="zip-fixture-over-http".getBytes(java.nio.charset.StandardCharsets.UTF_8);
  server.createContext("/feed.zip",r->{r.sendResponseHeaders(200,body.length);r.getResponseBody().write(body);r.close();});server.start();
  try(var camel=new DefaultCamelContext()){camel.addRoutes(new GtfsAcquisitionRoute());camel.start();Path target=temp.resolve("download.zip");camel.createProducerTemplate().requestBodyAndHeaders("direct:fetch-gtfs",null,Map.of("SourceUrl","http://127.0.0.1:"+server.getAddress().getPort()+"/feed.zip","TargetPath",target.toString()));assertThat(Files.readAllBytes(target)).isEqualTo(body);}
  finally{server.stop(0);}
 }
}
