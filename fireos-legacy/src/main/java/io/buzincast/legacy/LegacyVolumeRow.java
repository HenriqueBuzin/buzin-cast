package io.buzincast.legacy;

import android.content.Context;
import android.text.TextUtils;
import android.view.Gravity;
import android.widget.LinearLayout;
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
        Palette colors=palette(context);
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        String tag=sender?"volume-sender":"volume-receiver";
        String label=context.getString(sender?R.string.volume_client:R.string.volume_server);
        TextView title=text(context,label,13,colors.text,false);
        title.setMaxLines(2);title.setEllipsize(TextUtils.TruncateAt.END);
        title.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        addView(title,new LayoutParams(0,-2,1));
        bar=new VolumeBar(context);
        bar.setTag(tag);bar.setContentDescription(label);
        LayoutParams size=new LayoutParams(0,dp(context,48),3);
        size.setMargins(dp(context,10),dp(context,2),dp(context,10),dp(context,2));
        addView(bar,size);
        value=text(context,"",14,colors.accent,true);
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

    private final class VolumeBar extends LegacySlider {
        VolumeBar(Context context) {super(context,100);}
        @Override void step(int direction) {sink.step(direction);}
        @Override void change(float fraction) {
            show(Math.round(100*fraction));
            sink.set(fraction);
        }
        @Override void finished(boolean committed) {show(confirmed);}
        @Override CharSequence label() {return value.getText();}
    }
}
