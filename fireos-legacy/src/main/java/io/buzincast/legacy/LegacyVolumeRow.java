package io.buzincast.legacy;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import static io.buzincast.legacy.LegacyUi.*;

/** A drag previews the finger position. Once released, only the receiver's feedback is shown. */
final class LegacyVolumeRow extends LinearLayout {
    interface Sink {
        void set(float fraction);
        void step(int direction);
    }
    private final Sink sink;
    private final TextView value;
    private final VolumeBar bar;
    private int confirmed;

    LegacyVolumeRow(Context context,boolean sender,Sink sink) {
        super(context);
        this.sink=sink;
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        String tag=sender?"volume-sender":"volume-receiver";
        String label=context.getString(sender?R.string.volume_client:R.string.volume_server);
        TextView title=text(context,label,13,WHITE,false);
        title.setMaxLines(2);title.setEllipsize(TextUtils.TruncateAt.END);
        title.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        addView(title,new LayoutParams(0,-2,1));
        bar=new VolumeBar(context);
        bar.setTag(tag);bar.setContentDescription(label);
        LayoutParams size=new LayoutParams(0,dp(context,48),3);
        size.setMargins(dp(context,10),dp(context,2),dp(context,10),dp(context,2));
        addView(bar,size);
        value=text(context,"",14,MINT,true);
        value.setTag(tag+"-value");value.setGravity(Gravity.END);
        value.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        value.setMinWidth(dp(context,48));
        addView(value,new LayoutParams(-2,-2));
        update(0,false);
    }
    void update(float fraction,boolean enabled) {
        confirmed=Math.max(0,Math.min(100,Math.round(fraction*100)));
        if(!enabled)cancelGesture();
        bar.setEnabled(enabled);
        setAlpha(enabled?1f:.55f);
        if(!bar.dragging)show(confirmed);
    }
    void cancelGesture() {bar.cancel();}
    private void show(int percent) {
        if(bar.getProgress()==percent && value.length()>0)return;
        bar.setProgress(percent);
        value.setText(getContext().getString(R.string.volume_value,percent));
    }

    private final class VolumeBar extends SeekBar {
        private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int slop;
        private float startX,startY,lastRequest;
        private int heldKey;
        private boolean touching,dragging;

        VolumeBar(Context context) {
            super(context);
            slop=ViewConfiguration.get(context).getScaledTouchSlop();
            setMax(100);setSaveEnabled(false);
            focus(this,false);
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
            float x=start+(end-start)*getProgress()/100f;
            paint.setColor(0xff435667);canvas.drawLine(start,y,end,y,paint);
            paint.setColor(MINT);canvas.drawLine(start,y,x,y,paint);
            paint.setColor(isPressed() || hasFocus()?WHITE:MINT);
            canvas.drawCircle(x,y,dp(getContext(),isPressed()?9:7),paint);
        }
        @Override public boolean onKeyDown(int key,KeyEvent event) {
            if(key==KeyEvent.KEYCODE_DPAD_LEFT || key==KeyEvent.KEYCODE_DPAD_RIGHT) {
                if(isEnabled() && isShown()) {
                    if(event.getRepeatCount()==0) {cancel();heldKey=key;}
                    // A repeat after losing ownership must not target the next sender.
                    if(heldKey==key)sink.step(key==KeyEvent.KEYCODE_DPAD_RIGHT?1:-1);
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
            info.setText(LegacyVolumeRow.this.value.getText());
            if(isEnabled()) {
                if(getProgress()>0)info.addAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
                if(getProgress()<100)info.addAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
            }
        }
        @Override public boolean performAccessibilityAction(int action,Bundle arguments) {
            if(action==AccessibilityNodeInfo.ACTION_SCROLL_FORWARD || action==AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) {
                if(!isEnabled() || !isShown())return false;
                cancel();
                sink.step(action==AccessibilityNodeInfo.ACTION_SCROLL_FORWARD?1:-1);
                return true;
            }
            return super.performAccessibilityAction(action,arguments);
        }
        void cancel() {
            heldKey=0;
            if(!touching)return;
            if(dragging && getParent()!=null)getParent().requestDisallowInterceptTouchEvent(false);
            touching=dragging=false;setPressed(false);show(confirmed);
        }
        private void move(float x) {
            int width=getWidth()-getPaddingLeft()-getPaddingRight();
            if(width<=0)return;
            float fraction=Math.max(0f,Math.min(1f,(x-getPaddingLeft())/width));
            if(getLayoutDirection()==LAYOUT_DIRECTION_RTL)fraction=1-fraction;
            if(fraction==lastRequest)return;
            lastRequest=fraction;
            show(Math.round(100*fraction));
            sink.set(fraction);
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
                    cancel();requestFocusFromTouch();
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
}
