package pt.uminho.pentago.app.account;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.Semaphore;
import org.apache.camel.ProducerTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import pt.uminho.pentago.accounts.AccountErasure;
import pt.uminho.pentago.accounts.PassengerAccounts;

@RestController
@ConditionalOnProperty(name="pentago.modules.enabled",havingValue="true")
public class PassengerController {
    private final ProducerTemplate camel;private final AccountErasure erasure;private final PassengerAccounts accounts;
    private final String serviceToken;private final Semaphore registrations=new Semaphore(2);
    PassengerController(ProducerTemplate camel,AccountErasure erasure,PassengerAccounts accounts,
            @Value("${PENTAGO_SERVICE_TOKEN:}") String serviceToken){
        this.camel=camel;this.erasure=erasure;this.accounts=accounts;this.serviceToken=serviceToken;
    }
    @PostMapping("/api/p6/registo") Object register(@RequestBody Map<String,Object> request){
        if(!registrations.tryAcquire())return ResponseEntity.status(503).body(Map.of("estado","ERRO","mensagem","Serviço ocupado; tenta novamente"));
        try{return camel.requestBody("direct:validar-registo",request,Map.class);}finally{registrations.release();request.remove("palavra_passe");}
    }
    @PostMapping("/api/p4/favoritos") @Transactional
    public Object save(@RequestBody Map<String,Object> request){return camel.requestBody("direct:favoritos-guardar",request,Map.class);}
    @GetMapping("/api/p4/favoritos") @Transactional(readOnly=true)
    public Object favorites(){return camel.requestBody("direct:consultar-favoritos",null,Map.class);}
    @DeleteMapping("/api/p4/favoritos/{id}") @Transactional
    public Object remove(@PathVariable String id){return camel.requestBody("direct:remover-favorito",id,Map.class);}
    @PostMapping("/api/p6/conta/eliminacao")
    public Object erase(Authentication user,@RequestBody Map<String,Object> request){return erasure.request(user,request);}
    @GetMapping("/api/p6/conta/eliminacao/{id}")
    public Object erasureStatus(@PathVariable String id,@RequestHeader(value="X-PentaGo-Comprovativo",required=false) String proof){return erasure.status(id,proof);}
    @GetMapping("/internal/p6/contas/{id}/email")
    public Object internalEmail(@PathVariable String id,@RequestHeader(value="X-PentaGo-Service-Token",required=false) String token){
        if(serviceToken==null||serviceToken.isBlank())throw new IllegalStateException("Serviço interno não configurado");
        if(token==null||!MessageDigest.isEqual(serviceToken.getBytes(StandardCharsets.UTF_8),token.getBytes(StandardCharsets.UTF_8)))
            throw new SecurityException("Serviço não autorizado");
        return Map.of("id_conta",id,"email",accounts.email(id));
    }
    @ExceptionHandler(Exception.class) ResponseEntity<?> failed(Exception exception){
        Throwable error=exception;while(error.getCause()!=null&&error.getCause()!=error)error=error.getCause();
        if(error instanceof NoSuchElementException)return ResponseEntity.status(404).body(Map.of("estado","ERRO","mensagem","Operação não encontrada"));
        if(error instanceof SecurityException)return ResponseEntity.status(401).body(Map.of("estado","ERRO","mensagem","Sessão inválida ou expirada"));
        if(exception instanceof org.springframework.dao.DuplicateKeyException||containsDuplicate(exception))return ResponseEntity.status(409).body(Map.of("estado","ERRO","mensagem","Já existe um registo com estes dados"));
        boolean invalid=error instanceof IllegalArgumentException;
        return ResponseEntity.status(invalid?400:503).body(Map.of("estado","ERRO","mensagem",invalid?Objects.toString(error.getMessage(),"Dados inválidos"):"Não foi possível concluir a operação; tenta novamente"));
    }
    private boolean containsDuplicate(Throwable error){for(Throwable t=error;t!=null&&t!=t.getCause();t=t.getCause())if(t instanceof org.springframework.dao.DuplicateKeyException)return true;return false;}
}
