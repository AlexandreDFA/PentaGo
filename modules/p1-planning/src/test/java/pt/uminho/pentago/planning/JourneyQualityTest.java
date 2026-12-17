package pt.uminho.pentago.planning;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
class JourneyQualityTest {
    private Map<String,Object> leg(String mode,String start,String end){return Map.of("modo",mode,"partida","2026-12-12T"+start+":00Z","chegada","2026-12-12T"+end+":00Z");}
    @Test void rejectsOvernightWaitAndRetainsLowFrequencyConnectionsWithinLimit(){
        assertThat(JourneyQuality.reasonable(List.of(leg("BUS","00:00","00:10"),leg("BUS","06:33","06:43")),3600)).isFalse();
        assertThat(JourneyQuality.reasonable(List.of(leg("BUS","00:00","00:10"),leg("WALK","00:10","00:18"),leg("BUS","01:18","01:28")),3600)).isTrue();
        assertThat(JourneyQuality.reasonable(List.of(leg("BUS","00:00","00:10"),leg("BUS","01:11","01:21")),3600)).isFalse();
    }
}
