package dev.tracklab.observer;

/** Offline tests using synthetic coordinates only. Excluded from the APK. */
public final class PreviewStatsTest {
    private static int checks;
    private static void check(boolean ok,String name) {
        if(!ok) throw new AssertionError(name);
        checks++;
    }
    public static void main(String[] args) {
        String one="01234567-89ab-cdef-0123-456789abcdef";
        String two="11234567-89ab-cdef-0123-456789abcdef";
        PreviewStats p=new PreviewStats();
        check(!p.record(one,100,99,1,0,0),"cached before start");
        check(!p.record(one,100,105,1,Double.NaN,0),"invalid latitude");
        check(!p.record(one,100,105,1,0,181),"invalid longitude");
        check(p.record(one,100,105,1,0,0) && one.equals(p.sessionId),"first fix");
        check(!p.record(two,100,105,2,1,1) && !p.mixedSessions,"duplicate timestamp");
        check(p.record(one,100,110,2,0,0) && p.maxDriftMeters==0,"stationary point counted");
        p.record(one,100,115,3,0,0.0001);
        p.record(one,100,120,4,0,0.00005);
        check(Math.abs(p.maxDriftMeters-11.1195)<0.001,"peak distance from first point");
        check(p.count==4 && p.lastFixAtMillis==4,"statistics");
        check(p.coordinates(120).contains("0.0000500"),"fresh display");
        check(p.coordinates(120+PreviewStats.FRESH_NANOS).isEmpty(),"expire without callbacks");
        p.checkPlayback(one,false);
        check(!p.mixedSessions,"same playback");
        p.checkPlayback(two,false);
        check(p.mixedSessions,"different playback");
        p.finish();
        check(p.coordinates(120).isEmpty() && p.count==4,"stop hides coordinates");
        PreviewStats q=new PreviewStats();
        q.record(one,0,1,1,0,0);
        q.record(two,0,2,2,0,0);
        check(q.mixedSessions,"different previews");
        PreviewStats unknown=new PreviewStats();
        unknown.record("not a UUID",0,1,1,0,0);
        check(unknown.sessionId==null && unknown.count==1,"invalid identifier");
        unknown.record(one,0,2,2,0,0);
        check(unknown.mixedSessions,"unknown followed by identified preview");
        System.out.println("PreviewStats: "+checks+" checks passed");
    }
}
