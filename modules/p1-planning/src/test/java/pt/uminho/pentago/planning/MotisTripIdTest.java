package pt.uminho.pentago.planning;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import pt.uminho.pentago.contracts.MotisTripId;
class MotisTripIdTest {
 @Test void matchesNativeFixedTripsAndSeparatesSourceDateAndRawId(){
  assertThat(MotisTripId.matches("20261215_09:05_tub_43_337","tub","43_337","20261215","",true)).isTrue();
  assertThat(MotisTripId.matches("20261215_09:05_cp_43_337","tub","43_337","20261215","",true)).isFalse();
  assertThat(MotisTripId.matches("20261216_09:05_tub_43_337","tub","43_337","20261215","",true)).isFalse();
  assertThat(MotisTripId.matches("20261215_09:05_tub_43_3370","tub","43_337","20261215","",true)).isFalse();
 }
 @Test void frequencyRequiresExplicitInstanceAndSupportsExtendedGtfsTimes(){
  assertThat(MotisTripId.matches("20261215_25:05_tub_a_b","tub","a_b","20261215","",false)).isFalse();
  assertThat(MotisTripId.matches("20261215_25:05_tub_a_b","tub","a_b","20261215","25:05:00",false)).isTrue();
  assertThat(MotisTripId.matches("20261215_25:06_tub_a_b","tub","a_b","20261215","25:05:00",false)).isFalse();
 }
}
