package pt.uminho.pentago.transport;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
class NetworkVariantTest {
 private Map<String,Object> call(String trip,String shape,String direction,String stop,int departure){return Map.of("id_viagem",trip,"shape_id",shape,"sentido",direction,"destino","Centro","stop_id",stop,"departure_seconds",departure);}
 @Test void collapsesDeparturesButPreservesShapesDirectionsAndOrderedStops(){
  var rows=List.of(call("a","shape","0","A",100),call("a","shape","0","B",200),call("b","shape","0","A",300),call("b","shape","0","B",400),call("c","shape2","0","A",100),call("c","shape2","0","B",200),call("d","shape","1","A",100),call("d","shape","1","B",200),call("e","shape","0","B",100),call("e","shape","0","A",200));
  var grouped=NetworkQueries.groupVariants(rows);
  assertThat(grouped).hasSize(4);
  assertThat(NetworkQueries.groupVariants(rows.subList(2,4)).getFirst().get("chave_variante")).isEqualTo(grouped.stream().filter(v->v.get("id_viagem").equals("a")).findFirst().orElseThrow().get("chave_variante"));
  assertThat(grouped.stream().filter(v->v.get("id_viagem").equals("a")).findFirst().orElseThrow()).containsEntry("partidas",2).containsEntry("paragens",2);
 }
 @Test void exposesTerminalNamesWithoutMergingDifferentPatterns(){
  var rows=new ArrayList<Map<String,Object>>();
  for(var trip:List.of("a","b")){
   for(var stop:List.of("A","B")){
    var row=new HashMap<>(call(trip,trip,"0",stop,100));
    row.put("nome_paragem",stop.equals("A")?"Origem":"Destino");rows.add(row);
   }
  }
  var grouped=NetworkQueries.groupVariants(rows);
  assertThat(grouped).hasSize(2);
  assertThat(grouped.get(0)).containsEntry("origem","Origem").containsEntry("termino","Destino").containsEntry("percurso_numero",1);
  assertThat(grouped.get(1)).containsEntry("percurso_numero",2);
 }
 @Test void timetableMembershipUsesTheSamePatternAsCounts(){
  var rows=List.of(call("a","shape","0","A",100),call("a","shape","0","B",200),call("b","shape","0","A",300),call("b","shape","0","B",400),call("other","shape2","0","A",100),call("other","shape2","0","B",200));
  assertThat(NetworkQueries.variantTrips(rows,"a")).containsExactly("a","b");
  assertThatThrownBy(()->NetworkQueries.variantTrips(rows,"absent")).isInstanceOf(NoSuchElementException.class);
 }
}
