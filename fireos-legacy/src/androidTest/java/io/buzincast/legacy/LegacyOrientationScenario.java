package io.buzincast.legacy;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.res.Configuration;
import android.os.SystemClock;
import io.buzincast.fireos3probe.LegacyReceiverSession;
import io.buzincast.fireos3probe.ReceiverOptions;
import java.lang.reflect.Method;
import static io.buzincast.legacy.LegacyApprovalScenario.*;

final class LegacyOrientationScenario {
    private static LegacyReceiverSession session(Instrumentation runner,LegacyReceiverService service) {
        return (LegacyReceiverSession)read(runner,service,"session");
    }
    private static void click(Instrumentation runner,Activity activity,String tag) {
        ui(runner,()->LegacyRecordingScenario.click(activity,tag));
    }
    private static LegacyReceiverSession replaced(Instrumentation runner,LegacyReceiverService service,LegacyReceiverSession old) throws Exception {
        long deadline=SystemClock.elapsedRealtime()+30000;
        while(SystemClock.elapsedRealtime()<deadline) {
            LegacyReceiverSession next=session(runner,service);
            if(next!=null && next!=old && old.isClosed() && (Boolean)read(runner,service,"running"))return next;
            SystemClock.sleep(25);
        }
        throw new AssertionError("Receiver did not restart for a resolution preference");
    }
    private static LegacyReceiverSession select(Instrumentation runner,Activity activity,LegacyReceiverService service,String key) throws Exception {
        LegacyReceiverSession old=session(runner,service);
        click(runner,activity,"resolution");click(runner,activity,"resolution-"+key);
        LegacyReceiverSession next=replaced(runner,service,old);
        if(!new LegacyPreferences(activity).resolution().equals(key))throw new AssertionError("Resolution mode did not persist: "+key);
        return next;
    }
    private static void orientation(Instrumentation runner,LegacyReceiverService service,int orientation) {
        ui(runner,()-> {
            Configuration config=new Configuration(service.getResources().getConfiguration());
            config.orientation=orientation;service.onConfigurationChanged(config);
        });
    }
    private static void same(Instrumentation runner,LegacyReceiverService service,LegacyReceiverSession expected) {
        if(session(runner,service)!=expected || expected.isClosed())throw new AssertionError("Orientation replaced the active native receiver");
    }
    private static void capture(Activity activity,LegacyReceiverSession session,String tag) throws Exception {
        LegacyRtspProbe.info(activity,session.listeningPort(),"orientation-"+tag+".plist");
    }
    static void check(Instrumentation runner,Activity activity) throws Exception {
        LegacyReceiverService service=(LegacyReceiverService)read(runner,activity,"service");
        click(runner,activity,"nav-settings");
        LegacyReceiverSession old=session(runner,service);
        click(runner,activity,"max_fps");click(runner,activity,"max-fps-24");replaced(runner,service,old);
        LegacyReceiverSession current=select(runner,activity,service,"portrait");
        ReceiverOptions applied=(ReceiverOptions)read(runner,current,"options");
        if(applied.width>=applied.height || applied.fps!=24)throw new AssertionError("Explicit portrait mode is not portrait");
        capture(activity,current,"portrait");
        current=select(runner,activity,service,"landscape");
        capture(activity,current,"landscape");
        orientation(runner,service,Configuration.ORIENTATION_PORTRAIT);
        same(runner,service,current);capture(activity,current,"landscape-fixed");
        current=select(runner,activity,service,"auto");
        orientation(runner,service,Configuration.ORIENTATION_LANDSCAPE);capture(activity,current,"auto-landscape");
        click(runner,activity,"nav-overview");
        Object target=read(runner,activity,"textureTarget");
        if(target==null)throw new AssertionError("Missing video Surface");
        Method video=current.getClass().getDeclaredMethod("replay",byte[].class,long.class);video.setAccessible(true);
        byte[] frame=LegacyRecordingScenario.frame(runner);long pts=System.currentTimeMillis()*1000000L;
        for(int i=0;i<36;i++) {video.invoke(current,frame,pts+i*33333333L);SystemClock.sleep(65);}
        final LegacyReceiverSession active=current;
        await(()->active.mirroring() && (Boolean)read(runner,activity,"video"));
        // Inject the same service configuration callback Android supplies on
        // rotation. Keep the current stream and the original Surface attached.
        orientation(runner,service,Configuration.ORIENTATION_PORTRAIT);
        same(runner,service,current);
        if(!current.mirroring() || read(runner,activity,"textureTarget")!=target)throw new AssertionError("Orientation disturbed video output");
        capture(activity,current,"auto-portrait");
        orientation(runner,service,Configuration.ORIENTATION_LANDSCAPE);
        same(runner,service,current);capture(activity,current,"auto-return");
        if(read(runner,activity,"textureTarget")!=target || !"auto".equals(new LegacyPreferences(activity).resolution()))
            throw new AssertionError("Automatic mode or Surface was not preserved");
        LegacyMirrorScenario.teardownMirror(current.listeningPort());
        await(()->!active.mirroring());
    }
}
