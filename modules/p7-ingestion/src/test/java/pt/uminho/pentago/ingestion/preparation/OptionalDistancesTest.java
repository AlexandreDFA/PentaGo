package pt.uminho.pentago.ingestion.preparation;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class OptionalDistancesTest {
    private final OptionalDistances policy = new OptionalDistances();
    @Test void preservesIncreasingAndAbsentDistances() {
        assertThat(policy.invalidGroup(rows("", "0", "1.5", "20"))).isEmpty();
    }
    @Test void removesOnlyPresentValuesOfAnInvalidSeries() {
        var result = policy.invalidGroup(rows("", "10", "9"));
        assertThat(result).containsExactly(new OptionalDistances.Removal("1","10"),new OptionalDistances.Removal("2","9"));
    }
    @Test void rejectsNegativeAndNonNumericValues() {
        assertThat(policy.invalidGroup(rows("1","1"))).hasSize(2);
        assertThat(policy.invalidGroup(rows("-1"))).hasSize(1);
        assertThat(policy.invalidGroup(rows("NaN"))).hasSize(1);
    }
    private static List<Map<String,String>> rows(String... distances) {
        return java.util.stream.IntStream.range(0,distances.length)
            .mapToObj(i -> Map.of("_key",Integer.toString(i),"shape_dist_traveled",distances[i])).toList();
    }
}
