package pt.uminho.pentago.connections;

import java.time.*;
import java.util.*;
import org.apache.camel.builder.RouteBuilder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** 03.1.2.c / 03.1.3.c: explains the chosen MOTIS itinerary without rerouting it. */
@Component
@ConditionalOnProperty(name="pentago.modules.enabled",havingValue="true")
public class ConnectionQueries extends RouteBuilder {
    private final JdbcTemplate db;
    public ConnectionQueries(JdbcTemplate db){this.db=db;}
    public void configure(){
        from("direct:ligacoes-pedido").routeId("p3-obter-ligacoes")
            .process(e->{@SuppressWarnings("unchecked")var request=(Map<String,Object>)e.getMessage().getBody(Map.class);e.getMessage().setBody(obtain(request));})
            .to("direct:ligacoes-dados");
        from("direct:ligacoes-dados").routeId("p3-avaliar-ligacoes")
            .process(e->{@SuppressWarnings("unchecked")var data=(Map<String,Object>)e.getMessage().getBody(Map.class);e.getMessage().setBody(evaluate(data));})
            .to("direct:ligacoes-resposta");
        from("direct:ligacoes-resposta").routeId("p3-resposta").process(e->{});
    }
    @SuppressWarnings("unchecked")
    public Map<String,Object> obtain(Map<String,Object> request) {
        String dataset=Objects.toString(request.get("versao_dados"),"");UUID.fromString(dataset);
        if(!Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM publication WHERE dataset_id=?)",Boolean.class,dataset)))
            throw new IllegalArgumentException("O percurso não pertence a uma versão publicada");
        Object raw=request.get("etapas");
        if(!(raw instanceof List<?> list)||list.isEmpty()||list.size()>64)throw new IllegalArgumentException("Etapas do percurso inválidas");
        var stages=new ArrayList<Map<String,Object>>();
        for(Object value:list){if(!(value instanceof Map<?,?>))throw new IllegalArgumentException("Etapa inválida");stages.add(new LinkedHashMap<>((Map<String,Object>)value));}
        stages.sort(Comparator.comparingInt(s->((Number)s.get("seq")).intValue()));
        for(int i=0;i<stages.size();i++) {
            var stage=stages.get(i);
            if(((Number)stage.get("seq")).intValue()!=i+1)throw new IllegalArgumentException("Sequência de etapas inválida");
            Instant start=Instant.parse(stage.get("partida").toString()),end=Instant.parse(stage.get("chegada").toString());
            if(end.isBefore(start))throw new IllegalArgumentException("Horários de etapa inválidos");
            for(String key:List.of("paragem_partida","paragem_chegada")) {
                var stop=(Map<String,Object>)stage.get(key);if(stop==null)throw new IllegalArgumentException("Paragem em falta");
                if(stop.get("stopId")==null)continue;
                var rows=db.queryForList("SELECT s.name,s.latitude AS lat,s.longitude AS lon,s.identity_id AS id_paragem FROM stop_version s JOIN dataset_feed f ON f.version_id=s.version_id WHERE f.dataset_id=? AND CONCAT(f.feed_id,'_',s.source_id)=? LIMIT 1",dataset,stop.get("stopId"));
                var resolved=new LinkedHashMap<>(stop);if(!rows.isEmpty())resolved.putAll(rows.getFirst());stage.put(key,resolved);
            }
        }
        return Map.of("id_pedido",request.getOrDefault("id_pedido",UUID.randomUUID().toString()),"versao_dados",dataset,"etapas",stages);
    }
    @SuppressWarnings("unchecked")
    public Map<String,Object> evaluate(Map<String,Object> data) {
        var stages=(List<Map<String,Object>>)data.get("etapas");var connections=new ArrayList<Map<String,Object>>();int previous=-1;
        for(int current=0;current<stages.size();current++) {
            var next=stages.get(current);if("WALK".equals(next.get("modo")))continue;
            if(previous>=0&&!Boolean.TRUE.equals(next.get("continuidade_servico"))) {
                var before=stages.get(previous);var missing=new ArrayList<String>();double distance=0;long walkingSeconds=0;boolean known=true;
                for(int walk=previous+1;walk<current;walk++) {
                    var stage=stages.get(walk);if(stage.get("distancia_m") instanceof Number n)distance+=n.doubleValue();else known=false;
                    walkingSeconds+=Duration.between(Instant.parse(stage.get("partida").toString()),Instant.parse(stage.get("chegada").toString())).getSeconds();
                }
                var arrival=(Map<String,Object>)before.get("paragem_chegada");var departure=(Map<String,Object>)next.get("paragem_partida");
                if(current==previous+1&&(arrival.get("stopId")==null||departure.get("stopId")==null||!Objects.equals(arrival.get("stopId"),departure.get("stopId"))))known=false;
                if(!known)missing.add("distancia_pe_m");
                long interval=Duration.between(Instant.parse(before.get("chegada").toString()),Instant.parse(next.get("partida").toString())).getSeconds();
                var connection=new LinkedHashMap<String,Object>();connection.put("ordem",connections.size()+1);
                connection.put("paragem_chegada",arrival);connection.put("paragem_partida",departure);
                connection.put("linha_chegada",before.get("linha"));connection.put("linha_partida",next.get("linha"));
                connection.put("operador_chegada",before.get("nome_operador"));connection.put("operador_partida",next.get("nome_operador"));
                connection.put("tempo_transbordo_min",interval/60.0);connection.put("tempo_espera_min",Math.max(0,interval-walkingSeconds)/60.0);
                connection.put("distancia_pe_m",known?distance:null);connection.put("viavel",interval<walkingSeconds?Boolean.FALSE:known?Boolean.TRUE:null);
                connection.put("tipo_horario","tempo_quase_real".equals(before.get("tipo_horario"))||"tempo_quase_real".equals(next.get("tipo_horario"))?"tempo_quase_real":"programado");
                connection.put("em_falta",missing);connections.add(connection);
            }
            previous=current;
        }
        return Map.of("id_pedido",data.get("id_pedido"),"direto",connections.isEmpty(),"n_transbordos",connections.size(),"ligacoes",connections,"versao_dados",data.get("versao_dados"),"atualizado_em",Instant.now().toString());
    }
}
