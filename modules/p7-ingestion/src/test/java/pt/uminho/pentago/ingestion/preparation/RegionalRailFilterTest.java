package pt.uminho.pentago.ingestion.preparation;
import org.junit.jupiter.api.Test;
import java.util.*;
import pt.uminho.pentago.ingestion.preparation.RegionalRailFilter;
class RegionalRailFilterTest {
 @Test void trimsTripsWithoutInventingTimesOrMutatingSource() {
  var input=new LinkedHashMap<String,List<Map<String,String>>>();
  input.put("agency.txt",List.of(Map.of("agency_id","cp")));
  input.put("routes.txt",List.of(Map.of("route_id","r")));
  input.put("trips.txt",List.of(Map.of("trip_id","t","route_id","r","service_id","s")));
  input.put("calendar.txt",List.of(Map.of("service_id","s")));
  input.put("stops.txt",List.of("x","a","b","c","z").stream().map(id->Map.of("stop_id",id)).toList());
  var times=new ArrayList<Map<String,String>>();int sequence=0;
  for(String id:List.of("x","a","b","c","z"))times.add(Map.of("trip_id","t","stop_id",id,"stop_sequence",Integer.toString(++sequence),"arrival_time","10:0"+sequence+":00"));
  input.put("stop_times.txt",times);
  var r=new RegionalRailFilter().filter(input,Map.of("a","0303","c","0302"));
  var calls=r.tables().get("stop_times.txt");
  if(calls.size()!=3 || !"a".equals(calls.getFirst().get("stop_id")) || !"c".equals(calls.getLast().get("stop_id")))throw new AssertionError(r);
  if(!"1".equals(calls.get(1).get("pickup_type")) || !"1".equals(calls.get(1).get("drop_off_type")))throw new AssertionError("Outside boarding");
  if(!"10:03:00".equals(calls.get(1).get("arrival_time")))throw new AssertionError("Time changed");
  if(!"1".equals(calls.getFirst().get("drop_off_type"))||!"1".equals(calls.getLast().get("pickup_type")))throw new AssertionError("Terminal restrictions");
  if(input.get("stop_times.txt").size()!=5 || input.get("stop_times.txt").get(2).containsKey("pickup_type"))throw new AssertionError("Original mutated");
  System.out.println("PASS: CP trimming, outside boarding/alighting, terminal restrictions, immutable original, times unchanged: "+r.counts());
 }
}
