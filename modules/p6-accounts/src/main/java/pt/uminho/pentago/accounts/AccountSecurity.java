package pt.uminho.pentago.accounts;

import java.util.*;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.*;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.session.jdbc.config.annotation.web.http.EnableJdbcHttpSession;
import org.springframework.session.web.http.*;

@Configuration(proxyBeanMethods=false)
@ConditionalOnProperty(name="pentago.modules.enabled",havingValue="true")
@EnableJdbcHttpSession(maxInactiveIntervalInSeconds=1800)
class AccountSecurity {
    @Bean PasswordEncoder passwordEncoder() {return Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8();}
    @Bean CookieSerializer cookieSerializer(Environment env) {
        var cookie=new DefaultCookieSerializer(); cookie.setCookieName("PENTAGOSESSION");cookie.setCookiePath("/");
        cookie.setUseHttpOnlyCookie(true);cookie.setUseSecureCookie(env.getProperty("pentago.session.secure",Boolean.class,true));cookie.setSameSite("Lax");return cookie;
    }
    @Bean UserDetailsService accountUsers(JdbcTemplate db) {
        return username -> {
            var rows=db.queryForList("SELECT username,password_hash,role,enabled FROM user_account WHERE username=? OR email=?",username.strip(),username.strip().toLowerCase(Locale.ROOT));
            if(rows.isEmpty())throw new UsernameNotFoundException("Conta indisponível");var row=rows.getFirst();
            return User.withUsername(row.get("username").toString()).password(row.get("password_hash").toString()).roles(row.get("role").toString()).disabled(!Boolean.TRUE.equals(row.get("enabled"))).build();
        };
    }
    @Bean ApplicationRunner bootstrapAdmin(JdbcTemplate db,PasswordEncoder encoder,Environment env) {
        return args -> {
            String user=env.getProperty("PENTAGO_ADMIN_USERNAME"),password=env.getProperty("PENTAGO_ADMIN_PASSWORD");
            if(user==null || password==null)return;
            if(password.length()<5||password.length()>128)throw new IllegalStateException("A credencial administrativa deve ter entre 5 e 128 caracteres");
            db.update("INSERT IGNORE INTO user_account(username,password_hash,role,account_id) VALUES (?,?,'ADMINISTRADOR',UUID())",user,encoder.encode(password));
        };
    }
    @Bean SecurityFilterChain accountFilterChain(HttpSecurity http) throws Exception {
        return http.authorizeHttpRequests(a->a.requestMatchers("/actuator/health/**","/actuator/health","/p6/csrf","/p6/login","/api/p6/registo","/api/p6/sessao","/api/p6/conta/eliminacao","/api/p6/conta/eliminacao/**","/internal/p6/**").permitAll().requestMatchers("/p6/validate-sessao","/api/p6/conta","/api/p4/**").authenticated().anyRequest().denyAll())
            .exceptionHandling(e->e.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
            .formLogin(f->f.loginProcessingUrl("/p6/login").successHandler((req,res,auth)->{res.setContentType("application/json");res.getWriter().write("{\"estado\":\"OK\"}");}).failureHandler((req,res,error)->res.sendError(401)))
            .logout(l->l.logoutUrl("/p6/logout").logoutSuccessHandler((req,res,auth)->res.setStatus(204))).build();
    }
}
