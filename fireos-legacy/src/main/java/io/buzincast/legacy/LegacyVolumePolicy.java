package io.buzincast.legacy;

/** Main-thread-owned AirPlay volume negotiation. The network query only reads a volatile snapshot. */
final class LegacyVolumePolicy {
    interface Output {
        int index();
        int maximum();
        void index(int value);
        void gain(float value);
        boolean step(int direction);
    }
    private final Output output;
    private boolean active,sync=true;
    private float fraction=Float.NaN,target=-1;
    private int observed,preZero=-1,direction,steps;
    private long deadline;
    private volatile double queryDb;

    LegacyVolumePolicy(Output output) {this.output=output;observed=output.index();snapshot();}
    static float fraction(float db) {return db<=-144?0:Math.max(0,Math.min(1,(db+30)/30));}
    static float db(float fraction) {return fraction<=0?-144:-30+30*fraction;}
    static float gain(float fraction) {return fraction<=0?0:(float)Math.pow(10,db(fraction)/20);}
    private int max() {return Math.max(1,output.maximum());}
    double query() {return queryDb;}
    private void snapshot() {queryDb=sync?db(Math.max(0,Math.min(1,(float)observed/max()))):db(Float.isNaN(fraction)?1:fraction);}
    void connected(boolean value) {
        if(active==value)return;
        active=value;endDrive();fraction=Float.NaN;
        if(!value) {
            // Only undo our own mute; don't override a subsequent local volume change.
            if(preZero>=0 && output.index()==0)output.index(preZero);
            preZero=-1;
        }
        observed=output.index();output.gain(value?1:-1);snapshot();
    }
    void configure(boolean enabled) {
        if(sync==enabled)return;
        sync=enabled;endDrive();
        if(active)apply();else {observed=output.index();snapshot();}
    }
    void sender(float value,long now) {
        if(!active || Float.isNaN(value) || Float.isInfinite(value))return;
        fraction=fraction(value);
        if(target>=0 && now<deadline) {step(now);snapshot();}
        else {endDrive();apply();}
    }
    private void apply() {
        if(!active)return;
        observed=output.index();
        if(!sync) {
            output.gain(Float.isNaN(fraction)?1:gain(fraction));snapshot();return;
        }
        output.gain(1);
        if(!Float.isNaN(fraction)) {
            int requested=Math.round(fraction*max());
            if(requested==0 && observed>0 && preZero<0)preZero=observed;
            if(requested!=0)preZero=-1;
            if(requested!=observed)output.index(requested);
            observed=output.index();
            // Fixed-volume/unsupported routes may ignore setStreamVolume.
            // Attenuate locally instead of silently discarding the sender mute.
            if(observed!=requested)output.gain(gain(fraction));
        }
        snapshot();
    }
    void poll(long now) {
        if(!active)return;
        if(target>=0 && now>=deadline)endDrive();
        int actual=output.index();
        if(actual!=observed) {
            int hint=actual>observed?1:-1;
            observed=actual;
            if(actual!=0)preZero=-1;
            if(sync) {
                boolean pending=target>=0;
                target=(float)actual/max();direction=0;steps=0;
                if(!pending) {
                    if(Float.isNaN(fraction))send(hint,now);else step(now);
                }
            }
        }
        snapshot();
    }
    private void step(long now) {
        if(target<0)return;
        float delta=target-fraction;
        int want=Math.abs(delta)<=.033f?0:delta>0?1:-1;
        if(want==0 || direction!=0 && want!=direction || steps>=32)endDrive();
        else send(want,now);
    }
    private void send(int want,long now) {
        if(!output.step(want)) {endDrive();return;}
        direction=want;steps++;deadline=now+800;
    }
    void endDrive() {target=-1;direction=steps=0;deadline=0;}
}
