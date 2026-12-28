package io.buzincast.legacy;

import android.app.Activity;
import android.app.Instrumentation;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Base64;
import io.buzincast.fireos3probe.LegacyHevcDecodeScenario;
import io.buzincast.fireos3probe.LegacyReceiverSession;
import io.buzincast.fireos3probe.LegacyRelayPlayback;
import io.buzincast.fireos3probe.LegacyUrlPlayer;
import io.buzincast.media.MirrorPacket;
import io.buzincast.media.MirrorPacketCodec;
import java.io.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;

import static io.buzincast.legacy.LegacyApprovalScenario.await;
import static io.buzincast.legacy.LegacyApprovalScenario.read;
import static io.buzincast.legacy.LegacyApprovalScenario.ui;
import static io.buzincast.legacy.LegacyRelayAppScenario.*;

/** Authenticated BZCAST02 input, codec switch and recovery, plus the production
 * recording sink and local player with synthetic HEVC access units.
 * Does not enable or exercise HEVC negotiation in native AirPlay. */
final class LegacyHevcTransportScenario {
    private static final int WIDTH=322,HEIGHT=242,FRAMES=60;
    static void check(Instrumentation runner,Activity activity,Bundle result) throws Exception {
        LegacyReceiverService service=(LegacyReceiverService)read(runner,activity,"service");
        await(()->available(runner,service));
        LegacyReceiverSession owner=nativeSession(runner,service);
        if(owner==null || owner.isClosed())throw new AssertionError("No native receiver");
        byte[][] units=LegacyHevcDecodeScenario.relayFixture();
        byte[] avc=LegacyRecordingScenario.frame(runner);
        String capability=Build.VERSION.SDK_INT<21?"unsupported_api":
            LegacyHevcDecodeScenario.decoderAvailable()?"decoded_cropped_main":"no_decoder";
        boolean capable="decoded_cropped_main".equals(capability);
        ui(runner,()->click(activity,"nav-tools"));
        try {
            try(Peer peer=new Peer(runner,activity,service)) {
                LegacyRelayPlayback output=playback(runner,service);
                if(capable) {
                    streamHevc(peer,output,units,System.nanoTime());
                    streamAvc(peer,output,avc,System.nanoTime());
                    streamHevc(peer,output,units,System.nanoTime());
                    peer.channel.send(MirrorPacketCodec.INSTANCE.encode(MirrorPacket.End.INSTANCE));
                } else {
                    peer.video(LegacyHevcDecodeScenario.captureFixture(),System.nanoTime(),WIDTH,HEIGHT,true);
                }
                await(()->output.closed && playback(runner,service)==null);
                if(!capable && (output.decodedFrames!=0 ||
                    !service.relay().state().getMessage().contains("Unsupported relay video")))
                    throw new AssertionError("Unavailable HEVC was not explicitly rejected by the authenticated receiver");
            }
            await(()->available(runner,service));
            // A separate authenticated AVC session must work after HEVC
            // success or rejection, without replacing the native receiver.
            try(Peer peer=new Peer(runner,activity,service)) {
                LegacyRelayPlayback output=playback(runner,service);
                streamAvc(peer,output,avc,System.nanoTime());
                peer.channel.send(MirrorPacketCodec.INSTANCE.encode(MirrorPacket.End.INSTANCE));
                await(()->output.closed && playback(runner,service)==null);
            }
            await(()->available(runner,service));
            if(nativeSession(runner,service)!=owner || owner.isClosed())throw new AssertionError("Relay replaced native receiver");
            result.putString("hevc_transport",capability);
            result.putString("hevc_avc_recovery","pass");
            result.putString("hevc_recording",record(runner,activity,service,capability,result));
        } finally {
            ui(runner,()-> {service.relay().stop();service.stopUrl();});
        }
    }
    private static void streamHevc(Peer peer,LegacyRelayPlayback output,byte[][] units,long base) throws Exception {
        for(int i=0;i<3;i++)peer.video(units[i],base+i,WIDTH,HEIGHT,true);
        peer.video(units[3],base+3,WIDTH,HEIGHT,true);
        stream(peer,output,units[4],base+4,WIDTH,HEIGHT,true);
    }
    private static void streamAvc(Peer peer,LegacyRelayPlayback output,byte[] frame,long base) throws Exception {
        stream(peer,output,frame,base,160,90,false);
    }
    private static void stream(Peer peer,LegacyRelayPlayback output,byte[] frame,long base,int width,int height,boolean hevc) throws Exception {
        long before=output.decodedFrames;
        for(int i=0;i<30;i++) {
            peer.video(frame,base+i*80_000_000L,width,height,hevc);
            SystemClock.sleep(80);
            if(output.failure!=null)throw new AssertionError("Authenticated relay output failed",output.failure);
            if(output.decodedFrames>before && output.width==width && output.height==height && output.videoStats().hevc==hevc && output.videoStats().rendered>0) return;
        }
        await(()->{
            if(output.failure!=null)throw new AssertionError("Authenticated relay output failed",output.failure);
            return output.decodedFrames>before && output.width==width && output.height==height && output.videoStats().hevc==hevc && output.videoStats().rendered>0;
        });
    }
    private static String record(Instrumentation runner,Activity activity,LegacyReceiverService service,String capability,Bundle result) throws Exception {
        LegacyMirrorCapture capture=service.capture();
        byte[] frame=LegacyHevcDecodeScenario.captureFixture();
        LegacyHevcDecodeScenario.replaySession(nativeSession(runner,service),frame,System.nanoTime(),false);
        if(!BuildConfig.RECORDING_ENABLED) {
            result.putString("hevc_capture_path","restricted_disabled");
            capture.start();capture.video(frame,System.nanoTime(),WIDTH,HEIGHT,true);
            if(capture.active() || capture.busy() || capture.files().length!=0)
                throw new AssertionError("Restricted edition accepted HEVC recording");
            return "restricted_disabled";
        }
        if(!"decoded_cropped_main".equals(capability)) {
            result.putString("hevc_capture_path",capability);return capability;
        }
        ui(runner,()-> {
            click(activity,"nav-settings");
            if(new LegacyPreferences(activity).autoFullscreen())click(activity,"auto_fullscreen");
        });
        LegacyReceiverSession live=LegacyAdvertisementScenario.selectHevc(runner,activity,service,"on");
        boolean nativePath=live.hevcEnabled();
        result.putString("hevc_capture_path",nativePath?"native_session":"synthetic_sink");
        if(capture.files().length!=0)throw new AssertionError("Recording fixture requires an empty library");
        ui(runner,capture::start);
        if(!capture.active())throw new AssertionError("HEVC recording did not arm");
        // 40 ms stereo PCM per picture, exact 44.1 kHz sample count.
        short[] pcm=new short[1764*2];
        for(int i=0;i<pcm.length;i++)pcm[i]=(short)(Math.sin(i*.1)*1000);
        long base=System.nanoTime();
        LegacyReceiverSession.Capture production=(LegacyReceiverSession.Capture)read(runner,live,"capture");
        AtomicInteger forwarded=new AtomicInteger();
        AtomicReference<String> captureError=new AtomicReference<>();
        if(nativePath) {
            // Observe the production fan-out after JNI + player configuration.
            // Each audio block follows its matching video in the recorder queue.
            live.capture(new LegacyReceiverSession.Capture() {
                @Override public boolean active() {return production.active();}
                @Override public void ended() {production.ended();}
                @Override public void audio(short[] data,int offset,int count,long pts) {production.audio(data,offset,count,pts);}
                @Override public void video(byte[] data,long pts,int width,int height,boolean hevc) {
                    if(!hevc || width!=WIDTH || height!=HEIGHT || pts!=base+forwarded.get()*40_000_000L ||
                        !java.util.Arrays.equals(data,frame)) {
                        captureError.compareAndSet(null,"HEVC capture lost configuration, dimensions or PTS at frame "+forwarded.get());
                        return;
                    }
                    production.video(data,pts,width,height,true);
                    forwarded.incrementAndGet();
                }
            });
        }
        try {
            byte[][] units=LegacyHevcDecodeScenario.relayFixture();
            if(nativePath)for(int i=0;i<3;i++)LegacyHevcDecodeScenario.replaySession(live,units[i],base,true);
            for(int i=0;i<FRAMES;i++) {
                long pts=base+i*40_000_000L;
                if(nativePath) {
                    int expected=i+1;
                    LegacyHevcDecodeScenario.replaySession(live,units[4],pts,true);
                    await(()->forwarded.get()==expected || !capture.active() || captureError.get()!=null);
                    if(captureError.get()!=null)throw new AssertionError(captureError.get());
                } else capture.video(frame,pts,WIDTH,HEIGHT,true);
                capture.audio(pcm,0,pcm.length,pts);
                if(!capture.active())throw new AssertionError("HEVC capture terminated: "+capture.state().message);
                SystemClock.sleep(nativePath?40:10);
            }
            if(nativePath) {
                await(()->live.videoStats().hevc && live.videoStats().rendered>0);
                if(forwarded.get()!=FRAMES || live.isClosed())throw new AssertionError("Incomplete native video capture");
            }
            await(()->capture.state().recording);
        } finally {
            if(nativePath)live.capture(production);
            ui(runner,capture::stop);await(()->!capture.busy());
        }
        LegacyReceiverSession restored=LegacyAdvertisementScenario.selectHevc(runner,activity,service,"off");
        if(restored.hevcEnabled())throw new AssertionError("HEVC remained enabled after selecting Off");
        LegacyHevcDecodeScenario.replaySession(restored,frame,System.nanoTime(),false);
        ui(runner,()->click(activity,"nav-tools"));
        File[] files=capture.files();
        if(files.length!=1 || files[0].length()<4096)throw new AssertionError("HEVC MKV was not created");
        String name=files[0].getName();
        File artifact=new File(activity.getFilesDir(),"legacy-hevc-recording.b64");
        try(InputStream source=new FileInputStream(files[0]);ByteArrayOutputStream bytes=new ByteArrayOutputStream()) {
            LegacyRecordingScenario.copy(source,bytes);
            try(OutputStream destination=new FileOutputStream(artifact)) {destination.write(Base64.encode(bytes.toByteArray(),Base64.NO_WRAP));}
        }
        android.net.Uri uri=androidx.core.content.FileProvider.getUriForFile(activity,activity.getPackageName()+".recordings",capture.file(name));
        try(InputStream input=activity.getContentResolver().openInputStream(uri)) {
            if(input.read()!=0x1a || input.read()!=0x45 || input.read()!=0xdf || input.read()!=0xa3)
                throw new AssertionError("HEVC record was not available via the export URI");
        }
        ui(runner,()->{
            if(activity.findViewById(android.R.id.content).findViewWithTag("capture-refresh")==null)click(activity,"nav-tools");
            click(activity,"capture-refresh");click(activity,"capture-play:"+name);
        });
        AtomicReference<LegacyUrlPlayer.State> current=new AtomicReference<>();
        long deadline=SystemClock.elapsedRealtime()+60000;
        boolean played=false;
        while(SystemClock.elapsedRealtime()<deadline) {
            ui(runner,()->current.set(service.urlState()));
            LegacyUrlPlayer.State state=current.get();
            if(state!=null && state.failure!=null)throw new AssertionError("HEVC local player failed",state.failure);
            if(state!=null && state.playing && state.width==WIDTH && state.height==HEIGHT && state.positionMs>=250 && state.durationMs>=2000) {
                played=true;break;
            }
            SystemClock.sleep(20);
        }
        if(!played)throw new AssertionError("HEVC local MKV did not play: "+current.get());
        ui(runner,service::stopUrl);
        await(()->{ui(runner,()->current.set(service.urlState()));return current.get()==null;});
        capture.delete(name);
        if(capture.files().length!=0)throw new AssertionError("HEVC recording deletion failed");
        return "recorded_cropped_main";
    }
}
