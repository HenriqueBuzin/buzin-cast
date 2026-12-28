package io.buzincast.legacy;

/** Per-item video controls. Player snapshots never extend an existing idle deadline. */
final class LegacyVideoOverlay {
    static final long HIDE_MS=4000;
    private Object item;
    private boolean active,visible,pinned,touched;
    private long hideAt,feedbackUntil,offset,target;
    private boolean tapFeedback;
    private int heldDirection;

    boolean visible() {return visible;}
    boolean feedback() {return feedbackUntil!=0 && offset!=0;}
    long offset() {return offset;}
    long target() {return target;}
    long nextDeadline() {
        if(hideAt==0)return feedbackUntil;
        return feedbackUntil==0?hideAt:Math.min(hideAt,feedbackUntil);
    }
    void update(Object next,boolean videoReady,boolean playing,boolean busy,long now) {
        if(next!=item) {
            item=next;active=visible=pinned=touched=false;heldDirection=0;
            hideAt=feedbackUntil=offset=0;
        }
        if(item==null)return;
        if(!videoReady) {
            // Loading and audio-only streams must keep their controls reachable.
            visible=true;heldDirection=0;hideAt=feedbackUntil=0;return;
        }
        if(!active) {active=true;visible=false;}
        pinned=!playing || busy;
        if(pinned || touched)hideAt=0;
        else if(visible && hideAt==0)hideAt=now+HIDE_MS;
        expire(now);
    }
    void expire(long now) {
        if(hideAt!=0 && now>=hideAt) {visible=false;hideAt=0;}
        if(feedbackUntil!=0 && now>=feedbackUntil)feedbackUntil=offset=0;
    }
    void reveal(long now) {
        if(!active)return;
        visible=true;heldDirection=0;
        hideAt=pinned || touched?0:now+HIDE_MS;
        feedbackUntil=offset=0;
    }
    void toggle(long now) {
        if(!active)return;
        if(visible) {visible=false;hideAt=0;}
        else reveal(now);
    }
    void touch(boolean down,long now) {
        if(!active || (!visible && down))return;
        touched=down;
        if(visible)reveal(now);
    }
    boolean press(int direction,boolean repeat) {
        if(!active || visible || (direction!=1 && direction!=-1))return false;
        if(!repeat)heldDirection=direction;
        return heldDirection==direction;
    }
    void releaseKey() {heldDirection=0;}
    void seek(int direction,boolean tap,long position,long now) {
        if(!active || (direction!=1 && direction!=-1))return;
        if(now>=feedbackUntil || tapFeedback!=tap || tap && direction*offset<0)offset=0;
        tapFeedback=tap;
        offset+=direction*10000L;
        target=position;
        feedbackUntil=now+(tap?750:1000);
    }
    void drag(long start,long position,long now) {
        if(!active)return;
        offset=position-start;target=position;tapFeedback=true;feedbackUntil=now+750;
    }
    void clearFeedback() {feedbackUntil=offset=0;}
}
