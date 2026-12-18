package pt.uminho.pentago.ticketing;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.component.kafka.KafkaConstants;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/** C1–C4: synchronous purchase/inspection plus durable, idempotent asynchronous work. */
@Component
@ConditionalOnProperty(name="pentago.modules.enabled",havingValue="true")
public class TicketingService {
    public static final String EMISSION="pentago.bilhetes.emissao",SEND="pentago.bilhetes.envio",REJECTED="pentago.bilhetes.rejeitados";
    public static final String ERASURE="pentago.contas.eliminacao.p8",RESULTS="pentago.contas.eliminacao.resultados",CONTAS_REJECTED="pentago.contas.rejeitados";
    private final JdbcTemplate db;private final TransactionTemplate tx;private final ObjectMapper json=new ObjectMapper();
    private final PaymentGateway payments;private final AccountClient accounts;private final ProducerTemplate camel;
    private final TicketPdf pdf;private final TicketMailer mail;private final String brokers;
    private final long[] emailDelays;private final long erasureDelay;
    private final JourneyConfirmation confirmation;
    public TicketingService(JdbcTemplate db,PlatformTransactionManager manager,PaymentGateway payments,AccountClient accounts,
            ProducerTemplate camel,TicketPdf pdf,TicketMailer mail,JourneyConfirmation confirmation,
            @Value("${pentago.integration.kafka.brokers:localhost:9092}") String brokers,
            @Value("${pentago.ticketing.email.retry-seconds:60,240,300}") String retry,
            @Value("${pentago.ticketing.erasure.retry-seconds:15}") long erasureDelay){
        this.db=db;this.tx=new TransactionTemplate(manager);this.payments=payments;this.accounts=accounts;
        this.confirmation=confirmation;
        this.camel=camel;this.pdf=pdf;this.mail=mail;this.brokers=brokers;this.erasureDelay=erasureDelay;
        this.emailDelays=Arrays.stream(retry.split(",")).map(String::trim).filter(s->!s.isEmpty()).mapToLong(Long::parseLong).toArray();
        long retryWindow=0;for(int i=0;i<3;i++){long wait=delay(i);if(wait<1||wait>900)throw new IllegalArgumentException("Espera de reenvio inválida");retryWindow+=wait;}
        if(retryWindow>900)throw new IllegalArgumentException("Reenvios excedem a janela de 15 minutos");
    }
    public Map<String,Object> estimate(Map<String,Object> request){
        String requestId=identifier(request.get("id_pedido"),UUID.randomUUID().toString());
        var confirmed=confirmation.confirm(selection(request));
        var journey=confirmedJourney(confirmed);
        var price=new FareComposition().price(confirmed);
        var data=new LinkedHashMap<String,Object>();
        data.put("preco_estimado",price.amount());data.put("moeda",price.currency());
        data.put("preco_tipo",price.amount()==null?"NAO_CONFIRMADO":"INDICATIVO");
        data.put("mensagem",price.message());data.put("segmentos",journey.get("segmentos"));
        return envelope(requestId,"OK",data);
    }
    public Map<String,Object> purchase(Map<String,Object> request,String account){
        String requestId=identifier(request.get("id_pedido"),UUID.randomUUID().toString());
        String purchaseId=identifier(request.get("id_compra"),null);
        if(!Boolean.TRUE.equals(request.get("pagamento_confirmado")))
            throw new TicketingException("DADOS_INVALIDOS","É necessário confirmar o pagamento para adquirir o bilhete",400);
        var replay=findPurchase(purchaseId);
        if(replay!=null){
            if(!Objects.equals(account,replay.get("id_conta")))throw new TicketingException("DADOS_INVALIDOS","Identificador de compra já utilizado",409);
            if("APROVADO".equals(replay.get("estado")))return accepted(requestId,purchaseId,"Compra já confirmada");
            if("RECUSADO".equals(replay.get("estado")))throw new TicketingException("PAGAMENTO_RECUSADO","O pagamento não foi autorizado",402);
            return accepted(requestId,purchaseId,"Pagamento pendente de confirmação");
        }
        var confirmed=confirmation.confirm(selection(request));
        var journey=confirmedJourney(confirmed);
        var price=new FareComposition().price(confirmed);
        if(price.amount()==null)throw new TicketingException("DADOS_INVALIDOS",price.message(),400);
        if(!(request.get("preco_estimado") instanceof Number quoted))
            throw new TicketingException("DADOS_INVALIDOS","Preço estimado em falta",400);
        if(new BigDecimal(quoted.toString()).compareTo(price.amount())!=0)
            throw new TicketingException("PRECO_ALTERADO","O preço indicado não corresponde ao valor calculado pelo servidor",409);
        return withAccountLock(account,()->{
        if(db.queryForObject("SELECT COUNT(*) FROM ticketing_erasure_command WHERE id_conta=?",Integer.class,account)>0)
            throw new SecurityException("Conta em eliminação");
        var concurrent=findPurchase(purchaseId);
        if(concurrent!=null){
            if(!Objects.equals(account,concurrent.get("id_conta")))throw new TicketingException("DADOS_INVALIDOS","Identificador de compra já utilizado",409);
            if("RECUSADO".equals(concurrent.get("estado")))throw new TicketingException("PAGAMENTO_RECUSADO","Pagamento recusado",402);
            return accepted(requestId,purchaseId,"Compra já registada");
        }
        PaymentGateway.Payment payment;
        try { payment=payments.authorize(purchaseId,price.amount(),price.currency()); }
        catch(PaymentGateway.Unavailable unavailable){
            savePurchase(purchaseId,account,null,price,"PENDENTE",journey);
            throw new TicketingException("PAGAMENTO_INDISPONIVEL","Serviço de pagamentos indisponível; a compra ficou pendente",503);
        }
        if(!payment.approved()){
            savePurchase(purchaseId,account,null,price,"RECUSADO",journey);
            throw new TicketingException("PAGAMENTO_RECUSADO","O pagamento simulado não foi autorizado",402);
        }
        try {
            tx.executeWithoutResult(status->{
                db.update("INSERT INTO purchase(id_compra,id_conta,id_transacao,valor,moeda,estado,percurso,preco_tipo,preco_mensagem) VALUES (?,?,?,?,?,'APROVADO',?,?,?)",
                    purchaseId,account,payment.transactionId(),price.amount(),price.currency(),json.writeValueAsString(journey),"INDICATIVO",price.message());
                enqueueEmission(purchaseId,account,payment.transactionId(),price,journey,requestId);
            });
        } catch(DuplicateKeyException race){
            var winner=findPurchase(purchaseId);
            if(winner==null||!Objects.equals(account,winner.get("id_conta")))throw new TicketingException("DADOS_INVALIDOS","Identificador de compra já utilizado",409);
        }
        return accepted(requestId,purchaseId,"Pedido de bilhete aceite");
        });
    }
    private void enqueueEmission(String purchaseId,String account,String transaction,Price price,Map<String,Object> journey,String requestId){
        var message=new LinkedHashMap<String,Object>();
        message.put("id_mensagem",UUID.randomUUID().toString());message.put("tipo","PEDIDO_EMISSAO");message.put("versao_esquema",1);
        message.put("id_compra",purchaseId);message.put("id_correlacao",requestId);message.put("emitido_em",Instant.now().toString());
        message.put("prazo_emissao",Instant.now().plusSeconds(15).toString());
        message.put("id_conta",account);message.put("id_transacao",transaction);
        message.put("valor_pago",price.amount());message.put("moeda",price.currency());message.put("pago_em",Instant.now().toString());
        message.put("percurso",journey);
        outbox(EMISSION,purchaseId,message,0);
    }
    /** Resolve durable pending requests without a second authorization or dependence on P1. */
    public void reconcilePending(){
        for(var pending:db.queryForList("SELECT id_compra,id_conta FROM purchase WHERE estado='PENDENTE' AND id_conta IS NOT NULL ORDER BY criado_em,id_compra LIMIT 10")){
            String id=pending.get("id_compra").toString(),account=pending.get("id_conta").toString();
            try{withAccountLock(account,()->{
                var rows=db.queryForList("SELECT * FROM purchase WHERE id_compra=? AND id_conta=? AND estado='PENDENTE' FOR UPDATE",id,account);
                if(rows.isEmpty())return null;
                var row=rows.getFirst();
                var price=new Price(new BigDecimal(row.get("valor").toString()),row.get("moeda").toString(),Objects.toString(row.get("preco_mensagem"),"Estimativa confirmada"));
                var outcome=payments.status(id,price.amount(),price.currency());
                if(outcome.isEmpty())return null;
                var payment=outcome.get();
                if(payment.approved()&&(payment.transactionId()==null||payment.transactionId().isBlank()))throw new IllegalStateException("Pagamento sem referência autoritativa");
                if(db.update("UPDATE purchase SET estado=?,id_transacao=? WHERE id_compra=? AND estado='PENDENTE'",payment.approved()?"APROVADO":"RECUSADO",payment.transactionId(),id)!=1)return null;
                if(payment.approved())enqueueEmission(id,account,payment.transactionId(),price,read(row.get("percurso").toString()),id);
                return null;
            });}catch(RuntimeException unavailable){
                org.slf4j.LoggerFactory.getLogger(TicketingService.class).warn("P8 reconciliação adiada: type={}",unavailable.getClass().getSimpleName());
            }
        }
    }
    public Map<String,Object> status(String purchaseId,String account){
        var rows=db.queryForList("SELECT p.id_compra,p.id_conta,p.estado AS estado_compra,p.valor,p.moeda,p.preco_tipo,p.preco_mensagem,p.criado_em,p.percurso,t.id_bilhete,t.estado AS estado_bilhete,t.tentativas FROM purchase p LEFT JOIN ticket t ON t.id_compra=p.id_compra WHERE p.id_compra=?",identifier(purchaseId,null));
        if(rows.isEmpty()||!Objects.equals(account,rows.getFirst().get("id_conta")))throw new TicketingException("NAO_ENCONTRADO","Compra não encontrada",404);
        var data=new LinkedHashMap<>(rows.getFirst());data.remove("id_conta");addJourneySummary(data);
        return envelope(UUID.randomUUID().toString(),"OK",data);
    }
    public Map<String,Object> list(String account){
        var rows=db.queryForList("SELECT p.id_compra,p.estado AS estado_compra,p.valor,p.moeda,p.criado_em,p.percurso,t.id_bilhete,t.estado AS estado_bilhete FROM purchase p LEFT JOIN ticket t ON t.id_compra=p.id_compra WHERE p.id_conta=? ORDER BY p.criado_em DESC LIMIT 100",account);
        return envelope(UUID.randomUUID().toString(),"OK",Map.of("compras",rows.stream().map(row->{var data=new LinkedHashMap<>(row);addJourneySummary(data);return data;}).toList()));
    }
    /** Expose only presentation fields of the stored journey to its authenticated owner. */
    private void addJourneySummary(Map<String,Object> data){
        String state=Objects.toString(data.get("estado_bilhete"),"");
        data.put("estado_emissao",java.util.Set.of("EMITIDO","ENVIADO","ENVIO_FALHADO").contains(state)?"EMITIDO":state);
        data.put("estado_email",state.equals("ENVIADO")?"ENVIADO":state.equals("ENVIO_FALHADO")?"NAO_ENVIADO":"PENDENTE");
        Object stored=data.remove("percurso");
        try {
            Object decoded=stored instanceof String text?json.readValue(text,Map.class):stored;
            if(!(decoded instanceof Map<?,?> journey)||!(journey.get("segmentos") instanceof List<?> raw))return;
            var stages=raw.stream().filter(x->x instanceof Map<?,?>).map(x->(Map<?,?>)x).toList();
            if(stages.isEmpty())return;
            var first=stages.getFirst();var last=stages.getLast();
            var summary=new LinkedHashMap<String,Object>();
            summary.put("origem",summaryStop(first.get("paragem_partida")));
            summary.put("destino",summaryStop(last.get("paragem_chegada")));
            summary.put("partida",first.get("partida"));summary.put("chegada",last.get("chegada"));
            summary.put("linhas",stages.stream().map(x->Objects.toString(x.get("linha"),"")).filter(x->!x.isBlank()).distinct().toList());
            data.put("viagem",summary);
        } catch(RuntimeException invalid){ /* Legacy documents remain accessible without a summary. */ }
    }
    private static String summaryStop(Object raw){
        if(raw instanceof Map<?,?> stop)return Objects.toString(stop.get("nome"),Objects.toString(stop.get("name"),""));
        return Objects.toString(raw,"");
    }
    public byte[] document(String ticketId,String account){
        var rows=db.queryForList("SELECT t.*,p.id_transacao FROM ticket t JOIN purchase p ON p.id_compra=t.id_compra WHERE t.id_bilhete=? AND t.id_conta=?",identifier(ticketId,null),account);
        if(rows.isEmpty())throw new TicketingException("NAO_ENCONTRADO","Bilhete não encontrado",404);
        var data=new LinkedHashMap<>(rows.getFirst());
        if(data.get("percurso") instanceof String text)data.put("percurso",json.readValue(text,Map.class));
        return pdf.render(data);
    }
    public Map<String,Object> resend(String ticketId,String account){
        var rows=db.queryForList("SELECT t.id_bilhete,t.id_compra,t.id_conta FROM ticket t WHERE t.id_bilhete=?",identifier(ticketId,null));
        if(rows.isEmpty()||!Objects.equals(account,rows.getFirst().get("id_conta")))throw new TicketingException("NAO_ENCONTRADO","Bilhete não encontrado",404);
        tx.executeWithoutResult(status->{
            db.update("UPDATE ticket SET estado='EMITIDO',tentativas=0 WHERE id_bilhete=?",ticketId);
            var message=new LinkedHashMap<String,Object>();
            message.put("id_mensagem",UUID.randomUUID().toString());message.put("tipo","PEDIDO_ENVIO");message.put("versao_esquema",1);
            message.put("id_bilhete",ticketId);message.put("id_compra",rows.getFirst().get("id_compra"));message.put("id_conta",account);
            message.put("tentativa",0);message.put("emitido_em",Instant.now().toString());
            outbox(SEND,ticketId.toString(),message,0);
        });
        return envelope(UUID.randomUUID().toString(),"OK",Map.of("id_bilhete",ticketId,"estado","REENVIO_PEDIDO"));
    }
    // C2
    public void emit(String body){
        Map<String,Object> message=read(body);
        if(!"PEDIDO_EMISSAO".equals(message.get("tipo"))||!supportedSchema(message)){
            reject("gerar-bilhete",EMISSION,key(message),"ESQUEMA_DESCONHECIDO","Mensagem de emissão desconhecida");return;
        }
        String purchaseId=text(message,"id_compra"),account=text(message,"id_conta");
        var purchases=db.queryForList("SELECT id_compra,id_conta,valor,moeda,percurso,estado FROM purchase WHERE id_compra=?",purchaseId);
        if(purchases.isEmpty()||!"APROVADO".equals(purchases.getFirst().get("estado"))||!Objects.equals(account,purchases.getFirst().get("id_conta"))){
            reject("gerar-bilhete",EMISSION,purchaseId,"DADOS_INVALIDOS","Compra inexistente ou não paga");return;
        }
        var tickets=db.queryForList("SELECT id_bilhete,estado FROM ticket WHERE id_compra=?",purchaseId);
        if(!tickets.isEmpty()){
            if(!"ENVIADO".equals(tickets.getFirst().get("estado")))outbox(SEND,tickets.getFirst().get("id_bilhete").toString(),sendMessage(tickets.getFirst().get("id_bilhete").toString(),purchaseId,account,0),0);
            return;
        }
        String ticketId=UUID.randomUUID().toString();
        try {
            tx.executeWithoutResult(status->{
                var purchase=purchases.getFirst();
                db.update("INSERT INTO ticket(id_bilhete,id_compra,id_conta,valor,moeda,percurso,estado,tentativas) VALUES (?,?,?,?,?,?,'EMITIDO',0)",
                    ticketId,purchaseId,account,purchase.get("valor"),purchase.get("moeda"),purchase.get("percurso"));
                outbox(SEND,ticketId,sendMessage(ticketId,purchaseId,account,0),0);
            });
        } catch(DuplicateKeyException race){
            // Another delivery already created the single ticket for this purchase.
            var existing=db.queryForList("SELECT id_bilhete,estado FROM ticket WHERE id_compra=?",purchaseId);
            if(existing.isEmpty())throw race;
            if(!"ENVIADO".equals(existing.getFirst().get("estado")))
                outbox(SEND,existing.getFirst().get("id_bilhete").toString(),
                    sendMessage(existing.getFirst().get("id_bilhete").toString(),purchaseId,account,0),0);
        }
        if(message.get("prazo_emissao") instanceof String deadline){
            try{if(Instant.now().isAfter(Instant.parse(deadline)))reject("gerar-bilhete",EMISSION,purchaseId,"PRAZO_EXCEDIDO","Bilhete emitido acima do prazo; processamento continuou");}
            catch(RuntimeException ignored){}
        }
    }
    // C3
    public void send(String body){
        Map<String,Object> message=read(body);
        if(!"PEDIDO_ENVIO".equals(message.get("tipo"))||!supportedSchema(message)){
            reject("enviar-bilhete",SEND,Objects.toString(message.get("id_bilhete"),null),"ESQUEMA_DESCONHECIDO","Mensagem de envio desconhecida");return;
        }
        String ticketId=text(message,"id_bilhete"),account=text(message,"id_conta");
        int attempt=number(message.getOrDefault("tentativa",0));
        var rows=db.queryForList("SELECT t.id_bilhete,t.id_compra,t.id_conta,t.estado,t.tentativas,t.valor,t.moeda,t.percurso,p.id_transacao FROM ticket t JOIN purchase p ON p.id_compra=t.id_compra WHERE t.id_bilhete=?",ticketId);
        if(rows.isEmpty()){
            if(attempt>=3){reject("enviar-bilhete",SEND,ticketId,"MENSAGEM_MALFORMADA","Bilhete inexistente após novas tentativas");return;}
            outbox(SEND,ticketId,retryMessage(message,ticketId,text(message,"id_compra"),account,attempt+1),delay(attempt));
            return;
        }
        var ticket=rows.getFirst();
        if("ENVIADO".equals(ticket.get("estado")))return;
        if(attempt<0)throw new IllegalArgumentException("Tentativa inválida");
        if(message.get("prazo_envio") instanceof String deadline&&Instant.parse(deadline).isBefore(Instant.now())){
            finishFailed(ticketId,"EMAIL_INDISPONIVEL","Janela de envio de 15 minutos excedida");return;
        }
        if(ticket.get("id_conta")==null||attempt>3){
            finishFailed(ticketId,"EMAIL_INDISPONIVEL","Envio não concluído após três novas tentativas");return;
        }
        try {
            String email=accounts.email(ticket.get("id_conta").toString());
            var document=new LinkedHashMap<>(ticket);
            Object stored=ticket.get("percurso");
            document.put("percurso",stored instanceof String text?json.readValue(text,Map.class):stored);
            document.put("criado_em",Instant.now().toString());
            byte[] rendered=pdf.render(document);
            mail.send(email,ticketId,rendered);
            db.update("UPDATE ticket SET estado='ENVIADO',tentativas=? WHERE id_bilhete=?",attempt,ticketId);
        } catch(RuntimeException error){
            if(attempt>=3)finishFailed(ticketId,"EMAIL_INDISPONIVEL","Serviço de correio indisponível após três novas tentativas");
            else outbox(SEND,ticketId,retryMessage(message,ticketId,ticket.get("id_compra").toString(),ticket.get("id_conta").toString(),attempt+1),delay(attempt));
        }
    }
    // C4
    public void erase(String body){
        Map<String,Object> message=read(body);
        if(!"TRATAR_DADOS_CONTA".equals(message.get("tipo"))||!supportedSchema(message)||!"P8".equals(message.get("destino"))){
            rejectErasure(body,"MENSAGEM_MALFORMADA");return;
        }
        String command=text(message,"id_mensagem"),operation=text(message,"id_operacao"),account=text(message,"id_conta");
        withAccountLock(account,()->{
        var processed=db.queryForList("SELECT resultado FROM ticketing_erasure_command WHERE id_comando=?",command);
        if(!processed.isEmpty()&&!"PENDENTE".equals(processed.getFirst().get("resultado"))){
            outbox(RESULTS,account,erasureResult(message,processed.getFirst().get("resultado").toString()),0);return null;
        }
        db.update("INSERT IGNORE INTO ticketing_erasure_command(id_comando,id_operacao,id_conta,resultado) VALUES (?,?,?,'PENDENTE')",command,operation,account);
        long active=Objects.requireNonNull(db.queryForObject("SELECT (SELECT COUNT(*) FROM purchase WHERE id_conta=? AND estado='PENDENTE')+(SELECT COUNT(*) FROM ticket WHERE id_conta=? AND estado='EMITIDO')+(SELECT COUNT(*) FROM purchase p WHERE p.id_conta=? AND p.estado='APROVADO' AND NOT EXISTS(SELECT 1 FROM ticket t WHERE t.id_compra=p.id_compra))",Long.class,account,account,account));
        int attempt=number(message.getOrDefault("tentativa",0));
        if(active>0){
            message.put("tentativa",attempt+1);
            outbox(ERASURE,account,message,erasureDelay);return null;
        }
        String result="ANONIMIZADO";
        tx.executeWithoutResult(status->{
            if("ANONIMIZADO".equals(result)){
                db.update("UPDATE purchase SET id_conta=NULL,anonimizado_em=COALESCE(anonimizado_em,CURRENT_TIMESTAMP(6)) WHERE id_conta=?",account);
                db.update("UPDATE ticket SET id_conta=NULL,anonimizado_em=COALESCE(anonimizado_em,CURRENT_TIMESTAMP(6)) WHERE id_conta=?",account);
            }
            db.update("UPDATE ticketing_erasure_command SET resultado=? WHERE id_comando=?",result,command);
            outbox(RESULTS,account,erasureResult(message,result),0);
        });
        return null;
        });
    }
    public void publishOutbox(){
        var rows=db.queryForList("SELECT id,topic,message_key,payload FROM ticketing_outbox WHERE published_at IS NULL AND available_at<=CURRENT_TIMESTAMP(6) ORDER BY created_at LIMIT 50");
        for(var row:rows){
            String id=row.get("id").toString();
            try {
                camel.sendBodyAndHeader("kafka:"+row.get("topic")+"?brokers="+brokers,row.get("payload").toString(),KafkaConstants.KEY,row.get("message_key").toString());
                db.update("UPDATE ticketing_outbox SET published_at=CURRENT_TIMESTAMP(6),attempts=attempts+1 WHERE id=?",id);
            } catch(RuntimeException error){
                db.update("UPDATE ticketing_outbox SET attempts=attempts+1 WHERE id=?",id);
            }
        }
    }
    private void savePurchase(String id,String account,String transaction,Price price,String state,Map<String,Object> journey){
        try{db.update("INSERT INTO purchase(id_compra,id_conta,id_transacao,valor,moeda,estado,percurso,preco_tipo,preco_mensagem) VALUES (?,?,?,?,?,?,?,?,?)",
            id,account,transaction,price.amount(),price.currency(),state,json.writeValueAsString(journey),"INDICATIVO",price.message());}
        catch(DuplicateKeyException ignored){}
    }
    private void finishFailed(String ticketId,String code,String description){
        db.update("UPDATE ticket SET estado='ENVIO_FALHADO' WHERE id_bilhete=?",ticketId);
        reject("enviar-bilhete",SEND,ticketId,code,description);
    }
    private Map<String,Object> erasureResult(Map<String,Object> message,String result){
        var response=new LinkedHashMap<String,Object>();
        response.put("id_mensagem",UUID.randomUUID().toString());response.put("tipo","RESULTADO_ELIMINACAO");response.put("versao_esquema",1);
        response.put("id_operacao",message.get("id_operacao"));response.put("id_conta",message.get("id_conta"));
        response.put("emitido_em",Instant.now().toString());response.put("origem","P8");response.put("id_comando",message.get("id_mensagem"));
        response.put("estado","CONCLUIDO");response.put("resultado",result);return response;
    }
    private Map<String,Object> sendMessage(String ticketId,String purchaseId,String account,int attempt){
        var message=new LinkedHashMap<String,Object>();
        message.put("id_mensagem",UUID.randomUUID().toString());message.put("tipo","PEDIDO_ENVIO");message.put("versao_esquema",1);
        message.put("id_bilhete",ticketId);message.put("id_compra",purchaseId);message.put("id_conta",account);
        message.put("tentativa",attempt);message.put("emitido_em",Instant.now().toString());message.put("prazo_envio",Instant.now().plusSeconds(900).toString());return message;
    }
    private Map<String,Object> retryMessage(Map<String,Object> original,String ticket,String purchase,String account,int attempt){
        var next=sendMessage(ticket,purchase,account,attempt);
        next.put("prazo_envio",original.getOrDefault("prazo_envio",Instant.parse(Objects.toString(original.get("emitido_em"),Instant.now().toString())).plusSeconds(900).toString()));
        return next;
    }
    public void reject(String component,String topic,String key,String code,String description){
        if(ERASURE.equals(topic)){error(component,description,key);return;}
        var error=new LinkedHashMap<String,Object>();
        error.put("id_mensagem",UUID.randomUUID().toString());error.put("tipo","ERRO_PROCESSAMENTO");error.put("versao_esquema",1);
        error.put(SEND.equals(topic)?"id_bilhete":"id_compra",key);error.put("emitido_em",Instant.now().toString());error.put("topico_original",topic);
        error.put("componente",component);error.put("codigo",code);error.put("descricao",description);
        outbox(REJECTED,key==null?"unknown":key,error,0);
    }
    private void rejectErasure(String body,String code){
        try{@SuppressWarnings("unchecked")var message=(Map<String,Object>)json.readValue(body,Map.class);
            error("tratar-dados-P8","Comando de eliminação inválido",message.get("id_conta"));}
        catch(RuntimeException error){error("tratar-dados-P8","Comando de eliminação inválido",null);}
    }
    private void error(String component,String description,Object key){
        var error=new LinkedHashMap<String,Object>();
        error.put("id_mensagem",UUID.randomUUID().toString());error.put("tipo","ERRO_PROCESSAMENTO");error.put("versao_esquema",1);
        error.put("emitido_em",Instant.now().toString());error.put("topico_original",ERASURE);error.put("componente",component);
        error.put("codigo","MENSAGEM_MALFORMADA");error.put("descricao_sanitizada",description);
        outbox(CONTAS_REJECTED,key==null?"unknown":key.toString(),error,0);
    }
    private void outbox(String topic,String key,Map<String,Object> payload,long delaySeconds){
        db.update("INSERT INTO ticketing_outbox(id,topic,message_key,payload,available_at) VALUES (?,?,?,?,?)",UUID.randomUUID().toString(),topic,key,json.writeValueAsString(payload),java.sql.Timestamp.from(Instant.now().plusSeconds(delaySeconds)));
    }
    private long delay(int attempt){return emailDelays.length==0?60:emailDelays[Math.min(attempt,emailDelays.length-1)];}
    private Map<String,Object> findPurchase(String id){
        var rows=db.queryForList("SELECT id_compra,id_conta,estado FROM purchase WHERE id_compra=?",id);return rows.isEmpty()?null:rows.getFirst();
    }
    private Map<String,Object> accepted(String requestId,String purchaseId,String message){
        return envelope(requestId,"OK",Map.of("id_compra",purchaseId,"estado","ACEITE","mensagem",message));
    }
    private Map<String,Object> envelope(String requestId,String state,Object data){
        var response=new LinkedHashMap<String,Object>();response.put("id_pedido",requestId);response.put("versao_esquema",1);response.put("estado",state);response.put("dados",data);return response;
    }
    @SuppressWarnings("unchecked") private Map<String,Object> read(String body){
        try{return (Map<String,Object>)json.readValue(body,Map.class);}catch(RuntimeException error){throw new IllegalArgumentException("Mensagem ilegível");}
    }
    private Object stop(Object value){
        if(value instanceof Map<?,?> stop)return Map.of("nome",Objects.toString(stop.get("name"),Objects.toString(stop.get("nome"),"")),"id",Objects.toString(stop.get("id"),Objects.toString(stop.get("stopId"),"")));
        return Map.of("nome",Objects.toString(value,""));
    }
    private static boolean supportedSchema(Map<String,Object> message){return message.get("versao_esquema") instanceof Number version&&version.doubleValue()==1;}
    private static int number(Object value){
        if(value instanceof Number n){
            if(n.doubleValue()!=n.longValue()||n.longValue()<Integer.MIN_VALUE||n.longValue()>Integer.MAX_VALUE)
                throw new IllegalArgumentException("Campo inteiro inválido");
            return n.intValue();
        }
        return Integer.parseInt(Objects.toString(value,"0"));
    }
    private static String text(Map<String,Object> data,String field){Object value=data.get(field);if(value==null||value.toString().isBlank())throw new IllegalArgumentException("Campo em falta: "+field);return value.toString();}
    private static String key(Map<String,Object> data){return Objects.toString(data.get("id_compra"),Objects.toString(data.get("id_bilhete"),null));}
    private static String identifier(Object value,String fallback){
        String id=value==null?fallback:value.toString();
        if(id==null||!id.matches("[A-Za-z0-9_.:-]{1,80}"))throw new IllegalArgumentException("Identificador inválido");
        return id;
    }
    /** Existing personal DB serializes purchase/erasure even across JVMs. No new table. */
    private <T> T withAccountLock(String account,java.util.function.Supplier<T> action){
        TicketingException[] deferred=new TicketingException[1];
        T result=tx.execute(status->{
            String key="p8-account-"+account;
            if(!Integer.valueOf(1).equals(db.queryForObject("SELECT GET_LOCK(?,0)",Integer.class,key)))
                throw new TicketingException("OPERACAO_EM_CURSO","Outra operação da conta está em curso; tenta novamente",409);
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                new org.springframework.transaction.support.TransactionSynchronization(){
                    public void afterCompletion(int completion){db.queryForObject("SELECT RELEASE_LOCK(?)",Integer.class,key);}
                });
            try{return action.get();}
            catch(TicketingException failure){
                // Payment outcomes are durable even when HTTP reports a refusal/timeout.
                if(Set.of("PAGAMENTO_INDISPONIVEL","PAGAMENTO_RECUSADO").contains(failure.code())){deferred[0]=failure;return null;}
                throw failure;
            }
        });
        if(deferred[0]!=null)throw deferred[0];
        return result;
    }
    public record Price(BigDecimal amount,String currency,String message){}
    @SuppressWarnings("unchecked")
    private Map<String,Object> selection(Map<String,Object> request){
        if(!(request.get("percurso") instanceof Map<?,?> raw))throw new IllegalArgumentException("Percurso em falta");
        return (Map<String,Object>)raw;
    }
    @SuppressWarnings("unchecked")
    private Map<String,Object> confirmedJourney(Map<String,Object> confirmed){
        var nativeJourney=(Map<String,Object>)confirmed.get("itinerario");
        var stages=new ArrayList<Map<String,Object>>();
        for(var leg:(List<Map<String,Object>>)nativeJourney.get("legs")){
            if("WALK".equals(leg.get("mode")))continue;
            var stage=new LinkedHashMap<String,Object>();stage.put("seq",stages.size()+1);
            stage.put("modo",leg.get("mode"));stage.put("route_id",leg.get("routeId"));stage.put("id_operador",leg.get("agencyId"));
            stage.put("id_viagem",leg.get("tripId"));stage.put("linha",leg.get("displayName"));
            stage.put("paragem_partida",stop(leg.get("from")));stage.put("paragem_chegada",stop(leg.get("to")));
            stage.put("partida",leg.get("startTime"));stage.put("chegada",leg.get("endTime"));
            stage.put("tipo_horario",Boolean.TRUE.equals(leg.get("realTime"))?"tempo_quase_real":"programado");stages.add(stage);
        }
        return Map.of("id_percurso",confirmed.get("id_itinerario"),"versao_dados",confirmed.get("versao_dados"),"segmentos",stages);
    }
    public static class TicketingException extends RuntimeException {
        private final String code;private final int status;
        public TicketingException(String code,String message,int status){super(message);this.code=code;this.status=status;}
        public String code(){return code;}public int status(){return status;}
    }
}
