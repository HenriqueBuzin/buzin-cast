package io.buzincast.fireos3probe;

import android.app.Instrumentation;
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

/** Local HEVC proof only; the production RAOP and relay offers remain AVC-only. */
public final class LegacyHevcDecodeScenario {
    private static byte[] annex(String... parts) {
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        for(String part:parts) {
            byte[] bytes=Base64.decode(part,Base64.DEFAULT);
            out.write(0);out.write(0);out.write(0);out.write(1);out.write(bytes,0,bytes.length);
        }
        return out.toByteArray();
    }
    private static boolean decoderAvailable() {
        for(int i=0;i<MediaCodecList.getCodecCount();i++) {
            MediaCodecInfo info=MediaCodecList.getCodecInfoAt(i);
            if(!info.isEncoder())for(String mime:info.getSupportedTypes())
                if("video/hevc".equalsIgnoreCase(mime))return true;
        }
        return false;
    }
    public static String check(Instrumentation runner) throws Exception {
        if(Build.VERSION.SDK_INT<21)return "unsupported_api";
        if(!decoderAvailable())return "no_decoder";
        // x265 synthetic color frame; real VPS/SPS/PPS and a cropped 322x242 IDR.
        byte[] vps=annex("QAEMAf//AWAAAAMAkAAAAwAAAwA8ugJA");
        byte[] sps=annex("QgEBAWAAAAMAkAAAAwAAAwA8oAqIBAcREZbpKTC8BaAgAAADACAAAAMDIQ==");
        byte[] pps=annex("RAHAc8CJ");
        byte[] inter=annex("AgHQCXiDsJgAAKiA");
        byte[] idr=annex("KAGsdiQr/tyXYJ58Zad/ymfE0AAAAwAAAwAAAwAAAwAAAwAAAwAAAwAArYA=");
        AtomicReference<SurfaceTexture> texture=new AtomicReference<>();
        runner.runOnMainSync(()-> {
            SurfaceTexture target=new SurfaceTexture(0);
            target.setDefaultBufferSize(322,242);texture.set(target);
        });
        Surface surface=new Surface(texture.get());
        VideoFrameQueue queue=new VideoFrameQueue(false,true);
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
        },new AudioPlaybackClock());
        Thread worker=new Thread(()-> {
            try {player.run(stop::get);}catch(Throwable error) {failure.set(error);}
        },"local-hevc-validation");
        worker.start();
        try {
            long pts=System.nanoTime();
            queue.onVideoData(vps,pts,true);queue.onVideoData(sps,pts,true);queue.onVideoData(pps,pts,true);
            queue.onVideoData(inter,pts,true); // must wait for random-access picture
            for(int i=0;i<12 && failure.get()==null && player.renderedFrames==0;i++) {
                queue.onVideoData(idr,pts+(i+1)*40_000_000L,true);
                SystemClock.sleep(80);
            }
            long until=SystemClock.elapsedRealtime()+10000;
            while(player.renderedFrames==0 && failure.get()==null && SystemClock.elapsedRealtime()<until)SystemClock.sleep(20);
            if(failure.get()!=null)throw new AssertionError("HEVC local codec failed",failure.get());
            if(!size.get() || !capturedKey.get() || !queue.stats.snapshot(System.nanoTime()).hevc || player.renderedFrames==0 || player.skippedUntilIdr==0)
                throw new AssertionError("HEVC did not decode cropped video after a random-access picture");
        } finally {
            stop.set(true);queue.close();worker.join(5000);
            if(worker.isAlive()) {worker.interrupt();worker.join(2000);}
            if(worker.isAlive())throw new AssertionError("HEVC codec worker did not release its surface");
            runner.runOnMainSync(()->texture.get().release());
        }
        return "decoded_cropped_main";
    }
}
