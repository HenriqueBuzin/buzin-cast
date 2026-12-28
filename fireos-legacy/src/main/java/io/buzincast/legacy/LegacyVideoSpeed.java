package io.buzincast.legacy;

/** One open selector. Keep consecutive key presses relative to the last local request
 * while the player's previous state is still in transit. */
final class LegacyVideoSpeed {
    private static final int MIN=20,MAX=400,STEP=10;
    static final int RANGE=MAX-MIN;
    private static final long CONFIRM_MS=500;
    private float rate=1;
    private boolean skip;
    private long rateUntil,skipUntil;

    static float[] presets() {
        return new float[]{.2f,.25f,.5f,.75f,1,1.25f,1.5f,2,2.5f,3,3.5f,4};
    }
    float rate() {return rate;}
    boolean skip() {return skip;}
    int progress() {return Math.round(rate*100)-MIN;}

    void update(float speed,boolean skipSilence,long now) {
        if((speed==rate || now>=rateUntil) && valid(speed)) {rate=speed;rateUntil=0;}
        if(skipSilence==skip || now>=skipUntil) {skip=skipSilence;skipUntil=0;}
    }
    private boolean valid(float speed) {return speed>=MIN/100f && speed<=MAX/100f;}
    boolean select(float speed,long now) {
        if(!valid(speed) || speed==rate)return false;
        rate=speed;rateUntil=now+CONFIRM_MS;return true;
    }
    boolean step(int direction,long now) {
        if(direction!=-1 && direction!=1)return false;
        int value=Math.round(rate*100)+direction*STEP;
        return select(Math.min(MAX,Math.max(MIN,value))/100f,now);
    }
    boolean slide(float fraction,long now) {
        if(!(fraction>=0 && fraction<=1))return false;
        return select((MIN+Math.round(fraction*(RANGE/STEP))*STEP)/100f,now);
    }
    void skip(boolean enabled,long now) {skip=enabled;skipUntil=now+CONFIRM_MS;}
}
