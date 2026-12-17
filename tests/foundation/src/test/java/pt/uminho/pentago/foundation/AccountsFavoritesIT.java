package pt.uminho.pentago.foundation;

import java.net.*;
import java.net.http.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.ObjectMapper;
import pt.uminho.pentago.app.account.AccountApplication;
import static org.assertj.core.api.Assertions.*;

/** Real HTTP, Spring sessions, CSRF, Argon2id and MySQL; disposable identities only. */
class AccountsFavoritesIT {
    private final ObjectMapper json=new ObjectMapper();
    @Test void registersAuthenticatesAndIsolatesPersistentFavorites()throws Exception{
        try(var mysql=new MySQLContainer("mysql@sha256:32e5836cf9530d670b55a27114f647c7d6bca27efacb87b47f83b41e7362c378").withDatabaseName("personal")){
            mysql.start();
            String[] args={"--spring.profiles.active=modules","--spring.datasource.hikari.read-only=false","--server.port=0","--server.address=127.0.0.1","--spring.datasource.url="+mysql.getJdbcUrl(),"--spring.datasource.username="+mysql.getUsername(),"--spring.datasource.password="+mysql.getPassword(),"--spring.flyway.locations=classpath:db/migration/account","--spring.flyway.table=flyway_account_history","--pentago.session.secure=false","--pentago.accounts.kafka.enabled=false","--PENTAGO_DB_PASSWORD=unused"};
            try(var app=new SpringApplicationBuilder(AccountApplication.class).run(args)){
                String base="http://127.0.0.1:"+((WebServerApplicationContext)app).getWebServer().getPort();
                var db=app.getBean(JdbcTemplate.class);
                var a=HttpClient.newBuilder().cookieHandler(new CookieManager(null,CookiePolicy.ACCEPT_ALL)).build();
                var b=HttpClient.newBuilder().cookieHandler(new CookieManager(null,CookiePolicy.ACCEPT_ALL)).build();
                assertThat(send(a,base,"/api/p4/favoritos","GET",null,null).statusCode()).isEqualTo(401);
                String secret="abcde",email="passenger-a@example.invalid";
                var registration=Map.of("email",email,"palavra_passe",secret,"consentimento",true,"versao_aviso_privacidade","1","role","ADMINISTRADOR");
                assertThat(send(a,base,"/api/p6/registo","POST",registration,null).statusCode()).isIn(401,403);
                assertThat(db.queryForObject("SELECT COUNT(*) FROM user_account",Integer.class)).isZero();
                for(String invalid:List.of("abcd","x".repeat(129))) {
                    var rejected=new HashMap<String,Object>(registration);rejected.put("palavra_passe",invalid);
                    assertThat(send(a,base,"/api/p6/registo","POST",rejected,csrf(a,base)).statusCode()).isEqualTo(400);
                    assertThat(db.queryForObject("SELECT COUNT(*) FROM user_account",Integer.class)).isZero();
                }
                assertThat(send(a,base,"/api/p6/registo","POST",registration,csrf(a,base)).statusCode()).isEqualTo(200);
                assertThat(db.queryForObject("SELECT role FROM user_account WHERE email=?",String.class,email)).isEqualTo("PASSAGEIRO");
                assertThat(db.queryForObject("SELECT password_hash LIKE '$argon2id$%' FROM user_account WHERE email=?",Boolean.class,email)).isTrue();
                assertThat(send(a,base,"/api/p6/registo","POST",registration,csrf(a,base)).statusCode()).isEqualTo(409);
                login(a,base,email,secret);
                var favorite=Map.of("tipo_favorito","PERCURSO","designacao","Fixture","origem","tub_477","destino","tub_479","preferencias",Map.of("max_transbordos",1));
                var created=send(a,base,"/api/p4/favoritos","POST",favorite,csrf(a,base));assertThat(created.statusCode()).isEqualTo(200);
                @SuppressWarnings("unchecked")var data=(Map<String,Object>)json.readValue(created.body(),Map.class).get("dados");String id=data.get("id_favorito").toString();
                assertThat(send(a,base,"/api/p4/favoritos","POST",favorite,csrf(a,base)).statusCode()).isEqualTo(409);
                assertThat(db.queryForObject("SELECT COUNT(*) FROM favorite",Integer.class)).isEqualTo(1);
                var other=Map.of("email","passenger-b@example.invalid","palavra_passe",secret,"consentimento",true,"versao_aviso_privacidade","1");
                assertThat(send(b,base,"/api/p6/registo","POST",other,csrf(b,base)).statusCode()).isEqualTo(200);login(b,base,"passenger-b@example.invalid",secret);
                var listed=send(b,base,"/api/p4/favoritos","GET",null,null);assertThat(listed.statusCode()).isEqualTo(200);assertThat(listed.body()).contains("\"favoritos\":[]");
                assertThat(send(b,base,"/api/p4/favoritos/"+id,"DELETE",null,csrf(b,base)).statusCode()).isEqualTo(400);
                assertThat(db.queryForObject("SELECT COUNT(*) FROM favorite",Integer.class)).isEqualTo(1);
                assertThat(send(a,base,"/api/p4/favoritos/"+id,"DELETE",null,null).statusCode()).isEqualTo(403);
                assertThat(send(a,base,"/api/p4/favoritos/"+id,"DELETE",null,csrf(a,base)).statusCode()).isEqualTo(200);
                String stable=UUID.randomUUID().toString();
                for(String kind:List.of("LINHA","PARAGEM")){
                    var networkFavorite=Map.of("tipo_favorito",kind,"designacao","Rede fictícia", "destino",stable,"preferencias",Map.of());
                    var network=send(a,base,"/api/p4/favoritos","POST",networkFavorite,csrf(a,base));assertThat(network.statusCode()).isEqualTo(200);
                    assertThat(send(a,base,"/api/p4/favoritos","POST",networkFavorite,csrf(a,base)).statusCode()).isEqualTo(409);
                    @SuppressWarnings("unchecked")var networkData=(Map<String,Object>)json.readValue(network.body(),Map.class).get("dados");String networkId=networkData.get("id_favorito").toString();
                    assertThat(send(b,base,"/api/p4/favoritos/"+networkId,"DELETE",null,csrf(b,base)).statusCode()).isEqualTo(400);
                    assertThat(send(b,base,"/api/p4/favoritos","GET",null,null).body()).doesNotContain(networkId);
                    assertThat(db.queryForObject("SELECT kind FROM favorite WHERE id=?",String.class,networkId)).isEqualTo(kind);
                    assertThat(send(a,base,"/api/p4/favoritos/"+networkId,"DELETE",null,csrf(a,base)).statusCode()).isEqualTo(200);
                }
                assertThat(send(a,base,"/api/p4/favoritos","POST",Map.of("tipo_favorito","LINHA","designacao","Inválido","destino","7","preferencias",Map.of()),csrf(a,base)).statusCode()).isEqualTo(400);
                assertThat(send(a,base,"/p6/logout","POST",null,csrf(a,base)).statusCode()).isEqualTo(204);
                assertThat(send(a,base,"/api/p4/favoritos","GET",null,null).statusCode()).isEqualTo(401);
                assertThat(db.queryForObject("SELECT COUNT(*) FROM favorite",Integer.class)).isZero();
            }
        }
    }
    private Map<?,?> csrf(HttpClient client,String base)throws Exception{return json.readValue(send(client,base,"/p6/csrf","GET",null,null).body(),Map.class);}
    private void login(HttpClient client,String base,String email,String secret)throws Exception{
        var csrf=csrf(client,base);String form="username="+URLEncoder.encode(email,java.nio.charset.StandardCharsets.UTF_8)+"&password="+URLEncoder.encode(secret,java.nio.charset.StandardCharsets.UTF_8)+"&_csrf="+URLEncoder.encode(csrf.get("token").toString(),java.nio.charset.StandardCharsets.UTF_8);
        var response=client.send(HttpRequest.newBuilder(URI.create(base+"/p6/login")).header("Content-Type","application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(form)).build(),HttpResponse.BodyHandlers.ofString());assertThat(response.statusCode()).isEqualTo(200);
    }
    private HttpResponse<String> send(HttpClient client,String base,String path,String method,Object body,Map<?,?> csrf)throws Exception{
        var request=HttpRequest.newBuilder(URI.create(base+path));if(csrf!=null)request.header(csrf.get("header").toString(),csrf.get("token").toString());
        if(body!=null)request.header("Content-Type","application/json");request.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        return client.send(request.build(),HttpResponse.BodyHandlers.ofString());
    }
}
