package pt.uminho.pentago.app.mobility;

import java.util.Map;
import org.apache.camel.ProducerTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@ConditionalOnProperty(name="pentago.modules.enabled",havingValue="true")
class ConnectionsController {
    private final ProducerTemplate camel;
    ConnectionsController(ProducerTemplate camel){this.camel=camel;}
    @PostMapping("/api/p3/ligacoes") Object connections(@RequestBody Map<String,Object> request){return camel.requestBody("direct:ligacoes-pedido",request,Map.class);}
    @ExceptionHandler(Exception.class) ResponseEntity<?> failed(Exception error){
        Throwable cause=error;while(cause.getCause()!=null&&cause.getCause()!=cause)cause=cause.getCause();
        boolean invalid=cause instanceof IllegalArgumentException || cause instanceof java.time.DateTimeException;
        return ResponseEntity.status(invalid?400:503).body(Map.of("codigo",invalid?"LIGACOES_INVALIDAS":"LIGACOES_INDISPONIVEIS","mensagem",invalid?"Verifica o percurso ou realiza uma nova pesquisa":"Não foi possível consultar os transbordos. Tenta novamente.","pode_repetir",true));
    }
}
