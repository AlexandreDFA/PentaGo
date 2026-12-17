package pt.uminho.pentago.ingestion.preparation;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class FareConverterTest {
    @Test void formatsCurrencyAmountsExactlyWithoutRoundingOrChangingValue() {
        org.assertj.core.api.Assertions.assertThat(FareConverter.currencyAmount("1.1","EUR")).isEqualTo("1.10");
        org.assertj.core.api.Assertions.assertThat(FareConverter.currencyAmount("2","EUR")).isEqualTo("2.00");
        org.assertj.core.api.Assertions.assertThat(FareConverter.currencyAmount("120.00","JPY")).isEqualTo("120");
        org.assertj.core.api.Assertions.assertThatThrownBy(()->FareConverter.currencyAmount("1.111","EUR")).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void convertsKnownOdFareAndReportsUnknownProduct() {
        Map<String, List<Map<String, String>>> input = Map.of(
            "fare_attributes.txt", List.of(Map.of("fare_id", "p", "price", "2.50", "currency_type", "EUR",
                "payment_method", "0", "transfers", "1", "transfer_duration", "5400")),
            "fare_rules.txt", List.of(Map.of("fare_id", "p", "origin_id", "A", "destination_id", "B"),
                Map.of("fare_id", "missing", "origin_id", "B", "destination_id", "A")),
            "stops.txt", List.of(Map.of("stop_id", "a", "zone_id", "A"), Map.of("stop_id", "b", "zone_id", "B")),
            "trips.txt", List.of(Map.of("trip_id", "t", "route_id", "r")),
            "stop_times.txt", List.of(Map.of("trip_id", "t", "stop_id", "a", "stop_sequence", "1"),
                Map.of("trip_id", "t", "stop_id", "b", "stop_sequence", "2")));
        var result = new FareConverter().convert(name -> input.getOrDefault(name, List.of()));
        if (!result.tables().get("fare_products.txt").rows().equals(List.of(List.of("p", "Fare p", "2.50", "EUR"))))
            throw new AssertionError("Price or product changed");
        if (result.rejectedRules().size() != 1 || !result.rejectedRules().getFirst().contains("missing"))
            throw new AssertionError("Unknown tariff not reported");
        if (result.tables().get("fare_leg_rules.txt").rows().size() != 1)
            throw new AssertionError("Unknown fare emitted");
    }
    @Test void generatesCompactAreaSetsWithoutChangingStopIdentifiers() {
        var attributes=new java.util.ArrayList<Map<String,String>>();var rules=new java.util.ArrayList<Map<String,String>>();
        for(String zones:List.of("1","2","1_2")) {
            String product="p"+zones;attributes.add(Map.of("fare_id",product,"price",zones.equals("1_2")?"2.00":"1.55","currency_type","EUR","payment_method","0","transfers","0"));
            for(String zone:zones.split("_"))rules.add(Map.of("fare_id",product,"contains_id",zone));
        }
        var tables=Map.of("fare_attributes.txt",attributes,"fare_rules.txt",rules,"stops.txt",List.of(Map.of("stop_id","original-a","zone_id","1"),Map.of("stop_id","original-b","zone_id","2")));
        var result=new FareConverter().convert(file->tables.getOrDefault(file,List.of()));
        org.assertj.core.api.Assertions.assertThat(result.tables().get("fare_leg_rules.txt").rows()).hasSize(3);
        org.assertj.core.api.Assertions.assertThat(result.tables().get("area_set_elements.txt").rows()).hasSize(4);
        org.assertj.core.api.Assertions.assertThat(result.tables().get("stop_areas.txt").rows()).contains(List.of("1","original-a"));
        org.assertj.core.api.Assertions.assertThat(result.tables().get("fare_leg_rules.txt").columns()).contains("contains_exactly_area_set_id");
    }
    @Test void preservesRegionalAreasWithoutStopsAndAllValidRules() {
        var input=Map.of("fare_attributes.txt",List.of(Map.of("fare_id","p","price","2.50","currency_type","EUR","payment_method","0","transfers","1","transfer_duration","5400")),
            "fare_rules.txt",List.of(Map.of("fare_id","p","origin_id","REGIONAL_A","destination_id","REGIONAL_B")),
            "stops.txt",List.of(Map.of("stop_id","s","zone_id","LOCAL")));
        var result=new FareConverter().convert(file->input.getOrDefault(file,List.of()));
        org.assertj.core.api.Assertions.assertThat(result.rejectedRules()).isEmpty();
        org.assertj.core.api.Assertions.assertThat(result.tables().get("areas.txt").rows()).contains(List.of("REGIONAL_A","REGIONAL_A"),List.of("REGIONAL_B","REGIONAL_B"));
        org.assertj.core.api.Assertions.assertThat(result.tables().get("fare_leg_rules.txt").rows()).hasSize(1);
    }
}
