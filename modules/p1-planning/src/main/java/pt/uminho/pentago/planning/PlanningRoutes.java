package pt.uminho.pentago.planning;

import java.util.Map;
import org.apache.camel.builder.RouteBuilder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

/** The approved synchronous adaptation retains one explicit channel per 4SRS filter. */
@Configuration(proxyBeanMethods=false)
@ConditionalOnProperty(name="pentago.modules.enabled",havingValue="true")
public class PlanningRoutes {
    @Bean MotisClient motisClient(){return new MotisClient();}
    @Bean PlanningService planningService(JdbcTemplate db,MotisClient motis,@org.springframework.beans.factory.annotation.Value("${pentago.planning.max-transfer-wait-minutes:60}") long maxWait){return new PlanningService(db,motis,maxWait);}
    @Bean RouteBuilder planningFilters(PlanningService service,org.apache.camel.ProducerTemplate producer){return new RouteBuilder(){
        @SuppressWarnings("unchecked")
        public void configure(){
            from("direct:planeamento-reconfirmar").routeId("p1-reconfirmar-percurso")
                .process(e->e.getMessage().setBody(service.reconfirm((Map<String,Object>)e.getMessage().getBody(Map.class))));
            from("direct:planeamento-pedidos").routeId("p1-validar-localizacoes")
                .process(e->{var search=service.begin((Map<String,Object>)e.getMessage().getBody(Map.class));service.validateLocations(search);e.getMessage().setBody(search);})
                .to("direct:planeamento-localizacoes-validadas");
            from("direct:planeamento-localizacoes-validadas").routeId("p1-validar-data-hora")
                .process(e->service.validateDateTime(e.getMessage().getBody(PlanningService.Search.class)))
                .to("direct:planeamento-parametros-validados");
            from("direct:planeamento-parametros-validados").routeId("p1-consultar-transportes")
                .process(e->{
                    var search=e.getMessage().getBody(PlanningService.Search.class);service.loadTransport(search);
                    try{var information=producer.requestBody("direct:servico-pedido",Map.of("tipo_consulta","INDISPONIBILIDADES","versao_dados",search.publication.get("dataset_id")),Map.class);service.attachService(search,information);}
                    catch(Exception unavailable){service.attachService(search,Map.of("estado","DADOS_INDISPONIVEIS","mensagem","Informação de serviço temporariamente indisponível"));}
                })
                .to("direct:planeamento-dados-consultados");
            from("direct:planeamento-dados-consultados").routeId("p1-determinar-percursos")
                .process(e->e.getMessage().setBody(service.determine(e.getMessage().getBody(PlanningService.Search.class))));
            from("direct:planeamento-filtros").routeId("p1-atualizar-percursos")
                .process(e->{var request=(Map<String,Object>)e.getMessage().getBody(Map.class);e.getMessage().setBody(service.filter((Map<String,Object>)request.get("pesquisa"),request));});
        }
    };}
}
