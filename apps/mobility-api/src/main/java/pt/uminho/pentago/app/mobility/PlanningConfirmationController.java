package pt.uminho.pentago.app.mobility;

import java.util.Map;
import org.apache.camel.ProducerTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;

/** Internal P8→P1 contract; authentication belongs to the security chain. */
@RestController
@ConditionalOnProperty(name="pentago.modules.enabled",havingValue="true")
class PlanningConfirmationController {
    private static final Logger log=LoggerFactory.getLogger(PlanningConfirmationController.class);
    private final ProducerTemplate camel;
    PlanningConfirmationController(ProducerTemplate camel){this.camel=camel;}
    @PostMapping("/internal/p1/reconfirmar")
    Object reconfirm(@RequestBody Map<String,Object> request){
        return camel.requestBody("direct:planeamento-reconfirmar",request,Map.class);
    }
    @ExceptionHandler(Exception.class)
    org.springframework.http.ResponseEntity<?> failed(Exception failure){
        // Log only a controlled diagnostic category, never itinerary IDs, tokens or locations.
        Throwable cause=failure;
        String reason="UNCLASSIFIED";
        for(int depth=0;cause!=null&&depth<12;depth++,cause=cause.getCause()) {
            String message=cause.getMessage();
            if(message==null)continue;
            reason=switch(message) {
                case "O percurso selecionado já não está disponível" -> "NO_LEGS";
                case "O percurso selecionado foi cancelado" -> "CANCELLED";
                case "Não foi possível reconfirmar a alternativa exata" -> "NO_EXACT_MATCH";
                case "A versão do mapa já foi substituída; pesquisa novamente" -> "DATASET_RETIRED";
                case "Motor de mobilidade temporariamente indisponível" -> "MOTIS_UNAVAILABLE";
                case "Resposta do motor excede o limite" -> "MOTIS_RESPONSE_LIMIT";
                case "Identificador de itinerário inválido" -> "INVALID_ITINERARY";
                default -> "UNCLASSIFIED";
            };
            if(!"UNCLASSIFIED".equals(reason))break;
        }
        log.warn("P1 reconfirmation failed: reason={} type={}",reason,
            cause==null?failure.getClass().getSimpleName():cause.getClass().getSimpleName());
        return org.springframework.http.ResponseEntity.status(503).body(Map.of("estado","INDISPONIVEL","mensagem","Não foi possível reconfirmar a alternativa selecionada"));
    }
}
