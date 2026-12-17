package pt.uminho.pentago.contracts;

import java.util.Objects;

/** Match a native MOTIS trip instance against resolved GTFS-RT context, without splitting raw IDs. */
public final class MotisTripId {
    private MotisTripId() {}
    public static boolean matches(Object nativeId,Object source,Object trip,Object day,Object start,boolean fixedSchedule) {
        if(!(nativeId instanceof String id)||!(source instanceof String feed)||feed.isBlank()
            ||!(trip instanceof String raw)||raw.isBlank()||!(day instanceof String date)||!date.matches("[0-9]{8}"))return false;
        String prefix=date+"_",suffix="_"+feed+"_"+raw;
        if(!id.startsWith(prefix)||!id.endsWith(suffix)||id.length()<=prefix.length()+suffix.length())return false;
        String time=id.substring(prefix.length(),id.length()-suffix.length());
        Integer actual=seconds(time),expected=seconds(Objects.toString(start,""));
        return actual!=null&&(expected!=null?actual.equals(expected):fixedSchedule);
    }
    private static Integer seconds(String time){
        if(!time.matches("[0-9]{2,3}:[0-5][0-9](:[0-5][0-9])?"))return null;
        String[] parts=time.split(":");return Integer.parseInt(parts[0])*3600+Integer.parseInt(parts[1])*60+(parts.length==3?Integer.parseInt(parts[2]):0);
    }
}
