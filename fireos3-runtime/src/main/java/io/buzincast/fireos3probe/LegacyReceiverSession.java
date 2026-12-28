package io.buzincast.fireos3probe;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.view.Surface;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;

/** Owns native receiver, publisher, audio worker, video decoder and Surface. */
public final class LegacyReceiverSession {
    /** Callbacks borrow decoder buffers; a sink must copy before returning and never block. */
    public interface Capture {
        boolean active();
        void video(byte[] annexB,long ptsNs,int width,int height,boolean hevc);
        void audio(short[] pcm,int offset,int count,long ptsNs);
        void ended();
    }
    private volatile Capture capture;
    public void capture(Capture sink) {capture=sink;}
    public interface Listener {
        void ready(String name);
        void failed(Exception error);
        void stopped();
        default void videoStarted() {}
        default void videoStopped() {}
        default void videoSize(int width,int height) {}
        default void controlsChanged() {}
        default void mediaChanged() {}
        default void streamChanged() {}
        default void connectionChanged(int count) {}
        default void senderVolumeChanged(float db) {}
        default double senderVolumeQuery(double raw) {return raw;}
        /** Runs on the native admission worker, never on the UI or decoder thread. */
        default boolean authorize(String peer) {return true;}
        default void pin(String code) {}
        default boolean acceptsUrl() {return false;}
        default void urlPlay(long token,LegacyUrlRequest request) {}
        default void urlSeek(long token,float seconds) {}
        default void urlRate(long token,float rate) {}
        default void urlStop(long token) {}
    }
    private final Context context;
    private final LegacyAirPlayIdentity.Source identitySource;
    private final Listener listener;
    private final Object nativeLock = new Object();
    private final AudioPacketQueue audioQueue = new AudioPacketQueue();
    private final VideoFrameQueue queue;
    private final ReceiverOptions options;
    private final String nativeHevcDecoder;
    private LegacyNetwork requestedNetwork;
    private volatile LegacyDacp controls;
    private final LegacyMedia media;
    private final AtomicBoolean videoActive = new AtomicBoolean();
    private final AtomicBoolean mirrorActive = new AtomicBoolean();
    private final java.util.concurrent.atomic.AtomicLong streamEpoch=new java.util.concurrent.atomic.AtomicLong();
    final LegacyAudioPlayer audioPlayer;
    final AudioPlaybackClock playbackClock = new AudioPlaybackClock();
    final LegacyAvcPlayer videoPlayer;
    private volatile Thread audioWorker;
    private volatile Exception audioFailure;
    private final AtomicBoolean stopping = new AtomicBoolean();
    private final Thread worker;
    private long handle;
    private int displayWidth,displayHeight,displayFps;
    final CountDownLatch ready = new CountDownLatch(1);
    final CountDownLatch closed = new CountDownLatch(1);
    final CountDownLatch decoded = new CountDownLatch(1);
    volatile int port;
    volatile Exception failure;
    volatile LegacyNetwork network;

    LegacyReceiverSession(Context context, Surface surface, String identity, Listener listener) {
        this(context, surface, identity, listener, false);
    }
    LegacyReceiverSession(Context context, Surface surface, String identity, Listener listener, boolean muted) {
        this(context,surface,identity,listener,muted,null);
    }
    public LegacyReceiverSession(Context context, Surface surface, String identity, Listener listener, ReceiverOptions options) {
        this(context,surface,identity,listener,false,options);
    }
    public LegacyReceiverSession(Context context,Surface surface,String identity,Listener listener,ReceiverOptions options,LegacyNetwork network) {
        this(context,surface,identity,listener,false,options);requestedNetwork=network;
    }
    public LegacyReceiverSession(Context context,Surface surface,LegacyAirPlayIdentity.Source source,Listener listener,ReceiverOptions options,LegacyNetwork network) {
        this(context,surface,source,listener,false,options);requestedNetwork=network;
    }
    LegacyReceiverSession(Context context, Surface surface, String identity, Listener listener, boolean muted, ReceiverOptions options) {
        // The standalone probe keeps its explicit test identity.
        this(context,surface,()->new LegacyAirPlayIdentity(new File(context.getFilesDir(),"receiver.key"),identity),listener,muted,options);
    }
    private LegacyReceiverSession(Context context,Surface surface,LegacyAirPlayIdentity.Source source,Listener listener,boolean muted,ReceiverOptions options) {
        this.context = context.getApplicationContext();
        this.identitySource = source; this.listener = listener; this.options=options;
        displayWidth=options==null?1280:options.width;displayHeight=options==null?720:options.height;displayFps=options==null?30:options.fps;
        String hevcMode=options==null?"off":options.hevcMode;
        boolean fireTv="auto".equals(hevcMode) && ("Amazon".equalsIgnoreCase(android.os.Build.MANUFACTURER) ||
            this.context.getPackageManager().hasSystemFeature("amazon.hardware.fire_tv"));
        nativeHevcDecoder=LegacyHevcCapability.nativeDecoder(hevcMode,options==null || options.advertiseMirroring,
            displayWidth,displayHeight,displayFps,fireTv);
        media=new LegacyMedia(listener::mediaChanged);
        queue = new VideoFrameQueue(audioQueue, () -> { videoActive.set(false); listener.videoStopped(); },active-> {
            mirrorActive.set(active);if(active)streamEpoch.incrementAndGet();
            else {Capture sink=capture;if(sink!=null && sink.active())sink.ended();}
            media.mirroring(active);listener.streamChanged();
        },nativeHevcDecoder!=null);
        if(listener.acceptsUrl())queue.url.listener(new LegacyNativePlayback.Listener() {
            @Override public void play(long token,LegacyUrlRequest request) {listener.urlPlay(token,request);}
            @Override public void seek(long token,float seconds) {listener.urlSeek(token,seconds);}
            @Override public void rate(long token,float rate) {listener.urlRate(token,rate);}
            @Override public void stop(long token) {listener.urlStop(token);}
        });
        queue.connections(listener::streamChanged);
        queue.connectionEvents(listener::connectionChanged);
        queue.volume(new VideoFrameQueue.Volume() {
            @Override public void changed(float db) {listener.senderVolumeChanged(db);}
            @Override public double query(double raw) {return listener.senderVolumeQuery(raw);}
        });
        queue.admission(peer->!stopping.get() && listener.authorize(peer) && !stopping.get());
        if(options!=null && options.requirePin)queue.pin(listener::pin);
        queue.media(new VideoFrameQueue.Media() {
            @Override public void metadata(byte[] bytes) {media.metadata(bytes);}
            @Override public void artwork(byte[] bytes) {media.artwork(bytes);}
            @Override public void progress(long start,long current,long end) {
                if(!mirrorActive.get() && LegacyTrackTimeline.validProgress(start,current,end)) {LegacyDacp target=controls;if(target!=null)target.senderPlaying(true);}
                media.progress(start,current,end);
            }
        });
        audioPlayer = new LegacyAudioPlayer(audioQueue, muted, playbackClock,options,this::audioOutputChanged);
        audioPlayer.tap=(pcm,offset,count,pts)-> {Capture sink=capture;if(sink!=null && sink.active())sink.audio(pcm,offset,count,pts);};
        videoPlayer = new LegacyAvcPlayer(surface, queue, new LegacyAvcPlayer.Listener() {
            @Override public void decodedFrame() {
                decoded.countDown();
                if (videoActive.compareAndSet(false,true)) listener.videoStarted();
            }
            @Override public void resized(int width,int height) { listener.videoSize(width,height); }
            @Override public void encodedFrame(byte[] data,long pts,AvcConfig config) {
                Capture sink=capture;if(sink==null || !sink.active())return;
                byte[] sps=config.spsWithStartCode(),pps=config.ppsWithStartCode();
                byte[] packet=new byte[sps.length+pps.length+data.length];
                System.arraycopy(sps,0,packet,0,sps.length);System.arraycopy(pps,0,packet,sps.length,pps.length);
                System.arraycopy(data,0,packet,sps.length+pps.length,data.length);
                sink.video(packet,pts,config.width,config.height,false);
            }
            @Override public void encodedHevcFrame(byte[] data,long pts,HevcConfig config) {
                Capture sink=capture;if(sink==null || !sink.active())return;
                byte[] packet=config.capturePacket(data);
                if(packet==null) {sink.ended();return;}
                sink.video(packet,pts,config.width,config.height,true);
            }
        }, playbackClock,options!=null && options.lowLatency,options!=null && options.scheduledOutputBufferRelease,
            options==null?LegacyVideoDecoderPolicy.DEFAULT:options.videoDecoderPolicy,nativeHevcDecoder);
        videoPlayer.nativeHevcFps(displayFps);
        worker = new Thread(this::run, "fireos3-live-receiver");
    }

    public void start() { worker.start(); }
    /** Transfers ownership. Release the TextureView's SurfaceTexture in whenReleased,
     * never before the decoder has retired its old Surface. Null detaches video only. */
    public void setVideoSurface(Surface surface,Runnable whenReleased) {
        videoPlayer.setSurface(surface,whenReleased);
    }
    public void detachVideoOutput(Runnable detached) {
        if(detached==null)throw new IllegalArgumentException("Missing output handoff callback");
        videoPlayer.detachSurface(detached);
    }
    /** Transfer physical output only after both the codec Surface and AudioTrack retire.
     * Encoded input and the capture tap remain active during the handoff. */
    public void detachMediaOutput(Runnable detached) {
        if(detached==null)throw new IllegalArgumentException("Missing output handoff callback");
        java.util.concurrent.atomic.AtomicInteger remaining=new java.util.concurrent.atomic.AtomicInteger(2);
        Runnable retired=()-> {if(remaining.decrementAndGet()==0)detached.run();};
        audioPlayer.park(retired);videoPlayer.detachSurface(retired);
    }
    public void resumeMediaOutput() {audioPlayer.resume();}
    public boolean audioOutputActive() {return audioPlayer.outputActive;}
    public boolean audioOutputParked() {return audioPlayer.parked();}
    public void stop() {
        if (!stopping.compareAndSet(false, true)) return;
        queue.close(); audioQueue.close(); worker.interrupt();
        Thread audio = audioWorker;
        if (audio != null) audio.interrupt();
    }

    private void run() {
        LegacyDiscovery discovery = new LegacyDiscovery();
        CountDownLatch discoveryReady=new CountDownLatch(1);
        WifiManager.MulticastLock multicast = null;
        try {
            System.loadLibrary("fireos3_probe");
            network = LegacyNetwork.select(requestedNetwork,options!=null && options.usbOnly);
            if(requestedNetwork!=null && !requestedNetwork.equals(network))throw new java.net.SocketException("Selected local network changed before startup");
            controls=new LegacyDacp(service-> {
                try {if(!discoveryReady.await(10,java.util.concurrent.TimeUnit.SECONDS))throw new IOException("Discovery is not ready");}
                catch(InterruptedException interrupted) {Thread.currentThread().interrupt();throw new IOException("Discovery cancelled",interrupted);}
                return discovery.resolveControl(service,network);
            },()-> {LegacyDacp target=controls;if(target!=null)media.playing(target.state().playing);listener.controlsChanged();});
            queue.controls(new VideoFrameQueue.Controls() {
                @Override public void identity(String id,String token) {media.sender(id,token);LegacyDacp target=controls;if(target!=null)target.update(id,token);}
                @Override public void stopped() {LegacyDacp target=controls;if(target!=null)target.senderStopped();}
            });
            if(options==null || !options.usbOnly)
                multicast=LegacyMulticast.acquire(context,"buzin-api17-probe");
            LegacyAirPlayIdentity identity=identitySource.resolve();
            if(stopping.get())return;
            String[] video, audio;
            synchronized (nativeLock) {
                handle = NativeReceiver.startNetworkReceiver(identity.key.getAbsolutePath(),
                        queue, identity.address, network.address.getHostAddress(), network.prefix,
                        options == null ? null : options.name, options == null ? 0 : options.port,
                        options == null ? 1280 : options.width,options == null ? 720 : options.height,options == null ? 30 : options.fps,options!=null && options.requirePin,options==null || options.allowNewConnections,
                        options==null || options.advertiseVideo,options==null || options.advertiseMirroring,options==null || options.advertiseAudio,
                        options!=null && options.overscanned,options==null?-1:options.audioLatencyMs,
                        options==null || options.alacEnabled,options==null || options.aacEnabled,nativeHevcDecoder!=null);
                if (handle == 0) throw new IOException("Native video receiver could not start");
                port = NativeReceiver.receiverPort(handle);
                video = NativeReceiver.receiverTxt(handle, true);
                audio = NativeReceiver.receiverTxt(handle, false);
            }
            if (stopping.get()) return;
            audioWorker = new Thread(() -> {
                try { audioPlayer.run(stopping::get); }
                catch (Exception error) { if (!stopping.get()) audioFailure = error; }
                catch (LinkageError error) { if (!stopping.get()) audioFailure = new IOException("Legacy audio dependency failed", error); }
            }, "fireos3-live-audio");
            audioWorker.start();
            discovery.start(network.address, identity.address, port, video, audio,options == null ? null : options.name);
            discoveryReady.countDown();
            if (stopping.get()) return;
            ready.countDown(); listener.ready(discovery.name());
            videoPlayer.run(() -> stopping.get() || audioFailure != null);
            if (audioFailure != null) throw audioFailure;
        } catch (Exception error) {
            if (!stopping.get()) { failure = error; listener.failed(error); }
        } catch (LinkageError error) {
            failure = new IOException("Legacy receiver dependency could not load", error);
            listener.failed(failure);
        } finally {
            stopping.set(true);
            // Wake URL-ready and media queue waiters before JNI joins the HTTP
            // workers. This ordering also applies to an unexpected decoder failure.
            queue.close();audioQueue.close();
            Capture sink=capture;capture=null;if(sink!=null)sink.ended();
            // An interrupted start must still unregister records and join native workers.
            Thread.interrupted();
            discoveryReady.countDown();
            LegacyDacp previous=controls;controls=null;if(previous!=null)previous.close();
            media.close();
            try { discovery.close(); } catch (IOException error) { if (failure == null) failure = error; }
            synchronized (nativeLock) {
                if (handle != 0) { NativeReceiver.stopReceiver(handle); handle = 0; }
            }
            audioQueue.close();
            if (audioWorker != null) {
                audioWorker.interrupt();
                try {
                    audioWorker.join(5000);
                    if (audioWorker.isAlive() && failure == null) failure = new IOException("Audio output did not stop");
                } catch (InterruptedException error) {
                    if (failure == null) failure = error;
                    Thread.currentThread().interrupt();
                }
            }
            queue.close();videoPlayer.closeSurface();
            if (multicast != null && multicast.isHeld()) multicast.release();
            port = 0;
            ready.countDown(); closed.countDown(); listener.stopped();
        }
    }

    // Only the synthetic self-test calls this. The lock prevents use-after-free on stop.
    boolean replayHevc(byte[] annexB,long timeNs) {
        ByteBuffer packet=ByteBuffer.allocateDirect(annexB.length);packet.put(annexB);
        synchronized(nativeLock) {
            if(handle==0 || stopping.get())throw new IllegalStateException("Receiver stopped before HEVC replay");
            return NativeReceiver.replayReceiverVideoCodec(handle,packet,annexB.length,timeNs,true);
        }
    }
    void replay(byte[] annexB, long timeNs) {
        ByteBuffer packet = ByteBuffer.allocateDirect(annexB.length); packet.put(annexB);
        synchronized (nativeLock) {
            if (handle == 0 || stopping.get() || !NativeReceiver.replayReceiverVideo(handle, packet, annexB.length, timeNs)) {
                throw new IllegalStateException("Receiver stopped before replay");
            }
        }
    }

    void replayAudio(byte[] encoded, int codec, int spf, long timeNs, float volume, boolean flush) {
        replayAudio(encoded,codec,spf,timeNs,volume,flush,true);
    }
    void replayAudio(byte[] encoded,int codec,int spf,long timeNs,float volume,boolean flush,boolean nativeThread) {
        ByteBuffer packet = ByteBuffer.allocateDirect(encoded.length); packet.put(encoded);
        synchronized (nativeLock) {
            if (handle == 0 || stopping.get() || !NativeReceiver.replayReceiverAudio(handle, packet, encoded.length,
                    codec, spf, timeNs, volume, flush,nativeThread)) throw new IllegalStateException("Audio receiver stopped before replay");
        }
    }
    double senderVolume() { return audioQueue.volumeDb(); }
    // Synthetic metadata fixture, parallel to the separate probe's A/V fixtures.
    void replayMedia(byte[] bytes,int kind,long start,long current,long end) {
        ByteBuffer input=ByteBuffer.allocateDirect(bytes.length);input.put(bytes);
        synchronized(nativeLock) {
            if(handle==0 || stopping.get() || !NativeReceiver.replayReceiverMedia(handle,input,bytes.length,kind,start,current,end))
                throw new IllegalStateException("Metadata fixture rejected");
        }
    }
    public boolean isClosed() { return closed.getCount()==0; }
    public boolean hevcEnabled() {return nativeHevcDecoder!=null;}
    public int listeningPort() { return port; }
    public int connectionCount() {return queue.connectionCount();}
    public String localAddress() { return network == null ? null : network.address.getHostAddress(); }
    public LegacyDacp.State controls() {LegacyDacp current=controls;return current==null?LegacyDacp.inactive():current.state();}
    public boolean volumeStep(LegacyDacp.State expected,int direction) {
        LegacyDacp current=controls;
        return current!=null && current.volumeStep(expected,direction);
    }
    public LegacyMedia.State media() {return media.state();}
    public boolean mirroring() {return mirrorActive.get();}
    public LegacyVideoStats.Snapshot videoStats() {return queue.stats.snapshot(System.nanoTime());}
    public boolean audioActive() {return audioPlayer.streamActive;}
    public LegacyAudioStats audioStats() {return audioPlayer.snapshot();}
    private void audioOutputChanged() {if(audioPlayer.streamActive)streamEpoch.incrementAndGet();listener.streamChanged();}
    public long streamEpoch() {return streamEpoch.get();}
    public void urlPlayback(long token,long positionMs,long durationMs,float rate,boolean ready,boolean buffering) {
        queue.url.update(token,positionMs/1000.0,durationMs/1000.0,rate,ready,buffering);
    }
    public void finishUrl(long token) {queue.url.finish(token);}
    /** Update the next AirPlay negotiation, leaving current decoder/Surface ownership untouched. */
    public boolean updateDisplaySize(int width,int height,int fps) {
        if(stopping.get() || ready.getCount()!=0)return false;
        synchronized(nativeLock) {
            if(stopping.get() || handle==0 || width==displayWidth && height==displayHeight && fps==displayFps)return false;
            if(nativeHevcDecoder!=null && !LegacyHevcCapability.supportsNativeDecoder(nativeHevcDecoder,width,height,fps))return false;
            if(!NativeReceiver.setDisplaySize(handle,width,height,fps))return false;
            videoPlayer.nativeHevcFps(fps);
            displayWidth=width;displayHeight=height;displayFps=fps;return true;
        }
    }
    public void configureAudioBuffer(int cushionMs,int percentile) {audioPlayer.configureBuffer(cushionMs,percentile);}
    public void configureAudioDecoderPolicy(LegacyAudioDecoderPolicy policy) {audioPlayer.configureDecoderPolicy(policy);}
    public void configureAudioOutput(int frames,boolean lowLatency) {audioPlayer.configureOutput(frames,lowLatency);}
    /** Negative gain selects the standalone probe's original raw-dB path. */
    public void clientVolumeGain(float gain) {audioPlayer.clientGain=gain<0?-1:Math.min(1,gain);}
    public void audioFocusGain(float gain) {audioPlayer.focusGain=Math.max(0,Math.min(1,gain));}
    public void control(LegacyDacp.Command command,LegacyDacp.Completion completion) {
        LegacyDacp current=controls;
        if(current==null) {if(completion!=null)completion.complete(new IOException("Receiver is stopped"));}
        else current.command(command,completion);
    }
}
