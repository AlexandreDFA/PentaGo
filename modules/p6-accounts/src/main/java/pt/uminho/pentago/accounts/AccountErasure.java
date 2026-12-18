package pt.uminho.pentago.accounts;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.component.kafka.KafkaConstants;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/** C7/C8: synchronized authorization, durable operation state and coordinated P4/P8 erasure. */
@Component
@ConditionalOnProperty(name="pentago.modules.enabled",havingValue="true")
public class AccountErasure extends RouteBuilder {
    private final JdbcTemplate db;
    private final PassengerAccounts accounts;
    private final PasswordEncoder passwords;
    private final TransactionTemplate tx;
    private final ProducerTemplate camel;
    private final ObjectMapper json=new ObjectMapper();
    private final String brokers;
    private final boolean kafka;
    private final SecureRandom random=new SecureRandom();
    public AccountErasure(JdbcTemplate db,PassengerAccounts accounts,PasswordEncoder passwords,
            PlatformTransactionManager manager,ProducerTemplate camel,
            @Value("${pentago.integration.kafka.brokers:localhost:9092}") String brokers,
            @Value("${pentago.accounts.kafka.enabled:true}") boolean kafka){
        this.db=db;this.accounts=accounts;this.passwords=passwords;this.tx=new TransactionTemplate(manager);
        this.camel=camel;this.brokers=brokers;this.kafka=kafka;
    }
    public void configure(){
        if(!kafka)return;
        from("timer:p6-outbox?period=2000&delay=1500").routeId("p6-publicar-outbox").process(e->publish());
        from("kafka:pentago.contas.eliminacao.resultados?brokers="+brokers
                +"&groupId=account-p6-erasure-results&autoOffsetReset=earliest&maxPollRecords=1&autoCommitEnable=false&allowManualCommit=true&breakOnFirstError=true")
            .routeId("p6-concluir-eliminacao").process(e->{
                acceptResult(e.getMessage().getBody(String.class));
                var commit=e.getMessage().getHeader(KafkaConstants.MANUAL_COMMIT,org.apache.camel.component.kafka.consumer.KafkaManualCommit.class);
                if(commit!=null)commit.commit();
            });
    }
    public Map<String,Object> request(Authentication user,Map<String,Object> body){
        if(!Boolean.TRUE.equals(body.get("confirmado")))throw new IllegalArgumentException("É necessário confirmar a eliminação da conta");
        String supplied=Objects.toString(body.get("palavra_passe"),"");
        if(supplied.isEmpty()||supplied.length()>128)throw new IllegalArgumentException("Confirma a tua palavra-passe");
        var identity=accounts.identity(user);
        String account=identity.get("id_conta").toString(), username=identity.get("utilizador").toString();
        String hash=db.queryForObject("SELECT password_hash FROM user_account WHERE account_id=? AND enabled=TRUE",String.class,account);
        if(!passwords.matches(supplied,hash))throw new IllegalArgumentException("Confirmação da palavra-passe inválida");
        String proof=proof(), proofHash=hash(proof);
        String requestId=identifier(body.get("id_pedido"),UUID.randomUUID().toString());
        String operation=tx.execute(status->{
            var pending=db.queryForList("SELECT id_operacao FROM account_operation WHERE account_id=? AND active=1",account);
            if(!pending.isEmpty()){
                String id=pending.getFirst().get("id_operacao").toString();
                db.update("UPDATE account_operation SET proof_hash=?,id_pedido=?,updated_at=CURRENT_TIMESTAMP(6) WHERE id_operacao=?",proofHash,requestId,id);
                return id;
            }
            String id=UUID.randomUUID().toString();
            db.update("INSERT INTO account_operation(id_operacao,account_id,id_pedido,state,proof_hash,active) VALUES (?,?,?,'PENDENTE',?,1)",id,account,requestId,proofHash);
            db.update("UPDATE user_account SET enabled=FALSE WHERE account_id=?",account);
            db.update("DELETE FROM SPRING_SESSION WHERE PRINCIPAL_NAME=?",username);
            for(String component:List.of("P4","P8")){
                String command=UUID.randomUUID().toString();
                db.update("INSERT INTO account_operation_dependency(id_operacao,component,command_id,state) VALUES (?,?,?,'PENDENTE')",id,component,command);
                var payload=new LinkedHashMap<String,Object>();
                payload.put("id_mensagem",command);payload.put("tipo","TRATAR_DADOS_CONTA");payload.put("versao_esquema",1);
                payload.put("id_operacao",id);payload.put("id_conta",account);payload.put("emitido_em",java.time.Instant.now().toString());
                payload.put("destino",component);payload.put("finalidade","ELIMINACAO_CONTA");
                outbox("pentago.contas.eliminacao."+component.toLowerCase(Locale.ROOT),account,payload);
            }
            return id;
        });
        var data=new LinkedHashMap<String,Object>();
        data.put("id_operacao",operation);data.put("comprovativo",proof);
        data.put("mensagem","Eliminação iniciada. A conta foi bloqueada e as sessões foram invalidadas.");
        return Map.of("id_pedido",requestId,"versao_esquema",1,"estado","PENDENTE","dados",data);
    }
    public Map<String,Object> status(String operation,String proof){
        if(operation==null||!operation.matches("[A-Za-z0-9_.:-]{1,80}")||proof==null||proof.length()>200)
            throw new NoSuchElementException("Operação de eliminação não encontrada");
        var rows=db.queryForList("SELECT id_operacao,state,created_at,completed_at FROM account_operation WHERE id_operacao=? AND proof_hash=?",operation,hash(proof));
        if(rows.isEmpty())throw new NoSuchElementException("Operação de eliminação não encontrada");
        var row=rows.getFirst();var dependencies=db.queryForList("SELECT component AS componente,state AS estado,result AS resultado FROM account_operation_dependency WHERE id_operacao=? ORDER BY component",operation);
        var data=new LinkedHashMap<String,Object>();data.put("id_operacao",row.get("id_operacao"));data.put("estado",row.get("state"));
        data.put("dependencias",dependencies);data.put("conta_eliminada","CONCLUIDO".equals(row.get("state")));
        data.put("criado_em",row.get("created_at"));data.put("concluido_em",row.get("completed_at"));
        return Map.of("versao_esquema",1,"estado","OK","dados",data);
    }
    public void acceptResult(String message){
        Map<String,Object> data;
        try {@SuppressWarnings("unchecked")var parsed=(Map<String,Object>)json.readValue(message,Map.class);data=Objects.requireNonNull(parsed);}
        catch(RuntimeException malformed){
            rejectResult("Resultado de eliminação ilegível");return;
        }
        String operation=Objects.toString(data.get("id_operacao"),""),component=Objects.toString(data.get("origem"),"");
        String command=Objects.toString(data.get("id_comando"),""),result=Objects.toString(data.get("resultado"),"");
        if(!(data.get("versao_esquema") instanceof Number version)||version.doubleValue()!=1||!"RESULTADO_ELIMINACAO".equals(data.get("tipo"))||!Set.of("P4","P8").contains(component)
            ||operation.isBlank()||command.isBlank()||!(data.get("id_conta") instanceof String accountId)||accountId.isBlank()
            ||!"CONCLUIDO".equals(data.get("estado"))||!Set.of("ELIMINADO","ANONIMIZADO","CONSERVADO_POR_OBRIGACAO","NAO_APLICAVEL").contains(result)){
            rejectResult("Envelope de resultado de eliminação inválido");return;
        }
        tx.executeWithoutResult(status->{
            // Serialize the last acknowledgements: both must be visible before completion.
            var rows=db.queryForList("SELECT account_id,state FROM account_operation WHERE id_operacao=? FOR UPDATE",operation);
            if(rows.isEmpty()||!"PENDENTE".equals(rows.getFirst().get("state")))return;
            String account=rows.getFirst().get("account_id").toString();
            if(!account.equals(data.get("id_conta")))return;
            int changed=db.update("UPDATE account_operation_dependency SET state='CONCLUIDO',result=? WHERE id_operacao=? AND component=? AND command_id=? AND state='PENDENTE'",result,operation,component,command);
            if(changed==0)return;
            var dependencies=db.queryForList("SELECT state FROM account_operation_dependency WHERE id_operacao=?",operation);
            if(dependencies.size()==2&&dependencies.stream().allMatch(d->"CONCLUIDO".equals(d.get("state")))){
                db.update("DELETE FROM user_account WHERE account_id=?",account);
                db.update("UPDATE account_operation SET state='CONCLUIDO',active=NULL,completed_at=CURRENT_TIMESTAMP(6) WHERE id_operacao=?",operation);
            }
        });
        // Transaction failures propagate to Kafka; no offset is acknowledged.
    }
    private void rejectResult(String description){
        outbox("pentago.contas.rejeitados","p6",Map.of("id_mensagem",UUID.randomUUID().toString(),"tipo","ERRO_PROCESSAMENTO","versao_esquema",1,"codigo","MENSAGEM_MALFORMADA","descricao_sanitizada",description));
    }
    private void publish(){
        var rows=db.queryForList("SELECT id,topic,message_key,payload FROM account_outbox WHERE published_at IS NULL AND available_at<=CURRENT_TIMESTAMP(6) ORDER BY created_at LIMIT 50");
        for(var row:rows){
            String id=row.get("id").toString();
            try {
                camel.sendBodyAndHeader("kafka:"+row.get("topic")+"?brokers="+brokers,row.get("payload").toString(),KafkaConstants.KEY,row.get("message_key").toString());
                db.update("UPDATE account_outbox SET published_at=CURRENT_TIMESTAMP(6),attempts=attempts+1 WHERE id=?",id);
            } catch(RuntimeException error){
                db.update("UPDATE account_outbox SET attempts=attempts+1 WHERE id=?",id);
            }
        }
    }
    private void outbox(String topic,String key,Map<String,Object> payload){
        db.update("INSERT INTO account_outbox(id,topic,message_key,payload) VALUES (?,?,?,?)",UUID.randomUUID().toString(),topic,key,json.writeValueAsString(payload));
    }
    private static String identifier(Object value,String fallback){
        String id=value==null?fallback:value.toString();
        if(!id.matches("[A-Za-z0-9_.:-]{1,80}"))throw new IllegalArgumentException("Identificador do pedido inválido");
        return id;
    }
    private String proof(){
        byte[] bytes=new byte[32];random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
    private static String hash(String value){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
}
