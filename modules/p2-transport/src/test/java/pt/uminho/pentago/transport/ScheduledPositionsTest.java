package pt.uminho.pentago.transport;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
class ScheduledPositionsTest {
 private Map<String,Object> stop(double lon,double lat,int a,int d){return Map.of("longitude",lon,"latitude",lat,"arrival_seconds",a,"departure_seconds",d);}
 @Test void interpolatesAlongTheShapeNotTheStraightLine(){
  var shape=List.of(new ScheduledPositions.Point(-8.40,41.50),new ScheduledPositions.Point(-8.39,41.50),new ScheduledPositions.Point(-8.39,41.51));
  var stops=List.of(stop(-8.40,41.50,0,10),stop(-8.39,41.51,110,120));
  var start=ScheduledPositions.locate(shape,stops,5).orElseThrow();
  assertThat(start.lon()).isCloseTo(-8.40,within(.00001));
  var middle=ScheduledPositions.locate(shape,stops,60).orElseThrow();
  assertThat(middle.lon()).isCloseTo(-8.39,within(.00001));
  assertThat(middle.lat()).isBetween(41.50,41.51);
  assertThat(ScheduledPositions.locate(shape,stops,121)).isEmpty();
 }
 @Test void rejectsDistantOrAmbiguousGeometry(){
  var shape=List.of(new ScheduledPositions.Point(-8.4,41.5),new ScheduledPositions.Point(-8.39,41.5),new ScheduledPositions.Point(-8.4,41.5));
  assertThat(ScheduledPositions.projected(shape,new ScheduledPositions.Point(-8.4,41.5))).isEmpty();
  assertThat(ScheduledPositions.projected(shape,new ScheduledPositions.Point(-8.4,42))).isEmpty();
 }
}
