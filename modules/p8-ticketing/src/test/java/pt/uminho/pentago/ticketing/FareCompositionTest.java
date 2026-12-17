package pt.uminho.pentago.ticketing;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class FareCompositionTest {
    private Map<String,Object> product(){return Map.of("name","Single","amount",1.5499999523162842,"currency","EUR");}
    private Map<String,Object> confirmed(String rule,int legs){
        var journeys=new ArrayList<Map<String,Object>>();var fares=new ArrayList<Object>();
        for(int i=0;i<legs;i++){
            journeys.add(Map.of("mode","BUS","routeId","tub_1","fareTransferIndex",0,"effectiveFareLegIndex",i));
            fares.add(List.of(List.of(product())));
        }
        var transfer=new HashMap<String,Object>();transfer.put("effectiveFareLegProducts",fares);
        if(!rule.equals("NONE")){transfer.put("rule",rule);transfer.put("transferProducts",List.of(product()));}
        return Map.of("itinerario",Map.of("legs",journeys,"fareTransfers",List.of(transfer)),
            "produtos_canonicos",List.of(Map.of("feed_id","tub","payload",Map.of("fare_product_name","Single","amount","1.55","currency","EUR"))));
    }
    @Test void equalAmountsOnTwoLegsAreNotDeduplicated(){
        assertThat(new FareComposition().price(confirmed("NONE",2)).amount()).isEqualByComparingTo("3.10");
    }
    @Test void integratedProductIsChargedOnceForBothLegs(){
        assertThat(new FareComposition().price(confirmed("AB",2)).amount()).isEqualByComparingTo("1.55");
    }
    @Test void firstLegAndTransferFollowNativeRule(){
        assertThat(new FareComposition().price(confirmed("A_AB",2)).amount()).isEqualByComparingTo("3.10");
        assertThat(new FareComposition().price(confirmed("A_AB_B",2)).amount()).isEqualByComparingTo("4.65");
    }
    @Test void missingCatalogNeverMeansZero(){
        var data=new HashMap<>(confirmed("NONE",1));data.put("produtos_canonicos",List.of());
        assertThat(new FareComposition().price(data).amount()).isNull();
    }
}
