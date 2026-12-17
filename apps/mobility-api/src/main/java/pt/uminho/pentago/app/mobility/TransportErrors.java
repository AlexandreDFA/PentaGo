package pt.uminho.pentago.app.mobility;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
@RestControllerAdvice(assignableTypes={TransportController.class,ServiceController.class,pt.uminho.pentago.alerts.VehiclePositions.class})
@ConditionalOnProperty(name="pentago.modules.enabled",havingValue="true")
class TransportErrors {
 @ExceptionHandler(Exception.class)ResponseEntity<?> error(Exception exception){
  if(exception instanceof org.springframework.web.server.ResponseStatusException status)
   return ResponseEntity.status(status.getStatusCode()).body(Map.of("estado","ERRO","codigo","CONSULTA_INDISPONIVEL","descricao","Não foi possível concluir esta consulta.","dados",Map.of()));
  Throwable cause=exception;while(cause.getCause()!=null)cause=cause.getCause();boolean input=cause instanceof IllegalArgumentException;
  if(!input)org.slf4j.LoggerFactory.getLogger(TransportErrors.class).warn("Consulta de mobilidade indisponível: tipo={}",cause.getClass().getSimpleName());
  return ResponseEntity.status(input?HttpStatus.BAD_REQUEST:HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("estado","ERRO","codigo",input?"PEDIDO_INVALIDO":"FALHA_CARREGAMENTO","descricao",input?"Verifique os parâmetros da consulta.":"Não foi possível carregar os dados neste momento.","dados",Map.of()));
 }
}
