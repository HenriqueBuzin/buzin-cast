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
    // Match the TV welcome/connecting distinction: a listener without peers
    // still shows the welcome screen, and audio/URL/PIN take precedence.
    boolean idlePreview(boolean enabled,boolean running,int connections,boolean audio,
                        boolean alternatePlayback,boolean challenge) {
        return enabled && running && connections>0 && !mirroring && !audio && !alternatePlayback && !challenge;
    }
    boolean enter() {if(!mirroring)return false;fullscreen=true;return true;}
    void exit() {fullscreen=false;}
    void reset() {mirroring=fullscreen=false;}
}
