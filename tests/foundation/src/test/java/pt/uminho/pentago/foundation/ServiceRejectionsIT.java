package pt.uminho.pentago.foundation;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.clients.consumer.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.kafka.KafkaContainer;
import pt.uminho.pentago.alerts.ServiceInformation;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ServiceRejectionsIT {
 @Test void rejectsThroughKafkaWithoutChangingTheSynchronousFailureOrLeakingInput() throws Exception {
  try(var kafka=new KafkaContainer("apache/kafka@sha256:852a0d49fc4e656b022e7f23785411802c9a088c78a7c5e39f33969de9c227a7")){
   kafka.start();String brokers=kafka.getBootstrapServers();
   try(var admin=Admin.create(Map.of("bootstrap.servers",brokers))){admin.createTopics(List.of(new NewTopic("pentago.servico.rejeitados",1,(short)1),new NewTopic("pentago.dinamicos.trip_updates",1,(short)1))).all().get(15,TimeUnit.SECONDS);}
   var props=new Properties();props.put("bootstrap.servers",brokers);props.put("group.id","p5-rejection-test");props.put("auto.offset.reset","earliest");props.put("key.deserializer","org.apache.kafka.common.serialization.StringDeserializer");props.put("value.deserializer","org.apache.kafka.common.serialization.StringDeserializer");
   try(var consumer=new KafkaConsumer<String,String>(props);var context=new DefaultCamelContext()){
    consumer.subscribe(List.of("pentago.servico.rejeitados"));context.addRoutes(new ServiceInformation(mock(JdbcTemplate.class),brokers,true));context.start();
    try(var producer=context.createProducerTemplate()){
     assertThatThrownBy(()->producer.requestBody("direct:servico-pedido",Map.of("tipo_consulta","PRIVATE_INPUT_MARKER"))).hasRootCauseInstanceOf(IllegalArgumentException.class);
     String body=null;long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
     while(body==null&&System.nanoTime()<deadline)for(var record:consumer.poll(Duration.ofMillis(200)))body=record.value();
     assertThat(body).isNotNull().contains("ERRO_PROCESSAMENTO","FALHA_PROCESSAMENTO","id_correlacao").doesNotContain("PRIVATE_INPUT_MARKER");
    }
   }
  }
 }
}
