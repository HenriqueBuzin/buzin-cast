package io.buzincast.legacy;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.SeekBar;
import static io.buzincast.legacy.LegacyUi.*;

/** TV slider with direction keys, accessible steps and cancellable horizontal input. */
abstract class LegacySlider extends SeekBar {
    abstract void step(int direction);
    abstract void change(float fraction);
    abstract void finished(boolean committed);
    abstract CharSequence label();

    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Palette colors;
    private final int slop;
    private float startX,startY,lastRequest;
    private int heldKey;
    private boolean touching;
    boolean dragging;

    LegacySlider(Context context,int maximum) {
        this(context,maximum,palette(context));
    }
    LegacySlider(Context context,int maximum,Palette colors) {
        super(context);
        this.colors=colors;
        slop=ViewConfiguration.get(context).getScaledTouchSlop();
        setMax(maximum);setSaveEnabled(false);
        focus(this,false,colors);
        // Only completed horizontal gestures and taps should take focus.
        setOnTouchListener(null);
        int inset=dp(context,16);
        setPadding(inset,0,inset,0);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(dp(context,4));
    }
    @Override protected void onDraw(Canvas canvas) {
        // Explicit mirroring keeps API17's track and touch coordinates aligned.
        float left=getPaddingLeft(),right=getWidth()-getPaddingRight(),y=getHeight()/2f;
        boolean rtl=getLayoutDirection()==LAYOUT_DIRECTION_RTL;
        float start=rtl?right:left,end=rtl?left:right;
        float x=start+(end-start)*getProgress()/(float)getMax();
        paint.setColor(colors.outline);canvas.drawLine(start,y,end,y,paint);
        paint.setColor(colors.accent);canvas.drawLine(start,y,x,y,paint);
        paint.setColor(isPressed() || hasFocus()?colors.text:colors.accent);
        canvas.drawCircle(x,y,dp(getContext(),isPressed()?9:7),paint);
    }
    @Override public boolean onKeyDown(int key,KeyEvent event) {
        if(key==KeyEvent.KEYCODE_DPAD_LEFT || key==KeyEvent.KEYCODE_DPAD_RIGHT) {
            if(isEnabled() && isShown()) {
                if(event.getRepeatCount()==0) {cancel();heldKey=key;}
                // A repeat after losing ownership must not target the next media item.
                if(heldKey==key)step(key==KeyEvent.KEYCODE_DPAD_RIGHT?1:-1);
            }
            return true;
        }
        return super.onKeyDown(key,event);
    }
    @Override public boolean onKeyUp(int key,KeyEvent event) {
        if(key==KeyEvent.KEYCODE_DPAD_LEFT || key==KeyEvent.KEYCODE_DPAD_RIGHT) {
            if(key==heldKey)heldKey=0;
            return true;
        }
        return super.onKeyUp(key,event);
    }
    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setText(label());
        if(isEnabled()) {
            if(getProgress()>0)info.addAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
            if(getProgress()<getMax())info.addAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
        }
    }
    @Override public boolean performAccessibilityAction(int action,Bundle arguments) {
        if(action==AccessibilityNodeInfo.ACTION_SCROLL_FORWARD || action==AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) {
            if(!isEnabled() || !isShown())return false;
            cancel();
            step(action==AccessibilityNodeInfo.ACTION_SCROLL_FORWARD?1:-1);
            return true;
        }
        return super.performAccessibilityAction(action,arguments);
    }
    void cancel() {finish(false);}
    private void finish(boolean committed) {
        heldKey=0;
        if(!touching)return;
        if(dragging && getParent()!=null)getParent().requestDisallowInterceptTouchEvent(false);
        touching=dragging=false;setPressed(false);finished(committed);
    }
    private void move(float x) {
        int width=getWidth()-getPaddingLeft()-getPaddingRight();
        if(width<=0)return;
        float fraction=Math.max(0f,Math.min(1f,(x-getPaddingLeft())/width));
        if(getLayoutDirection()==LAYOUT_DIRECTION_RTL)fraction=1-fraction;
        if(fraction==lastRequest)return;
        lastRequest=fraction;
        change(fraction);
    }
    @Override public boolean onTouchEvent(MotionEvent event) {
        if(!isEnabled() || !isShown()) {cancel();return false;}
        int action=event.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN) {
            cancel();touching=true;lastRequest=Float.NaN;
            startX=event.getX();startY=event.getY();
            return true;
        }
        if(!touching)return true;
        if(action==MotionEvent.ACTION_CANCEL || event.getPointerCount()!=1) {cancel();return true;}
        if(action!=MotionEvent.ACTION_MOVE && action!=MotionEvent.ACTION_UP)return true;
        float x=event.getX();
        if(!dragging) {
            float dx=Math.abs(x-startX),dy=Math.abs(event.getY()-startY);
            if(dy>slop && dy>=dx) {cancel();return true;}
            if(dx>slop) {
                dragging=true;setPressed(true);
                if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent(true);
            }
        }
        if(action==MotionEvent.ACTION_UP) {
            boolean tap=!dragging;
            move(x);
            if(touching) {
                finish(true);requestFocusFromTouch();
                if(tap)performClick();
            }
        } else if(dragging)move(x);
        return true;
    }
    @Override public boolean performClick() {super.performClick();return true;}
    @Override protected void onFocusChanged(boolean focused,int direction,Rect previous) {
        if(!focused)cancel();
        super.onFocusChanged(focused,direction,previous);
    }
    @Override public void onWindowFocusChanged(boolean focused) {
        if(!focused)cancel();
        super.onWindowFocusChanged(focused);
    }
    @Override protected void onDetachedFromWindow() {cancel();super.onDetachedFromWindow();}
}
