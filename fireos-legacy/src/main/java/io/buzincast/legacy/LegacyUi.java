package io.buzincast.legacy;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Platform Views keep focus and selected destination independent on API17. */
final class LegacyUi {
    /** Immutable per-window corporate colors. The orange UI tint is adapted
     * for readability; the product mark and corporate PNGs retain the exact corporate colors. */
    static final class Palette {
        final boolean light;
        final int background,sidebar,surface,card,outline,muted,text,accent,onAccent,accentPanel,focusedPanel,gradient,error,errorPanel,errorOutline;
        Palette(boolean light,int background,int sidebar,int surface,int card,int outline,int muted,int text,int accent,
                int onAccent,int accentPanel,int focusedPanel,int gradient,int error,int errorPanel,int errorOutline) {
            this.light=light;this.background=background;this.sidebar=sidebar;this.surface=surface;this.card=card;this.outline=outline;
            this.muted=muted;this.text=text;this.accent=accent;this.onAccent=onAccent;this.accentPanel=accentPanel;
            this.focusedPanel=focusedPanel;this.gradient=gradient;this.error=error;this.errorPanel=errorPanel;
            this.errorOutline=errorOutline;
        }
    }
    static final Palette DARK=new Palette(false,0xff1a1a1a,0xff151515,0xff252525,0xff2a2a2a,0xff4d4d4d,
        0xffc4c4c6,0xfff2f2f2,0xffff906d,0xff1a1a1a,0xff3b211b,0xff50281e,0xff2a211e,
        0xffffb4ab,0xff392321,0xff915952);
    static final Palette LIGHT=new Palette(true,0xfff2f2f2,0xffe9e9e9,0xffffffff,0xffe7e7e7,0xff858585,
        0xff525252,0xff1a1a1a,0xffb52e06,0xffffffff,0xffffe5dc,0xfffad8cb,0xfffff2ed,
        0xffb3261e,0xfffce8e6,0xffb3261e);
    // The calibration guide and captions are functional video surfaces, not
    // decorative brand artwork. Retain the established high-contrast guide.
    static final int GUIDE_ACCENT=0xff7cf4cd,VIDEO_BLACK=0xff000000,VIDEO_WHITE=0xfff2f2f2,VIDEO_MUTED=0xffc4c4c6;
    interface PaletteHost { Palette uiPalette(); }
    static Palette palette(Context context) {
        while(context!=null) {
            if(context instanceof PaletteHost)return ((PaletteHost)context).uiPalette();
            if(!(context instanceof ContextWrapper))break;
            Context base=((ContextWrapper)context).getBaseContext();
            if(base==context)break;
            context=base;
        }
        return DARK;
    }
    static Palette resolvePalette(String preference,int uiMode) {
        boolean light="light".equals(preference) || ("system".equals(preference)
            && (uiMode&Configuration.UI_MODE_NIGHT_MASK)==Configuration.UI_MODE_NIGHT_NO);
        return light?LIGHT:DARK;
    }
    static int dp(Context context,float value) { return Math.round(value*context.getResources().getDisplayMetrics().density); }
    static GradientDrawable shape(Context context,int color,int stroke,int width,int radius) {
        GradientDrawable result=new GradientDrawable(); result.setColor(color); result.setCornerRadius(dp(context,radius));
        if (width>0) result.setStroke(dp(context,width),stroke); return result;
    }
    static void focus(View view,boolean filled) {
        focus(view,filled,palette(view.getContext()));
    }
    static void focus(View view,boolean filled,Palette colors) {
        focus(view,filled,colors.surface,1,colors);
    }
    static void focus(View view,boolean filled,int normalColor,int normalStroke) {
        focus(view,filled,normalColor,normalStroke,palette(view.getContext()));
    }
    private static void focus(View view,boolean filled,int normalColor,int normalStroke,Palette colors) {
        view.setBackground(focusBackground(view.getContext(),filled,normalColor,normalStroke,colors));
        view.setFocusable(true); view.setFocusableInTouchMode(true);
        view.setOnTouchListener((target,event)-> { if (event.getActionMasked()==MotionEvent.ACTION_UP) target.requestFocusFromTouch(); return false; });
    }
    private static StateListDrawable focusBackground(Context context,boolean filled,int normalColor,int normalStroke,Palette colors) {
        StateListDrawable states=new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_focused},shape(context,filled?colors.accent:colors.focusedPanel,filled?colors.text:colors.accent,2,12));
        states.addState(new int[]{android.R.attr.state_selected},shape(context,colors.accentPanel,colors.accent,2,12));
        states.addState(new int[]{},shape(context,filled?colors.accent:normalColor,colors.outline,filled?0:normalStroke,12));
        return states;
    }
    static void styleEditor(EditText input) {
        Context context=input.getContext();Palette colors=palette(context);
        input.setTextColor(colors.text);input.setHintTextColor(colors.muted);
        // Customize the field, not the platform IME or the EditText touch listener.
        input.setBackground(focusBackground(context,false,colors.surface,1,colors));
        input.setPadding(dp(context,12),dp(context,6),dp(context,12),dp(context,6));
    }
    static TextView text(Context context,CharSequence value,int size,int color,boolean bold) {
        TextView text=new TextView(context); text.setText(value); text.setTextSize(size); text.setTextColor(color);
        if (bold) text.setTypeface(Typeface.DEFAULT,Typeface.BOLD); text.setLineSpacing(dp(context,3),1); return text;
    }
    static LinearLayout column(Context context) { LinearLayout result=new LinearLayout(context);result.setOrientation(LinearLayout.VERTICAL);return result; }
    static Button button(Context context,int label,boolean filled,Runnable click) {
        return button(context,label,filled,click,palette(context));
    }
    static Button button(Context context,int label,boolean filled,Runnable click,Palette colors) {
        Button result=new Button(context); result.setText(label); result.setAllCaps(false);result.setTextSize(13);
        result.setTextColor(filled?colors.onAccent:colors.text); result.setPadding(dp(context,16),dp(context,6),dp(context,16),dp(context,6));
        result.setMinHeight(0); result.setMinimumHeight(dp(context,46));focus(result,filled,colors.surface,1,colors);
        result.setOnClickListener(v->click.run()); return result;
    }
    static LinearLayout row(Context context,CharSequence title,CharSequence detail,Runnable click) {
        Palette colors=palette(context);
        LinearLayout row=column(context);row.setPadding(dp(context,16),dp(context,12),dp(context,16),dp(context,12));
        row.addView(text(context,title,15,colors.text,true));
        if (detail!=null && detail.length()>0) row.addView(text(context,detail,12,colors.muted,false));
        focus(row,false);row.setOnClickListener(v->click.run());return row;
    }
    static void addSpaced(LinearLayout parent,View view,int height) {
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,height<0?height:dp(parent.getContext(),height));
        params.bottomMargin=dp(parent.getContext(),10);parent.addView(view,params);
    }
}
