package io.buzincast.legacy;

import android.app.Activity;
import android.app.Instrumentation;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.TextureView;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import java.util.concurrent.atomic.AtomicReference;

/** Exercise the paused 64 by 64 remote-seek fixture through the TV controls. */
final class LegacyVideoScaleScenario {
    private interface Probe {String problem();}

    private static void await(Instrumentation runner,long timeout,Probe probe) {
        long end=SystemClock.uptimeMillis()+timeout;
        AtomicReference<String> problem=new AtomicReference<>();
        AtomicReference<Throwable> failure=new AtomicReference<>();
        do {
            runner.runOnMainSync(()-> {
                try {problem.set(probe.problem());}catch(Throwable error) {failure.set(error);}
            });
            if(failure.get()!=null)throw new AssertionError(failure.get());
            if(problem.get()==null)return;
            SystemClock.sleep(20);
        } while(SystemClock.uptimeMillis()<end);
        throw new AssertionError(problem.get());
    }

    private static String focus(Activity activity,String tag) {
        View button=activity.findViewById(android.R.id.content).findViewWithTag(tag);
        return activity.hasWindowFocus() && button!=null && button.isShown() && button.isEnabled() &&
            button.requestFocus() && button.hasFocus()?null:"Could not focus "+tag;
    }

    private static String inspect(Activity activity,int label,boolean changed) {
        View root=activity.findViewById(android.R.id.content);
        Button button=root.findViewWithTag("url-scale");
        String expected=activity.getString(label);
        if(button==null || !button.isShown() || !button.hasFocus() || !expected.contentEquals(button.getText()))
            return "Expected focused video scale button for "+expected;
        if(changed) {
            TextView feedback=root.findViewWithTag("url-seek-feedback");
            if(feedback==null || !feedback.isShown() || feedback.getWidth()==0 || !expected.contentEquals(feedback.getText()))
                return "Missing video scale indicator for "+expected;
        }
        TextureView surface=root.findViewWithTag("url-video-surface");
        if(surface==null || !surface.isShown() || !surface.isAvailable() || surface.getWidth()<=0 || surface.getHeight()<=0)
            return "Video texture unavailable for "+expected;
        int width=surface.getWidth(),height=surface.getHeight();
        // URL video uses the entire texture irrespective of the mirroring margin.
        int side=label==R.string.scale_hundred_percent?64:
            label==R.string.scale_crop?Math.max(width,height):Math.min(width,height);
        int w=label==R.string.scale_stretch?width:side,h=label==R.string.scale_stretch?height:side;
        RectF frame=new RectF(0,0,width,height);
        surface.getTransform(new Matrix()).mapRect(frame);
        if(Math.abs(frame.width()-w)<=1 && Math.abs(frame.height()-h)<=1 &&
                Math.abs(frame.centerX()-width/2f)<=1 && Math.abs(frame.centerY()-height/2f)<=1)return null;
        return expected+" expected "+w+"x"+h+" centered in "+width+"x"+height+", got "+frame;
    }

    private static void fingers(Instrumentation runner,Activity activity,long down,int action,int span) {
        runner.runOnMainSync(()-> {
            View touch=activity.findViewById(android.R.id.content).findViewWithTag("url-video-touch");
            int n=action==MotionEvent.ACTION_DOWN || action==MotionEvent.ACTION_UP?1:2;
            MotionEvent.PointerProperties[] ids=new MotionEvent.PointerProperties[n];
            MotionEvent.PointerCoords[] points=new MotionEvent.PointerCoords[n];
            for(int i=0;i<n;i++) {
                ids[i]=new MotionEvent.PointerProperties();ids[i].id=i;ids[i].toolType=MotionEvent.TOOL_TYPE_FINGER;
                points[i]=new MotionEvent.PointerCoords();
                points[i].x=(touch.getWidth()+(i==0?-span:span))/2f;points[i].y=touch.getHeight()/2f;
                points[i].pressure=1;points[i].size=.1f;points[i].touchMajor=24;
            }
            MotionEvent event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,n,ids,points,
                0,0,1,1,0,0,InputDevice.SOURCE_TOUCHSCREEN,0);
            try {touch.dispatchTouchEvent(event);}finally {event.recycle();}
        });
    }

    private static void pinch(Instrumentation runner,Activity activity) {
        long down=SystemClock.uptimeMillis();
        int second=1<<MotionEvent.ACTION_POINTER_INDEX_SHIFT;
        fingers(runner,activity,down,MotionEvent.ACTION_DOWN,160);
        fingers(runner,activity,down,MotionEvent.ACTION_POINTER_DOWN|second,160);
        try {
            for(int span=200;span<=480;span+=40) {
                SystemClock.sleep(35);
                fingers(runner,activity,down,MotionEvent.ACTION_MOVE,span);
            }
            await(runner,1000,()-> {
                View root=activity.findViewById(android.R.id.content);
                TextView feedback=root.findViewWithTag("url-seek-feedback");
                TextureView texture=root.findViewWithTag("url-video-surface");
                RectF frame=new RectF(0,0,texture.getWidth(),texture.getHeight());
                texture.getTransform(new Matrix()).mapRect(frame);
                return feedback.isShown() && feedback.getText().toString().endsWith("%") &&
                    frame.width()>Math.min(texture.getWidth(),texture.getHeight())+1 &&
                    Math.abs(frame.width()-frame.height())<=1?null:"Pinch did not enlarge the square video";
            });
        } finally {
            fingers(runner,activity,down,MotionEvent.ACTION_POINTER_UP|second,480);
            fingers(runner,activity,down,MotionEvent.ACTION_UP,480);
        }
        await(runner,1000,()->activity.findViewById(android.R.id.content).findViewWithTag("url-seek-feedback").isShown()
            ?"Zoom feedback outlived the pinch":null);
    }

    static void check(Instrumentation runner,Activity activity) {
        await(runner,3000,()->focus(activity,"url-scale"));
        await(runner,3000,()->inspect(activity,R.string.scale_best_fit,false));
        pinch(runner,activity);
        await(runner,3000,()->focus(activity,"url-scale"));
        long lastPress=0;
        for(int label:new int[]{R.string.scale_stretch,R.string.scale_crop,R.string.scale_hundred_percent,R.string.scale_best_fit}) {
            lastPress=SystemClock.uptimeMillis();
            runner.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
            await(runner,1500,()->inspect(activity,label,true));
        }
        await(runner,2500,()-> {
            View feedback=activity.findViewById(android.R.id.content).findViewWithTag("url-seek-feedback");
            return feedback!=null && feedback.isShown()?"Video scale indicator did not expire":null;
        });
        if(SystemClock.uptimeMillis()-lastPress<750)throw new AssertionError("Video scale indicator expired too early");
        await(runner,500,()->inspect(activity,R.string.scale_best_fit,false));
        await(runner,3000,()->focus(activity,"url-toggle"));
    }
}
