package pt.uminho.pentago.ingestion.preparation;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Source-driven Fares v1 conversion for the two tariff families studied in the routing lab.
 * Pure transformation: no database, network, publication or implicit approval.
 * Unknown products, areas and ambiguous journeys are reported, never priced by guessing.
 */
public final class FareConverter {
    public record Table(List<String> columns, List<List<String>> rows) {}
    public record Result(String mode, Map<String, Table> tables, Map<String, Long> counts,
                         List<List<String>> rejectedRules, List<List<String>> ambiguousPairs) {}
    @FunctionalInterface public interface Input { List<Map<String, String>> rows(String file); }
    private record Pair(String from, String to) {}
    private record RoutePair(String route, String from, String to) {}
    private record Call(int sequence, String stop, String pickup, String dropOff) {}
    private record Visit(String stop, String pickup, String dropOff) {}
    private record Pattern(String route, List<Visit> visits) {}
    private record Patterns(Map<String, List<Call>> trips, Set<Pattern> unique) {}
    private static final Comparator<Pair> PAIR_ORDER = Comparator.comparing(Pair::from).thenComparing(Pair::to);
    private static final Comparator<RoutePair> ROUTE_PAIR_ORDER = Comparator.comparing(RoutePair::route).thenComparing(RoutePair::from).thenComparing(RoutePair::to);
    private static final List<String> TRANSFER_COLUMNS = List.of("from_leg_group_id", "to_leg_group_id", "transfer_count", "duration_limit", "duration_limit_type", "fare_transfer_type", "fare_product_id");
    private static final Comparator<List<String>> ROW_ORDER = (left,right) -> {
        for (int i=0; i<Math.min(left.size(),right.size()); i++) {
            int c=left.get(i).compareTo(right.get(i)); if (c!=0) return c;
        }
        return Integer.compare(left.size(),right.size());
    };

    public Result convert(Input input) {
        var attributes = input.rows("fare_attributes.txt");
        var rules = input.rows("fare_rules.txt");
        if (attributes.isEmpty() && rules.isEmpty()) return new Result("no_legacy_fares", Map.of(), Map.of(), List.of(), List.of());
        if (attributes.isEmpty() || rules.isEmpty()) throw new IllegalArgumentException("Conjunto Fares v1 incompleto");
        var fares = new TreeMap<String, Map<String,String>>();
        for (var row : attributes) {
            String id = required(row,"fare_id");
            if (fares.putIfAbsent(id,row)!=null) throw new IllegalArgumentException("fare_id duplicado: "+id);
            if (new BigDecimal(required(row,"price")).signum()<0) throw new IllegalArgumentException("Tarifa negativa: "+id);
            required(row,"currency_type");
        }
        var stops = new TreeMap<String,String>();
        for (var row : input.rows("stops.txt")) {
            String id=required(row,"stop_id");
            if (stops.putIfAbsent(id,value(row,"zone_id"))!=null) throw new IllegalArgumentException("stop_id duplicado: "+id);
        }
        var patterns = patterns(input);
        boolean od = rules.stream().allMatch(row -> !value(row,"origin_id").isBlank() && !value(row,"destination_id").isBlank()
            && value(row,"route_id").isBlank() && value(row,"contains_id").isBlank());
        boolean crowns = rules.stream().allMatch(row -> !value(row,"contains_id").isBlank()
            && value(row,"route_id").isBlank() && value(row,"origin_id").isBlank() && value(row,"destination_id").isBlank());
        boolean routesOnly = rules.stream().allMatch(row -> !value(row,"route_id").isBlank()
            && value(row,"origin_id").isBlank() && value(row,"destination_id").isBlank() && value(row,"contains_id").isBlank());
        if (routesOnly) return routeFares(input,fares,rules);
        if (od) return originDestination(input, fares, rules, stops, patterns);
        if (crowns) return crowns(input, fares, rules, stops, patterns);
        throw new IllegalArgumentException("Família tarifária não suportada; não é possível determinar preços sem validação adicional");
    }

    private Result routeFares(Input input, Map<String,Map<String,String>> fares,List<Map<String,String>> rules) {
        if(fares.values().stream().anyMatch(f -> !"0".equals(value(f,"transfers"))))
            throw new IllegalArgumentException("Transbordos por linha não suportados; preservar e rever a política");
        var knownRoutes=new HashSet<String>(); input.rows("routes.txt").forEach(row->knownRoutes.add(required(row,"route_id")));
        var legs=new ArrayList<List<String>>(); var networks=new TreeMap<String,String>(); var rejected=new ArrayList<List<String>>();
        var assigned=new HashMap<String,String>();
        for(var rule:rules) {
            String route=required(rule,"route_id"),product=required(rule,"fare_id");
            if(!fares.containsKey(product) || !knownRoutes.contains(route)) {
                rejected.add(List.of(route,product,!fares.containsKey(product)?"unknown_fare_id":"unknown_route_id")); continue;
            }
            String previous=assigned.putIfAbsent(route,product);
            if(previous!=null && !previous.equals(product))throw new IllegalArgumentException("Preços por linha contraditórios: "+route);
            if(previous!=null)continue;
            String network="ROUTE_"+route; networks.put(route,network); legs.add(List.of(network,product));
        }
        var tables=new LinkedHashMap<String,Table>();
        tables.put("fare_products.txt",products(fares));
        tables.put("networks.txt",table(List.of("network_id","network_name"),networks.values().stream().map(n->List.of(n,n)).toList()));
        tables.put("route_networks.txt",table(List.of("network_id","route_id"),networks.entrySet().stream().map(e->List.of(e.getValue(),e.getKey())).toList()));
        tables.put("fare_leg_rules.txt",table(List.of("network_id","fare_product_id"),legs));
        return new Result("route_fares_v2",tables,Map.of("source_rules",(long)rules.size(),"direct_rules",(long)legs.size(),"rejected_rules",(long)rejected.size()),rejected,List.of());
    }

    private Result originDestination(Input input, Map<String,Map<String,String>> fares, List<Map<String,String>> rules,
                                     Map<String,String> stops, Patterns patterns) {
        for (var fare : fares.values()) {
            if (!"1".equals(value(fare,"transfers")) || !"5400".equals(value(fare,"transfer_duration")) || !"0".equals(value(fare,"payment_method")))
                throw new IllegalArgumentException("Política OD diferente da estudada (um transbordo, 5400 s)");
        }
        Set<String> zones = new TreeSet<>(stops.values());
        if (zones.contains("") || zones.stream().anyMatch(z -> z.contains("__"))) throw new IllegalArgumentException("Zonas OD vazias ou ambíguas");
        // Shared regional matrices legitimately include areas without stops in this feed.
        for(var rule:rules){zones.add(required(rule,"origin_id"));zones.add(required(rule,"destination_id"));}
        var matrix = new TreeMap<Pair,String>(PAIR_ORDER);
        var rejected = new ArrayList<List<String>>();
        for (var row : rules) {
            var pair = new Pair(required(row,"origin_id"),required(row,"destination_id"));
            String product=required(row,"fare_id");
            if (!fares.containsKey(product) || !zones.contains(pair.from()) || !zones.contains(pair.to())) {
                var reasons=new ArrayList<String>();
                if (!fares.containsKey(product)) reasons.add("unknown_fare_id");
                if (!zones.contains(pair.from())) reasons.add("unknown_origin_area");
                if (!zones.contains(pair.to())) reasons.add("unknown_destination_area");
                rejected.add(List.of(pair.from(),pair.to(),product,String.join(";",reasons)));
                continue;
            }
            String previous=matrix.putIfAbsent(pair,product);
            if (previous!=null && !previous.equals(product)) throw new IllegalArgumentException("Matriz OD com preços contraditórios: "+pair);
        }
        var reachable = new HashSet<Pair>();
        for (var pattern : patterns.unique()) {
            var visits=pattern.visits();
            for (int i=0;i<visits.size();i++) {
                if ("1".equals(visits.get(i).pickup())) continue;
                for (int j=i+1;j<visits.size();j++) {
                    if (!"1".equals(visits.get(j).dropOff())) reachable.add(new Pair(zone(stops,visits.get(i).stop()),zone(stops,visits.get(j).stop())));
                }
            }
        }
        var incoming=new HashMap<String,Set<String>>();
        var outgoing=new HashMap<String,Set<String>>();
        for (var pair : reachable) if (matrix.containsKey(pair)) {
            incoming.computeIfAbsent(pair.to(),k->new TreeSet<>()).add(pair.from());
            outgoing.computeIfAbsent(pair.from(),k->new TreeSet<>()).add(pair.to());
        }
        var links=new TreeSet<Pair>(PAIR_ORDER);
        for (String z : incoming.keySet()) if (outgoing.containsKey(z)) links.add(new Pair(z,z));
        long amiValid=0;
        var positions=new HashMap<String,Map<Integer,String>>();
        patterns.trips().forEach((trip,calls)->{
            var lookup=new HashMap<Integer,String>();
            calls.forEach(call->lookup.put(call.sequence(),call.stop()));
            positions.put(trip,lookup);
        });
        for (var row : input.rows("transfers_ami.txt")) {
            String from=value(row,"from_trip_id"), to=value(row,"to_trip_id");
            if (from.equals(to) || !positions.containsKey(from) || !positions.containsKey(to)) continue;
            try {
                String a=positions.get(from).get(Integer.parseInt(value(row,"from_stop_sequence")));
                String b=positions.get(to).get(Integer.parseInt(value(row,"to_stop_sequence")));
                if (a!=null && b!=null && a.equals(value(row,"from_stop_id")) && b.equals(value(row,"to_stop_id"))) {
                    links.add(new Pair(zone(stops,a),zone(stops,b))); amiValid++;
                }
            } catch (NumberFormatException ignored) { /* Not a verified connection. */ }
        }
        var transfers=new TreeSet<List<String>>(ROW_ORDER);
        long missingTransfer=0;
        for (var link : links) {
            for (String a : incoming.getOrDefault(link.from(),Set.of())) {
                for (String d : outgoing.getOrDefault(link.to(),Set.of())) {
                    String product=matrix.get(new Pair(a,d));
                    if (product==null) { missingTransfer++; continue; }
                    transfers.add(transfer(group(new Pair(a,link.from())),group(new Pair(link.to(),d)),5400,product));
                }
            }
        }
        var legRules=new ArrayList<List<String>>();
        matrix.forEach((pair,product)->legRules.add(List.of(reachable.contains(pair)?group(pair):"",pair.from(),pair.to(),product)));
        var tables=new LinkedHashMap<String,Table>();
        tables.put("areas.txt",table(List.of("area_id","area_name"),zones.stream().map(z->List.of(z,z)).toList()));
        tables.put("stop_areas.txt",table(List.of("area_id","stop_id"),stops.entrySet().stream().map(e->List.of(e.getValue(),e.getKey())).toList()));
        tables.put("fare_products.txt",products(fares));
        tables.put("fare_leg_rules.txt",table(List.of("leg_group_id","from_area_id","to_area_id","fare_product_id"),legRules));
        tables.put("fare_transfer_rules.txt",table(TRANSFER_COLUMNS,new ArrayList<>(transfers)));
        long missingDirect=reachable.stream().filter(pair->!matrix.containsKey(pair)).count();
        return new Result("od_matrix_v2",tables,Map.of("source_rules",(long)rules.size(),"direct_rules",(long)legRules.size(),
            "rejected_rules",(long)rejected.size(),"missing_direct_od",missingDirect,"transfer_rules",(long)transfers.size(),
            "missing_transfer_candidates",missingTransfer,"verified_ami_rows",amiValid),rejected,List.of());
    }

    private Result crowns(Input input, Map<String,Map<String,String>> fares, List<Map<String,String>> rules,
                          Map<String,String> stops, Patterns patterns) {
        if (!new HashSet<>(stops.values()).equals(Set.of("1","2"))) throw new IllegalArgumentException("Coroas diferentes das estudadas para TUB");
        var byProduct=new TreeMap<String,Set<String>>();
        var rejected=new ArrayList<List<String>>();
        for (var row : rules) {
            String product=required(row,"fare_id"), zone=required(row,"contains_id");
            if (!fares.containsKey(product)) {
                rejected.add(List.of(zone,"",product,"unknown_fare_id")); continue;
            }
            byProduct.computeIfAbsent(product,k->new TreeSet<>()).add(zone);
        }
        var direct=new TreeMap<String,String>(); var integrated=new TreeMap<String,String>();
        byProduct.forEach((product,zones)->{
            var fare=fares.get(product);
            if (!"EUR".equals(value(fare,"currency_type")) || !"0".equals(value(fare,"payment_method"))) throw new IllegalArgumentException("Metadados TUB não suportados");
            String key=String.join("_",zones);
            var target=switch(value(fare,"transfers")) { case "0" -> direct; case "1" -> integrated; default -> throw new IllegalArgumentException("Transbordos TUB não suportados"); };
            if (target.putIfAbsent(key,product)!=null) throw new IllegalArgumentException("Tarifas TUB ambíguas: "+key);
        });
        if (!direct.keySet().equals(Set.of("1","2","1_2")) || !direct.keySet().containsAll(integrated.keySet())) throw new IllegalArgumentException("Cobertura de coroas incompleta");
        integrated.forEach((key,product)->{
            if (new BigDecimal(fares.get(product).get("price")).compareTo(new BigDecimal(fares.get(direct.get(key)).get("price")))!=0)
                throw new IllegalArgumentException("Preço direto/integrado diferente: "+key);
        });
        var legs=new ArrayList<List<String>>();
        direct.forEach((key,product)->legs.add(List.of("CROWN_"+key,product,"SET_"+key)));
        var ambiguous=new ArrayList<List<String>>();
        var transfers=new ArrayList<List<String>>();
        for (String a : direct.keySet()) for (String b : direct.keySet()) {
            var union=new TreeSet<String>(); union.addAll(List.of(a.split("_"))); union.addAll(List.of(b.split("_")));
            String product=integrated.get(String.join("_",union));
            if (product==null) continue;
            int duration=Integer.parseInt(required(fares.get(product),"transfer_duration"));
            if (duration<=0) throw new IllegalArgumentException("Duração de transbordo inválida");
            transfers.add(transfer("CROWN_"+a,"CROWN_"+b,duration,product));
        }
        var tables=new LinkedHashMap<String,Table>();
        tables.put("areas.txt",table(List.of("area_id","area_name"),List.of(List.of("1","Coroa 1"),List.of("2","Coroa 2"))));
        tables.put("stop_areas.txt",table(List.of("area_id","stop_id"),stops.entrySet().stream().map(e->List.of(e.getValue(),e.getKey())).toList()));
        tables.put("area_set_elements.txt",table(List.of("area_set_id","area_id"),List.of(List.of("SET_1","1"),List.of("SET_2","2"),List.of("SET_1_2","1"),List.of("SET_1_2","2"))));
        tables.put("fare_products.txt",products(fares));
        tables.put("fare_leg_rules.txt",table(List.of("leg_group_id","fare_product_id","contains_exactly_area_set_id"),legs));
        tables.put("fare_transfer_rules.txt",table(TRANSFER_COLUMNS,transfers));
        return new Result("tub_crowns_v2",tables,Map.of("source_rules",(long)rules.size(),"direct_rules",(long)legs.size(),"ambiguous_pairs",(long)ambiguous.size(),
            "transfer_rules",(long)transfers.size(),"rejected_rules",(long)rejected.size()),rejected,ambiguous);
    }

    private static Patterns patterns(Input input) {
        var routes=new HashMap<String,String>();
        for (var row : input.rows("trips.txt")) routes.put(required(row,"trip_id"),required(row,"route_id"));
        var trips=new HashMap<String,List<Call>>();
        for (var row : input.rows("stop_times.txt")) {
            String trip=required(row,"trip_id");
            if (!routes.containsKey(trip)) throw new IllegalArgumentException("Viagem inexistente: "+trip);
            trips.computeIfAbsent(trip,k->new ArrayList<>()).add(new Call(Integer.parseInt(required(row,"stop_sequence")),required(row,"stop_id"),value(row,"pickup_type"),value(row,"drop_off_type")));
        }
        var patterns=new HashSet<Pattern>();
        trips.forEach((trip,calls)->{
            calls.sort(Comparator.comparingInt(Call::sequence));
            patterns.add(new Pattern(routes.get(trip),calls.stream().map(c->new Visit(c.stop(),c.pickup(),c.dropOff())).toList()));
        });
        return new Patterns(trips,patterns);
    }
    private static Table products(Map<String,Map<String,String>> fares) {
        return table(List.of("fare_product_id","fare_product_name","amount","currency"),fares.entrySet().stream().map(e->List.of(e.getKey(),"Fare "+e.getKey(),currencyAmount(e.getValue().get("price"),e.getValue().get("currency_type")),e.getValue().get("currency_type"))).toList());
    }
    static String currencyAmount(String value,String currency) {
        int digits=java.util.Currency.getInstance(currency).getDefaultFractionDigits();
        if(digits<0)throw new IllegalArgumentException("Unidade monetária sem precisão definida: "+currency);
        try{return new BigDecimal(value).setScale(digits,java.math.RoundingMode.UNNECESSARY).toPlainString();}
        catch(ArithmeticException error){throw new IllegalArgumentException("Montante não representável sem arredondamento em "+currency,error);}
    }
    private static Table table(List<String> columns,List<List<String>> rows) { return new Table(columns,rows); }
    private static List<String> transfer(String from,String to,int duration,String product) { return List.of(from,to,from.equals(to)?"1":"",Integer.toString(duration),"1","2",product); }
    private static String group(Pair pair) { return "OD_"+pair.from()+"__"+pair.to(); }
    private static String zone(Map<String,String> stops,String stop) { String z=stops.get(stop); if (z==null || z.isBlank()) throw new IllegalArgumentException("Paragem sem zona: "+stop); return z; }
    private static String value(Map<String,String> row,String key) { return row.getOrDefault(key,""); }
    private static String required(Map<String,String> row,String key) { String v=value(row,key); if (v.isBlank()) throw new IllegalArgumentException("Campo tarifário obrigatório: "+key); return v; }
}
