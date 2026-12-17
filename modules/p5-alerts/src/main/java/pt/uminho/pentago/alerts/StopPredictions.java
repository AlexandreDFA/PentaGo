package pt.uminho.pentago.alerts;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import com.google.transit.realtime.GtfsRealtime.*;
import pt.uminho.pentago.contracts.RealtimeSnapshot;

/** A conservative projection: never manufacture a prediction from GPS or a missing update. */
final class StopPredictions {
    private StopPredictions() {}
    static Map<String,Object> departure(Map<String,Object> row,String date,List<TripUpdate> candidates){
        String serviceDate=date.replace("-","");
        var matches=candidates.stream().filter(u->{
            var t=u.getTrip();
            if(!t.hasStartDate()||!serviceDate.equals(t.getStartDate())||!t.getTripId().equals(row.get("id_viagem"))||t.hasRouteId()&&!t.getRouteId().equals(row.get("route_id_original")))return false;
            if(!t.hasStartTime()||t.getStartTime().isBlank())return true;
            if(!(row.get("inicio_segundos") instanceof Number n))return false;
            long sec=n.longValue();
            return String.format(Locale.ROOT,"%02d:%02d:%02d",sec/3600,sec/60%60,sec%60).equals(t.getStartTime());
        }).toList();
        if(matches.size()!=1)return Map.of();
        var u=matches.getFirst();
        if(u.getTrip().getScheduleRelationship()==TripDescriptor.ScheduleRelationship.CANCELED)return Map.of("estado_rt","CANCELADA");
        if(u.getTrip().getScheduleRelationship()!=TripDescriptor.ScheduleRelationship.SCHEDULED)return Map.of();
        if(!(row.get("ordem") instanceof Number sequence))return Map.of();
        var calls=u.getStopTimeUpdateList().stream().filter(s->s.hasStopSequence()?s.getStopSequence()==sequence.intValue()&&(!s.hasStopId()||s.getStopId().equals(row.get("stop_id_original"))):s.hasStopId()&&s.getStopId().equals(row.get("stop_id_original"))&&row.get("ocorrencias_paragem") instanceof Number count&&count.intValue()==1).toList();
        if(calls.isEmpty()){
            Long delay=u.hasDelay()?(long)u.getDelay():null;
            var preceding=u.getStopTimeUpdateList().stream().filter(s->s.hasStopSequence()&&s.getStopSequence()<sequence.intValue()).sorted(Comparator.comparingInt(TripUpdate.StopTimeUpdate::getStopSequence)).toList();
            for(var prior:preceding){
                if(prior.getScheduleRelationship()==TripUpdate.StopTimeUpdate.ScheduleRelationship.SKIPPED)continue;
                if(prior.getScheduleRelationship()==TripUpdate.StopTimeUpdate.ScheduleRelationship.NO_DATA){delay=null;continue;}
                var event=prior.hasDeparture()?prior.getDeparture():prior.hasArrival()?prior.getArrival():null;
                // An absolute earlier event needs its own canonical stop to derive
                // deviation. This projection has only the requested departure.
                delay=event!=null&&event.hasDelay()&&!event.hasTime()?(long)event.getDelay():null;
            }
            if(delay!=null&&row.get("partida_segundos") instanceof Number seconds){
                var base=LocalDate.parse(date).atTime(12,0).atZone(ZoneId.of(Objects.toString(row.get("timezone"),"Europe/Lisbon"))).toInstant().minusSeconds(43200);
                return Map.of("estado_rt","PREVISAO_RT","previsao",base.plusSeconds(seconds.longValue()+delay).toString(),"origem_previsao","ATRASO_PROPAGADO_GTFS_RT");
            }
            return Map.of();
        }
        if(calls.size()!=1)return Map.of();
        var call=calls.getFirst();
        if(call.getScheduleRelationship()==TripUpdate.StopTimeUpdate.ScheduleRelationship.SKIPPED)return Map.of("estado_rt","SUPRIMIDA");
        if(call.getScheduleRelationship()!=TripUpdate.StopTimeUpdate.ScheduleRelationship.SCHEDULED||!call.hasDeparture())return Map.of();
        var event=call.getDeparture();Instant prediction=null;
        if(event.hasTime()&&event.getTime()>0)prediction=Instant.ofEpochSecond(event.getTime());
        else if(event.hasDelay()&&row.get("partida_segundos") instanceof Number sec&&sec.longValue()>=0){
            try{prediction=LocalDate.parse(date).atTime(12,0).atZone(ZoneId.of(Objects.toString(row.get("timezone"),"Europe/Lisbon"))).toInstant().minusSeconds(43200).plusSeconds(sec.longValue()+event.getDelay());}catch(DateTimeException ignored){}
        }
        return prediction==null?Map.of():Map.of("estado_rt","PREVISAO_RT","previsao",prediction.toString());
    }
    static List<Map<String,Object>> next(List<Map<String,Object>> stops, VehiclePosition vehicle,
                                         RealtimeSnapshot snapshot, long now, String timezone) throws java.io.IOException {
        return next(stops,vehicle,snapshot,now,timezone,false);
    }
    static List<Map<String,Object>> next(List<Map<String,Object>> stops, VehiclePosition vehicle,
                                         RealtimeSnapshot snapshot, long now, String timezone,boolean fixedSchedule) throws java.io.IOException {
        if(stops.isEmpty())return List.of();
        Integer current = vehicle.hasCurrentStopSequence()?vehicle.getCurrentStopSequence():null;
        if(current==null && vehicle.hasStopId() && !vehicle.getStopId().isBlank()) {
            var matches=stops.stream().filter(s->vehicle.getStopId().equals(s.get("stop_id"))).toList();
            if(matches.size()==1)current=((Number)matches.getFirst().get("ordem")).intValue();
        }
        if(current==null)return List.of(); // No trustworthy progress reference.
        final int first=current;
        if(stops.stream().noneMatch(s->((Number)s.get("ordem")).intValue()==first&&(!vehicle.hasStopId()||vehicle.getStopId().isBlank()||vehicle.getStopId().equals(s.get("stop_id")))))return List.of();
        var trip=vehicle.getTrip();
        if(trip.getScheduleRelationship()!=TripDescriptor.ScheduleRelationship.SCHEDULED)return List.of();
        // If a descriptor names a different instance start, static template times are not proven.
        if(trip.hasStartTime()&&!trip.getStartTime().isBlank()){
            if(!(stops.getFirst().get("partida_segundos") instanceof Number n))return List.of();
            long sec=n.longValue();
            if(!String.format(Locale.ROOT,"%02d:%02d:%02d",sec/3600,sec/60%60,sec%60).equals(trip.getStartTime()))return List.of();
        }
        TripUpdate update=null;
        if(snapshot!=null && snapshot.timestamp()>=now-90 && snapshot.timestamp()<=now+120) {
            var matches=FeedMessage.parseFrom(snapshot.protobuf()).getEntityList().stream().filter(FeedEntity::hasTripUpdate).map(FeedEntity::getTripUpdate)
                .filter(u->ServiceInformation.sameInstance(trip,u.getTrip(),fixedSchedule) && (!fixedSchedule||startMatches(u.getTrip(),stops)) && (!u.hasTimestamp() || u.getTimestamp()>=now-90 && u.getTimestamp()<=now+120)).toList();
            if(matches.size()==1)update=matches.getFirst();
        }
        Instant base=null;
        try {
            // GTFS service-day origin: local noon minus 12 hours (handles DST and >24h).
            if(trip.hasStartDate()&&!trip.getStartDate().isBlank())base=LocalDate.parse(trip.getStartDate(),DateTimeFormatter.BASIC_ISO_DATE)
                .atTime(12,0).atZone(ZoneId.of(timezone)).toInstant().minusSeconds(43200);
        } catch(DateTimeException ignored) { /* Absolute RT times may still be available. */ }
        boolean canceled=update!=null&&update.getTrip().getScheduleRelationship()==TripDescriptor.ScheduleRelationship.CANCELED;
        boolean scheduled=update!=null&&update.getTrip().getScheduleRelationship()==TripDescriptor.ScheduleRelationship.SCHEDULED;
        var result=new ArrayList<Map<String,Object>>();
        Long propagated=scheduled&&update.hasDelay()?(long)update.getDelay():null;
        for(var stop:stops){
            int sequence=((Number)stop.get("ordem")).intValue();
            var row=new LinkedHashMap<String,Object>();row.put("ordem",sequence);row.put("nome",stop.get("nome"));
            var seconds=stop.get("chegada_segundos") instanceof Number n?n.longValue():null;
            if(seconds!=null&&seconds>=0)row.put("programado_segundos",seconds);
            Instant arrival=null;String state=canceled?"CANCELADA":"SEM_DADOS";
            if(scheduled){
                // Match stop_sequence first. stop_id alone is accepted only if it occurs once in this trip.
                var matching=update.getStopTimeUpdateList().stream().filter(s->s.hasStopSequence()?s.getStopSequence()==sequence&&(!s.hasStopId()||s.getStopId().equals(stop.get("stop_id"))):s.hasStopId()&&s.getStopId().equals(stop.get("stop_id"))&&stops.stream().filter(x->s.getStopId().equals(x.get("stop_id"))).count()==1).toList();
                if(matching.size()==1){
                    var match=matching.getFirst();
                    if(match.getScheduleRelationship()==TripUpdate.StopTimeUpdate.ScheduleRelationship.SKIPPED)state="SUPRIMIDA";
                    else if(match.getScheduleRelationship()==TripUpdate.StopTimeUpdate.ScheduleRelationship.NO_DATA)propagated=null;
                    else if(match.getScheduleRelationship()==TripUpdate.StopTimeUpdate.ScheduleRelationship.SCHEDULED&&(match.hasArrival()||match.hasDeparture())){
                        var event=match.hasArrival()?match.getArrival():match.getDeparture();
                        if(!match.hasArrival()){
                            row.put("tipo_previsao","partida");
                            seconds=stop.get("partida_segundos") instanceof Number n?n.longValue():null;
                        }
                        if(event.hasTime()&&event.getTime()>0)arrival=Instant.ofEpochSecond(event.getTime());
                        else if(event.hasDelay()&&base!=null&&seconds!=null&&seconds>=0)arrival=base.plusSeconds(seconds+event.getDelay());
                        if(arrival!=null){state="PREVISAO_RT";row.put("previsao",arrival.toString());}
                        var forward=match.hasDeparture()?match.getDeparture():match.getArrival();
                        var planned=stop.get(match.hasDeparture()?"partida_segundos":"chegada_segundos");
                        propagated=forward.hasTime()&&base!=null&&planned instanceof Number n?forward.getTime()-base.plusSeconds(n.longValue()).getEpochSecond():forward.hasDelay()?(long)forward.getDelay():null;
                    }
                    else propagated=null;
                }
                else if(matching.isEmpty()&&propagated!=null&&base!=null&&seconds!=null&&seconds>=0){row.put("previsao",base.plusSeconds(seconds+propagated).toString());state="PREVISAO_RT";row.put("origem_previsao","ATRASO_PROPAGADO_GTFS_RT");}
                else if(matching.size()>1)propagated=null;
            }
            if(sequence<first)continue;
            row.put("estado",state);result.add(row);
            if(result.size()==30)break;
        }
        return result;
    }
    private static boolean startMatches(TripDescriptor descriptor,List<Map<String,Object>> stops){
        if(descriptor.getStartTime().isBlank())return true;
        if(stops.isEmpty()||!(stops.getFirst().get("partida_segundos") instanceof Number n))return false;
        long seconds=n.longValue();return descriptor.getStartTime().equals(String.format(Locale.ROOT,"%02d:%02d:%02d",seconds/3600,seconds/60%60,seconds%60));
    }
}
