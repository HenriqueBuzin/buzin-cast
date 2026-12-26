package io.buzincast.fireos3probe;

/** Maps video-only source timestamps onto the monotonic playback clock.
 * Re-anchor after discontinuities rather than holding the decoder indefinitely. */
final class LegacyFramePacing {
    static final long MAX_EARLY_NS=250000000L, MAX_LATE_NS=150000000L, NATIVE_LEAD_NS=8000000L;
    private boolean anchored;
    private long basePts,baseClock,lastPts;

    long videoDelay(long pts,long now) {
        if(pts<=0) {reset();return 0;}
        if(!anchored || pts<lastPts || pts-lastPts>MAX_EARLY_NS) return anchor(pts,now);
        long elapsed=now-baseClock;
        if(elapsed<0)return anchor(pts,now);
        long delay=(pts-basePts)-elapsed;
        if(delay< -MAX_LATE_NS || delay>MAX_EARLY_NS)return anchor(pts,now);
        lastPts=pts;
        return delay;
    }
    private long anchor(long pts,long now) {
        anchored=true;basePts=lastPts=pts;baseClock=now;return 0;
    }
    void reset() {anchored=false;}
    static boolean nativeTimestampSupported(int sdk) {return sdk>=21;}
    static long leadNs(boolean aligned,int sdk) {
        return aligned && !nativeTimestampSupported(sdk)?0:NATIVE_LEAD_NS;
    }
}
