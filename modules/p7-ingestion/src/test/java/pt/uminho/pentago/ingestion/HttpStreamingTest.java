package pt.uminho.pentago.ingestion;

import java.net.InetSocketAddress;
import java.nio.file.*;
import java.util.Map;
import java.util.concurrent.*;
import com.sun.net.httpserver.HttpServer;
import org.apache.camel.impl.DefaultCamelContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pt.uminho.pentago.ingestion.acquisition.GtfsAcquisitionRoute;
import static org.assertj.core.api.Assertions.*;

class HttpStreamingTest {
    @TempDir Path temp;
    @Test void writesWhileTheHttpResponseIsStillInFlight()throws Exception {
        var firstChunk=new CountDownLatch(1);var finish=new CountDownLatch(1);
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/large",exchange->{
            exchange.sendResponseHeaders(200,128*1024);
            try(var output=exchange.getResponseBody()) {
                output.write(new byte[64*1024]);output.flush();firstChunk.countDown();
                try{if(!finish.await(5,TimeUnit.SECONDS))throw new java.io.IOException("Cliente não fez streaming");}
                catch(InterruptedException error){Thread.currentThread().interrupt();throw new java.io.IOException(error);}
                output.write(new byte[64*1024]);
            }finally{exchange.close();}
        });server.start();
        try(var camel=new DefaultCamelContext();var executor=Executors.newSingleThreadExecutor()) {
            camel.addRoutes(new GtfsAcquisitionRoute());camel.start();Path target=temp.resolve("download.part");
            var producer=camel.createProducerTemplate();
            Future<?> download=executor.submit(()->producer.requestBodyAndHeaders("direct:fetch-gtfs",null,
                Map.of("SourceUrl","http://127.0.0.1:"+server.getAddress().getPort()+"/large","TargetPath",target.toString()),Map.class));
            try {
                assertThat(firstChunk.await(3,TimeUnit.SECONDS)).isTrue();
                long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);
                while(System.nanoTime()<deadline&&(!Files.exists(target)||Files.size(target)==0))Thread.sleep(10);
                assertThat(Files.exists(target)&&Files.size(target)>0).as("bytes no disco antes do fim da resposta HTTP").isTrue();
            }finally{finish.countDown();}
            download.get(5,TimeUnit.SECONDS);assertThat(Files.size(target)).isEqualTo(128*1024);
        }finally{finish.countDown();server.stop(0);}
    }
}
