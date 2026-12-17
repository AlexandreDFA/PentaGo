package pt.uminho.pentago.app.mobility;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;

/** Technical health access only; P6 authentication belongs to phase 4. */
@Configuration(proxyBeanMethods = false)
class FoundationSecurity {
    @Bean
    SecurityFilterChain foundationFilterChain(HttpSecurity http, org.springframework.core.env.Environment env) throws Exception {
        return http.authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                        .requestMatchers("/internal/p1/reconfirmar").access((authentication,context)->{
                            String expected=env.getProperty("PENTAGO_PLANNING_SERVICE_TOKEN","");
                            String supplied=context.getRequest().getHeader("X-PentaGo-Planning-Token");
                            return new org.springframework.security.authorization.AuthorizationDecision(
                                env.getProperty("pentago.modules.enabled",Boolean.class,false)&&expected.length()>=32&&supplied!=null
                                &&java.security.MessageDigest.isEqual(expected.getBytes(java.nio.charset.StandardCharsets.UTF_8),supplied.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                        })
                        .requestMatchers("/api/p1/**","/api/p2/**","/api/p3/**","/api/p5/posicoes","/api/p5/posicoes/detalhe","/api/p5/consultas").access((authentication, context) -> new org.springframework.security.authorization.AuthorizationDecision(env.getProperty("pentago.modules.enabled", Boolean.class, false)))
                        .anyRequest().denyAll())
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                // These POSTs are stateless read-only queries; account/favourite/ticket mutations retain CSRF protection.
                .csrf(csrf->csrf.ignoringRequestMatchers("/internal/p1/reconfirmar","/api/p1/pesquisar","/api/p1/filtrar","/api/p3/ligacoes","/api/p5/consultas"))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .build();
    }

    @Bean
    UserDetailsService noFunctionalUsers() {
        return new InMemoryUserDetailsManager();
    }
}
