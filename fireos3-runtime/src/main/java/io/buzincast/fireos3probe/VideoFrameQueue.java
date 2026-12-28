package io.buzincast.fireos3probe;

import java.util.ArrayDeque;

/** Bounded handoff from native receiver threads to the API 17 decoder worker. */
final class VideoFrameQueue {
    static final int MAX_BYTES = 4 * 1024 * 1024;
    // A quarter-second at 60 fps fits the scheduler's maximum wait. Encoded
    // memory remains independently capped at 4 MiB, including large IDRs.
    static final int MAX_FRAMES = 16;
    private final ArrayDeque<Frame> frames = new ArrayDeque<>();
    final LegacyVideoStats stats=new LegacyVideoStats();
    private final boolean recoverRelayOverflow,allowHevc;
    private int bytes;
    private volatile int relayEpoch;
    private boolean waitingForRelayIdr;
    private AvcConfig relayRecoveryConfig;
    private final HevcConfig.Collector relayHevcCollector=new HevcConfig.Collector();
    private HevcConfig relayHevcConfig;
    private Boolean relayHevc;
    private boolean relayOutputReady=true;
    private volatile boolean closed;
    private volatile int activeConnections;
    interface Pin {void display(String code);}
    private volatile Pin pin;
    private final java.util.Set<String> trustedKeys=new java.util.HashSet<>();
    void pin(Pin value) {pin=value;}
    @SuppressWarnings("unused") public void onDisplayPin(String code) {
        Pin listener=pin;
        if(!closed && listener!=null && code!=null && code.matches("[0-9]{4}"))listener.display(code);
    }
    @SuppressWarnings("unused") public void onRegisterClient(String key) {
        synchronized(this) {
            if(closed || pin==null || key==null || !key.matches("[A-Za-z0-9+/]{43}=") || trustedKeys.size()>=16 && !trustedKeys.contains(key))return;
            trustedKeys.add(key);
        }
        Pin listener=pin;if(listener!=null && !closed)listener.display(null);
    }
    @SuppressWarnings("unused") public synchronized boolean onCheckRegister(String key) {
        return !closed && pin!=null && trustedKeys.contains(key);
    }
    interface Admission {boolean allow(String peer);}
    private volatile Admission admission;
    void admission(Admission value) {admission=value;}
    @SuppressWarnings("unused") public boolean onConnectionRequest(String peer) {
        Admission gate=admission;
        return !closed && (gate==null || gate.allow(peer)) && !closed;
    }
    final LegacyNativePlayback url=new LegacyNativePlayback();
    @SuppressWarnings("unused") public boolean videoUrlEnabled() {return url.enabled();}
    @SuppressWarnings("unused") public boolean onVideoPlay(byte[] bytes,float seconds) {
        String location;
        try {location=java.nio.charset.Charset.forName("UTF-8").newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(bytes)).toString();}
        catch(java.nio.charset.CharacterCodingException invalid) {return false;}
        try {url.play(location,seconds);}catch(IllegalArgumentException invalid) {return false;}
        if(!url.enabled())return false;
        onVideoReset();if(audio!=null)audio.flush();return true;
    }
    @SuppressWarnings("unused") public void onVideoWaitReady() {
        try {url.awaitReady(10000);}catch(InterruptedException interrupted) {Thread.currentThread().interrupt();}
    }
    @SuppressWarnings("unused") public void onVideoScrub(float seconds) {url.seek(seconds);}
    @SuppressWarnings("unused") public void onVideoRate(float rate) {url.rate(rate);}
    @SuppressWarnings("unused") public void onVideoStop() {url.stop();}
    @SuppressWarnings("unused") public double[] getVideoPlaybackInfo() {return url.state().values();}
    @SuppressWarnings("unused") public void onVideoUrlReset(boolean abandoned) {
        LegacyNativePlayback.State state=url.state();
        if(!abandoned || state.ready && !state.buffering && state.rate==0)url.stop();
    }
    private volatile Runnable connectionsChanged;
    interface ConnectionCount {void changed(int count);}
    private volatile ConnectionCount connectionCountChanged;
    void connectionEvents(ConnectionCount changed) {connectionCountChanged=changed;}
    void connections(Runnable changed) {connectionsChanged=changed;}
    int connectionCount() {return activeConnections;}
    @SuppressWarnings("unused") public void onConnectionChanged(boolean connected) {
        Runnable changed;ConnectionCount event;int count;
        synchronized(this) {
            if(closed)return;
            activeConnections=Math.max(0,activeConnections+(connected?1:-1));changed=connectionsChanged;
            count=activeConnections;event=connectionCountChanged;
        }
        if(event!=null)event.changed(count);
        if(changed!=null)changed.run();
    }
    private String failure;
    private int generation;
    private final AudioPacketQueue audio;
    private final Runnable reset;
    interface Mirror {void changed(boolean active);}
    private final Mirror mirror;
    private boolean mirroring;
    interface Controls {void identity(String id,String token);void stopped();}
    private volatile Controls controls;
    interface Media {void metadata(byte[] bytes);void artwork(byte[] bytes);void progress(long start,long current,long end);}
    private volatile Media media;
    void media(Media media) {this.media=media;}
    @SuppressWarnings("unused") public synchronized void onMetadata(byte[] bytes) {Media target=media;if(target!=null)target.metadata(bytes);}
    @SuppressWarnings("unused") public synchronized void onArtwork(byte[] bytes) {Media target=media;if(target!=null)target.artwork(bytes);}
    @SuppressWarnings("unused") public synchronized void onProgress(long start,long current,long end) {Media target=media;if(target!=null)target.progress(start,current,end);}
    void controls(Controls controls) {this.controls=controls;}
    @SuppressWarnings("unused") public void onDacpId(String id,String token) {
        Controls target=controls;if(target!=null)target.identity(id,token);
    }
    @SuppressWarnings("unused") public void onSenderStopped() {
        Controls target=controls;if(target!=null)target.stopped();
    }

    VideoFrameQueue() { this(null); }
    VideoFrameQueue(boolean recoverRelayOverflow) { this(null,null,null,recoverRelayOverflow,false); }
    /** Explicit opt-in for a capable relay or local decoder validation. */
    VideoFrameQueue(boolean recoverRelayOverflow,boolean allowHevc) {this(null,null,null,recoverRelayOverflow,allowHevc);}
    VideoFrameQueue(AudioPacketQueue audio) { this(audio,null); }
    VideoFrameQueue(AudioPacketQueue audio, Runnable reset) { this(audio,reset,null); }
    VideoFrameQueue(AudioPacketQueue audio,Runnable reset,Mirror mirror) {this(audio,reset,mirror,false,false);}
    VideoFrameQueue(AudioPacketQueue audio,Runnable reset,Mirror mirror,boolean allowHevc) {this(audio,reset,mirror,false,allowHevc);}
    boolean allowsHevc() {return allowHevc;}
    private VideoFrameQueue(AudioPacketQueue audio,Runnable reset,Mirror mirror,boolean recoverRelayOverflow,boolean allowHevc) {
        this.audio=audio;this.reset=reset;this.mirror=mirror;this.recoverRelayOverflow=recoverRelayOverflow;this.allowHevc=allowHevc;
    }
    private void mirrorMode(boolean active) {
        if(mirroring==active)return;
        mirroring=active;if(mirror!=null)mirror.changed(active);
    }
    @SuppressWarnings("unused") public boolean audioEnabled() { return audio != null; }
    @SuppressWarnings("unused") public void onAudioData(byte[] data, int codec, long timeNs) {
        if (audio != null) audio.offer(data, codec, timeNs);
    }
    @SuppressWarnings("unused") public void onAudioFormat(int codec, int spf) { if (audio != null) audio.format(codec, spf); }
    @SuppressWarnings("unused") public void onAudioFlush() { if (audio != null) audio.flush(); }
    interface Volume {void changed(float db);double query(double raw);}
    private volatile Volume volume;
    void volume(Volume callbacks) {volume=callbacks;}
    @SuppressWarnings("unused") public void onAudioVolume(float db) {
        if(closed || audio==null || Float.isNaN(db) || Float.isInfinite(db))return;
        audio.volume(db);
        Volume sink=volume;
        if(sink!=null && activeConnections>0)sink.changed((float)audio.volumeDb());
    }
    @SuppressWarnings("unused") public double getAudioVolume() {
        double raw=audio==null?0:audio.volumeDb();
        Volume sink=volume;
        return sink!=null && activeConnections>0?sink.query(raw):raw;
    }

    static final class Frame {
        final byte[] data;
        final long timeNs;
        final long receivedNs=System.nanoTime();
        final int generation;
        final int relayEpoch;
        final AvcConfig recoveryConfig;
        final HevcConfig hevcRecoveryConfig;
        final boolean hevc;
        Frame(byte[] data,long timeNs,int generation,int relayEpoch,AvcConfig recoveryConfig,HevcConfig hevcRecoveryConfig,boolean hevc) {
            this.data=data;this.timeNs=timeNs;this.generation=generation;
            this.relayEpoch=relayEpoch;this.recoveryConfig=recoveryConfig;this.hevcRecoveryConfig=hevcRecoveryConfig;this.hevc=hevc;
        }
    }

    // JNI owns a fresh byte[] per invocation. Do not block a network worker.
    @SuppressWarnings("unused")
    public synchronized void onVideoData(byte[] data, long timeNs, boolean h265) {
        if (closed || failure != null) return;
        if ((h265 && !allowHevc) || data == null || data.length == 0 || timeNs < 0) {
            failure = "Unsupported or invalid video frame";
        } else if (data.length > MAX_BYTES) {
            failure = "Receiver video queue exceeded its budget";
        } else {
            if(recoverRelayOverflow && allowHevc) {
                selectRelayCodec(h265);
                if(h265)try {
                    HevcConfig next=relayHevcCollector.accept(data);
                    if(!relayHevcCollector.complete())relayHevcConfig=null;
                    else if(next!=null)relayHevcConfig=next;
                } catch(IllegalArgumentException malformed) {
                    failure="Invalid HEVC relay packet";
                }
            }
            stats.input(generation,data.length,System.nanoTime(),h265);
            if (failure==null && (frames.size() >= MAX_FRAMES || data.length > MAX_BYTES - bytes)) {
                if (!recoverRelayOverflow) {
                    failure = "Receiver video queue exceeded its budget";
                    stats.discarded(generation,1);
                } else {
                    discardRelayBacklog();
                }
            }
            if (failure==null) {
                if (waitingForRelayIdr) {
                    boolean ready=h265?relayHevcConfig!=null && HevcConfig.containsRandomAccess(data):AvcConfig.containsIdr(data);
                    if(!ready) {
                        if(!h265) {
                            AvcConfig config=AvcConfig.fromAnnexB(data);
                            if(config!=null)relayRecoveryConfig=config;
                        }
                        stats.discarded(generation,1);return;
                    }
                }
                mirrorMode(true);
                HevcConfig recovery=h265 && waitingForRelayIdr?relayHevcConfig:null;
                frames.addLast(new Frame(data,timeNs,generation,relayEpoch,relayRecoveryConfig,recovery,h265));
                bytes+=data.length;
                waitingForRelayIdr=false;
                relayRecoveryConfig=null;
            }
        }
        if (failure != null) {stats.discarded(generation,frames.size());frames.clear();bytes=0;}
        notifyAll();
    }

    private void selectRelayCodec(boolean hevc) {
        if(relayHevc!=null && relayHevc==hevc)return;
        if(relayHevc!=null) {
            // Never let an old codec's parameter sets cross a codec switch,
            // even if the decoder worker never sees the intermediate stream.
            frames.clear();bytes=0;relayEpoch++;generation++;stats.reset(generation);
            waitingForRelayIdr=true;
        } else if(hevc)waitingForRelayIdr=true;
        relayHevc=hevc;relayRecoveryConfig=null;relayHevcConfig=null;relayHevcCollector.reset();
    }

    private void discardRelayBacklog() {
        // Gaps invalidate dependent pictures. Save parameter sets from the
        // newest queued packet that has them, in case the next IDR omits them.
        // HEVC keeps a bounded collector of all received parameter sets,
        // including those already consumed and those dropped during recovery.
        if(!Boolean.TRUE.equals(relayHevc))for (java.util.Iterator<Frame> iterator=frames.descendingIterator();iterator.hasNext();) {
            Frame frame=iterator.next();
            AvcConfig config=AvcConfig.fromAnnexB(frame.data);
            if (config==null) config=frame.recoveryConfig;
            if (config!=null) {relayRecoveryConfig=config;break;}
        }
        stats.discarded(generation,frames.size());frames.clear();
        bytes=0;
        waitingForRelayIdr=true;
        relayEpoch++;
    }

    int relayEpoch() { return relayEpoch; }

    synchronized boolean recoverRelayStall(int expectedEpoch) {
        if (!recoverRelayOverflow || failure!=null) return false;
        if (!closed && expectedEpoch==relayEpoch) {
            discardRelayBacklog();
            notifyAll();
        }
        return true;
    }

    @SuppressWarnings("unused")
    public synchronized void onVideoReset() {
        if (closed) return;
        frames.clear();
        bytes = 0;
        failure = null;
        waitingForRelayIdr=false;
        relayRecoveryConfig=null;relayHevcConfig=null;relayHevc=null;relayHevcCollector.reset();
        generation++;stats.reset(generation);
        mirrorMode(false);
        if (reset != null) reset.run();
        notifyAll();
    }

    synchronized int generation() { return generation; }

    /** Hold encoded input, not the worker: surface retirement still runs
     * while the UI has not attached its first Surface. */
    synchronized void holdRelayOutput() {
        if(!recoverRelayOverflow)throw new IllegalStateException("Not a relay queue");
        relayOutputReady=false;
    }
    synchronized void activateRelayOutput() {
        relayOutputReady=true;notifyAll();
    }

    synchronized Frame take(long timeoutMs) throws InterruptedException {
        long remaining = timeoutMs;
        long start = System.nanoTime();
        while ((!relayOutputReady || frames.isEmpty()) && !closed && failure == null && remaining > 0) {
            wait(remaining);
            remaining = timeoutMs - (System.nanoTime() - start) / 1_000_000L;
        }
        if (failure != null) throw new IllegalStateException(failure);
        if (!relayOutputReady || frames.isEmpty()) return null;
        Frame frame = frames.removeFirst();
        bytes -= frame.data.length;
        return frame;
    }

    synchronized void close() {
        closed = true;stats.reset(generation+1);
        trustedKeys.clear();pin=null;
        url.close();
        activeConnections=0;connectionsChanged=null;connectionCountChanged=null;volume=null;
        mirrorMode(false);
        controls=null;
        media=null;
        frames.clear();
        relayRecoveryConfig=null;relayHevcConfig=null;relayHevc=null;relayHevcCollector.reset();
        bytes = 0;
        notifyAll();
    }
}
