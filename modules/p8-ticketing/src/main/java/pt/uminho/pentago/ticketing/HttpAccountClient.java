package pt.uminho.pentago.ticketing;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
@ConditionalOnProperty(name="pentago.modules.enabled",havingValue="true")
public class HttpAccountClient implements AccountClient {
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private final ObjectMapper json=new ObjectMapper();
    private final String base,serviceToken;
    public HttpAccountClient(@Value("${pentago.account.base-url:http://127.0.0.1:8082}") String base,
            @Value("${PENTAGO_SERVICE_TOKEN:}") String serviceToken){this.base=pt.uminho.pentago.contracts.TransportSecurity.serviceUrl(base);this.serviceToken=serviceToken;}
    public String account(String cookie){
        if(cookie==null||cookie.isBlank())throw new SecurityException("Sessão inválida ou expirada");
        try {
            var request=HttpRequest.newBuilder(URI.create(base+"/p6/validate-sessao")).timeout(Duration.ofSeconds(3))
                .header("Cookie",cookie).GET().build();
            var response=http.send(request,HttpResponse.BodyHandlers.ofString());
            if(response.statusCode()!=200)throw new SecurityException("Sessão inválida ou expirada");
            @SuppressWarnings("unchecked")var data=(Map<String,Object>)json.readValue(response.body(),Map.class);
            if(!Boolean.TRUE.equals(data.get("valida"))||data.get("id_conta")==null)throw new SecurityException("Sessão inválida ou expirada");
            return data.get("id_conta").toString();
        } catch(SecurityException error){throw error;}
        catch(Exception error){throw new Unavailable("Serviço de contas indisponível",error);}
    }
    public String email(String account){
        if(account==null||!account.matches("[A-Za-z0-9-]{1,80}")||serviceToken==null||serviceToken.isBlank())
            throw new IllegalStateException("Serviço de contas não configurado");
        try {
            var request=HttpRequest.newBuilder(URI.create(base+"/internal/p6/contas/"+URLEncoder.encode(account,StandardCharsets.UTF_8)+"/email"))
                .timeout(Duration.ofSeconds(3)).header("X-PentaGo-Service-Token",serviceToken).GET().build();
            var response=http.send(request,HttpResponse.BodyHandlers.ofString());
            if(response.statusCode()==404)throw new IllegalStateException("Email indisponível para esta conta");
            if(response.statusCode()!=200)throw new Unavailable("Serviço de contas indisponível",null);
            @SuppressWarnings("unchecked")var data=(Map<String,Object>)json.readValue(response.body(),Map.class);
            if(data.get("email")==null)throw new IllegalStateException("Email indisponível para esta conta");
            return data.get("email").toString();
        } catch(IllegalStateException error){throw error;}
        catch(Exception error){throw new Unavailable("Serviço de contas indisponível",error);}
    }
}
