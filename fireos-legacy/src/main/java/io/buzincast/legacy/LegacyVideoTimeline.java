package io.buzincast.legacy;

import java.util.Locale;

/** Position shown while the player catches up to an interactive seek. */
final class LegacyVideoTimeline {
    static final int MAX=10000;
    private Object item;
    private long duration,position,target=-1,deadline;
    private boolean enabled,dragging;

    boolean update(Object id,long length,long current,boolean seekable,long now) {
        boolean usable=id!=null && length>0 && seekable;
        boolean reset=item!=id || duration!=length || enabled!=usable;
        if(reset)cancel();
        item=id;duration=Math.max(0,length);enabled=usable;
        position=Math.max(0,duration>0?Math.min(current,duration):current);
        if(!dragging && target>=0 && (now>=deadline || Math.abs(position-target)<=2000))target=-1;
        return reset;
    }
    boolean enabled() {return enabled;}
    long shown() {return target<0?position:target;}
    int progress() {return duration<=0?0:(int)Math.round(MAX*(double)shown()/duration);}
    long move(double fraction) {
        if(!enabled || Double.isNaN(fraction) || Double.isInfinite(fraction))return -1;
        dragging=true;
        long next=Math.round(Math.max(0,Math.min(1,fraction))*duration);
        if(next==target)return -1;
        return target=next;
    }
    long drag(long start,float dx) {
        if(!enabled || Float.isNaN(dx) || Float.isInfinite(dx))return -1;
        // Same 50 ms per physical pixel as the current player's horizontal gesture.
        return move((start+dx*50.0)/duration);
    }
    void release(long now) {dragging=false;deadline=now+3000;}
    void cancel() {dragging=false;target=-1;deadline=0;}
    long step(int direction,long now) {
        if(!enabled || (direction!=1 && direction!=-1))return -1;
        long base=shown();
        long next=direction<0?Math.max(0,base-10000):base+Math.min(10000,duration-base);
        if(next==base)return -1;
        release(now);
        return target=next;
    }
    static String clock(long ms) {
        long s=Math.max(0,ms/1000);
        return s>=3600?String.format(Locale.US,"%d:%02d:%02d",s/3600,s/60%60,s%60):
            String.format(Locale.US,"%d:%02d",s/60,s%60);
    }
    String time(boolean remaining) {
        String current=remaining && duration>0?"-"+clock(duration-shown()):clock(shown());
        return "\u202a"+current+" / "+clock(duration)+"\u202c";
    }
}
