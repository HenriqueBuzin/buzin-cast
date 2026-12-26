package io.buzincast.legacy;

import android.app.Activity;
import android.app.Instrumentation;
import android.os.SystemClock;
import android.graphics.Matrix;
import android.graphics.drawable.ColorDrawable;
import android.graphics.RectF;
import android.view.KeyEvent;
import android.view.TextureView;
import android.widget.TextView;
import android.view.View;
import android.widget.FrameLayout;
import io.buzincast.fireos3probe.LegacyReceiverSession;
import io.buzincast.fireos3probe.ReceiverOptions;
import io.buzincast.fireos3probe.LegacyAudioDecoderPolicy;
import io.buzincast.fireos3probe.LegacyAudioStats;
import io.buzincast.fireos3probe.LegacyVideoDecoderPolicy;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.net.Socket;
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
    private static boolean idlePreview(Instrumentation runner,Activity activity,Object target,boolean expected) {
        if(expected && !preview(runner,activity,target))return false;
        AtomicBoolean result=new AtomicBoolean();
        ui(runner,()-> {
            try {
                View root=activity.findViewById(android.R.id.content);
                View panel=root.findViewWithTag("video-preview-panel"),cover=root.findViewWithTag("idle-preview-cover");
                View fullscreen=root.findViewWithTag("video-fullscreen");
                TextureView texture=(TextureView)LegacyRecordingScenario.field(activity,"texture");
                if(panel==null || cover==null || fullscreen==null)return;
                if(expected) {
                    FrameLayout layer=(FrameLayout)cover.getParent();
                    result.set(panel.isShown() && cover.isShown() && !fullscreen.isShown() &&
                        layer.indexOfChild(cover)>layer.indexOfChild(texture) &&
                        cover.getWidth()==layer.getWidth() && cover.getHeight()==layer.getHeight() &&
                        cover.getBackground() instanceof ColorDrawable &&
                        ((ColorDrawable)cover.getBackground()).getColor()==0xff000000);
                } else {
                    FrameLayout layer=(FrameLayout)cover.getParent();
                    View shell=(View)LegacyRecordingScenario.field(activity,"shell");
                    FrameLayout container=(FrameLayout)layer.getParent();
                    result.set(!panel.isShown() && !cover.isShown() &&
                        container.indexOfChild(layer)<container.indexOfChild(shell) &&
                        LegacyRecordingScenario.field(activity,"textureTarget")==target);
                }
            } catch(Exception failure) {throw new AssertionError(failure);}
        });
        return result.get();
    }
    private static boolean shown(Instrumentation runner,Activity activity,String tag) {
        AtomicBoolean result=new AtomicBoolean();
        ui(runner,()-> {
            View view=activity.findViewById(android.R.id.content).findViewWithTag(tag);
            result.set(view!=null && view.isShown());
        });
        return result.get();
    }
    private static boolean diagnosticsShown(Instrumentation runner,Activity activity,String tag,String... expected) {
        AtomicBoolean result=new AtomicBoolean();
        ui(runner,()-> {
            TextView overlay=(TextView)activity.findViewById(android.R.id.content).findViewWithTag(tag);
            if(overlay==null || !overlay.isShown())return;
            String value=overlay.getText().toString();
            for(String item:expected)if(!value.contains(item))return;
            result.set(true);
        });
        return result.get();
    }
    private static int benchmarks(Instrumentation runner,LegacyReceiverService service,String match) {
        java.util.concurrent.atomic.AtomicInteger count=new java.util.concurrent.atomic.AtomicInteger();
        ui(runner,()-> {
            try {
                for(Object event:(Iterable<?>)LegacyRecordingScenario.field(service,"events"))
                    if(event.toString().startsWith("BENCHMARK ") && event.toString().contains(match))count.incrementAndGet();
            } catch(Exception failure) {throw new AssertionError(failure);}
        });
        return count.get();
    }
    private static int outputFrames(int requested,boolean lowLatency) {
        int minimum=android.media.AudioTrack.getMinBufferSize(44100,android.media.AudioFormat.CHANNEL_OUT_STEREO,
            android.media.AudioFormat.ENCODING_PCM_16BIT);
        return io.buzincast.fireos3probe.LegacyAudioOutputPolicy.bufferBytes(minimum,requested,lowLatency)/
            io.buzincast.fireos3probe.LegacyAudioOutputPolicy.BYTES_PER_FRAME;
    }
    private static void verifyOutput(Instrumentation runner,LegacyReceiverService service,LegacyReceiverSession current,
                                     Object player,int requested,boolean lowLatency) throws Exception {
        int frames=outputFrames(requested,lowLatency);
        await(()-> {
            Object applied=read(runner,player,"appliedOutput");
            return current.audioActive() && (Boolean)read(runner,player,"outputActive") &&
                applied!=null && (Integer)read(runner,applied,"frames")==requested &&
                (Boolean)read(runner,applied,"lowLatency")==lowLatency &&
                (Integer)read(runner,player,"outputBufferFrames")==frames &&
                (Long)read(runner,player,"playedFrames")>0;
        });
        if(session(runner,service)!=current)throw new AssertionError("Hardware output replaced the RTSP receiver");
    }
    private static void decoderLabel(Instrumentation runner,Activity activity,String tag,boolean requested) {
        ui(runner,()-> {
            android.widget.LinearLayout row=(android.widget.LinearLayout)activity.findViewById(android.R.id.content).findViewWithTag(tag);
            if(row==null)throw new AssertionError("Missing codec setting "+tag);
            String label=((TextView)row.getChildAt(1)).getText().toString();
            String on=activity.getString(R.string.chip_on),off=activity.getString(R.string.chip_off);
            if(!label.startsWith(requested?on+" · ":off+" → "+on+" · ") ||
                    !label.contains(activity.getString(R.string.legacy_software_audio_required)))
                throw new AssertionError("Requested/effective distinction missing: "+label);
        });
    }
    private static boolean softwareAudio(Instrumentation runner,LegacyReceiverSession current,Object player,String codec) {
        LegacyAudioStats stats=current.audioStats();
        long[] counters=(long[])read(runner,player,"diagnostics");
        return current.audioActive() && stats!=null && codec.equals(stats.codec) &&
            "FFmpeg".equals(stats.decoderBackend) && counters!=null && counters[0]>0 && counters[1]>100 &&
            (Long)read(runner,player,"playedFrames")>0;
    }
    private static void checkDecoderPreference(Instrumentation runner,Activity activity,LegacyReceiverService service,
            LegacyReceiverSession current,LegacyPreferences prefs,Object player,int codec,String codecLabel) throws Exception {
        String key=codec==2?"force_sw_alac":"force_sw_aac";
        boolean first=prefs.audioDecoderPolicy().requestedSoftware(codec);
        decoderLabel(runner,activity,key,first);
        await(()->softwareAudio(runner,current,player,codecLabel));
        int output=(Integer)read(runner,player,"outputGeneration");
        long samples=(Long)read(runner,player,"decodedSamples"),played=(Long)read(runner,player,"playedFrames");
        for(boolean requested:new boolean[]{!first,first}) {
            click(runner,activity,key);
            if(prefs.audioDecoderPolicy().requestedSoftware(codec)!=requested ||
                    prefs.options().audioDecoderPolicy.requestedSoftware(codec)!=requested)
                throw new AssertionError("Decoder preference did not persist independently");
            decoderLabel(runner,activity,key,requested);
            LegacyAudioDecoderPolicy active=(LegacyAudioDecoderPolicy)read(runner,player,"decoderPolicy");
            if(active.requestedSoftware(codec)!=requested || !active.effectiveSoftware(codec))
                throw new AssertionError("Unsafe or stale effective decoder policy");
            final long previous=samples,previousPlayed=played;
            await(()->softwareAudio(runner,current,player,codecLabel) &&
                (Long)read(runner,player,"decodedSamples")>previous && (Long)read(runner,player,"playedFrames")>=previousPlayed);
            if(session(runner,service)!=current || (Integer)read(runner,player,"outputGeneration")!=output)
                throw new AssertionError("An ineffective codec change interrupted PCM output or RTSP");
            samples=(Long)read(runner,player,"decodedSamples");played=(Long)read(runner,player,"playedFrames");
        }
    }
    private static void aacDecoderPreferences(Instrumentation runner,Activity activity,LegacyReceiverService service,
            LegacyReceiverSession current,LegacyPreferences prefs,Object player,Method audio,JSONArray fixtures) throws Exception {
        for(int n=1;n<fixtures.length();n++) {
            JSONObject fixture=fixtures.getJSONObject(n);
            int codec=fixture.getInt("codec"),spf=fixture.getInt("samplesPerFrame");
            if(codec!=4 && codec!=8)throw new AssertionError("Missing AAC fixture");
            JSONArray packets=fixture.getJSONArray("packets");byte[][] data=new byte[packets.length()][];
            for(int i=0;i<data.length;i++)data[i]=android.util.Base64.decode(packets.getString(i),android.util.Base64.DEFAULT);
            await(()->!current.audioActive());
            click(runner,activity,"nav-settings");
            AtomicBoolean sending=new AtomicBoolean(true);
            FutureTask<Void> sender=new FutureTask<>(()-> {
                long base=System.currentTimeMillis()*1_000_000L;
                for(int i=0;sending.get();i++) {
                    audio.invoke(current,data[i%data.length],codec,i==0?spf:0,base+i*spf*1_000_000_000L/44100,-12f,i==0,false);
                    SystemClock.sleep(spf*1000L/44100);
                }
                return null;
            });
            try(Socket peer=LegacyDiscoveryScenario.options(current.listeningPort())) {
                await(()->current.connectionCount()>0);
                new Thread(sender,"media-settings-aac").start();
                try {checkDecoderPreference(runner,activity,service,current,prefs,player,codec,codec==4?"AAC-LC":"AAC-ELD");}
                finally {sending.set(false);sender.get(5,java.util.concurrent.TimeUnit.SECONDS);}
                await(()->!current.audioActive());
            }
            await(()->current.connectionCount()==0);
            click(runner,activity,"nav-overview");
        }
    }
    private static void idleSetting(Instrumentation runner,Activity activity) {
        click(runner,activity,"nav-settings");click(runner,activity,"idle_preview");click(runner,activity,"nav-overview");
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
    private static boolean fitted(Instrumentation runner,Activity activity,int percent) {
        AtomicBoolean result=new AtomicBoolean();
        ui(runner,()-> {
            try {
                TextureView texture=(TextureView)LegacyRecordingScenario.field(activity,"texture");
                int width=texture.getWidth(),height=texture.getHeight();
                int sourceWidth=(Integer)LegacyRecordingScenario.field(activity,"videoWidth");
                int sourceHeight=(Integer)LegacyRecordingScenario.field(activity,"videoHeight");
                if(width<=0 || height<=0 || sourceWidth<=0 || sourceHeight<=0)return;
                // Inspect the platform texture's real matrix, not just the saved preference.
                Matrix matrix=texture.getTransform(new Matrix());
                RectF fitted=new RectF(0,0,width,height);matrix.mapRect(fitted);
                double safe=1-2*percent/100.0;
                double scale=Math.min(width*safe/sourceWidth,height*safe/sourceHeight);
                int w=Math.max(1,(int)(sourceWidth*scale)),h=Math.max(1,(int)(sourceHeight*scale));
                result.set(Math.abs(fitted.left-(width-w)/2)<=1 && Math.abs(fitted.top-(height-h)/2)<=1
                    && Math.abs(fitted.width()-w)<=1 && Math.abs(fitted.height()-h)<=1);
            } catch(Exception failure) {throw new AssertionError(failure);}
        });
        return result.get();
    }
    private static void marginLabel(Instrumentation runner,Activity activity,String suffix,String selected) {
        ui(runner,()-> {
            View root=activity.findViewById(android.R.id.content);
            TextView label=(TextView)root.findViewWithTag("tv-margin-value");
            if(label==null || !label.getText().toString().endsWith(suffix))throw new AssertionError("Missing current margin: "+suffix);
            for(int percent:new int[]{0,2,3,5,8}) {
                String tag="tv-margin-"+percent;View chip=root.findViewWithTag(tag);
                if(chip==null || chip.isSelected()!=tag.equals(selected))throw new AssertionError("Incorrect selected margin: "+tag);
            }
        });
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
        click(runner,activity,"developer_options");
        if(prefs.debugEnabled() || prefs.benchmarkLog() || prefs.scheduledOutputBufferRelease() || applied.scheduledOutputBufferRelease)throw new AssertionError("Diagnostics must default to off");
        click(runner,activity,"debug_enabled");click(runner,activity,"benchmark_log");
        if(!prefs.debugEnabled() || !prefs.benchmarkLog())throw new AssertionError("Diagnostics preferences did not persist");
        Object idleSurface=read(runner,activity,"textureTarget");
        if(idleSurface==null || prefs.idlePreview())throw new AssertionError("Idle preview default/initial surface mismatch");
        // OPTIONS opens a real native RTSP peer without audio/video packets.
        click(runner,activity,"nav-overview");
        try(Socket peer=LegacyDiscoveryScenario.options(current.listeningPort())) {
            await(()->current.connectionCount()>0);
            await(()->idlePreview(runner,activity,idleSurface,false));
            idleSetting(runner,activity);
            if(!prefs.idlePreview())throw new AssertionError("Idle preview did not persist");
            await(()->idlePreview(runner,activity,idleSurface,true));
            idleSetting(runner,activity);
            if(prefs.idlePreview())throw new AssertionError("Idle preview did not disable");
            await(()->idlePreview(runner,activity,idleSurface,false));
            idleSetting(runner,activity);
            await(()->idlePreview(runner,activity,idleSurface,true));
        }
        await(()->current.connectionCount()==0 && idlePreview(runner,activity,idleSurface,false));
        if(session(runner,service)!=current)throw new AssertionError("Preview setting restarted receiver");
        click(runner,activity,"nav-settings");click(runner,activity,"audio_auto_buffer");
        if(prefs.audioAutoBuffer())throw new AssertionError("Manual audio mode was not saved");
        byte[] packet;JSONArray fixtures;
        try(InputStream input=runner.getContext().getAssets().open("audio_samples.json");ByteArrayOutputStream output=new ByteArrayOutputStream()) {
            LegacyRecordingScenario.copy(input,output);
            fixtures=new JSONArray(output.toString("UTF-8"));
            if(fixtures.length()!=4)throw new AssertionError("Missing AAC/ALAC fixtures");
            JSONObject fixture=fixtures.getJSONObject(0);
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
        try(Socket peer=LegacyDiscoveryScenario.options(current.listeningPort())) {
            await(()->current.connectionCount()>0);
            new Thread(sender,"media-settings-audio").start();
            try {
                await(()->current.audioActive() && Math.abs((Integer)read(runner,player,"tunedCushionMs")-40)<=1);
                click(runner,activity,"nav-overview");
                await(()->idlePreview(runner,activity,idleSurface,false) && shown(runner,activity,"now-playing"));
                await(()->diagnosticsShown(runner,activity,"debug-page","ALAC","40 ms") &&
                    benchmarks(runner,service,"audio=ALAC")>0);
                click(runner,activity,"nav-settings");
                click(runner,activity,"audio_cushion_ms");
                if(!current.audioActive())throw new AssertionError("Audio stopped before buffer adjustment");
                click(runner,activity,"audio-cushion-80");
                await(()->current.audioActive() && Math.abs((Integer)read(runner,player,"tunedCushionMs")-80)<=1);
                if(session(runner,service)!=current || prefs.audioCushion()!=80)throw new AssertionError("Buffer change replaced the AirPlay receiver");
                if(prefs.outputBufferFrames()!=0 || prefs.lowLatency())throw new AssertionError("Unexpected output defaults");
                int automatic=outputFrames(0,false),explicit=outputFrames(8192,false);
                verifyOutput(runner,service,current,player,0,false);
                int previousTrack=(Integer)read(runner,player,"outputGeneration");
                long decoded=(Long)read(runner,player,"decodedSamples");
                click(runner,activity,"oboe_buffer_frames");click(runner,activity,"audio-output-8192");
                verifyOutput(runner,service,current,player,8192,false);
                int explicitTrack=(Integer)read(runner,player,"outputGeneration");
                if(prefs.outputBufferFrames()!=8192 || prefs.options().outputBufferFrames!=8192 ||
                    automatic!=explicit && explicitTrack<=previousTrack)
                    throw new AssertionError("Hardware preference was not applied to AudioTrack");
                click(runner,activity,"low_latency");
                verifyOutput(runner,service,current,player,8192,true);
                if(!prefs.lowLatency() || (Integer)read(runner,player,"outputGeneration")!=explicitTrack)
                    throw new AssertionError("Low latency must not override an explicit output buffer");
                click(runner,activity,"oboe_buffer_frames");click(runner,activity,"audio-output-0");
                verifyOutput(runner,service,current,player,0,true);
                if(prefs.outputBufferFrames()!=0 || !prefs.lowLatency())throw new AssertionError("Automatic low latency not persisted");
                click(runner,activity,"low_latency");
                verifyOutput(runner,service,current,player,0,false);
                if(prefs.lowLatency() || (Long)read(runner,player,"decodedSamples")<decoded ||
                    Math.abs((Integer)read(runner,player,"tunedCushionMs")-80)>1)
                    throw new AssertionError("PCM reallocation reset the independent decoder or jitter timeline");
                if(!prefs.audioDecoderPolicy().forceSwAlac || prefs.audioDecoderPolicy().forceSwAac)
                    throw new AssertionError("Software preference defaults differ from current app");
                checkDecoderPreference(runner,activity,service,current,prefs,player,2,"ALAC");
            } finally {
                feeding.set(false);sender.get(5,java.util.concurrent.TimeUnit.SECONDS);
            }
            click(runner,activity,"nav-overview");
            await(()->!current.audioActive() && idlePreview(runner,activity,idleSurface,true));
        }
        await(()->current.connectionCount()==0 && idlePreview(runner,activity,idleSurface,false));
        aacDecoderPreferences(runner,activity,service,current,prefs,player,audio,fixtures);
        click(runner,activity,"nav-settings");
        click(runner,activity,"audio_auto_buffer");click(runner,activity,"audio_adaptive_step");click(runner,activity,"audio-adaptive-4");
        if(!prefs.audioAutoBuffer() || prefs.options().percentile!=99 || session(runner,service)!=current)
            throw new AssertionError("Adaptive buffer preference was not applied independently");
        click(runner,activity,"tv-margin-0");
        if(prefs.margin()!=0 || session(runner,service)!=current)throw new AssertionError("Auto fit restarted receiver or did not persist");
        marginLabel(runner,activity,activity.getString(R.string.chip_auto),"tv-margin-0");
        click(runner,activity,"auto_fullscreen");click(runner,activity,"nav-overview");
        if(prefs.autoFullscreen())throw new AssertionError("Automatic fullscreen was not disabled");
        Object surface=read(runner,activity,"textureTarget");
        if(surface==null)throw new AssertionError("Missing initial Surface");
        Method video=current.getClass().getDeclaredMethod("replay",byte[].class,long.class);video.setAccessible(true);
        byte[] frame=LegacyRecordingScenario.frame(runner);
        frames(video,current,frame,36);
        await(()->preview(runner,activity,surface));
        await(()->diagnosticsShown(runner,activity,"debug-video","H.264") &&
            benchmarks(runner,service,"codec=H.264")>0 &&
            current.videoStats().frames>0 && current.videoStats().rendered>0);
        click(runner,activity,"nav-settings");click(runner,activity,"benchmark_log");
        if(prefs.benchmarkLog() || !prefs.debugEnabled())throw new AssertionError("Logging toggle changed overlay preference");
        int stoppedLogs=benchmarks(runner,service,"");
        click(runner,activity,"nav-overview");
        frames(video,current,frame,23);
        if(benchmarks(runner,service,"")!=stoppedLogs)throw new AssertionError("Disabled benchmark continued logging");
        await(()->diagnosticsShown(runner,activity,"debug-video","H.264"));
        click(runner,activity,"nav-settings");click(runner,activity,"debug_enabled");click(runner,activity,"nav-overview");
        await(()->!shown(runner,activity,"debug-video") && preview(runner,activity,surface));
        if(prefs.debugEnabled() || session(runner,service)!=current)throw new AssertionError("Diagnostic toggle restarted decoder");
        if((Boolean)read(runner,activity,"video"))throw new AssertionError("Disabled automatic fullscreen hid navigation");
        await(()->fitted(runner,activity,0));
        click(runner,activity,"nav-settings");click(runner,activity,"tv-margin-8");
        marginLabel(runner,activity,"8%","tv-margin-8");
        click(runner,activity,"nav-overview");frames(video,current,frame,4);
        await(()->preview(runner,activity,surface) && fitted(runner,activity,8));
        click(runner,activity,"nav-settings");click(runner,activity,"calibration");
        // Force touch mode and remove the overlay's focus before the remote
        // event. Calibration belongs to the Activity, not a focusable child.
        runner.setInTouchMode(true);
        ui(runner,()-> {View focus=activity.getCurrentFocus();if(focus!=null)focus.clearFocus();});
        runner.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT);
        await(()-> {
            LegacyCalibrationView draft=(LegacyCalibrationView)read(runner,activity,"calibration");
            return draft!=null && draft.margin()==7 && prefs.margin()==8;
        });
        runner.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
        await(()->read(runner,activity,"calibration")==null && prefs.margin()==7);
        marginLabel(runner,activity,"7%",null);
        click(runner,activity,"calibration");runner.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT);
        ui(runner,activity::onBackPressed);
        if(prefs.margin()!=7)throw new AssertionError("Cancelling calibration overwrote saved margin");
        marginLabel(runner,activity,"7%",null);
        click(runner,activity,"nav-overview");frames(video,current,frame,4);
        await(()->preview(runner,activity,surface) && fitted(runner,activity,7));
        if(session(runner,service)!=current)throw new AssertionError("Margin adjustment replaced the receiver");
        click(runner,activity,"video-fullscreen");
        await(()->fullscreen(runner,activity,surface) && fitted(runner,activity,7));
        ui(runner,activity::onBackPressed);await(()->preview(runner,activity,surface) && fitted(runner,activity,7));
        frames(video,current,frame,12);
        if((Boolean)read(runner,activity,"video") || session(runner,service)!=current)
            throw new AssertionError("Manual exit re-entered fullscreen or restarted AirPlay");
        LegacyMirrorScenario.teardownMirror(current.listeningPort());await(()->!current.mirroring() && !((LegacyPresentation)read(runner,activity,"presentation")).mirroring());
        click(runner,activity,"nav-settings");click(runner,activity,"auto_fullscreen");click(runner,activity,"nav-overview");
        frames(video,current,frame,36);
        await(()->fullscreen(runner,activity,surface));
        ui(runner,activity::onBackPressed);
        LegacyMirrorScenario.teardownMirror(current.listeningPort());await(()->!current.mirroring() && !((LegacyPresentation)read(runner,activity,"presentation")).mirroring());
        // After actual AVC frames, a new waiting peer must see the opaque cover,
        // not the last frame left in the still-attached TextureView.
        try(Socket peer=LegacyDiscoveryScenario.options(current.listeningPort())) {
            await(()->current.connectionCount()>0 && idlePreview(runner,activity,surface,true));
        }
        await(()->current.connectionCount()==0 && idlePreview(runner,activity,surface,false));
        if(session(runner,service)!=current || read(runner,activity,"textureTarget")!=surface || surface!=idleSurface)
            throw new AssertionError("Preview/fullscreen transitions did not preserve the original surface and receiver");
        click(runner,activity,"nav-settings");click(runner,activity,"scheduled_output_buffer_release");
        LegacyReceiverSession paced=replacement(runner,service,current);
        if(!prefs.scheduledOutputBufferRelease() || !((ReceiverOptions)read(runner,paced,"options")).scheduledOutputBufferRelease)
            throw new AssertionError("Frame pacing preference did not reach the live decoder");
        click(runner,activity,"nav-overview");
        Object videoPlayer=read(runner,paced,"videoPlayer");
        frames(video,paced,frame,12);
        boolean nativeSchedule=android.os.Build.VERSION.SDK_INT>=21;
        await(()->(Integer)read(runner,videoPlayer,"renderedFrames")>0 &&
            (Integer)read(runner,videoPlayer,nativeSchedule?"nativeScheduledFrames":"softwarePacedFrames")>0);
        if((Integer)read(runner,videoPlayer,nativeSchedule?"softwarePacedFrames":"nativeScheduledFrames")!=0)
            throw new AssertionError("Wrong frame release backend for API level");
        // Feed real AVC data with source intervals larger than arrival intervals.
        // This exercises the video-only source clock and bounded waits.
        long base=System.currentTimeMillis()*1_000_000L;
        for(int i=0;i<12;i++) {video.invoke(paced,frame,base+i*100_000_000L);SystemClock.sleep(45);}
        await(()->(Integer)read(runner,videoPlayer,"waitedFrames")>0);
        if((Boolean)read(runner,activity,"video"))ui(runner,activity::onBackPressed);
        LegacyMirrorScenario.teardownMirror(paced.listeningPort());
        await(()->!paced.mirroring() && !((LegacyPresentation)read(runner,activity,"presentation")).mirroring());
        click(runner,activity,"nav-settings");click(runner,activity,"scheduled_output_buffer_release");
        LegacyReceiverSession unpaced=replacement(runner,service,paced);
        if(prefs.scheduledOutputBufferRelease() || ((ReceiverOptions)read(runner,unpaced,"options")).scheduledOutputBufferRelease)
            throw new AssertionError("Frame pacing did not switch off");
        // Modern keys must survive migration even on OS versions that cannot
        // consume them. Exercise the actual UI, restarted session and AVC output.
        if(!prefs.videoDecoderPolicy().enforceSdr || !prefs.videoDecoderPolicy().allowFrameDrop ||
                !"auto".equals(prefs.videoDecoderPolicy().operatingRate) || !prefs.audioDecoderPolicy().realtimePriority)
            throw new AssertionError("Advanced decoder defaults differ from the current receiver");
        if(android.os.Build.VERSION.SDK_INT<23)ui(runner,()-> {
            for(String tag:new String[]{"enforce_sdr","allow-frame-drop","priority","operating_rate"}) {
                android.widget.LinearLayout row=(android.widget.LinearLayout)activity.findViewById(android.R.id.content).findViewWithTag(tag);
                if(row==null || !((TextView)row.getChildAt(1)).getText().toString().contains(activity.getString(R.string.legacy_decoder_hint_unavailable)))
                    throw new AssertionError("Unsupported decoder hint is not disclosed: "+tag);
            }
        });
        click(runner,activity,"enforce_sdr");
        LegacyReceiverSession sdr=replacement(runner,service,unpaced);
        click(runner,activity,"allow-frame-drop");
        LegacyReceiverSession drop=replacement(runner,service,sdr);
        click(runner,activity,"priority");
        LegacyReceiverSession priority=replacement(runner,service,drop);
        click(runner,activity,"operating_rate");click(runner,activity,"operating-rate-on");
        LegacyReceiverSession tuned=replacement(runner,service,priority);
        ReceiverOptions options=(ReceiverOptions)read(runner,tuned,"options");
        if(prefs.videoDecoderPolicy().enforceSdr || prefs.videoDecoderPolicy().allowFrameDrop ||
                prefs.audioDecoderPolicy().realtimePriority || !"on".equals(prefs.videoDecoderPolicy().operatingRate) ||
                options.videoDecoderPolicy.enforceSdr || options.videoDecoderPolicy.allowFrameDrop ||
                options.audioDecoderPolicy.realtimePriority || !"on".equals(options.videoDecoderPolicy.operatingRate) ||
                options.audioDecoderPolicy.supportsSystemDecoderPriority())
            throw new AssertionError("Decoder setting did not reach the restarted receiver");
        LegacyAudioDecoderPolicy liveAudio=(LegacyAudioDecoderPolicy)read(runner,read(runner,tuned,"audioPlayer"),"decoderPolicy");
        if(liveAudio.realtimePriority || liveAudio.supportsSystemDecoderPriority())
            throw new AssertionError("Priority preference did not reach the software audio policy");
        Object tunedPlayer=read(runner,tuned,"videoPlayer");
        click(runner,activity,"nav-overview");frames(video,tuned,frame,12);
        await(()->(Integer)read(runner,tunedPlayer,"renderedFrames")>0);
        LegacyVideoDecoderPolicy live=(LegacyVideoDecoderPolicy)read(runner,tunedPlayer,"decoderPolicy");
        java.util.Map<?,?> appliedHints=(java.util.Map<?,?>)read(runner,tunedPlayer,"configuredHints");
        if(live.enforceSdr || live.allowFrameDrop || !"on".equals(live.operatingRate))
            throw new AssertionError("Decoder did not receive requested policy");
        if(android.os.Build.VERSION.SDK_INT<23 && (!appliedHints.isEmpty() || (Integer)read(runner,tunedPlayer,"hintFallbacks")!=0))
            throw new AssertionError("Unsupported keys reached old MediaCodec instead of being omitted");
        if((Boolean)read(runner,activity,"video"))ui(runner,activity::onBackPressed);
        LegacyMirrorScenario.teardownMirror(tuned.listeningPort());
        await(()->!tuned.mirroring());
    }
}
