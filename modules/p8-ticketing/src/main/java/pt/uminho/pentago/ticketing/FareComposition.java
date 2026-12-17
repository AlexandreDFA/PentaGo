package pt.uminho.pentago.ticketing;

import java.math.*;
import java.util.*;
import tools.jackson.databind.ObjectMapper;

/** Composes MOTIS-selected products, never evaluates GTFS fare rules itself. */
final class FareComposition {
    private final ObjectMapper json=new ObjectMapper();
    private String currency;
    private List<Map<String,Object>> catalog;
    @SuppressWarnings("unchecked")
    TicketingService.Price price(Map<String,Object> confirmed){
        currency=null;
        try {
            catalog=(List<Map<String,Object>>)confirmed.get("produtos_canonicos");
            var itinerary=(Map<String,Object>)confirmed.get("itinerario");
            var transfers=(List<Map<String,Object>>)itinerary.get("fareTransfers");
            if(transfers==null||transfers.isEmpty()||catalog==null)throw new IllegalArgumentException("Tarifa incompleta");
            var groups=new TreeMap<Integer,Set<Integer>>();var feeds=new HashMap<Integer,String>();
            for(var leg:(List<Map<String,Object>>)itinerary.get("legs")){
                if("WALK".equals(leg.get("mode")))continue;
                if(!(leg.get("fareTransferIndex") instanceof Number fi)||!(leg.get("effectiveFareLegIndex") instanceof Number li))
                    throw new IllegalArgumentException("Segmento sem cobertura tarifária");
                int f=fi.intValue(),l=li.intValue();if(f<0||f>=transfers.size()||l<0)throw new IllegalArgumentException("Cobertura tarifária inválida");
                groups.computeIfAbsent(f,k->new TreeSet<>()).add(l);
                String route=Objects.toString(leg.get("routeId"),"");
                var sources=catalog.stream().map(c->c.get("feed_id").toString()).distinct().filter(s->route.startsWith(s+"_")).toList();
                if(sources.size()!=1)throw new IllegalArgumentException("Fonte tarifária desconhecida");
                String prior=feeds.putIfAbsent(f,sources.getFirst());
                if(prior!=null&&!prior.equals(sources.getFirst()))throw new IllegalArgumentException("Tarifa entre operadores não confirmada");
            }
            if(groups.isEmpty()||groups.size()!=transfers.size())throw new IllegalArgumentException("Grupos tarifários sobrepostos ou incompletos");
            BigDecimal total=BigDecimal.ZERO;
            for(var entry:groups.entrySet()){
                var group=transfers.get(entry.getKey());String feed=feeds.get(entry.getKey());
                var legs=(List<?>)group.get("effectiveFareLegProducts");
                if(legs==null||legs.isEmpty()||entry.getValue().size()!=legs.size()||entry.getValue().stream().anyMatch(i->i>=legs.size()))
                    throw new IllegalArgumentException("Cobertura tarifária parcial");
                String rule=Objects.toString(group.get("rule"),"NONE");
                if(!Set.of("NONE","AB","A_AB","A_AB_B").contains(rule))throw new IllegalArgumentException("Regra tarifária desconhecida");
                if(!rule.equals("AB")){
                    int count=rule.equals("A_AB")?1:legs.size();
                    for(int i=0;i<count;i++){
                        if(!(legs.get(i) instanceof List<?> options)||options.size()!=1||!(options.getFirst() instanceof List<?> products)||products.isEmpty())
                            throw new IllegalArgumentException("Produtos tarifários alternativos ou desconhecidos");
                        for(Object product:products)total=total.add(product((Map<String,Object>)product,feed));
                    }
                }
                var transfer=(List<?>)group.getOrDefault("transferProducts",List.of());
                if(rule.equals("NONE")&&!transfer.isEmpty())throw new IllegalArgumentException("Produto de transbordo sem regra confirmada");
                if(transfer.size()>1||rule.equals("AB")&&transfer.isEmpty())throw new IllegalArgumentException("Produto integrado desconhecido ou ambíguo");
                if(!transfer.isEmpty())total=total.add(product((Map<String,Object>)transfer.getFirst(),feed));
            }
            if(currency==null||total.signum()<0)throw new IllegalArgumentException("Total tarifário não confirmado");
            return new TicketingService.Price(total,currency,"Estimativa completa dos produtos indicados pelo MOTIS; pagamento simulado, sem validade comercial.");
        }catch(IllegalArgumentException|ClassCastException|NullPointerException e){
            return new TicketingService.Price(null,null,e instanceof IllegalArgumentException?e.getMessage():"Informação tarifária incompleta ou ambígua");
        }
    }
    @SuppressWarnings("unchecked")
    private BigDecimal product(Map<String,Object> product,String feed){
        String code=Objects.toString(product.get("currency"),"");
        if(currency!=null&&!currency.equals(code))throw new IllegalArgumentException("Produtos com moedas diferentes");
        int precision=Currency.getInstance(code).getDefaultFractionDigits();
        if(precision!=2)throw new IllegalArgumentException("Moeda ainda não suportada na bilhética");
        var matches=new ArrayList<BigDecimal>();
        for(var row:catalog)if(feed.equals(row.get("feed_id"))){
            Object raw=row.get("payload");var value=raw instanceof Map<?,?>?(Map<String,Object>)raw:json.readValue(raw.toString(),Map.class);
            if(Objects.equals(value.get("fare_product_name"),product.get("name"))&&code.equals(value.get("currency"))){
                BigDecimal exact=new BigDecimal(value.get("amount").toString()).setScale(precision,RoundingMode.UNNECESSARY);
                if(product.get("amount") instanceof Number n&&Double.isFinite(n.doubleValue())&&Math.abs(exact.doubleValue()-n.doubleValue())<=0.00001)matches.add(exact);
            }
        }
        if(matches.size()!=1)throw new IllegalArgumentException("Produto sem correspondência canónica inequívoca");
        currency=code;return matches.getFirst();
    }
}
