package io.buzincast.fireos3probe;

import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Process;
import java.io.IOException;

/** Single owner for codec, jitter reads and legacy AudioTrack. No audio work on network threads. */
final class LegacyAudioPlayer {
    interface StopSignal { boolean stopped(); }
    private final AudioPacketQueue queue;
    private final boolean muted;
    private final AudioPlaybackClock clock;
    private static final class BufferConfig {
        final int cushionMs,percentile;
        BufferConfig(int cushionMs,int percentile) {this.cushionMs=cushionMs;this.percentile=percentile;}
    }
    private volatile BufferConfig bufferConfig;
    private volatile LegacyAudioDecoderPolicy decoderPolicy;
    private static final class OutputConfig {
        final int frames;final boolean lowLatency;
        OutputConfig(int frames,boolean lowLatency) {this.frames=frames;this.lowLatency=lowLatency;}
    }
    private volatile OutputConfig outputConfig;
    private volatile OutputConfig appliedOutput;
    // Constructor allocation, not a claim about the driver's internal period.
    volatile int outputBufferFrames,outputGeneration;
    volatile long decodedSamples, writtenFrames, playedFrames;
    volatile int playEvents;
    volatile int tunedCushionMs;
    private volatile long[] diagnostics;
    private volatile int diagnosticCodec;
    volatile boolean running, outputActive, streamActive;
    private final AudioOutputHandoff handoff=new AudioOutputHandoff();
    volatile float focusGain=1,clientGain=-1;
    private final Runnable outputChanged;
    interface PcmTap {void decoded(short[] pcm,int offset,int count,long ptsNs);}
    volatile PcmTap tap;

    LegacyAudioPlayer(AudioPacketQueue queue, boolean muted, AudioPlaybackClock clock) {
        this(queue,muted,clock,null);
    }
    LegacyAudioPlayer(AudioPacketQueue queue,boolean muted,AudioPlaybackClock clock,ReceiverOptions options) {
        this(queue,muted,clock,options,()->{});
    }
    LegacyAudioPlayer(AudioPacketQueue queue,boolean muted,AudioPlaybackClock clock,ReceiverOptions options,Runnable outputChanged) {
        this.queue = queue; this.muted = muted; this.clock = clock;
        this.outputChanged=outputChanged;
        decoderPolicy=options==null?LegacyAudioDecoderPolicy.DEFAULT:options.audioDecoderPolicy;
        bufferConfig=new BufferConfig(options==null?20:options.cushionMs,options==null?95:options.percentile);
        outputConfig=new OutputConfig(options==null?0:options.outputBufferFrames,options!=null && options.lowLatency);
    }

    void configureBuffer(int cushionMs,int percentile) {
        if(cushionMs<0 || cushionMs>1000 || percentile<1 || percentile>100)
            throw new IllegalArgumentException("Invalid legacy buffer configuration");
        BufferConfig current=bufferConfig;
        if(current.cushionMs!=cushionMs || current.percentile!=percentile)
            bufferConfig=new BufferConfig(cushionMs,percentile);
    }
    void configureDecoderPolicy(LegacyAudioDecoderPolicy policy) {
        if(policy==null)throw new IllegalArgumentException("Missing audio decoder policy");
        // The effective backend is unchanged. Preserve PCM timing, jitter
        // history and the active decoder when only the requested value changes.
        decoderPolicy=policy;
    }
    void configureOutput(int frames,boolean lowLatency) {
        if(!LegacyAudioOutputPolicy.validRequest(frames))throw new IllegalArgumentException("Invalid hardware buffer frames");
        OutputConfig current=outputConfig;
        if(current.frames!=frames || current.lowLatency!=lowLatency) {
            outputConfig=new OutputConfig(frames,lowLatency);queue.wakeReader();
        }
    }
    void park(Runnable released) {handoff.park(released);queue.wakeReader();}
    void resume() {handoff.resume();queue.wakeReader();}
    boolean parked() {return handoff.parked();}
    void run(StopSignal stop) throws Exception {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);
        LegacyAudioDecoder decoder = null;
        BufferConfig applied=null;
        AudioTrack track = null;
        int trackMinimum=0,trackBytes=0;
        int generation = -1;
        short[] pcm = new short[882]; // 10 ms stereo
        long firstSignalFrame = -1;
        boolean signalled = false;
        float lastGain = 0;
        long lastPacketNs = 0;
        AudioPacketQueue.Packet pending = null;
        try {
            handoff.start();running = true;
            while (!stop.stopped()) {
                if(handoff.parked()) {
                    if(track!=null) {
                        release(track);track=null;outputActive=false;outputBufferFrames=0;
                        writtenFrames=playedFrames=0;firstSignalFrame=-1;signalled=false;clock.reset();
                    }
                    handoff.released();
                }
                // A sender can disappear without a flush/teardown callback.
                // Release output after silence on the encoded input, then rebuild on demand.
                if (generation != queue.generation() || (decoder != null && System.nanoTime()-lastPacketNs > 2000000000L)) {
                    if (decoder != null) { decoder.close(); decoder = null; }
                    if (track != null) { release(track); track = null; outputActive=false;outputBufferFrames=0; }
                    stream(false);
                    generation = queue.generation(); writtenFrames = playedFrames = decodedSamples = 0;
                    firstSignalFrame = -1; signalled = false;
                    clock.reset();
                }
                AudioPacketQueue.Packet packet = pending != null ? pending : queue.take(decoder == null ? 1000 : 0);
                pending = null;
                for (int budget = 0; packet != null && budget < 8; budget++) {
                    if (packet.generation != queue.generation()) {
                        packet = budget == 7 ? null : queue.take(0); continue;
                    }
                    if (packet.generation != generation) { pending = packet; break; }
                    BufferConfig requested=bufferConfig;
                    if(decoder!=null && (applied.cushionMs!=requested.cushionMs || applied.percentile!=requested.percentile)) {
                        // Like the current engine, apply new jitter policy on
                        // the encoded-packet owner thread. No RTSP restart or
                        // cross-thread native decoder mutation.
                        decoder.close();decoder=null;
                        if(track!=null) {release(track);track=null;outputActive=false;outputBufferFrames=0;}
                        stream(false);
                        writtenFrames=playedFrames=decodedSamples=0;
                        firstSignalFrame=-1;signalled=false;clock.reset();
                    }
                    if (decoder == null) {
                        decoder = new LegacyAudioDecoder(packet.codec,packet.spf,requested.cushionMs,requested.percentile,
                            decoderPolicy.effectiveSoftware(packet.codec));
                        applied=requested;
                        diagnosticCodec=packet.codec;stream(true);
                    }
                    decoder.decode(packet.data, packet.timeNs);
                    lastPacketNs = System.nanoTime();
                    long[] stats=decoder.stats();decodedSamples=stats[0];tunedCushionMs=(int)stats[2];diagnostics=stats;
                    // Do not remove a ninth packet without processing it.
                    packet = budget == 7 ? null : queue.take(0);
                }
                if (decoder == null || generation != queue.generation()) continue;
                OutputConfig requestedOutput=outputConfig;
                if(track!=null && requestedOutput!=appliedOutput) {
                    // API17/22 cannot resize a live AudioTrack. Retire only the
                    // PCM output on its owner thread, preserving the compressed
                    // decoder, jitter timeline, RTSP session and capture tap.
                    int requestedBytes=LegacyAudioOutputPolicy.bufferBytes(trackMinimum,requestedOutput.frames,requestedOutput.lowLatency);
                    if(requestedBytes!=trackBytes) {
                        release(track);track=null;outputActive=false;outputBufferFrames=0;
                        writtenFrames=playedFrames=0;firstSignalFrame=-1;signalled=false;clock.reset();
                    }
                    appliedOutput=requestedOutput;
                }
                if(track==null && !handoff.parked()) {
                    trackMinimum=AudioTrack.getMinBufferSize(44100,AudioFormat.CHANNEL_OUT_STEREO,AudioFormat.ENCODING_PCM_16BIT);
                    if(trackMinimum<=0)throw new IOException("Legacy PCM output unsupported");
                    trackBytes=LegacyAudioOutputPolicy.bufferBytes(trackMinimum,requestedOutput.frames,requestedOutput.lowLatency);
                    track=createTrack(trackBytes);
                    track.setStereoVolume(0,0); // apply sender volume before the first PCM write
                    lastGain=0;
                    track.play();outputBufferFrames=trackBytes/LegacyAudioOutputPolicy.BYTES_PER_FRAME;
                    appliedOutput=requestedOutput;outputGeneration++;outputActive=true;
                }
                decoder.read(pcm, 441);
                long[] timing = decoder.timing();
                PcmTap sink=tap;
                if(sink!=null)for(int i=0;i<timing.length;i+=3) {
                    int start=(int)timing[i]*2,count=(int)timing[i+1]*2;
                    if(start>=0 && count>0 && start<=pcm.length-count && timing[i+2]>=0)sink.decoded(pcm,start,count,timing[i+2]);
                }
                // Keep decoding and tapping timestamped PCM even while URL output owns
                // the hardware. A new native stream still signals its takeover via stream().
                if(track==null || handoff.parked()) {Thread.sleep(10);continue;}
                if (firstSignalFrame < 0) {
                    for (int i=0; i<pcm.length; i++) if (pcm[i] != 0) {
                        firstSignalFrame = writtenFrames + i/2; break;
                    }
                }
                float override=clientGain;
                float gain = muted ? 0 : (override<0?queue.gain():override)*focusGain;
                if (gain != lastGain) { track.setStereoVolume(gain, gain); lastGain = gain; }
                int offset = 0;
                while (offset < pcm.length && !stop.stopped() && generation == queue.generation() && !handoff.parked()) {
                    int wrote = track.write(pcm, offset, pcm.length-offset);
                    if (wrote <= 0) throw new IOException("Receiver AudioTrack write failed: " + wrote);
                    offset += wrote;
                }
                for (int i=0; i<timing.length; i+=3) {
                    long accepted = Math.min(timing[i+1], offset/2L-timing[i]);
                    if (accepted > 0) clock.submit(writtenFrames+timing[i], accepted, timing[i+2]);
                }
                writtenFrames += offset/2;
                playedFrames = clock.updateHead(track.getPlaybackHeadPosition(), System.nanoTime());
                if (!signalled && firstSignalFrame >= 0 && playedFrames > firstSignalFrame) {
                    signalled = true; playEvents++;
                }
            }
        } finally {
            boolean retired=false;
            try {if(track!=null)release(track);retired=true;}
            finally {
                try {if(decoder!=null)decoder.close();}
                finally {
                    clock.reset();outputActive=!retired && track!=null;if(retired)outputBufferFrames=0;running=false;
                    try {stream(false);}finally {handoff.stopped(retired);}
                }
            }
        }
    }
    LegacyAudioStats snapshot() {
        long[] values=diagnostics;
        return streamActive && values!=null && values.length>=11?new LegacyAudioStats(diagnosticCodec,values):null;
    }
    private void stream(boolean active) {
        if(!active)diagnostics=null;
        if(streamActive==active)return;streamActive=active;outputChanged.run();
    }

    private static AudioTrack createTrack(int bytes) throws IOException {
        AudioTrack track = new AudioTrack(AudioManager.STREAM_MUSIC, 44100, AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_16BIT, bytes, AudioTrack.MODE_STREAM);
        if (track.getState() != AudioTrack.STATE_INITIALIZED) { track.release(); throw new IOException("Legacy PCM output init failed"); }
        return track;
    }
    private static void release(AudioTrack track) {
        try { if (track.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) track.stop(); }
        finally { track.release(); }
    }
}
