package io.buzincast.fireos3probe;

import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.SystemClock;
import android.view.Surface;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Collections;

/** API 17 streaming decoder. All MediaCodec operations belong to one worker. */
final class LegacyAvcPlayer {
    interface StopSignal { boolean stopped(); }
    interface Listener {
        void decodedFrame();
        default void resized(int width,int height) {}
        default void encodedFrame(byte[] data,long ptsNs,AvcConfig config) {}
        default void encodedHevcFrame(byte[] data,long ptsNs,HevcConfig config) {}
    }
    private final OwnedTargetSlot<Surface> targets=new OwnedTargetSlot<>();
    private OwnedTargetSlot.Target<Surface> target;
    private final java.util.concurrent.ConcurrentLinkedQueue<Runnable> detachReplies=new java.util.concurrent.ConcurrentLinkedQueue<>();
    private volatile boolean displayClosed;
    private final VideoFrameQueue queue;
    private final Listener listener;
    private final AudioPlaybackClock clock;
    private final boolean lowLatency,alignedRelease;
    private final LegacyVideoDecoderPolicy decoderPolicy;
    volatile Map<String,Integer> configuredHints=Collections.emptyMap();
    volatile int hintFallbacks;
    private final LegacyFramePacing pacing=new LegacyFramePacing();
    private long releaseNs;
    volatile int nativeScheduledFrames,softwarePacedFrames;
    volatile int waitedFrames, droppedFrames, renderedFrames;
    volatile long lastDelayNs = AudioPlaybackClock.UNKNOWN;
    volatile long lastRenderedPtsNs = AudioPlaybackClock.UNKNOWN;
    volatile long lastRenderDelayNs = AudioPlaybackClock.UNKNOWN;
    volatile long lastQueueDelayNs,lastDecodeDelayNs;
    volatile int queuedFrames, outputFrames;
    volatile int skippedWithoutTarget,skippedUntilIdr;
    // The codec gets small relative tags; Unix NTP stays outside the platform codec.
    // This also preserves nanoseconds and separates resets/clock jumps from decoder time.
    private static final class Pending {
        final long pts,queuedNs;
        Pending(long pts,long queuedNs) { this.pts=pts;this.queuedNs=queuedNs; }
    }
    private final LinkedHashMap<Long,Pending> timestamps = new LinkedHashMap<>();
    private long nextTokenUs = 1000;
    private final MediaCodec.BufferInfo output = new MediaCodec.BufferInfo();
    private MediaCodec codec;
    private final String nativeHevcDecoder;
    private ByteBuffer[] inputs;
    private AvcConfig config;
    private HevcConfig hevcConfig;
    private final HevcConfig.Collector hevcCollector=new HevcConfig.Collector();
    private boolean hevcStream;
    private int generation = -1;
    private int relayEpoch;
    private int relayStallsWithoutFrame;

    LegacyAvcPlayer(Surface surface, VideoFrameQueue queue, Listener listener, AudioPlaybackClock clock) {
        this(surface,queue,listener,clock,false);
    }
    LegacyAvcPlayer(Surface surface,VideoFrameQueue queue,Listener listener,AudioPlaybackClock clock,boolean lowLatency) {
        this(surface,queue,listener,clock,lowLatency,false);
    }
    LegacyAvcPlayer(Surface surface,VideoFrameQueue queue,Listener listener,AudioPlaybackClock clock,boolean lowLatency,boolean alignedRelease) {
        this(surface,queue,listener,clock,lowLatency,alignedRelease,LegacyVideoDecoderPolicy.DEFAULT);
    }
    LegacyAvcPlayer(Surface surface,VideoFrameQueue queue,Listener listener,AudioPlaybackClock clock,boolean lowLatency,
                    boolean alignedRelease,LegacyVideoDecoderPolicy decoderPolicy) {
        this(surface,queue,listener,clock,lowLatency,alignedRelease,decoderPolicy,null);
    }
    LegacyAvcPlayer(Surface surface,VideoFrameQueue queue,Listener listener,AudioPlaybackClock clock,boolean lowLatency,
                    boolean alignedRelease,LegacyVideoDecoderPolicy decoderPolicy,String nativeHevcDecoder) {
        this.nativeHevcDecoder=nativeHevcDecoder;
        setSurface(surface,null);this.queue = queue; this.listener = listener; this.clock = clock;
        this.lowLatency=lowLatency;this.alignedRelease=alignedRelease;this.decoderPolicy=decoderPolicy;
    }

    void setSurface(Surface surface,Runnable whenReleased) {
        targets.request(surface,surface==null?null:()-> {
            try {surface.release();} finally {if(whenReleased!=null)whenReleased.run();}
        });
    }
    /** Acknowledge only after the decoder has stopped using its old Surface. */
    void detachSurface(Runnable detached) {
        targets.request(null,null);
        if(displayClosed) {detached.run();return;}
        detachReplies.add(detached);
        if(displayClosed && detachReplies.remove(detached))detached.run();
    }
    private void acknowledgeDetach() {Runnable reply;while((reply=detachReplies.poll())!=null)reply.run();}
    void closeSurface() { try {targets.close();}finally {displayClosed=true;acknowledgeDetach();} }
    private void applyTarget() {
        if(targets.changed()) {releaseCodec();target=targets.activate();}
        if(target==null && !targets.changed())acknowledgeDetach();
    }

    private boolean outputChanged() {
        return targets.changed() || queue.relayEpoch()!=relayEpoch;
    }

    void run(StopSignal stop) throws IOException, InterruptedException {
        try {
            while (!stop.stopped()) {
                int current = queue.generation();
                if (current != generation) { releaseCodec();resetStreamConfig();generation = current; }
                applyTarget();
                VideoFrameQueue.Frame frame = queue.take(codec == null ? 50 : 10);
                applyTarget();
                int currentRelayEpoch = queue.relayEpoch();
                if (currentRelayEpoch!=relayEpoch) {
                    releaseCodec();
                    relayEpoch=currentRelayEpoch;
                }
                if (frame != null) {
                    if (frame.relayEpoch!=relayEpoch) {queue.stats.discarded(frame.generation,1);continue;}
                    if (frame.generation != generation) {
                        releaseCodec();resetStreamConfig();generation = frame.generation;
                    }
                    if(frame.hevc!=hevcStream) {
                        releaseCodec();resetStreamConfig();hevcStream=frame.hevc;
                    }
                    if(hevcStream) {
                        processHevc(frame,stop);
                        drain(stop);
                        continue;
                    }
                    AvcConfig received = AvcConfig.fromAnnexB(frame.data);
                    if (received==null) received=frame.recoveryConfig;
                    if (received != null && (config == null || !config.matches(received))) {
                        releaseCodec();config=received;
                    }
                    if(config!=null)listener.encodedFrame(frame.data,frame.timeNs,config);
                    if(target==null) {skippedWithoutTarget++;queue.stats.discarded(frame.generation,1);continue;}
                    // A fresh API17 codec cannot resume from dependent P/B frames.
                    // Keep the parameter sets across display changes, not stream resets.
                    if(codec==null) {
                        if(config==null || !AvcConfig.containsIdr(frame.data)) {skippedUntilIdr++;queue.stats.discarded(frame.generation,1);continue;}
                        configure(config);
                    }
                    if (codec != null) enqueue(frame, stop);
                }
                drain(stop);
            }
        } finally { try {releaseCodec();} finally {closeSurface();} }
    }

    private void resetStreamConfig() {
        config=null;hevcConfig=null;hevcCollector.reset();hevcStream=false;
    }

    private void processHevc(VideoFrameQueue.Frame frame,StopSignal stop) throws IOException,InterruptedException {
        if(android.os.Build.VERSION.SDK_INT<21)throw new IOException("HEVC decoding unavailable below API21");
        if(frame.hevcRecoveryConfig!=null) {
            hevcCollector.restore(frame.hevcRecoveryConfig);
            if(!frame.hevcRecoveryConfig.matches(hevcConfig))releaseCodec();
            hevcConfig=frame.hevcRecoveryConfig;
        }
        HevcConfig received=hevcCollector.accept(frame.data);
        if(!hevcCollector.complete() && hevcConfig!=null) {releaseCodec();hevcConfig=null;}
        if(received!=null && !received.matches(hevcConfig)) {
            releaseCodec();hevcConfig=received;
        }
        if(!HevcConfig.containsPicture(frame.data))return;
        if(hevcConfig!=null)listener.encodedHevcFrame(frame.data,frame.timeNs,hevcConfig);
        if(target==null) {skippedWithoutTarget++;queue.stats.discarded(frame.generation,1);return;}
        if(codec==null) {
            if(hevcConfig==null || !HevcConfig.containsRandomAccess(frame.data)) {
                skippedUntilIdr++;queue.stats.discarded(frame.generation,1);return;
            }
            configureFormat("video/hevc",hevcConfig.width,hevcConfig.height,hevcConfig.codecSpecificData(),null);
        }
        enqueue(frame,stop);
    }

    private void configure(AvcConfig next) throws IOException {
        configureFormat("video/avc",next.width,next.height,next.spsWithStartCode(),next.ppsWithStartCode());
        config=next;
    }

    private void configureFormat(String mime,int width,int height,byte[] csd0,byte[] csd1) throws IOException {
        releaseCodec();
        Map<String,Integer> hints=decoderPolicy.hints(android.os.Build.VERSION.SDK_INT,lowLatency);
        try {startCodec(mime,width,height,csd0,csd1,hints);}
        catch(IOException | RuntimeException rejected) {
            if(hints.isEmpty())throw rejected;
            // Optional codec hints may be rejected even on a supported SDK.
            // Release that instance and retry the same video configuration once.
            hintFallbacks++;
            android.util.Log.w("LegacyAvcPlayer","Optional MediaFormat hints rejected; retrying without hints",rejected);
            startCodec(mime,width,height,csd0,csd1,Collections.<String,Integer>emptyMap());
        }
        listener.resized(width,height);
    }

    private void startCodec(String mime,int width,int height,byte[] csd0,byte[] csd1,Map<String,Integer> hints) throws IOException {
        MediaFormat format=MediaFormat.createVideoFormat(mime,width,height);
        format.setByteBuffer("csd-0",ByteBuffer.wrap(csd0));
        if(csd1!=null)format.setByteBuffer("csd-1",ByteBuffer.wrap(csd1));
        format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, VideoFrameQueue.MAX_BYTES);
        for(Map.Entry<String,Integer> hint:hints.entrySet())format.setInteger(hint.getKey(),hint.getValue());
        MediaCodec candidate=nativeHevcDecoder!=null && "video/hevc".equals(mime)?
            MediaCodec.createByCodecName(nativeHevcDecoder):MediaCodec.createDecoderByType(mime);
        boolean started=false;
        try {
            candidate.configure(format,target.value,null,0);
            candidate.start();
            ByteBuffer[] buffers=candidate.getInputBuffers();
            codec=candidate;inputs=buffers;configuredHints=hints;started=true;
        } finally {
            if(!started)try {candidate.release();} catch(RuntimeException cleanup) {
                android.util.Log.w("LegacyAvcPlayer","Could not release rejected decoder",cleanup);
            }
        }
    }

    private void enqueue(VideoFrameQueue.Frame frame, StopSignal stop) throws InterruptedException {
        long deadline = SystemClock.elapsedRealtime()+1000;
        while (!stop.stopped()) {
            if(outputChanged())return;
            int index = codec.dequeueInputBuffer(10000);
            if (index >= 0) {
                ByteBuffer buffer = inputs[index]; buffer.clear();
                if (frame.data.length > buffer.remaining()) throw new IllegalStateException("Video frame exceeds decoder input capacity");
                buffer.put(frame.data);
                if (timestamps.size() >= 64) throw new IllegalStateException("Video output timestamp budget exceeded");
                long token = nextTokenUs; nextTokenUs += 1000;
                long queuedNs=System.nanoTime();lastQueueDelayNs=queuedNs-frame.receivedNs;
                codec.queueInputBuffer(index, 0, frame.data.length, token, 0);
                timestamps.put(token,new Pending(frame.timeNs,queuedNs)); queuedFrames++;
                return;
            }
            drain(stop);
            if (SystemClock.elapsedRealtime() > deadline) {
                if (outputChanged() || stop.stopped()) return;
                if (relayStallsWithoutFrame<2 && queue.recoverRelayStall(relayEpoch)) {
                    relayStallsWithoutFrame++;
                    android.util.Log.w("LegacyAvcPlayer","Relay decoder input stalled; waiting for a new IDR");
                    return;
                }
                throw new IllegalStateException("Video decoder input stalled");
            }
        }
    }

    private void drain(StopSignal stop) throws InterruptedException {
        if (codec == null) return;
        for (int attempt=0; attempt<32; attempt++) {
            if(outputChanged())return;
            int index = codec.dequeueOutputBuffer(output, 0);
            if (index >= 0) {
                boolean frame = output.size > 0 && (output.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0;
                boolean render = false;
                long sourcePts = AudioPlaybackClock.UNKNOWN;
                try {
                    if (frame) {
                        outputFrames++;
                        Pending pending = timestamps.remove(output.presentationTimeUs);
                        if (pending == null) throw new IllegalStateException("Video output has no source timestamp");
                        sourcePts = pending.pts;lastDecodeDelayNs=System.nanoTime()-pending.queuedNs;
                        render = readyToRender(sourcePts,stop) && !outputChanged() && !stop.stopped() && generation==queue.generation();
                    }
                }
                finally {
                    if(render && alignedRelease && LegacyFramePacing.nativeTimestampSupported(android.os.Build.VERSION.SDK_INT)) {
                        Api21.release(codec,index,releaseNs);nativeScheduledFrames++;
                    } else {
                        codec.releaseOutputBuffer(index,render);
                        if(render && alignedRelease)softwarePacedFrames++;
                    }
                }
                if(frame)queue.stats.output(generation,render,System.nanoTime());
                if (frame && !render) droppedFrames++;
                if (render) {
                    relayStallsWithoutFrame=0;
                    lastRenderDelayNs=lastDelayNs; lastRenderedPtsNs=sourcePts;
                    renderedFrames++; listener.decodedFrame();
                }
            } else if (index != MediaCodec.INFO_OUTPUT_FORMAT_CHANGED && index != MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED) {
                return;
            }
        }
    }

    private boolean readyToRender(long ptsNs, StopSignal stop) throws InterruptedException {
        long started = System.nanoTime();
        long unknownSince=0;
        boolean waited = false;
        long lead=LegacyFramePacing.leadNs(alignedRelease,android.os.Build.VERSION.SDK_INT);
        while (!stop.stopped() && generation == queue.generation() && !outputChanged()) {
            long now = System.nanoTime(), delay = clock.delayNs(ptsNs, now);
            lastDelayNs = delay;
            if (delay == AudioPlaybackClock.UNKNOWN) {
                if(unknownSince==0)unknownSince=now;
                // A short hole in PCM metadata must not immediately turn an
                // already-synchronized stream into video-only. Pure video and
                // explicit flush still render immediately; recovery is bounded.
                if(clock.recentlyActive(now) && now-unknownSince<100000000L && now-started<250000000L) {
                    if(!waited) {waitedFrames++;waited=true;}
                    Thread.sleep(2);continue;
                }
                if(!alignedRelease)return true;
                delay=pacing.videoDelay(ptsNs,now);lastDelayNs=delay;
            } else {
                unknownSince=0;
                if(alignedRelease)pacing.reset();
            }
            if (delay < -LegacyFramePacing.MAX_LATE_NS || delay > LegacyFramePacing.MAX_EARLY_NS ||
                    now-started > LegacyFramePacing.MAX_EARLY_NS) return false;
            if (delay <= lead) {
                if(alignedRelease)releaseNs=now+Math.max(0,delay);
                return true;
            }
            if (!waited) { waitedFrames++; waited=true; }
            Thread.sleep(Math.min(5, Math.max(1, (delay-lead)/1000000L)));
        }
        return false;
    }

    // Isolate the API21 overload from the API17 class verifier.
    @android.annotation.TargetApi(21)
    private static final class Api21 {
        static void release(MediaCodec codec,int index,long timestampNs) {
            codec.releaseOutputBuffer(index,timestampNs);
        }
    }

    private void releaseCodec() {
        pacing.reset();
        MediaCodec previous = codec;
        codec = null; inputs = null; configuredHints=Collections.emptyMap(); timestamps.clear(); nextTokenUs=1000;
        if (previous != null) previous.release();
    }
}
