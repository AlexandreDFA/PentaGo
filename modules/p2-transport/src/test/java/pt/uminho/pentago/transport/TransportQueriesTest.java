package pt.uminho.pentago.transport;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.*;

class TransportQueriesTest {
    @Test void searchesPublishedNetworkWithBoundLiteralTermAndStablePagination() {
        var db=mock(JdbcTemplate.class);
        when(db.queryForList(startsWith("SELECT p.id,p.dataset_id"))).thenReturn(List.of(Map.of("id",3,"dataset_id","dataset","created_at","2026-12-11")));
        var term="%_ CP";
        when(db.queryForList(startsWith("SELECT r.identity_id AS id_linha"),eq("dataset"),eq(term),eq(term),eq(term),eq(term),eq(25),eq(50)))
            .thenReturn(List.of(Map.of("id_linha","route","designacao","CP")));
        var response=new TransportQueries(db).query("consultar-linhas-municipio",Map.of("q",term,"limite","25","inicio","50"));
        assertThat(response).containsEntry("versao_dados","dataset").containsEntry("estado","OK");
        assertThat(response.get("dados")).isEqualTo(Map.of("linhas",List.of(Map.of("id_linha","route","designacao","CP"))));
        verify(db).queryForList(argThat(sql->sql.contains("LOCATE")&&sql.contains("ORDER BY r.short_name,r.identity_id")&&!sql.contains(term)),eq("dataset"),eq(term),eq(term),eq(term),eq(term),eq(25),eq(50));
    }
    @Test void filtersProgrammedDepartureTimeBeforePagination() {
        var db=mock(JdbcTemplate.class);
        when(db.queryForList(startsWith("SELECT p.id,p.dataset_id"))).thenReturn(List.of(Map.of("id",3,"dataset_id","dataset","created_at","2026-12-11")));
        var date=java.time.LocalDate.of(2026,12,11);
        new TransportQueries(db).query("consultar-horarios-data",Map.of("data",date.toString(),"id_linha","line","id_paragem","stop","desde_segundos","36000","limite","20"));
        verify(db).queryForList(argThat(sql->sql.contains("AND s.departure_seconds>=? ORDER BY")&&!sql.contains("36000")),eq("dataset"),eq("line"),eq("line"),eq("stop"),eq("stop"),isNull(),isNull(),eq(date),eq(date),eq(date),eq(date.getDayOfWeek().getValue()),eq(date),eq(36000),eq(20),eq(0));
        assertThatThrownBy(()->new TransportQueries(db).query("consultar-horarios-data",Map.of("data",date.toString(),"desde_segundos","-1"))).isInstanceOf(IllegalArgumentException.class);
    }
}
