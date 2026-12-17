package pt.uminho.pentago.ticketing;

import java.util.*;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.errors.TopicExistsException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;

@Configuration(proxyBeanMethods=false)
@org.springframework.boot.autoconfigure.condition.ConditionalOnExpression("${pentago.modules.enabled:false} && ${pentago.ticketing.kafka.enabled:true}")
public class TicketingTopics {
    @Bean org.apache.camel.spring.boot.CamelContextConfiguration ticketingTopicInitializer(
            @Value("${pentago.integration.kafka.brokers:localhost:9092}") String brokers){
        return new org.apache.camel.spring.boot.CamelContextConfiguration(){
            public void beforeApplicationStart(org.apache.camel.CamelContext context){
                try(var admin=Admin.create(pt.uminho.pentago.contracts.TransportSecurity.kafkaProperties(brokers))){
                    var names=List.of(TicketingService.EMISSION,TicketingService.SEND,TicketingService.REJECTED,
                        TicketingService.ERASURE,TicketingService.RESULTS);
                    var existing=admin.listTopics().names().get(30,TimeUnit.SECONDS);
                    var topics=names.stream().filter(n->!existing.contains(n)).map(n->new NewTopic(n,3,(short)1)).toList();
                    for(var future:admin.createTopics(topics).values().values())try{future.get(30,TimeUnit.SECONDS);}
                    catch(java.util.concurrent.ExecutionException error){if(!(error.getCause() instanceof TopicExistsException))throw error;}
                }catch(Exception error){throw new IllegalStateException("Não foi possível preparar os canais de bilhética",error);}
            }
            public void afterApplicationStart(org.apache.camel.CamelContext context){}
        };
    }
}
