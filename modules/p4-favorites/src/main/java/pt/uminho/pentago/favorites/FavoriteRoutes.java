package pt.uminho.pentago.favorites;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.Instant;
import java.util.*;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.component.kafka.KafkaConstants;
import org.apache.camel.component.kafka.consumer.KafkaManualCommit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/** C1–C4: the identity header is set only by P6, never copied from HTTP input. */
@Component
@ConditionalOnProperty(name="pentago.modules.enabled",havingValue="true")
public class FavoriteRoutes extends RouteBuilder {
    private final JdbcTemplate db;private final ObjectMapper json=new ObjectMapper();private final TransactionTemplate tx;
    private final String brokers;private final boolean kafka;
    public FavoriteRoutes(JdbcTemplate db,PlatformTransactionManager manager,
            @Value("${pentago.integration.kafka.brokers:localhost:9092}") String brokers,
            @Value("${pentago.accounts.kafka.enabled:true}") boolean kafka){
        this.db=db;this.tx=new TransactionTemplate(manager);this.brokers=brokers;this.kafka=kafka;
    }
    public void configure(){
        from("direct:favoritos-guardar").routeId("p4-validar-favorito").to("direct:validar-sessao")
            .process(e->{
                @SuppressWarnings("unchecked")var data=(Map<String,Object>)e.getMessage().getBody(Map.class);
                @SuppressWarnings("unchecked")var account=(Map<String,Object>)e.getMessage().getHeader("PentaGoAccount");
                var validated=validate(data);
                if(db.queryForObject("SELECT COUNT(*) FROM favorite WHERE account_id=? AND content_hash=?",Integer.class,account.get("id_conta"),fingerprint(validated))>0)
                    throw new org.springframework.dao.DuplicateKeyException("Favorito já existente");
                e.getMessage().setBody(validated);
            })
            .to("direct:guardar-favorito");
        from("direct:guardar-favorito").routeId("p4-guardar-favorito").process(e->{
            @SuppressWarnings("unchecked")var data=(Map<String,Object>)e.getMessage().getBody(Map.class);
            @SuppressWarnings("unchecked")var account=(Map<String,Object>)e.getMessage().getHeader("PentaGoAccount");
            e.getMessage().setBody(save(account.get("id_conta").toString(),data));
        });
        from("direct:consultar-favoritos").routeId("p4-consultar-favoritos").to("direct:validar-sessao").process(e->{
            @SuppressWarnings("unchecked")var account=(Map<String,Object>)e.getMessage().getHeader("PentaGoAccount");
            var rows=db.queryForList("SELECT id AS id_favorito,kind AS tipo_favorito,name AS designacao,origin AS origem,destination AS destino,preferences AS preferencias,created_at AS criado_em FROM favorite WHERE account_id=? ORDER BY created_at DESC LIMIT 200",account.get("id_conta"));
            for(var row:rows)row.put("preferencias",json.readValue(row.get("preferencias").toString(),Map.class));
            e.getMessage().setBody(response(Map.of("favoritos",rows)));
        });
        from("direct:remover-favorito").routeId("p4-remover-favorito").to("direct:validar-sessao").process(e->{
            @SuppressWarnings("unchecked")var account=(Map<String,Object>)e.getMessage().getHeader("PentaGoAccount");
            String id=e.getMessage().getBody(String.class);UUID.fromString(id);
            if(db.update("DELETE FROM favorite WHERE id=? AND account_id=?",id,account.get("id_conta"))!=1)throw new IllegalArgumentException("Favorito não encontrado");
            e.getMessage().setBody(response(Map.of("id_favorito",id,"eliminado",true)));
        });
        if(kafka) from("kafka:pentago.contas.eliminacao.p4?brokers="+brokers
                +"&groupId=account-p4-erasure&autoOffsetReset=earliest&maxPollRecords=5&autoCommitEnable=false&allowManualCommit=true&breakOnFirstError=true")
            .routeId("p4-tratar-dados-conta").process(e->erase(e));
    }
    /** C4: one idempotent local transaction per command; the result is published from the shared outbox. */
    public void erase(org.apache.camel.Exchange exchange){
        String body=exchange.getMessage().getBody(String.class);var commit=exchange.getMessage().getHeader(KafkaConstants.MANUAL_COMMIT,KafkaManualCommit.class);
        Map<?,?> data;
        try {data=json.readValue(body,Map.class);}
        catch(RuntimeException malformed){reject("MENSAGEM_MALFORMADA");if(commit!=null)commit.commit();return;}
        if(data==null){reject("MENSAGEM_MALFORMADA");if(commit!=null)commit.commit();return;}
        String type=Objects.toString(data.get("tipo"),""),destination=Objects.toString(data.get("destino"),"");
        String account=Objects.toString(data.get("id_conta"),""),command=Objects.toString(data.get("id_mensagem"),"");
        String operation=Objects.toString(data.get("id_operacao"),"");
        if(!(data.get("versao_esquema") instanceof Number version)||version.doubleValue()!=1
            ||!"TRATAR_DADOS_CONTA".equals(type)||!"P4".equals(destination)
            ||!account.matches("[A-Za-z0-9_.:-]{1,80}")||!command.matches("[A-Za-z0-9_.:-]{1,80}")
            ||!operation.matches("[A-Za-z0-9_.:-]{1,80}")){
            reject("MENSAGEM_MALFORMADA");if(commit!=null)commit.commit();return;
        }
        tx.executeWithoutResult(status->{
            db.update("DELETE FROM favorite WHERE account_id=?",account);
            var result=new LinkedHashMap<String,Object>();
            result.put("id_mensagem",UUID.randomUUID().toString());result.put("tipo","RESULTADO_ELIMINACAO");
            result.put("versao_esquema",1);result.put("id_operacao",operation);result.put("id_conta",account);
            result.put("emitido_em",Instant.now().toString());result.put("origem","P4");result.put("id_comando",command);
            result.put("estado","CONCLUIDO");result.put("resultado","ELIMINADO");
            db.update("INSERT INTO account_outbox(id,topic,message_key,payload) VALUES (?,?,?,?)",UUID.randomUUID().toString(),
                "pentago.contas.eliminacao.resultados",account,json.writeValueAsString(result));
        });
        if(commit!=null)commit.commit();
    }
    private void reject(String code){
        var rejected=new LinkedHashMap<String,Object>();
        rejected.put("id_mensagem",UUID.randomUUID().toString());rejected.put("tipo","ERRO_PROCESSAMENTO");rejected.put("versao_esquema",1);
        rejected.put("emitido_em",Instant.now().toString());rejected.put("topico_original","pentago.contas.eliminacao.p4");
        rejected.put("componente","tratar-dados-P4");rejected.put("codigo",code);rejected.put("descricao_sanitizada","Comando de eliminação inválido");
        rejected.put("tentativas",1);
        db.update("INSERT INTO account_outbox(id,topic,message_key,payload) VALUES (?,?,?,?)",UUID.randomUUID().toString(),
            "pentago.contas.rejeitados","p4",json.writeValueAsString(rejected));
    }
    public Map<String,Object> validate(Map<String,Object> request){
        String kind=Objects.toString(request.get("tipo_favorito"),""),name=text(request,"designacao",100),destination=text(request,"destino",200);
        if(!Set.of("PERCURSO","DESTINO","LINHA","PARAGEM").contains(kind))throw new IllegalArgumentException("Tipo de favorito inválido");
        String origin=kind.equals("PERCURSO")?text(request,"origem",200):"";
        if(Set.of("LINHA","PARAGEM").contains(kind)){try{UUID.fromString(destination);}catch(IllegalArgumentException invalid){throw new IllegalArgumentException("Identidade de rede inválida");}}
        var preferences=new TreeMap<String,Object>();
        if(request.get("preferencias") instanceof Map<?,?> submitted)for(var field:submitted.entrySet()) {
            if(Set.of("LINHA","PARAGEM").contains(kind))throw new IllegalArgumentException("Preferências não aplicáveis a linhas ou paragens");
            String key=field.getKey().toString();
            if(Set.of("origem_nome","destino_nome").contains(key)){String label=Objects.toString(field.getValue(),"").strip();if(label.length()>200)throw new IllegalArgumentException("Nome demasiado longo");preferences.put(key,label);continue;}
            int max=switch(key){case "max_transbordos"->10;case "max_distancia_pe"->20000;default->throw new IllegalArgumentException("Preferência desconhecida");};
            int value=Integer.parseInt(field.getValue().toString());if(value<0||value>max)throw new IllegalArgumentException("Preferência inválida");preferences.put(key,value);
        }
        return Map.of("tipo_favorito",kind,"designacao",name,"origem",origin,"destino",destination,"preferencias",preferences);
    }
    private Map<String,Object> save(String account,Map<String,Object> data){
        String hash=fingerprint(data);
        String id=UUID.randomUUID().toString();
        db.update("INSERT INTO favorite(id,account_id,kind,name,origin,destination,preferences,content_hash) VALUES (?,?,?,?,?,?,?,?)",id,account,data.get("tipo_favorito"),data.get("designacao"),data.get("origem"),data.get("destino"),json.writeValueAsString(data.get("preferencias")),hash);
        return response(Map.of("id_favorito",id,"designacao",data.get("designacao")));
    }
    private String fingerprint(Map<String,Object> data){
        var identity=new TreeMap<String,Object>(data);identity.remove("designacao");
        if(data.get("preferencias") instanceof Map<?,?> raw){var prefs=new TreeMap<String,Object>();raw.forEach((k,v)->{if(!Set.of("origem_nome","destino_nome").contains(k.toString()))prefs.put(k.toString(),v);});identity.put("preferencias",prefs);}
        String hash;
        try{hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsString(identity).getBytes(StandardCharsets.UTF_8)));}catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
        return hash;
    }
    private String text(Map<String,Object> request,String key,int maximum){String value=Objects.toString(request.get(key),"").strip();if(value.isEmpty()||value.length()>maximum)throw new IllegalArgumentException("Campo inválido: "+key);return value;}
    private Map<String,Object> response(Object data){return Map.of("id_pedido",UUID.randomUUID().toString(),"versao_esquema",1,"estado","OK","dados",data);}
}
