package pt.uminho.pentago.alerts;

import java.util.*;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.errors.TopicExistsException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.*;

@Configuration(proxyBeanMethods=false)
@ConditionalOnExpression("${pentago.modules.enabled:false} && ${pentago.realtime.enabled:true}")
class ServiceTopics {
    static final String REJECTED="pentago.servico.rejeitados";
    @Bean org.apache.camel.spring.boot.CamelContextConfiguration serviceTopicInitializer(
        @Value("${pentago.integration.kafka.brokers:localhost:9092}") String brokers){
        return new org.apache.camel.spring.boot.CamelContextConfiguration(){
            public void beforeApplicationStart(org.apache.camel.CamelContext context){
                try(var admin=Admin.create(pt.uminho.pentago.contracts.TransportSecurity.kafkaProperties(brokers))){
                    try{admin.createTopics(List.of(new NewTopic(REJECTED,1,(short)1))).all().get(15,TimeUnit.SECONDS);}
                    catch(java.util.concurrent.ExecutionException error){if(!(error.getCause() instanceof TopicExistsException))throw error;}
                }catch(Exception error){throw new IllegalStateException("Não foi possível preparar rejeitados P5",error);}
            }
            public void afterApplicationStart(org.apache.camel.CamelContext context){}
        };
    }
}
