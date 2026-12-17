package pt.uminho.pentago.ingestion.preparation;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import com.google.transit.realtime.GtfsRealtime.*;
import org.springframework.jdbc.core.JdbcTemplate;

/** Filters a FULL snapshot against the exact static version captured by a MOTIS instance. */
public final class RealtimeCompatibility {
    private final JdbcTemplate db;
    public RealtimeCompatibility(JdbcTemplate db){this.db=db;}
    public FeedMessage filter(String version,FeedMessage original) {
        var result=original.toBuilder().clearEntity();
        LocalDate observed=Instant.ofEpochSecond(original.getHeader().getTimestamp()).atZone(ZoneId.of("Europe/Lisbon")).toLocalDate();
        for(var entity:original.getEntityList()) {
            if(!entity.hasTripUpdate()||entity.getIsDeleted())continue;
            var update=entity.getTripUpdate();var trip=update.getTrip();
            if(trip.hasScheduleRelationship() && trip.getScheduleRelationship()!=TripDescriptor.ScheduleRelationship.SCHEDULED
                && trip.getScheduleRelationship()!=TripDescriptor.ScheduleRelationship.CANCELED)continue;
            var matches=db.queryForList("SELECT route_id,service_id FROM trip_version WHERE version_id=? AND source_id=?",version,trip.getTripId());
            if(matches.size()!=1)continue;
            var known=matches.getFirst();
            if(trip.hasRouteId()&&!trip.getRouteId().equals(known.get("route_id")))continue;
            LocalDate date;
            try{date=trip.hasStartDate()?LocalDate.parse(trip.getStartDate(),DateTimeFormatter.BASIC_ISO_DATE):observed;}
            catch(java.time.format.DateTimeParseException invalid){continue;}
            if(!active(version,known.get("service_id").toString(),date)
                && (trip.hasStartDate()||!active(version,known.get("service_id").toString(),date.minusDays(1))))continue;
            var calls=db.queryForList("SELECT stop_sequence,stop_id FROM stop_time_version WHERE version_id=? AND trip_id=?",version,trip.getTripId());
            boolean compatible=true;
            for(var stop:update.getStopTimeUpdateList()) {
                long count=calls.stream().filter(c->(!stop.hasStopSequence()||((Number)c.get("stop_sequence")).intValue()==stop.getStopSequence())
                    &&(!stop.hasStopId()||c.get("stop_id").equals(stop.getStopId()))).count();
                if(!stop.hasStopSequence()&&!stop.hasStopId()||count!=1){compatible=false;break;}
            }
            if(compatible)result.addEntity(entity);
        }
        return result.build();
    }
    private boolean active(String version,String service,LocalDate date) {
        var exception=db.queryForList("SELECT exception_type FROM service_exception_version WHERE version_id=? AND service_id=? AND service_date=?",Integer.class,version,service,date);
        if(!exception.isEmpty())return exception.getFirst()==1;
        return Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM service_calendar_version WHERE version_id=? AND service_id=? AND start_date<=? AND end_date>=? AND SUBSTRING(weekdays,?,1)='1')",Boolean.class,version,service,date,date,date.getDayOfWeek().getValue()));
    }
}
