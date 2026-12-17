package pt.uminho.pentago.transport;
import java.time.*;
import java.util.*;

/** A civil-time window, applied after P5 enrichment and before pagination. */
public final class DepartureWindow {
    private DepartureWindow() {}
    public static Instant programmed(LocalDate serviceDay,Number seconds,String timezone){return ServiceAvailability.origin(serviceDay,timezone).plusSeconds(seconds.longValue());}
    public static Instant selected(LocalDate day,int seconds){
        if(seconds<0||seconds>=86400)throw new IllegalArgumentException("Hora civil inválida");
        var wall=day.atStartOfDay().plusSeconds(seconds);var zone=ZoneId.of("Europe/Lisbon");
        var offsets=zone.getRules().getValidOffsets(wall);if(offsets.isEmpty())throw new IllegalArgumentException("Esta hora não existe na data escolhida devido à mudança da hora");
        return wall.toInstant(offsets.getFirst());
    }
    public static List<Map<String,Object>> select(List<Map<String,Object>> rows,Instant since,Instant until,int offset,int limit){
        if(offset<0||limit<1||limit>1000)throw new IllegalArgumentException("Paginação inválida");
        var ordered=rows.stream().filter(row->{var instant=effective(row);return !instant.isBefore(since)&&instant.isBefore(until);})
            .sorted(Comparator.comparing(DepartureWindow::effective).thenComparing(row->Objects.toString(row.get("id_viagem"),"")).thenComparingInt(row->((Number)row.get("ordem")).intValue())).toList();
        return ordered.subList(Math.min(offset,ordered.size()),Math.min(ordered.size(),offset+limit));
    }
    static Instant effective(Map<String,Object> row){
        if("PREVISAO_RT".equals(row.get("estado_rt"))&&row.get("previsao") instanceof String prediction)try{return Instant.parse(prediction);}catch(DateTimeException ignored){}
        return Instant.parse(row.get("partida_programada").toString());
    }
}
