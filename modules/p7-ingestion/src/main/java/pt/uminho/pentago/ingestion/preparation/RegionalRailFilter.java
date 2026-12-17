package pt.uminho.pentago.ingestion.preparation;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure CP regional projection from the routing-lab algorithm. The caller must
 * supply stop memberships derived from validated CAOP geometries (not guesses).
 * Keeps original trip IDs, stop sequences and times; never enables boarding at
 * an outside intermediate stop. Does not publish or edit the original feed.
 */
public final class RegionalRailFilter {
    public record Result(Map<String,List<Map<String,String>>> tables, Map<String,Long> counts) {}
    private final Set<String> municipalities;
    public RegionalRailFilter() { this(pt.uminho.pentago.contracts.MunicipalityScope.configured().keySet()); }
    public RegionalRailFilter(Set<String> municipalities) {
        if(municipalities.isEmpty()||municipalities.stream().anyMatch(code->!code.matches("[0-9]{4}")))throw new IllegalArgumentException("Âmbito municipal inválido");
        this.municipalities=Set.copyOf(municipalities);
    }
    public static final Set<String> SUPPORTED_FILES = Set.of("agency.txt","routes.txt","trips.txt","stops.txt","stop_times.txt","calendar.txt","calendar_dates.txt");

    public Result filter(Map<String,List<Map<String,String>>> input, Map<String,String> stopMunicipality) {
        if (!SUPPORTED_FILES.containsAll(input.keySet()) || !input.keySet().containsAll(Set.of("agency.txt","routes.txt","trips.txt","stops.txt","stop_times.txt"))) {
            throw new IllegalArgumentException("Esquema CP diferente do validado no laboratório; não omitir ficheiros desconhecidos");
        }
        var stops = new HashMap<String,Map<String,String>>();
        for (var stop : input.get("stops.txt")) {
            if (stops.putIfAbsent(required(stop,"stop_id"),stop)!=null) throw new IllegalArgumentException("stop_id duplicado");
        }
        var inside = new HashSet<String>();
        stopMunicipality.forEach((id, municipality)->{
            if (!stops.containsKey(id)) throw new IllegalArgumentException("Paragem CAOP desconhecida: "+id);
            if (municipalities.contains(municipality)) inside.add(id);
        });
        var timesByTrip = new HashMap<String,List<Map<String,String>>>();
        for (var time : input.get("stop_times.txt")) {
            if (!stops.containsKey(required(time,"stop_id"))) throw new IllegalArgumentException("stop_time sem paragem");
            timesByTrip.computeIfAbsent(required(time,"trip_id"),key->new ArrayList<>()).add(time);
        }
        var keptTrips = new ArrayList<Map<String,String>>();
        var keptTimes = new ArrayList<Map<String,String>>();
        var keptStops = new HashSet<String>();
        var keptRoutes = new HashSet<String>();
        var keptServices = new HashSet<String>();
        var outside = new HashSet<String>();
        var tripIds = new HashSet<String>();
        long trimmed=0;
        for (var trip : input.get("trips.txt")) {
            String tripId=required(trip,"trip_id");
            if (!tripIds.add(tripId)) throw new IllegalArgumentException("trip_id duplicado: "+tripId);
            var calls=timesByTrip.get(tripId);
            if (calls==null || calls.size()<2) continue;
            calls.sort(Comparator.comparingInt(row->Integer.parseInt(required(row,"stop_sequence"))));
            int first=-1,last=-1,previous=-1;
            for(int i=0;i<calls.size();i++) {
                var call=calls.get(i);
                int sequence=Integer.parseInt(required(call,"stop_sequence"));
                if (sequence<=previous) throw new IllegalArgumentException("stop_sequence não crescente: "+tripId);
                previous=sequence;
                if (!inside.contains(call.get("stop_id"))) continue;
                if(first<0 && !"1".equals(call.get("pickup_type"))) first=i;
                if(!"1".equals(call.get("drop_off_type"))) last=i;
            }
            if(first<0 || last<=first) continue;
            var regionalStops=new HashSet<String>();
            for(int i=first;i<=last;i++) if(inside.contains(calls.get(i).get("stop_id"))) regionalStops.add(calls.get(i).get("stop_id"));
            if(regionalStops.size()<2) continue;
            keptTrips.add(trip);keptRoutes.add(required(trip,"route_id"));keptServices.add(required(trip,"service_id"));
            if(first!=0 || last!=calls.size()-1) trimmed++;
            for(int i=first;i<=last;i++) {
                var row=new LinkedHashMap<>(calls.get(i));String stop=row.get("stop_id");keptStops.add(stop);
                if(!inside.contains(stop)) {row.put("pickup_type","1");row.put("drop_off_type","1");outside.add(stop);}
                if(i==first) row.put("drop_off_type","1");
                if(i==last) row.put("pickup_type","1");
                keptTimes.add(row);
            }
        }
        if(!tripIds.containsAll(timesByTrip.keySet())) throw new IllegalArgumentException("stop_time sem viagem");
        if(keptTrips.isEmpty()) throw new IllegalArgumentException("Sem viagens ferroviárias regionais");
        // Preserve referenced parent stations, including recursively referenced parents.
        var pending=new ArrayList<>(keptStops);
        for(int i=0;i<pending.size();i++) {
            String parent=stops.get(pending.get(i)).getOrDefault("parent_station","");
            if(!parent.isBlank()) {
                if(!stops.containsKey(parent)) throw new IllegalArgumentException("parent_station inexistente: "+parent);
                if(keptStops.add(parent)) pending.add(parent);
            }
        }
        var routes=input.get("routes.txt").stream().filter(row->keptRoutes.contains(row.get("route_id"))).toList();
        if(routes.stream().map(row->row.get("route_id")).distinct().count()!=keptRoutes.size()) throw new IllegalArgumentException("Viagem sem linha");
        var calendar=input.getOrDefault("calendar.txt",List.of()).stream().filter(row->keptServices.contains(row.get("service_id"))).toList();
        var exceptions=input.getOrDefault("calendar_dates.txt",List.of()).stream().filter(row->keptServices.contains(row.get("service_id"))).toList();
        var services=new HashSet<String>();calendar.forEach(row->services.add(row.get("service_id")));exceptions.forEach(row->services.add(row.get("service_id")));
        if(!services.containsAll(keptServices)) throw new IllegalArgumentException("Viagem sem calendário");
        var result=new LinkedHashMap<String,List<Map<String,String>>>();
        result.put("agency.txt",input.get("agency.txt"));result.put("routes.txt",routes);result.put("trips.txt",keptTrips);
        result.put("stops.txt",input.get("stops.txt").stream().filter(row->keptStops.contains(row.get("stop_id"))).toList());
        result.put("stop_times.txt",keptTimes);
        if(input.containsKey("calendar.txt"))result.put("calendar.txt",calendar);
        if(input.containsKey("calendar_dates.txt"))result.put("calendar_dates.txt",exceptions);
        return new Result(result,Map.of("source_trips",(long)tripIds.size(),"regional_trips",(long)keptTrips.size(),"trimmed_trips",trimmed,"regional_stops",keptStops.stream().filter(inside::contains).count(),"outside_intermediate_stops",(long)outside.size(),"stop_times",(long)keptTimes.size(),"routes",(long)routes.size()));
    }

    private static String required(Map<String,String> row,String key) {
        String value=row.get(key);if(value==null||value.isBlank())throw new IllegalArgumentException("Campo CP obrigatório: "+key);return value;
    }
}
