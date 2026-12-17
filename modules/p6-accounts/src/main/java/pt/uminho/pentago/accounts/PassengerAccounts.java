package pt.uminho.pentago.accounts;

import java.util.*;
import org.apache.camel.builder.RouteBuilder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** C3–C5 registration and the P6-owned session contract used by P4/P8. */
@Component
@ConditionalOnProperty(name="pentago.modules.enabled",havingValue="true")
public class PassengerAccounts extends RouteBuilder {
    private final JdbcTemplate db;private final PasswordEncoder passwords;
    public PassengerAccounts(JdbcTemplate db,PasswordEncoder passwords){this.db=db;this.passwords=passwords;}
    public static final class Registration {
        final String id,email,privacy;String secret;
        Registration(String id,String email,String secret,String privacy){this.id=id;this.email=email;this.secret=secret;this.privacy=privacy;}
        public String toString(){return "Registration[credentials redacted]";}
    }
    public void configure(){
        from("direct:validar-registo").routeId("p6-validar-registo")
            .process(e->{@SuppressWarnings("unchecked")var data=(Map<String,Object>)e.getMessage().getBody(Map.class);e.getMessage().setBody(validateRegistration(data));})
            .to("direct:verificar-unicidade");
        from("direct:verificar-unicidade").routeId("p6-verificar-unicidade")
            .process(e->{var data=e.getMessage().getBody(Registration.class);if(db.queryForObject("SELECT COUNT(*) FROM user_account WHERE username=? OR email=?",Integer.class,data.email,data.email)>0){data.secret=null;throw new org.springframework.dao.DuplicateKeyException("Já existe uma conta com este email");}})
            .to("direct:criar-conta-validada");
        from("direct:criar-conta-validada").routeId("p6-criar-conta")
            .process(e->e.getMessage().setBody(create(e.getMessage().getBody(Registration.class))));
        from("direct:validar-sessao").routeId("p6-validar-sessao")
            .process(e->e.getMessage().setHeader("PentaGoAccount",identity(SecurityContextHolder.getContext().getAuthentication())));
    }
    public Registration validateRegistration(Map<String,Object> request){
        String email=Objects.toString(request.get("email"),"").strip().toLowerCase(Locale.ROOT);
        String secret=Objects.toString(request.get("palavra_passe"),"");
        if(email.length()>150||!email.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+"))throw new IllegalArgumentException("Indica um email válido (até 150 caracteres)");
        if(secret.length()<5||secret.length()>128)throw new IllegalArgumentException("A palavra-passe deve ter entre 5 e 128 caracteres");
        if(!Boolean.TRUE.equals(request.get("consentimento"))||!"1".equals(request.get("versao_aviso_privacidade")))throw new IllegalArgumentException("É necessário ler e aceitar a informação sobre os dados do protótipo");
        return new Registration(UUID.randomUUID().toString(),email,secret,"1");
    }
    private Map<String,Object> create(Registration data){
        try {
            String hash=passwords.encode(data.secret);
            db.update("INSERT INTO user_account(username,password_hash,role,account_id,email,privacy_version,consent_at) VALUES (?,?,'PASSAGEIRO',?,?,?,CURRENT_TIMESTAMP(6))",data.email,hash,data.id,data.email,data.privacy);
            return Map.of("id_pedido",UUID.randomUUID().toString(),"versao_esquema",1,"estado","OK","dados",Map.of("id_conta",data.id));
        }finally{data.secret=null;}
    }
    public Map<String,Object> identity(Authentication user){
        if(user==null||!user.isAuthenticated()||user instanceof AnonymousAuthenticationToken)throw new SecurityException("Sessão inválida ou expirada");
        // P4 mutations hold this shared lock through their short transaction; account closure must take the exclusive lock.
        String lock=TransactionSynchronizationManager.isActualTransactionActive()&&!TransactionSynchronizationManager.isCurrentTransactionReadOnly()?" FOR SHARE":"";
        var rows=db.queryForList("SELECT account_id AS id_conta,username AS utilizador,email,role AS papel FROM user_account WHERE username=? AND enabled=TRUE"+lock,user.getName());
        if(rows.isEmpty())throw new SecurityException("Sessão inválida ou expirada");return rows.getFirst();
    }
    /** Service-only lookup used by P8 to address an already paid ticket. The caller must authenticate the service. */
    public String email(String account){
        var rows=db.queryForList("SELECT email FROM user_account WHERE account_id=?",account);
        if(rows.isEmpty()||rows.getFirst().get("email")==null)throw new NoSuchElementException("Email indisponível");
        return rows.getFirst().get("email").toString();
    }
}
