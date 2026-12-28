package io.buzincast.legacy;

import android.content.Context;
import android.os.Build;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewConfiguration;

/** Gestures on the video itself, separate from the controls and decoder surface. */
final class LegacyVideoTouch extends View {
    interface Sink {
        void toggle();
        void doubleTap(int direction);
        void drag(float dx);
        void finishDrag(boolean committed);
        void zoom(float factor);
        void finishZoom();
    }
    private final Sink sink;
    private final ScaleGestureDetector scale;
    private final int slop,doubleSlop;
    private float startX,startY,lastDx;
    private long firstUp;
    private boolean touching,dragging,pending,second,pinching;
    private final Runnable confirmTap=()-> {
        if(!pending)return;
        pending=false;
        performClick();
    };

    LegacyVideoTouch(Context context,Sink sink) {
        super(context);
        this.sink=sink;
        ViewConfiguration config=ViewConfiguration.get(context);
        slop=config.getScaledTouchSlop();doubleSlop=config.getScaledDoubleTapSlop();
        scale=new ScaleGestureDetector(context,new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector detector) {
                float factor=detector.getScaleFactor();
                if(pinching && factor>0 && factor!=1 && !Float.isInfinite(factor))sink.zoom(factor);
                return true;
            }
        });
        // A double tap is a playback action. Zoom requires exactly two fingers.
        if(Build.VERSION.SDK_INT>=19)scale.setQuickScaleEnabled(false);
        setClickable(true);
    }
    boolean dragging() {return dragging || pinching;}
    void cancel() {
        if(pending) {removeCallbacks(confirmTap);pending=false;}
        finish(false);
        if(pinching) {
            pinching=false;
            if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent(false);
            sink.finishZoom();
        }
    }
    private void finish(boolean committed) {
        boolean wasDragging=dragging;
        touching=dragging=second=false;
        if(wasDragging) {
            if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent(false);
            sink.finishDrag(committed);
        }
    }
    @Override public boolean performClick() {
        if(!isEnabled() || !isShown() || !hasWindowFocus())return false;
        super.performClick();
        sink.toggle();
        return true;
    }
    @Override public boolean onTouchEvent(MotionEvent event) {
        if(!isEnabled() || !isShown() || !hasWindowFocus()) {cancel();return false;}
        int action=event.getActionMasked();
        if(action==MotionEvent.ACTION_CANCEL || event.getPointerCount()>2) {cancel();return true;}
        float x=event.getX(),y=event.getY(),dx=x-startX,dy=y-startY;
        if(action==MotionEvent.ACTION_DOWN) {
            // startX/startY still identify the first tap until the next down.
            long interval=event.getEventTime()-firstUp;
            boolean pair=pending && interval>=0 && interval<=ViewConfiguration.getDoubleTapTimeout() &&
                dx*dx+dy*dy<=(float)doubleSlop*doubleSlop;
            boolean confirmPrevious=pending && !pair;
            cancel();
            touching=true;second=pair;startX=x;startY=y;lastDx=Float.NaN;
            scale.onTouchEvent(event);
            if(confirmPrevious)performClick();
            return true;
        }
        if(action==MotionEvent.ACTION_POINTER_DOWN) {
            // A horizontal seek that already crossed slop owns this gesture.
            if(!touching || dragging || event.getPointerCount()!=2) {cancel();return true;}
            finish(false);
            pinching=true;
            if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent(true);
        }
        if(pinching) {
            if(event.getPointerCount()!=2) {cancel();return true;}
            scale.onTouchEvent(event);
            // The remaining finger cannot start a new gesture without another DOWN.
            if(action==MotionEvent.ACTION_POINTER_UP)cancel();
            return true;
        }
        if(event.getPointerCount()!=1) {cancel();return true;}
        if(!touching || (action!=MotionEvent.ACTION_MOVE && action!=MotionEvent.ACTION_UP))return true;
        if(Math.abs(dy)>slop && Math.abs(dy)>=Math.abs(dx)) {cancel();return true;}
        if(!dragging && Math.abs(dx)>slop) {
            dragging=true;
            if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent(true);
        }
        if(dragging) {
            if(dx!=lastDx) {lastDx=dx;sink.drag(dx);}
            if(action==MotionEvent.ACTION_UP && dragging)finish(true);
        } else if(action==MotionEvent.ACTION_UP) {
            boolean pair=second;
            finish(false);
            if(event.getEventTime()-event.getDownTime()>=ViewConfiguration.getLongPressTimeout())return true;
            if(pair) {
                // These zones follow the video, even in right-to-left locales.
                sink.doubleTap(x<getWidth()*.35f?-1:x>getWidth()*.65f?1:0);
            } else {
                firstUp=event.getEventTime();pending=true;
                postDelayed(confirmTap,ViewConfiguration.getDoubleTapTimeout());
            }
        }
        return true;
    }
    @Override public void setEnabled(boolean enabled) {
        if(!enabled)cancel();
        super.setEnabled(enabled);
    }
    @Override protected void onVisibilityChanged(View changed,int visibility) {
        if(visibility!=VISIBLE)cancel();
        super.onVisibilityChanged(changed,visibility);
    }
    @Override public void onWindowFocusChanged(boolean focused) {
        if(!focused)cancel();
        super.onWindowFocusChanged(focused);
    }
    @Override protected void onDetachedFromWindow() {cancel();super.onDetachedFromWindow();}
}
