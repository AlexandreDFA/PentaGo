package pt.uminho.pentago.planning;

import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import tools.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Fixed engine paths only; clients cannot choose an upstream URL or inject a query. */
public final class MotisClient {
    private static final Logger log=LoggerFactory.getLogger(MotisClient.class);
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private final ObjectMapper json=new ObjectMapper();
    private final ThreadLocal<Long> planningNanos=new ThreadLocal<>();
    public void beginMeasurement(){planningNanos.set(0L);}
    public String endMeasurement(){Long nanos=planningNanos.get();planningNanos.remove();return String.format(Locale.ROOT,"%.3f",(nanos==null?0:nanos)/1_000_000.0);}
    public Object get(String base,String path,Map<String,String> parameters) {
        long started=System.nanoTime();
        try{return json.readValue(bytes(base,path,parameters,"application/json",8_000_000),Object.class);}
        finally{if("/api/v6/plan".equals(path)&&planningNanos.get()!=null)planningNanos.set(planningNanos.get()+System.nanoTime()-started);}
    }
    public byte[] bytes(String base,String path,Map<String,String> parameters,String accept,int maximum) {
        String query=parameters.entrySet().stream().map(e->encode(e.getKey())+"="+encode(e.getValue())).collect(java.util.stream.Collectors.joining("&"));
        var builder=HttpRequest.newBuilder(URI.create(pt.uminho.pentago.contracts.TransportSecurity.engineUrl(base)+path+(query.isEmpty()?"":"?"+query)))
            .timeout(Duration.ofSeconds(6)).header("Accept",accept);
        if(accept.equals("application/vnd.mapbox-vector-tile"))builder.header("Accept-Encoding","gzip");
        var request=builder.build();
        try {
            var response=http.send(request,HttpResponse.BodyHandlers.ofInputStream());
            try(var body=response.body()) {
                if(response.statusCode()!=200){
                    // Fixed engine path only; do not log query strings or coordinates.
                    log.warn("MOTIS upstream failed: path={} status={}",path.startsWith("/tiles/")?"/tiles/{z}/{x}/{y}.mvt":path,response.statusCode());
                    throw new IllegalStateException("Motor de mobilidade temporariamente indisponível");
                }
                byte[] result=body.readNBytes(maximum+1);
                if(result.length>maximum)throw new IllegalStateException("Resposta do motor excede o limite");
                return result;
            }
        }catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException("Pesquisa interrompida",e);}
        catch(IOException e){throw new IllegalStateException("Motor de mobilidade temporariamente indisponível",e);}
    }
    public byte[] tile(String base,int z,int x,int y){return bytes(base,"/tiles/"+z+"/"+x+"/"+y+".mvt",Map.of(),"application/vnd.mapbox-vector-tile",4_000_000);}
    private static String encode(String value){return URLEncoder.encode(value,StandardCharsets.UTF_8);}
}
