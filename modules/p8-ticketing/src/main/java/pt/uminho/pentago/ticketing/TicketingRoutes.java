package pt.uminho.pentago.ticketing;

import org.apache.camel.Exchange;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.component.kafka.KafkaConstants;
import org.apache.camel.component.kafka.consumer.KafkaManualCommit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** C1–C4 asynchronous pipelines. Offsets are committed only after the local effect is durable. */
@Component
@ConditionalOnProperty(name="pentago.modules.enabled",havingValue="true")
public class TicketingRoutes extends RouteBuilder {
    private final TicketingService service;private final String brokers;private final boolean kafka;
    public TicketingRoutes(TicketingService service,@Value("${pentago.integration.kafka.brokers:localhost:9092}") String brokers,
            @Value("${pentago.ticketing.kafka.enabled:true}") boolean kafka){this.service=service;this.brokers=brokers;this.kafka=kafka;}
    public void configure(){
        if(!kafka)return;
        from("timer:p8-reconcile?period=15000&delay=5000").routeId("p8-reconciliar-pagamentos").process(e->service.reconcilePending());
        from("timer:p8-outbox?period=2000&delay=1500").routeId("p8-publicar-outbox").process(e->service.publishOutbox());
        from("kafka:"+TicketingService.EMISSION+"?brokers="+brokers+"&groupId=ticketing-emission&autoOffsetReset=earliest&maxPollRecords=5&autoCommitEnable=false&allowManualCommit=true&breakOnFirstError=true")
            .routeId("p8-gerar-bilhete").process(e->consume(e,TicketingService.EMISSION,"gerar-bilhete",body->service.emit(body)));
        from("kafka:"+TicketingService.SEND+"?brokers="+brokers+"&groupId=ticketing-send&autoOffsetReset=earliest&maxPollRecords=5&autoCommitEnable=false&allowManualCommit=true&breakOnFirstError=true")
            .routeId("p8-enviar-bilhete").process(e->consume(e,TicketingService.SEND,"enviar-bilhete",body->service.send(body)));
        from("kafka:"+TicketingService.ERASURE+"?brokers="+brokers+"&groupId=ticketing-erasure&autoOffsetReset=earliest&maxPollRecords=5&autoCommitEnable=false&allowManualCommit=true&breakOnFirstError=true")
            .routeId("p8-tratar-dados-conta").process(e->consume(e,TicketingService.ERASURE,"tratar-dados-P8",body->service.erase(body)));
    }
    private void consume(Exchange exchange,String topic,String component,Consumer consumer){
        String body=exchange.getMessage().getBody(String.class);
        try {
            consumer.accept(body);
            commit(exchange);
        } catch(IllegalArgumentException invalid){
            service.reject(component,topic,exchange.getMessage().getHeader(KafkaConstants.KEY,String.class),"MENSAGEM_MALFORMADA","Mensagem de bilhética inválida");
            commit(exchange);
        }
    }
    private void commit(Exchange exchange){
        var commit=exchange.getMessage().getHeader(KafkaConstants.MANUAL_COMMIT,KafkaManualCommit.class);
        if(commit!=null)commit.commit();
    }
    @FunctionalInterface private interface Consumer { void accept(String body); }
}
