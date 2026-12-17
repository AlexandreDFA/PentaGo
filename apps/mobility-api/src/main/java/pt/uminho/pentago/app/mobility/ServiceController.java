package pt.uminho.pentago.app.mobility;
import java.util.Map;
import org.apache.camel.ProducerTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;
@RestController
@ConditionalOnProperty(name="pentago.modules.enabled",havingValue="true")
class ServiceController {
    private final ProducerTemplate camel;
    ServiceController(ProducerTemplate camel){this.camel=camel;}
    @PostMapping("/api/p5/consultas") Object query(@RequestBody Map<String,Object> request){return camel.requestBody("direct:servico-pedido",request,Map.class);}
}
