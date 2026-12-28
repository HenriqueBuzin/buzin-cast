package io.buzincast.fireos3probe;

import android.app.Instrumentation;
import android.app.Activity;
import java.io.File;
import java.nio.ByteBuffer;
import io.buzincast.legacy.LegacyRtspProbe;
import android.graphics.SurfaceTexture;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.os.Build;
import android.os.SystemClock;
import android.util.Base64;
import android.view.Surface;
import java.io.ByteArrayOutputStream;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Local HEVC, production relay output and explicitly requested native receiver proof. */
public final class LegacyHevcDecodeScenario {
    private static byte[] annex(String... parts) {
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        for(String part:parts) {
            byte[] bytes=Base64.decode(part,Base64.DEFAULT);
            out.write(0);out.write(0);out.write(0);out.write(1);out.write(bytes,0,bytes.length);
        }
        return out.toByteArray();
    }
    public static boolean decoderAvailable() {
        if(Build.VERSION.SDK_INT<21)return false;
        for(int i=0;i<MediaCodecList.getCodecCount();i++) {
            MediaCodecInfo info=MediaCodecList.getCodecInfoAt(i);
            if(!info.isEncoder())for(String mime:info.getSupportedTypes())
                if("video/hevc".equalsIgnoreCase(mime))return true;
        }
        return false;
    }
    public static byte[][] relayFixture() {
        return new byte[][]{annex("QAEMAf//AWAAAAMAkAAAAwAAAwA8ugJA"),
            annex("QgEBAWAAAAMAkAAAAwAAAwA8oAqIBAcREZbpKTC8BaAgAAADACAAAAMDIQ=="),
            annex("RAHAc8CJ"),
            annex("AgHQCXiDsJgAAKiA"),
            annex("KAGsdiQr/tyXYJ58Zad/ymfE0AAAAwAAAwAAAwAAAwAAAwAAAwAAAwAArYA=")};
    }
    public static void replaySession(LegacyReceiverSession session,byte[] bytes,long pts,boolean expected) {
        if(session.replayHevc(bytes,pts)!=expected)throw new AssertionError("Native HEVC session admission differs");
    }
    /** The live receiver must survive malformed native input without a service restart. */
    public static void verifyAvcRecovery(LegacyReceiverSession session,byte[] avc) throws Exception {
        long drops=session.videoStats().drops;
        replaySession(session,new byte[]{0,0,0,1,0x42,1},System.nanoTime(),true);
        long deadline=SystemClock.elapsedRealtime()+5000;
        while(session.videoStats().drops==drops && !session.isClosed() && SystemClock.elapsedRealtime()<deadline)
            SystemClock.sleep(20);
        if(session.videoStats().drops<=drops || session.isClosed())throw new AssertionError("Native SPS rejection lost the live receiver");
        long rendered=session.videoStats().rendered;
        for(int i=0;i<16 && session.videoStats().rendered==rendered;i++) {
            session.replay(avc,System.nanoTime());SystemClock.sleep(80);
        }
        deadline=SystemClock.elapsedRealtime()+5000;
        while(session.videoStats().rendered==rendered && !session.isClosed() && SystemClock.elapsedRealtime()<deadline)
            SystemClock.sleep(20);
        if(session.isClosed() || session.videoStats().hevc || session.videoStats().rendered<=rendered)
            throw new AssertionError("Native AVC failed to recover in the same HEVC session");
    }
    public static byte[] captureFixture() {
        byte[][] units=relayFixture();
        HevcConfig.Collector collector=new HevcConfig.Collector();
        collector.accept(units[0]);collector.accept(units[1]);
        HevcConfig config=collector.accept(units[2]);
        if(config==null || config.width!=322 || config.height!=242)throw new AssertionError("Invalid synthetic HEVC configuration");
        return config.capturePacket(units[4]);
    }
    public static String check(Instrumentation runner) throws Exception {
        if(Build.VERSION.SDK_INT<21)return "unsupported_api";
        if(!decoderAvailable())return "no_decoder";
        return decode(runner,new VideoFrameQueue(false,true),0,null);
    }
    private static void input(VideoFrameQueue queue,long handle,byte[] data,long pts) {
        if(handle==0)queue.onVideoData(data,pts,true);
        else if(!replay(handle,data,pts,true))throw new AssertionError("Native HEVC callback rejected");
    }
    private static boolean replay(long handle,byte[] data,long pts,boolean hevc) {
        ByteBuffer buffer=ByteBuffer.allocateDirect(data.length);buffer.put(data);
        return NativeReceiver.replayReceiverVideoCodec(handle,buffer,data.length,pts,hevc);
    }
    private static String decode(Instrumentation runner,VideoFrameQueue queue,long handle,String decoder) throws Exception {
        // x265 synthetic color frame; real VPS/SPS/PPS and a cropped 322x242 IDR.
        byte[][] units=relayFixture();
        byte[] vps=units[0],sps=units[1],pps=units[2],inter=units[3],idr=units[4];
        AtomicReference<SurfaceTexture> texture=new AtomicReference<>();
        runner.runOnMainSync(()-> {
            SurfaceTexture target=new SurfaceTexture(0);
            target.setDefaultBufferSize(322,242);texture.set(target);
        });
        Surface surface=new Surface(texture.get());
        AtomicBoolean stop=new AtomicBoolean(),size=new AtomicBoolean(),capturedKey=new AtomicBoolean();
        AtomicReference<Throwable> failure=new AtomicReference<>();
        LegacyAvcPlayer player=new LegacyAvcPlayer(surface,queue,new LegacyAvcPlayer.Listener() {
            @Override public void decodedFrame() {}
            @Override public void resized(int width,int height) {size.set(width==322 && height==242);}
            @Override public void encodedFrame(byte[] data,long pts,AvcConfig config) {
                throw new AssertionError("HEVC incorrectly reached the AVC-only capture channel");
            }
            @Override public void encodedHevcFrame(byte[] data,long pts,HevcConfig config) {
                if(!HevcConfig.containsPicture(data))throw new AssertionError("Capture received HEVC parameter sets without a picture");
                byte[] packet=config.capturePacket(data);
                if(packet==null || !config.matches(new HevcConfig.Collector().accept(packet)) ||
                    config.width!=322 || config.height!=242 || pts<0)
                    throw new AssertionError("HEVC capture lost codec configuration, dimensions or time");
                if(HevcConfig.containsRandomAccess(data))capturedKey.set(true);
            }
        },new AudioPlaybackClock(),false,false,LegacyVideoDecoderPolicy.DEFAULT,decoder);
        Thread worker=new Thread(()-> {
            try {player.run(stop::get);}catch(Throwable error) {failure.set(error);}
        },"local-hevc-validation");
        worker.start();
        try {
            if(handle!=0) {
                // A truncated replacement SPS invalidates the previous configuration.
                // The following bare IDR must not reach capture or the decoder.
                long before=System.nanoTime();
                input(queue,handle,vps,before);input(queue,handle,sps,before);input(queue,handle,pps,before);
                input(queue,handle,new byte[]{0,0,0,1,0x42,1},before);
                input(queue,handle,idr,before);
                long deadline=SystemClock.elapsedRealtime()+5000;
                while(player.skippedUntilIdr==0 && failure.get()==null && SystemClock.elapsedRealtime()<deadline)
                    SystemClock.sleep(10);
                if(failure.get()!=null)throw new AssertionError("Malformed SPS terminated native video",failure.get());
                if(player.nativeHevcRejections!=1 || player.skippedUntilIdr!=1 || capturedKey.get() || player.queuedFrames!=0)
                    throw new AssertionError("Invalid SPS retained stale native HEVC configuration");
            }
            long pts=System.nanoTime();
            input(queue,handle,vps,pts);input(queue,handle,sps,pts);input(queue,handle,pps,pts);
            input(queue,handle,inter,pts); // must wait for random-access picture
            for(int i=0;i<12 && failure.get()==null && player.renderedFrames==0;i++) {
                input(queue,handle,idr,pts+(i+1)*40_000_000L);
                SystemClock.sleep(80);
            }
            long until=SystemClock.elapsedRealtime()+10000;
            while(player.renderedFrames==0 && failure.get()==null && SystemClock.elapsedRealtime()<until)SystemClock.sleep(20);
            if(failure.get()!=null)throw new AssertionError("HEVC local codec failed",failure.get());
            if(!size.get() || !capturedKey.get() || !queue.stats.snapshot(System.nanoTime()).hevc || player.renderedFrames==0 ||
                    player.skippedUntilIdr<(handle==0?1:2))
                throw new AssertionError("HEVC did not decode cropped video after a random-access picture");
        } finally {
            stop.set(true);queue.close();worker.join(5000);
            if(worker.isAlive()) {worker.interrupt();worker.join(2000);}
            if(worker.isAlive())throw new AssertionError("HEVC codec worker did not release its surface");
            runner.runOnMainSync(()->texture.get().release());
        }
        if(failure.get()!=null)throw new AssertionError("HEVC codec cleanup failed",failure.get());
        if(player.nativeHevcDecoderFailures!=0)throw new AssertionError("Native HEVC decoder reported a failure");
        return "decoded_cropped_main";
    }
    /** Isolated ephemeral native receiver; no network publication or real sender negotiation. */
    public static String checkNative(Instrumentation runner,Activity activity) throws Exception {
        String decoder=LegacyHevcCapability.nativeDecoder(true,true,336,256,30);
        String result=Build.VERSION.SDK_INT<21?"unsupported_api":decoder==null?"unsupported_mode":"decoded_native_main";
        for(String name:new String[]{"off","hidden","requested"}) {
            boolean request=!"off".equals(name),mirroring=!"hidden".equals(name);
            boolean enabled=request && mirroring && decoder!=null;
            // The hidden case requests HEVC with a permissive queue, to test
            // the independent mirroring gate even on a capable API.
            VideoFrameQueue queue=new VideoFrameQueue(false,("hidden".equals(name) || enabled));
            File key=File.createTempFile("hevc-native-",".key",activity.getFilesDir());
            if(!key.delete())throw new AssertionError("Cannot prepare isolated native identity");
            long handle=0;
            try {
                handle=NativeReceiver.startNetworkReceiver(key.getAbsolutePath(),queue,"02:00:00:00:00:66",
                    "127.0.0.1",8,"HEVC native fixture",0,336,256,30,false,true,false,mirroring,false,false,-1,false,false,request);
                if(handle==0)throw new AssertionError("Isolated native receiver failed");
                LegacyRtspProbe.info(activity,NativeReceiver.receiverPort(handle),"hevc-native-"+name+".plist");
                String[] txt=NativeReceiver.receiverTxt(handle,true);
                String features=null;
                for(int i=0;i<txt.length;i+=2)if("features".equals(txt[i])) {
                    if(features!=null)throw new AssertionError("Duplicate native feature flags");
                    features=txt[i+1];
                }
                if(features==null)throw new AssertionError("Missing native feature flags");
                LegacyRtspProbe.write(activity,"hevc-native-"+name+".txt",features.getBytes("US-ASCII"));
                if(enabled) {
                    decode(runner,queue,handle,decoder);
                } else {
                    long pts=System.nanoTime();
                    if(replay(handle,relayFixture()[4],pts,true) || queue.take(0)!=null)
                        throw new AssertionError("Unavailable HEVC reached native video queue: "+name);
                    if(!replay(handle,new byte[]{0,0,1,0x65,1},pts,false))
                        throw new AssertionError("Native AVC callback regressed");
                    VideoFrameQueue.Frame frame=queue.take(500);
                    if(frame==null || frame.hevc)throw new AssertionError("Native AVC frame lost");
                }
            } finally {
                if(handle!=0)NativeReceiver.stopReceiver(handle);
                queue.close();key.delete();
            }
        }
        return result;
    }
    public static String checkRelay(Instrumentation runner) throws Exception {
        // The relay accepts only on API21+ with an installed decoder, even
        // though the authenticated transport itself can carry the codec bit.
        byte[][] units=relayFixture();
        byte[] vps=units[0],sps=units[1],pps=units[2],inter=units[3],idr=units[4];
        LegacyRelayPlayback playback=new LegacyRelayPlayback(()->{});
        AtomicReference<SurfaceTexture> texture=new AtomicReference<>();
        AtomicBoolean retired=new AtomicBoolean();
        try {
            long pts=System.nanoTime();
            if(Build.VERSION.SDK_INT<21 || !decoderAvailable()) {
                try {
                    playback.video(idr,pts,322,242,true);
                    throw new AssertionError("Relay accepted unavailable HEVC");
                } catch(IllegalArgumentException expected) {return Build.VERSION.SDK_INT<21?"unsupported_api":"no_decoder";}
            }
            playback.video(vps,pts,322,242,true);playback.video(sps,pts+1,322,242,true);
            playback.video(pps,pts+2,322,242,true);playback.video(idr,pts+3,322,242,true);
            // Saturate the pre-Surface queue with dependent pictures. The next
            // bare IDR must recover using the separately delivered parameters.
            for(int i=0;i<VideoFrameQueue.MAX_FRAMES;i++)playback.video(inter,pts+4+i,322,242,true);
            if(playback.videoStats().drops<VideoFrameQueue.MAX_FRAMES || playback.decodedFrames!=0)
                throw new AssertionError("Relay did not bound the pre-Surface HEVC queue");
            runner.runOnMainSync(()->{
                SurfaceTexture target=new SurfaceTexture(0);target.setDefaultBufferSize(322,242);texture.set(target);
                playback.surface(new Surface(target),()->retired.set(true));
            });
            long base=System.nanoTime();
            for(int i=0;i<20 && playback.decodedFrames==0 && playback.failure==null;i++) {
                playback.video(idr,base+i*40_000_000L,322,242,true);
                SystemClock.sleep(80);
            }
            long until=SystemClock.elapsedRealtime()+10000;
            while(playback.decodedFrames==0 && playback.failure==null && SystemClock.elapsedRealtime()<until)SystemClock.sleep(20);
            if(playback.failure!=null)throw new AssertionError("HEVC relay output failed",playback.failure);
            if(playback.decodedFrames==0 || playback.width!=322 || playback.height!=242 || !playback.videoStats().hevc)
                throw new AssertionError("HEVC relay failed to decode after pre-Surface overflow");
            return "decoded_cropped_main";
        } finally {
            playback.close();
            long until=SystemClock.elapsedRealtime()+7000;
            while(!playback.closed && SystemClock.elapsedRealtime()<until)SystemClock.sleep(20);
            if(!playback.closed || (texture.get()!=null && !retired.get()))
                throw new AssertionError("HEVC relay did not retire output");
            if(texture.get()!=null)runner.runOnMainSync(()->texture.get().release());
        }
    }

}
