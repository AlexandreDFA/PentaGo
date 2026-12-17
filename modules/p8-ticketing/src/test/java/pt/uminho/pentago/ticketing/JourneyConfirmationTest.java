package pt.uminho.pentago.ticketing;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
class JourneyConfirmationTest {
    private Map<String,Object> stage(){return new HashMap<>(Map.of("modo","BUS","route_id","tub_1","id_viagem","trip1","partida","08:00","chegada","08:10","paragem_partida",Map.of("id","a"),"paragem_chegada",Map.of("id","b")));}
    private Map<String,Object> nativeJourney(){return Map.of("legs",List.of(Map.of("mode","BUS","routeId","tub_1","tripId","trip1","startTime","08:00","endTime","08:10","from",Map.of("stopId","a"),"to",Map.of("stopId","b"))));}
    @Test void rejectsDifferentTripStopOrTime(){
        for(var field:List.of("id_viagem","route_id","partida","chegada")){
            var stage=stage();stage.put(field,"tampered");
            assertThatThrownBy(()->JourneyConfirmation.verifySelection(Map.of("etapas",List.of(stage)),nativeJourney())).isInstanceOf(IllegalArgumentException.class);
        }
        var stage=stage();stage.put("paragem_chegada",Map.of("id","other"));
        assertThatThrownBy(()->JourneyConfirmation.verifySelection(Map.of("etapas",List.of(stage)),nativeJourney())).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void browserFaresDoNotAffectSelection(){
        assertThatCode(()->JourneyConfirmation.verifySelection(Map.of("etapas",List.of(stage()),"tarifas",Map.of("amount",0)),nativeJourney())).doesNotThrowAnyException();
    }
}
