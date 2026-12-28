package io.buzincast.legacy;

import android.app.Activity;
import android.app.Instrumentation;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.TextView;
import io.buzincast.fireos3probe.LegacyUrlPlayer;
import java.util.concurrent.atomic.AtomicReference;

/** Exercise the same playback controls with TV keys and touch through the window. */
final class LegacyOverlayScenario {
    interface PausedSnapshot {void check(long positionMs) throws Exception;}
    private interface Condition {boolean test();}
    private static void await(Instrumentation runner,String message,long timeout,Condition check) {
        long end=SystemClock.uptimeMillis()+timeout;
        AtomicReference<Boolean> ready=new AtomicReference<>();
        AtomicReference<Throwable> failure=new AtomicReference<>();
        do {
            runner.runOnMainSync(()-> {
                try {ready.set(check.test());}catch(Throwable e) {failure.set(e);}
            });
            if(failure.get()!=null)throw new AssertionError(failure.get());
            if(ready.get())return;
            SystemClock.sleep(20);
        } while(SystemClock.uptimeMillis()<end);
        throw new AssertionError(message);
    }
    private static View find(Activity activity,String tag) {
        return activity.findViewById(android.R.id.content).findViewWithTag(tag);
    }
    private static boolean controls(Activity activity,boolean visible) {
        View bar=find(activity,"url-controls");
        if(!activity.hasWindowFocus() || bar==null)return false;
        if(visible)return bar.isShown() && bar.getWidth()>0;
        View touch=find(activity,"url-video-touch");
        return bar.getVisibility()==View.GONE && touch!=null && touch.isShown() && touch.getWidth()>0;
    }
    static void hidden(Instrumentation runner,Activity activity) {
        runner.waitForIdleSync();
        await(runner,"Video controls were not hidden over an active video",3000,()->controls(activity,false));
    }
    static void visible(Instrumentation runner,Activity activity) {
        await(runner,"Playback controls did not appear",3000,()->controls(activity,true));
    }
    static void reveal(Instrumentation runner,Activity activity,int key) {
        hidden(runner,activity);
        runner.sendKeyDownUpSync(key);
        await(runner,"Key "+key+" did not reveal and focus Play/Pause",3000,()-> {
            View toggle=find(activity,"url-toggle");
            return controls(activity,true) && toggle!=null && toggle.isEnabled() && toggle.hasFocus();
        });
    }
    static void ensureVisible(Instrumentation runner,Activity activity) {
        runner.waitForIdleSync();
        AtomicReference<Boolean> needsKey=new AtomicReference<>();
        await(runner,"Video controls did not finish layout",3000,()-> {
            needsKey.set(controls(activity,false));
            return needsKey.get() || controls(activity,true);
        });
        if(needsKey.get())reveal(runner,activity,KeyEvent.KEYCODE_DPAD_CENTER);
    }
    private static boolean paused(LegacyReceiverService service,Object owner,long position) {
        LegacyUrlPlayer.State value=service.urlState();
        return value!=null && value.itemId==owner && value.phase==LegacyUrlPlayer.Phase.READY &&
            !value.playing && !value.buffering && value.seekable && Math.abs(value.positionMs-position)<=250;
    }
    private static int[] point(Instrumentation runner,Activity activity,float fraction) {
        int[] point=new int[2];
        runner.runOnMainSync(()-> {
            View content=activity.findViewById(android.R.id.content);
            content.getLocationOnScreen(point);
            point[0]+=Math.round(content.getWidth()*fraction);point[1]+=content.getHeight()/2;
        });
        return point;
    }
    private static void pointer(Instrumentation runner,long down,int action,int x,int y) {
        MotionEvent event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x,y,0);
        try {runner.sendPointerSync(event);}finally {event.recycle();}
    }
    private static void tap(Instrumentation runner,Activity activity,int count) {
        tap(runner,activity,count,.5f);
    }
    private static void tap(Instrumentation runner,Activity activity,int count,float fraction) {
        int[] point=point(runner,activity,fraction);
        for(int i=0;i<count;i++) {
            if(i>0)SystemClock.sleep(75);
            long down=SystemClock.uptimeMillis();
            pointer(runner,down,MotionEvent.ACTION_DOWN,point[0],point[1]);
            pointer(runner,down,MotionEvent.ACTION_UP,point[0],point[1]);
        }
    }
    private static void drag(Instrumentation runner,Activity activity,int direction) {
        int[] start=point(runner,activity,.5f);
        int end=start[0]+direction*100;
        long down=SystemClock.uptimeMillis();
        pointer(runner,down,MotionEvent.ACTION_DOWN,start[0],start[1]);
        try {
            SystemClock.sleep(80);
            pointer(runner,down,MotionEvent.ACTION_MOVE,end-direction,start[1]);
            runner.waitForIdleSync();
            SystemClock.sleep(60);
            pointer(runner,down,MotionEvent.ACTION_MOVE,end,start[1]);
            runner.waitForIdleSync();
        } finally {pointer(runner,down,MotionEvent.ACTION_UP,end,start[1]);}
    }
    private static void seek(Instrumentation runner,Activity activity,LegacyReceiverService service,Object owner,
                             int key,String sign,long target) {
        long start=SystemClock.uptimeMillis();
        runner.sendKeyDownUpSync(key);
        await(runner,"Missing hidden seek feedback for "+sign+"10",1500,()-> {
            TextView label=(TextView)find(activity,"url-seek-feedback");
            if(!controls(activity,false) || label==null || !label.isShown())return false;
            String text=label.getText().toString().replaceAll("[\\p{Cf}\\s]","");
            return text.startsWith(sign+"10") && text.endsWith(target==0?"0:00":"0:10");
        });
        await(runner,"Hidden seek feedback did not expire",2500,()-> {
            View label=find(activity,"url-seek-feedback");
            return label==null || !label.isShown();
        });
        if(SystemClock.uptimeMillis()-start<750)throw new AssertionError("Seek feedback disappeared too early");
        await(runner,"Hidden seek changed pause, item or controls, or missed "+target+" ms",5000,
            ()->controls(activity,false) && paused(service,owner,target));
    }
    static void check(Instrumentation runner,Activity activity,LegacyReceiverService service,Object owner,
                      PausedSnapshot snapshot) throws Exception {
        hidden(runner,activity);
        seek(runner,activity,service,owner,KeyEvent.KEYCODE_DPAD_RIGHT,"+",10000);
        snapshot.check(10000);
        seek(runner,activity,service,owner,KeyEvent.KEYCODE_DPAD_LEFT,"-",0);
        snapshot.check(0);
        for(int direction:new int[]{1,-1}) {
            tap(runner,activity,2,direction>0?.75f:.25f);
            await(runner,"Side double tap missed the 10 s jump",5000,
                ()->controls(activity,false) && paused(service,owner,direction>0?10000:0));
        }
        for(int direction:new int[]{1,-1}) {
            drag(runner,activity,direction);
            await(runner,"100 px drag missed the 5 s jump",5000,
                ()->controls(activity,false) && paused(service,owner,direction>0?5000:0));
        }
        snapshot.check(0);
        tap(runner,activity,2);
        await(runner,"Center double tap did not resume with controls hidden",5000,()-> {
            LegacyUrlPlayer.State state=service.urlState();
            return state!=null && state.itemId==owner && state.playing && state.positionMs>=500 && controls(activity,false);
        });
        runner.sendKeyDownUpSync(KeyEvent.KEYCODE_MEDIA_PAUSE);
        visible(runner,activity);
        await(runner,"Media Pause did not pause",5000,()-> {
            LegacyUrlPlayer.State state=service.urlState();
            return state!=null && state.itemId==owner && !state.playing && !state.buffering;
        });
        long position=LegacyUrlScenario.pausedPosition(runner,service);
        // Cross the four-second playback timeout while paused, with no further input.
        SystemClock.sleep(4400);
        await(runner,"Paused controls expired or video resumed",500,()->controls(activity,true) && paused(service,owner,position));
        LegacyVideoScaleScenario.check(runner,activity);
        await(runner,"Changing video size altered playback",500,()->controls(activity,true) && paused(service,owner,position));
        snapshot.check(position);
        tap(runner,activity,1);hidden(runner,activity);
        tap(runner,activity,1);visible(runner,activity);
        for(int key:new int[]{KeyEvent.KEYCODE_DPAD_UP,KeyEvent.KEYCODE_DPAD_DOWN,KeyEvent.KEYCODE_ENTER,KeyEvent.KEYCODE_DPAD_CENTER}) {
            tap(runner,activity,1);
            reveal(runner,activity,key);
            await(runner,"Reveal key changed the paused video",500,()->paused(service,owner,position));
        }
        snapshot.check(position);
        // The second OK acts on the focused button. Regular player ticks must not extend the timer.
        long start=SystemClock.uptimeMillis();
        runner.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
        await(runner,"Focused OK did not start playback",3000,()-> {
            LegacyUrlPlayer.State state=service.urlState();
            return state!=null && state.itemId==owner && state.playing && controls(activity,true);
        });
        await(runner,"Playback controls did not expire",6000,()-> {
            LegacyUrlPlayer.State state=service.urlState();
            return state!=null && state.itemId==owner && state.playing && controls(activity,false);
        });
        if(SystemClock.uptimeMillis()-start<3750)throw new AssertionError("Playback controls expired before four seconds");
    }
}
