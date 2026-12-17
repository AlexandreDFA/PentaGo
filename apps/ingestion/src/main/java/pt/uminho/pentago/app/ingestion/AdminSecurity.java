package pt.uminho.pentago.app.ingestion;

import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.csrf.*;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Configuration(proxyBeanMethods=false)
@ConditionalOnProperty(name="pentago.modules.enabled",havingValue="true")
class AdminSecurity {
    private static final ObjectMapper JSON=new ObjectMapper();
    @Bean UserDetailsService noLocalAccounts() {return new InMemoryUserDetailsManager();}
    @Bean SecurityFilterChain adminChain(HttpSecurity http,@Value("${pentago.account.url:http://account-api:8080}") String accountUrl) throws Exception {
        final String accountBase=pt.uminho.pentago.contracts.TransportSecurity.serviceUrl(accountUrl);
        var client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        var filter=new OncePerRequestFilter() {
            protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain) throws ServletException,IOException {
                if(request.getRequestURI().startsWith("/api/admin/")) {
                    String cookie=request.getHeader("Cookie");if(cookie==null) {response.setStatus(401);return;}
                    try {
                        boolean read=Set.of("GET","HEAD","OPTIONS").contains(request.getMethod());
                        var builder=HttpRequest.newBuilder(URI.create(accountBase+"/p6/validate-sessao")).timeout(Duration.ofSeconds(3)).header("Cookie",cookie);
                        if(!read) {builder.POST(HttpRequest.BodyPublishers.noBody());String csrf=request.getHeader("X-CSRF-TOKEN");if(csrf!=null)builder.header("X-CSRF-TOKEN",csrf);}
                        var result=client.send(builder.build(),HttpResponse.BodyHandlers.ofString());
                        if(result.statusCode()!=200){
                            int mapped=result.statusCode()==401?401:result.statusCode()==403?403:503;
                            response.setStatus(mapped);return;
                        }
                        var data=JSON.readValue(result.body(),new TypeReference<Map<String,Object>>(){});
                        @SuppressWarnings("unchecked") var roles=(List<String>)data.getOrDefault("papeis",List.of());
                        var auth=new UsernamePasswordAuthenticationToken(data.get("utilizador"),null,roles.stream().map(SimpleGrantedAuthority::new).toList());
                        var context=SecurityContextHolder.createEmptyContext();context.setAuthentication(auth);SecurityContextHolder.setContext(context);
                    } catch(InterruptedException e) {Thread.currentThread().interrupt();response.setStatus(503);return;}
                    catch(Exception e) {response.setStatus(503);return;}
                }
                chain.doFilter(request,response);
            }
        };
        var csrf=new CookieCsrfTokenRepository();csrf.setCookieName("P7-CSRF");csrf.setHeaderName("X-P7-CSRF");
        return http.csrf(c->c.csrfTokenRepository(csrf).csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler()))
            .sessionManagement(s->s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(a->a.requestMatchers("/actuator/health","/actuator/health/**","/admin","/admin.js","/internal/gtfsrt/**").permitAll().requestMatchers("/api/admin/**").hasAnyRole("GESTOR","ADMINISTRADOR").anyRequest().denyAll())
            .addFilterBefore(filter,UsernamePasswordAuthenticationFilter.class).build();
    }
}
