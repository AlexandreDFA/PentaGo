package pt.uminho.pentago.planning;
import java.time.*;
import java.util.*;
/** Filters unreasonable waits without changing the timetable or fabricating a connection. */
public final class JourneyQuality {
    private JourneyQuality() {}
    public static boolean reasonable(List<Map<String,Object>> legs,long maxWaitSeconds) {
        Instant previousArrival=null;long walking=0;
        try {
            for(var leg:legs){
                var start=Instant.parse(leg.get("partida").toString());var end=Instant.parse(leg.get("chegada").toString());
                if(end.isBefore(start))return false;
                if("WALK".equals(leg.get("modo"))){walking+=Duration.between(start,end).toSeconds();continue;}
                if(previousArrival!=null&&Duration.between(previousArrival,start).toSeconds()-walking>maxWaitSeconds)return false;
                previousArrival=end;walking=0;
            }
            return true;
        }catch(RuntimeException invalid){return false;}
    }
}
