package io.buzincast.legacy;

/** Fullscreen is a per-stream user choice, independent of the decoder's Surface. */
final class LegacyPresentation {
    private boolean mirroring,fullscreen;
    boolean update(boolean hasVideo,boolean urlActive,boolean pinVisible,boolean automatic) {
        boolean active=hasVideo && !urlActive;
        boolean started=active && !mirroring;
        mirroring=active;
        if(!active || pinVisible)fullscreen=false;
        else if(started && automatic)fullscreen=true;
        return urlActive && hasVideo || fullscreen;
    }
    boolean mirroring() {return mirroring;}
    boolean enter() {if(!mirroring)return false;fullscreen=true;return true;}
    void exit() {fullscreen=false;}
    void reset() {mirroring=fullscreen=false;}
}
