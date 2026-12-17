package pt.uminho.pentago.app.ingestion;
import org.junit.jupiter.api.Test;
import pt.uminho.pentago.contracts.RealtimeSources;
import static org.assertj.core.api.Assertions.*;
class RealtimeSourcesTest {
 @Test void independentSourcesAndTypes(){
  var feeds=RealtimeSources.parse("a|https://example.test/a.pb|;b||https://example.test/b.pb");
  assertThat(feeds).containsExactly(new RealtimeSources.Feed("a","trip_updates","https://example.test/a.pb"),new RealtimeSources.Feed("b","vehicle_positions","https://example.test/b.pb"));
 }
 @Test void defaultPreservesTubAndInvalidConfigurationFailsClosed(){
  assertThat(RealtimeSources.parse(RealtimeSources.DEFAULT)).hasSize(2);
  assertThat(RealtimeSources.parse("")).isEmpty();
  for(String invalid:new String[]{"a|http://example.test/a.pb|","a|https://u:p@example.test/a.pb|","a|https://example.test/a.pb?key=secret|","a|||","a||;a||"})assertThatThrownBy(()->RealtimeSources.parse(invalid)).isInstanceOf(IllegalArgumentException.class);
 }
 @Test void rejectsDifferentialStaleAndWrongTypedSnapshots(){
  long now=1000;
  var header=com.google.transit.realtime.GtfsRealtime.FeedHeader.newBuilder().setGtfsRealtimeVersion("2.0").setTimestamp(now);
  var feed=com.google.transit.realtime.GtfsRealtime.FeedMessage.newBuilder().setHeader(header);
  RealtimeRoutes.validateSnapshot(feed.build(),"trip_updates",now);
  assertThatThrownBy(()->RealtimeRoutes.validateSnapshot(feed.setHeader(header.clone().setTimestamp(1)).build(),"trip_updates",now)).hasMessage("FEED_EXPIRADO");
  assertThatThrownBy(()->RealtimeRoutes.validateSnapshot(feed.setHeader(header.clone().setIncrementality(com.google.transit.realtime.GtfsRealtime.FeedHeader.Incrementality.DIFFERENTIAL)).build(),"trip_updates",now)).hasMessage("DIFFERENTIAL_NAO_SUPORTADO");
 }
}
