package pt.uminho.pentago.connections;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ConnectionQueriesTest {
    @Test void explainsWalkAndWaitingWithoutRecalculatingTheRoute(){
        var queries=new ConnectionQueries(mock(JdbcTemplate.class));
        var stages=List.of(stage("BUS","08:00","08:10",Map.of("stopId","a")),stage("WALK","08:10","08:12",Map.of("stopId","a")),stage("RAIL","08:15","08:30",Map.of("stopId","b")));
        var result=queries.evaluate(Map.of("id_pedido","query","versao_dados","snapshot","etapas",stages));
        assertThat(result.get("n_transbordos")).isEqualTo(1);
        @SuppressWarnings("unchecked")var connections=(List<Map<String,Object>>)result.get("ligacoes");
        assertThat(connections.getFirst()).containsEntry("tempo_transbordo_min",5.0).containsEntry("tempo_espera_min",3.0).containsEntry("distancia_pe_m",120.0).containsEntry("viavel",true);
    }
    @Test void missingPedestrianDataDoesNotBecomeAZeroDistanceConnection(){
        var queries=new ConnectionQueries(mock(JdbcTemplate.class));
        var result=queries.evaluate(Map.of("id_pedido","query","versao_dados","snapshot","etapas",List.of(stage("BUS","08:00","08:10",Map.of("stopId","a")),stage("RAIL","08:15","08:30",Map.of("stopId","b")))));
        @SuppressWarnings("unchecked")var connections=(List<Map<String,Object>>)result.get("ligacoes");
        assertThat(connections.getFirst()).containsEntry("viavel",null).containsEntry("distancia_pe_m",null);
    }
    private Map<String,Object> stage(String mode,String start,String end,Map<String,String> stop){
        return Map.of("modo",mode,"partida","2026-12-11T"+start+":00Z","chegada","2026-12-11T"+end+":00Z","paragem_partida",stop,"paragem_chegada",stop,"distancia_m",120);
    }
}
