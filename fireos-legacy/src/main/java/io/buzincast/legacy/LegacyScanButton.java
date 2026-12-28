package io.buzincast.legacy;

import android.content.Context;
import android.graphics.Rect;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.widget.Button;
import io.buzincast.fireos3probe.LegacyDacp;

/** A held audio scan is a pair of DACP commands, unlike a URL seek. */
final class LegacyScanButton extends Button {
    interface Sink {void command(LegacyDacp.Command command);}
    private static final int TOUCH=-1;
    private final Sink sink;
    private final LegacyDacp.Command direction;
    private final LegacyUi.Palette colors;
    private int held;

    LegacyScanButton(Context context,boolean forward,Sink sink) {
        super(context);
        this.sink=sink;
        colors=LegacyUi.palette(context);
        direction=forward?LegacyDacp.Command.FAST_FORWARD:LegacyDacp.Command.REWIND;
        setTag(forward?"sender-forward":"sender-rewind");
        setText(forward?"▶▶":"◀◀");setTextSize(14);setTextColor(colors.text);
        setContentDescription(context.getString(forward?R.string.cd_fast_forward:R.string.cd_rewind));
        setPadding(0,0,0,0);setClickable(true);LegacyUi.focus(this,false);
    }
    private void begin(int input) {
        if(held!=0)return;
        held=input;setPressed(true);setTextColor(colors.accent);
        sink.command(direction);
    }
    private void release() {
        if(held==0)return;
        held=0;setPressed(false);setTextColor(colors.text);
        sink.command(LegacyDacp.Command.RESUME);
    }
    @Override public boolean performClick() {
        if(!isEnabled() || !isShown())return false;
        super.performClick();
        // Accessibility services can invoke a click without a preceding press.
        if(held==0)begin(TOUCH);
        release();return true;
    }
    @Override public boolean onTouchEvent(MotionEvent event) {
        if(!isEnabled())return false;
        int action=event.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN) {
            requestFocusFromTouch();begin(TOUCH);
        } else if(held==TOUCH) {
            if(action==MotionEvent.ACTION_UP)performClick();
            else if(action==MotionEvent.ACTION_CANCEL || action==MotionEvent.ACTION_POINTER_DOWN ||
                    action==MotionEvent.ACTION_MOVE && (event.getX()<0 || event.getX()>=getWidth() ||
                    event.getY()<0 || event.getY()>=getHeight()))release();
        }
        return true;
    }
    private static boolean select(int key) {
        return key==KeyEvent.KEYCODE_DPAD_CENTER || key==KeyEvent.KEYCODE_ENTER ||
            key==KeyEvent.KEYCODE_NUMPAD_ENTER || key==KeyEvent.KEYCODE_BUTTON_A;
    }
    @Override public boolean onKeyDown(int key,KeyEvent event) {
        if(!select(key))return super.onKeyDown(key,event);
        if(isEnabled() && event.getRepeatCount()==0)begin(key);
        return true;
    }
    @Override public boolean onKeyUp(int key,KeyEvent event) {
        if(!select(key))return super.onKeyUp(key,event);
        if(held==key) {if(event.isCanceled())release();else performClick();}
        return true;
    }
    @Override protected void onFocusChanged(boolean focused,int direction,Rect previous) {
        if(!focused)release();
        super.onFocusChanged(focused,direction,previous);
    }
    @Override public void onWindowFocusChanged(boolean focused) {
        if(!focused)release();
        super.onWindowFocusChanged(focused);
    }
    @Override protected void onDetachedFromWindow() {release();super.onDetachedFromWindow();}
}
