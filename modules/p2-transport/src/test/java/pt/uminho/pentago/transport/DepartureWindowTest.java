package pt.uminho.pentago.transport;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
class DepartureWindowTest {
 @Test void previousServiceDayAndRealtimeAreFilteredBeforePaging(){
  var day=LocalDate.of(2026,12,12);var rows=new ArrayList<Map<String,Object>>();
  rows.add(new HashMap<>(Map.of("id_viagem","overnight","ordem",1,"partida_programada",DepartureWindow.programmed(day.minusDays(1),88200,"Europe/Lisbon").toString())));
  rows.add(new HashMap<>(Map.of("id_viagem","delayed","ordem",1,"partida_programada","2026-12-11T23:50:00Z","estado_rt","PREVISAO_RT","previsao","2026-12-12T00:40:00Z")));
  rows.add(new HashMap<>(Map.of("id_viagem","expired","ordem",1,"partida_programada","2026-12-11T23:55:00Z")));
  var selected=DepartureWindow.select(rows,Instant.parse("2026-12-12T00:00:00Z"),Instant.parse("2026-12-13T00:00:00Z"),1,1);
  assertThat(selected).hasSize(1);assertThat(selected.getFirst()).containsEntry("id_viagem","delayed");
 }
 @Test void handlesLisbonDstWithoutInventingMissingWallTime(){
  assertThatThrownBy(()->DepartureWindow.selected(LocalDate.of(2026,3,29),5400)).isInstanceOf(IllegalArgumentException.class);
  assertThat(DepartureWindow.programmed(LocalDate.of(2026,3,29),9000,"Europe/Lisbon")).isEqualTo(Instant.parse("2026-03-29T01:30:00Z"));
  assertThat(DepartureWindow.selected(LocalDate.of(2026,10,25),5400)).isEqualTo(Instant.parse("2026-10-25T00:30:00Z"));
 }
}
