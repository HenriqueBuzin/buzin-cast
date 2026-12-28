package io.buzincast.legacy;

/** Size the URL frame in physical pixels without changing its decoder surface. */
final class LegacyVideoScale {
    enum Mode {BEST_FIT, STRETCH, CROP, HUNDRED_PERCENT}
    static final class Frame {
        final float x,y,width,height;
        Frame(int w,int h,float width,float height) {
            this.x=(w-width)/2;this.y=(h-height)/2;
            this.width=width;this.height=height;
        }
    }
    private Object item;
    private Mode mode=Mode.BEST_FIT;
    private float zoom=1;
    private boolean zooming;
    private long indicatorUntil;

    void update(Object next) {
        if(item==next)return;
        item=next;mode=Mode.BEST_FIT;zoom=1;zooming=false;indicatorUntil=0;
    }
    Mode mode() {return mode;}
    boolean zooming() {return zooming;}
    int percent() {return (int)(zoom*100);}
    void next(long now) {
        if(item==null)return;
        Mode[] modes=Mode.values();
        mode=modes[(mode.ordinal()+1)%modes.length];
        zoom=1;zooming=false;indicatorUntil=now+1000;
    }
    long deadline(long now) {return indicatorUntil>now?indicatorUntil:0;}
    void zoom(float factor,long durationMs) {
        if(item==null || durationMs<=0 || factor<=0 || Float.isNaN(factor) || Float.isInfinite(factor))return;
        zoom=Math.max(.25f,Math.min(4f,zoom*factor));
        zooming=true;
    }
    void finishZoom() {zooming=false;}
    Frame frame(int w,int h,int sourceWidth,int sourceHeight) {
        if(w<=0 || h<=0 || sourceWidth<=0 || sourceHeight<=0)return null;
        float sx=(float)w/sourceWidth,sy=(float)h/sourceHeight;
        switch(mode) {
            case STRETCH:return new Frame(w,h,w*zoom,h*zoom);
            case HUNDRED_PERCENT:return new Frame(w,h,sourceWidth*zoom,sourceHeight*zoom);
            default:
                float scale=(mode==Mode.CROP?Math.max(sx,sy):Math.min(sx,sy))*zoom;
                return new Frame(w,h,sourceWidth*scale,sourceHeight*scale);
        }
    }
}
