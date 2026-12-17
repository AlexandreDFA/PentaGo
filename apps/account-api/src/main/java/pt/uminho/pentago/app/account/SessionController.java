package pt.uminho.pentago.app.account;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;
@RestController
@ConditionalOnProperty(name="pentago.modules.enabled",havingValue="true")
class SessionController {
    private final pt.uminho.pentago.accounts.PassengerAccounts accounts;
    SessionController(pt.uminho.pentago.accounts.PassengerAccounts accounts){this.accounts=accounts;}
    @GetMapping("/p6/csrf") Object csrf(CsrfToken token) {return Map.of("token",token.getToken(),"header",token.getHeaderName(),"parameter",token.getParameterName());}
    @RequestMapping(value="/p6/validate-sessao",method={RequestMethod.GET,RequestMethod.POST})
    Object validate(Authentication user) {var account=accounts.identity(user);return Map.of("valida",true,"id_conta",account.get("id_conta"),"utilizador",account.get("utilizador"),"papeis",java.util.List.of("ROLE_"+account.get("papel")));}
    @GetMapping("/api/p6/sessao") Object current(Authentication user){
        if(user==null||user instanceof org.springframework.security.authentication.AnonymousAuthenticationToken)return Map.of("autenticado",false);
        return Map.of("autenticado",true,"conta",accounts.identity(user));
    }
    @GetMapping("/api/p6/conta") Object account(Authentication user){return Map.of("estado","OK","dados",accounts.identity(user));}
}
