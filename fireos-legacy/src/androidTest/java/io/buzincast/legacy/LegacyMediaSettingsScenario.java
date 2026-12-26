package io.buzincast.legacy;

import android.app.Activity;
import android.app.Instrumentation;
import android.os.SystemClock;
import android.view.View;
import android.widget.FrameLayout;
import io.buzincast.fireos3probe.LegacyReceiverSession;
import io.buzincast.fireos3probe.ReceiverOptions;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicBoolean;
import static io.buzincast.legacy.LegacyApprovalScenario.*;

/** Real legacy decoder output while changing presentation and buffering policy. */
final class LegacyMediaSettingsScenario {
    private static void click(Instrumentation runner,Activity activity,String tag) {
        ui(runner,()->LegacyRecordingScenario.click(activity,tag));
    }
    private static LegacyReceiverSession session(Instrumentation runner,LegacyReceiverService service) {
        return (LegacyReceiverSession)read(runner,service,"session");
    }
    private static LegacyReceiverSession replacement(Instrumentation runner,LegacyReceiverService service,LegacyReceiverSession previous) throws Exception {
        await(()->session(runner,service)!=null && session(runner,service)!=previous && (Boolean)read(runner,service,"running"));
        return session(runner,service);
    }
    private static boolean preview(Instrumentation runner,Activity activity,Object target) {
        java.util.concurrent.atomic.AtomicBoolean result=new java.util.concurrent.atomic.AtomicBoolean();
        ui(runner,()-> {
            // Inspect actual Views rather than a preference or a simulated fullscreen flag.
            View slot=activity.findViewById(android.R.id.content).findViewWithTag("video-preview");
            try {
                View layer=(View)LegacyRecordingScenario.field(activity,"videoLayer");
                View shell=(View)LegacyRecordingScenario.field(activity,"shell");
                result.set(slot!=null && slot.isShown() && slot.getWidth()>0 && layer.getWidth()==slot.getWidth()
                    && ((FrameLayout)layer.getParent()).indexOfChild(layer)>((FrameLayout)layer.getParent()).indexOfChild(shell)
                    && LegacyRecordingScenario.field(activity,"textureTarget")==target);
            } catch(Exception failure) {throw new AssertionError(failure);}
        });
        return result.get();
    }
    private static boolean fullscreen(Instrumentation runner,Activity activity,Object target) {
        AtomicBoolean result=new AtomicBoolean();
        ui(runner,()-> {
            try {
                result.set((Boolean)LegacyRecordingScenario.field(activity,"video")
                    && ((View)LegacyRecordingScenario.field(activity,"shell")).getVisibility()==View.GONE
                    && ((View)LegacyRecordingScenario.field(activity,"videoLayer")).getWidth()==((View)LegacyRecordingScenario.field(activity,"root")).getWidth()
                    && ((View)LegacyRecordingScenario.field(activity,"videoLayer")).getHeight()==((View)LegacyRecordingScenario.field(activity,"root")).getHeight()
                    && LegacyRecordingScenario.field(activity,"textureTarget")==target);
            } catch(Exception failure) {throw new AssertionError(failure);}
        });
        return result.get();
    }
    private static void frames(Method video,LegacyReceiverSession session,byte[] frame,int count) throws Exception {
        long base=System.currentTimeMillis()*1_000_000L;
        for(int i=0;i<count;i++) {video.invoke(session,frame,base+i*33_333_333L);SystemClock.sleep(65);}
    }
    static void check(Instrumentation runner,Activity activity) throws Exception {
        LegacyReceiverService service=(LegacyReceiverService)read(runner,activity,"service");
        LegacyPreferences prefs=new LegacyPreferences(activity);
        LegacyReceiverSession initial=session(runner,service);
        click(runner,activity,"nav-settings");
        click(runner,activity,"resolution");click(runner,activity,"resolution-1280x720");
        LegacyReceiverSession hd=replacement(runner,service,initial);
        if(!prefs.resolution().equals("1280x720"))throw new AssertionError("Resolution preference did not persist");
        click(runner,activity,"max_fps");click(runner,activity,"max-fps-24");
        LegacyReceiverSession current=replacement(runner,service,hd);
        ReceiverOptions applied=(ReceiverOptions)read(runner,current,"options");
        if(applied.width!=1280 || applied.height!=720 || applied.fps!=24 || prefs.maxFps()!=24)
            throw new AssertionError("Effective supported resolution/FPS did not reach the receiver");
        click(runner,activity,"developer_options");click(runner,activity,"audio_auto_buffer");
        if(prefs.audioAutoBuffer())throw new AssertionError("Manual audio mode was not saved");
        byte[] packet;
        try(InputStream input=runner.getContext().getAssets().open("audio_samples.json");ByteArrayOutputStream output=new ByteArrayOutputStream()) {
            LegacyRecordingScenario.copy(input,output);
            JSONObject fixture=new JSONArray(output.toString("UTF-8")).getJSONObject(0);
            packet=android.util.Base64.decode(fixture.getJSONArray("packets").getString(0),android.util.Base64.DEFAULT);
        }
        Method audio=current.getClass().getDeclaredMethod("replayAudio",byte[].class,int.class,int.class,long.class,float.class,boolean.class,boolean.class);
        audio.setAccessible(true);
        Object player=read(runner,current,"audioPlayer");
        AtomicBoolean feeding=new AtomicBoolean(true);
        FutureTask<Void> sender=new FutureTask<>(()-> {
            long base=System.currentTimeMillis()*1_000_000L;
            for(int i=0;feeding.get();i++) {
                audio.invoke(current,packet,2,i==0?352:0,base+i*352L*1_000_000_000L/44100,-12f,i==0,false);
                SystemClock.sleep(8);
            }
            return null;
        });
        new Thread(sender,"media-settings-audio").start();
        try {
            await(()->current.audioActive() && Math.abs((Integer)read(runner,player,"tunedCushionMs")-40)<=1);
            click(runner,activity,"audio_cushion_ms");
            if(!current.audioActive())throw new AssertionError("Audio stopped before buffer adjustment");
            click(runner,activity,"audio-cushion-80");
            await(()->current.audioActive() && Math.abs((Integer)read(runner,player,"tunedCushionMs")-80)<=1);
            if(session(runner,service)!=current || prefs.audioCushion()!=80)throw new AssertionError("Buffer change replaced the AirPlay receiver");
        } finally {
            feeding.set(false);sender.get(5,java.util.concurrent.TimeUnit.SECONDS);
        }
        await(()->!current.audioActive());
        click(runner,activity,"audio_auto_buffer");click(runner,activity,"audio_adaptive_step");click(runner,activity,"audio-adaptive-4");
        if(!prefs.audioAutoBuffer() || prefs.options().percentile!=99 || session(runner,service)!=current)
            throw new AssertionError("Adaptive buffer preference was not applied independently");
        click(runner,activity,"auto_fullscreen");click(runner,activity,"nav-overview");
        if(prefs.autoFullscreen())throw new AssertionError("Automatic fullscreen was not disabled");
        Object surface=read(runner,activity,"textureTarget");
        if(surface==null)throw new AssertionError("Missing initial Surface");
        Method video=current.getClass().getDeclaredMethod("replay",byte[].class,long.class);video.setAccessible(true);
        byte[] frame=LegacyRecordingScenario.frame(runner);
        frames(video,current,frame,36);
        await(()->preview(runner,activity,surface));
        if((Boolean)read(runner,activity,"video"))throw new AssertionError("Disabled automatic fullscreen hid navigation");
        click(runner,activity,"video-fullscreen");
        await(()->fullscreen(runner,activity,surface));
        ui(runner,activity::onBackPressed);await(()->preview(runner,activity,surface));
        frames(video,current,frame,12);
        if((Boolean)read(runner,activity,"video") || session(runner,service)!=current)
            throw new AssertionError("Manual exit re-entered fullscreen or restarted AirPlay");
        LegacyMirrorScenario.teardownMirror(current.listeningPort());await(()->!current.mirroring() && !((LegacyPresentation)read(runner,activity,"presentation")).mirroring());
        click(runner,activity,"nav-settings");click(runner,activity,"auto_fullscreen");click(runner,activity,"nav-overview");
        frames(video,current,frame,36);
        await(()->fullscreen(runner,activity,surface));
        ui(runner,activity::onBackPressed);
        LegacyMirrorScenario.teardownMirror(current.listeningPort());await(()->!current.mirroring() && !((LegacyPresentation)read(runner,activity,"presentation")).mirroring());
        if(session(runner,service)!=current || read(runner,activity,"textureTarget")!=surface)
            throw new AssertionError("Fullscreen transitions did not preserve the original surface and receiver");
    }
}
