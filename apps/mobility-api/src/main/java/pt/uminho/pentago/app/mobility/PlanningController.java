package pt.uminho.pentago.app.mobility;

import java.util.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import java.util.concurrent.Semaphore;
import org.apache.camel.ProducerTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import pt.uminho.pentago.planning.*;

@RestController
@ConditionalOnProperty(name="pentago.modules.enabled",havingValue="true")
class PlanningController {
    private static final Logger log=LoggerFactory.getLogger(PlanningController.class);
    private final ProducerTemplate camel;
    private final PlanningService service;
    private final MotisClient motis;
    private final Semaphore slots;
    PlanningController(ProducerTemplate camel,PlanningService service,MotisClient motis,@Value("${pentago.planning.max-concurrent:8}") int concurrent){this.camel=camel;this.service=service;this.motis=motis;this.slots=new Semaphore(Math.max(1,concurrent));}
    @PostMapping("/api/p1/pesquisar") Object search(@RequestBody Map<String,Object> request){return dispatch("direct:planeamento-pedidos",request);}
    @PostMapping("/api/p1/filtrar") Object filter(@RequestBody Map<String,Object> request){return dispatch("direct:planeamento-filtros",request);}
    @GetMapping("/api/p1/locais") Object places(@RequestParam("texto") String text){return Map.of("locais",service.places(service.publication(),text));}
    @GetMapping("/api/p1/geocodificacao-inversa") Object reverse(@RequestParam("lat") double lat,@RequestParam("lon") double lon){
        if(!Double.isFinite(lat)||!Double.isFinite(lon)||lat< -90||lat>90||lon< -180||lon>180)throw new IllegalArgumentException("Coordenadas inválidas");
        return motis.get(service.publication().get("instance_url").toString(),"/api/v1/reverse-geocode",Map.of("place",lat+","+lon,"language","pt","numResults","3"));
    }
    @GetMapping("/api/p1/mapa/{dataset}/paragens") Object mapStops(@PathVariable("dataset") String dataset,
        @RequestParam("south") double south,@RequestParam("west") double west,@RequestParam("north") double north,@RequestParam("east") double east){
        if(!slots.tryAcquire())return ResponseEntity.status(503).header("Retry-After","2").build();
        try{return service.mapStops(dataset,south,west,north,east);}finally{slots.release();}
    }
    @GetMapping("/api/p1/mapa/{dataset}/{z}/{x}/{y}.mvt") ResponseEntity<byte[]> tile(@PathVariable String dataset,@PathVariable int z,@PathVariable int x,@PathVariable int y){
        try {
            if(z<0||z>20||x<0||y<0||x>=(1L<<z)||y>=(1L<<z))throw new IllegalArgumentException("Tile inválido");
            // A tile URL pins the dataset selected by the journey; never mix map versions within it.
            String base=service.engineForDataset(dataset);
            var bytes=motis.tile(base,z,x,y);
            return ResponseEntity.ok().header(HttpHeaders.CONTENT_ENCODING,"gzip").header(HttpHeaders.CACHE_CONTROL,"public,max-age=300").contentType(MediaType.parseMediaType("application/vnd.mapbox-vector-tile")).body(bytes);
        } catch (RuntimeException failure) {
            // A binary tile response must not enter the JSON exception handler.
            // No gzip header, no cached error and no attempt to serialize a Map.
            int status=failure instanceof IllegalArgumentException?400:503;
            log.warn("Tile failed: z={} x={} y={} status={} type={}",z,x,y,status,failure.getClass().getSimpleName());
            return ResponseEntity.status(status).header(HttpHeaders.CACHE_CONTROL,"no-store").build();
        }
    }
    private Object dispatch(String route,Map<String,Object> request){
        if(!slots.tryAcquire())return ResponseEntity.status(503).header("Retry-After","2").body(Map.of("resultado","sobrecarga","mensagem","Serviço ocupado; tenta novamente dentro de instantes"));
        motis.beginMeasurement();
        try {
            var result=camel.requestBody(route,request,Map.class);
            return ResponseEntity.ok().header("Server-Timing","engine;dur="+motis.endMeasurement()).body(result);
        }finally{motis.endMeasurement();slots.release();}
    }
    @ExceptionHandler(Exception.class) ResponseEntity<?> failed(Exception exception,HttpServletRequest request){
        Throwable error=exception;while(error.getCause()!=null&&error.getCause()!=error)error=error.getCause();
        boolean invalid=error instanceof IllegalArgumentException || exception instanceof MethodArgumentTypeMismatchException;
        if(request.getRequestURI().startsWith("/api/p1/mapa/") && request.getRequestURI().endsWith(".mvt")){
            log.warn("Tile failed before response: status={} type={}",invalid?400:503,exception.getClass().getSimpleName());
            return ResponseEntity.status(invalid?400:503).header(HttpHeaders.CACHE_CONTROL,"no-store").build();
        }
        return ResponseEntity.status(invalid?400:503).contentType(MediaType.APPLICATION_JSON).body(Map.of("resultado",invalid?"parametros_invalidos":"indisponivel","mensagem",invalid?Objects.toString(error.getMessage(),"Pedido inválido"):"Não foi possível concluir a consulta; tenta novamente"));
    }
}
