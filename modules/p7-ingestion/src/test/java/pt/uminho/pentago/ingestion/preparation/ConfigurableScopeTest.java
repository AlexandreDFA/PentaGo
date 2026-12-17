package pt.uminho.pentago.ingestion.preparation;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import pt.uminho.pentago.contracts.MunicipalityScope;

class ConfigurableScopeTest {
    @Test void newMunicipalityNeedsConfigurationNotCode() {
        var scope=MunicipalityScope.parse("0303=Braga;0304=Cabeceiras de Basto");
        assertThat(scope).containsEntry("0304","Cabeceiras de Basto").hasSize(2);
        var input=new LinkedHashMap<String,List<Map<String,String>>>();
        input.put("agency.txt",List.of(Map.of("agency_id","cp")));
        input.put("routes.txt",List.of(Map.of("route_id","r")));
        input.put("trips.txt",List.of(Map.of("trip_id","t","route_id","r","service_id","s")));
        input.put("calendar.txt",List.of(Map.of("service_id","s")));
        input.put("stops.txt",List.of(Map.of("stop_id","a"),Map.of("stop_id","b")));
        input.put("stop_times.txt",List.of(Map.of("trip_id","t","stop_id","a","stop_sequence","1"),Map.of("trip_id","t","stop_id","b","stop_sequence","2")));
        var membership=Map.of("a","0303","b","0304");
        assertThat(new RegionalRailFilter(scope.keySet()).filter(input,membership).counts().get("regional_trips")).isEqualTo(1);
        assertThatThrownBy(()->new RegionalRailFilter(Set.of("0303")).filter(input,membership)).hasMessageContaining("Sem viagens");
        assertThat(input.get("stop_times.txt").getFirst()).doesNotContainKey("drop_off_type");
    }
    @Test void malformedOrDuplicateScopeIsRejected() {
        for(String invalid:List.of("","0303=Braga;0303=Outra","303=Braga","0303=","0303=Braga;","0303=Braga\nOutra"))
            assertThatThrownBy(()->MunicipalityScope.parse(invalid)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void boundariesAcceptAConfiguredMunicipalityAndStillRejectMissingDocuments() {
        String polygon="{\"features\":[{\"properties\":{\"dtmn\":\"0304\"},\"geometry\":{\"type\":\"Polygon\",\"coordinates\":[[[0,0],[1,0],[1,1],[0,1],[0,0]]]}}]}";
        assertThat(new MunicipalBoundaries(Map.of("0304",polygon),Set.of("0304")).municipality(.5,.5)).isEqualTo("0304");
        assertThatThrownBy(()->new MunicipalBoundaries(Map.of("0304",polygon),Set.of("0303","0304"))).hasMessageContaining("incompletos");
    }
}
