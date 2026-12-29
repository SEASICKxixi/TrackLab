package dev.tracklab.observer;

import java.util.Objects;

/** Separate from the exercise clock and path. Only aggregate fields may be persisted. */
final class PreviewStats {
    String sessionId;
    int count;
    double maxDriftMeters;
    boolean mixedSessions;
    long lastFixAtMillis;

    private long lastNanos;
    private double firstLat, firstLon;
    private double currentLat=Double.NaN, currentLon=Double.NaN;
    static final long FRESH_NANOS=3_000_000_000L;

    // Called only for GPS fixes with both the Android mock flag and TrackLab preview tag.
    boolean record(String id,long notBefore,long nanos,long millis,double lat,double lon) {
        if(nanos<notBefore || nanos<=lastNanos || millis<=0 ||
           !(Math.abs(lat)<=90 && Math.abs(lon)<=180)) return false;
        if(id!=null && !id.matches("(?i)[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")) id=null;
        if(count==0) {
            sessionId=id;
            firstLat=lat; firstLon=lon;
        } else {
            if(!Objects.equals(sessionId,id)) mixedSessions=true;
            double dy=Math.sin(Math.toRadians(lat-firstLat)/2);
            double dx=Math.sin(Math.toRadians(lon-firstLon)/2);
            double h=dy*dy+Math.cos(Math.toRadians(firstLat))*Math.cos(Math.toRadians(lat))*dx*dx;
            double metres=2*6371008.8*Math.asin(Math.min(1,Math.sqrt(h)));
            maxDriftMeters=Math.max(maxDriftMeters,metres);
        }
        count++;
        lastNanos=nanos;
        lastFixAtMillis=millis;
        currentLat=lat; currentLon=lon;
        return true;
    }

    void checkPlayback(String playbackId,boolean mixed) {
        if(count>0 && (mixed || !Objects.equals(sessionId,playbackId))) mixedSessions=true;
    }

    boolean fresh(long now) {
        return !Double.isNaN(currentLat) && now>=lastNanos && now-lastNanos<FRESH_NANOS;
    }
    String coordinates(long now) {
        if(!fresh(now)) return "";
        return String.format(java.util.Locale.US,"WGS-84  纬度 %.7f　经度 %.7f",currentLat,currentLon);
    }
    void hide() { currentLat=currentLon=Double.NaN; }
    void finish() { hide(); firstLat=firstLon=Double.NaN; }
}
