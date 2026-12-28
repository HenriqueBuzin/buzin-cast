package io.buzincast.fireos3probe;

import java.nio.charset.Charset;

/** Immutable receiver identity/configuration; changes require one complete restart. */
public final class ReceiverOptions {
    public final String name;
    public final int port;
    public final int width,height,fps,cushionMs,percentile;
    /** Zero selects the legacy automatic AudioTrack allocation. */
    public final int outputBufferFrames;
    public final boolean scheduledOutputBufferRelease;
    public final LegacyAudioDecoderPolicy audioDecoderPolicy;
    public final LegacyVideoDecoderPolicy videoDecoderPolicy;
    public final boolean lowLatency,requirePin,allowNewConnections,usbOnly;
    public final boolean advertiseVideo,advertiseMirroring,advertiseAudio,overscanned;
    /** Compressed codec offers, independent of actual decoder and direct RTSP admission. */
    public final boolean alacEnabled,aacEnabled;
    /** Explicit request only. Decoder capability and mirroring advertisement are still required. */
    public final String hevcMode;
    /** -1 preserves the native default; nonnegative values are sender-reported milliseconds. */
    public final int audioLatencyMs;
    public ReceiverOptions(String name, int port) {
        this(name,port,1280,720,30,false,20,95);
    }
    public ReceiverOptions(String name,int port,int width,int height,int fps,boolean lowLatency,int cushionMs,int percentile) {
        this(name,port,width,height,fps,lowLatency,cushionMs,percentile,false);
    }
    public ReceiverOptions(String name,int port,int width,int height,int fps,boolean lowLatency,int cushionMs,int percentile,boolean requirePin) {
        this(name,port,width,height,fps,lowLatency,cushionMs,percentile,requirePin,true);
    }
    public ReceiverOptions(String name,int port,int width,int height,int fps,boolean lowLatency,int cushionMs,int percentile,boolean requirePin,boolean allowNewConnections) {
        this(name,port,width,height,fps,lowLatency,cushionMs,percentile,requirePin,allowNewConnections,false);
    }
    public ReceiverOptions(String name,int port,int width,int height,int fps,boolean lowLatency,int cushionMs,int percentile,boolean requirePin,boolean allowNewConnections,boolean usbOnly) {
        this(name,port,width,height,fps,lowLatency,cushionMs,percentile,requirePin,allowNewConnections,usbOnly,true,true,true,false,-1);
    }
    public ReceiverOptions(String name,int port,int width,int height,int fps,boolean lowLatency,int cushionMs,int percentile,
                           boolean requirePin,boolean allowNewConnections,boolean usbOnly,boolean advertiseVideo,
                           boolean advertiseMirroring,boolean advertiseAudio,boolean overscanned,int audioLatencyMs) {
        // Standalone probe and existing fixture constructors retain the full compressed offer.
        this(name,port,width,height,fps,lowLatency,cushionMs,percentile,requirePin,allowNewConnections,usbOnly,
            advertiseVideo,advertiseMirroring,advertiseAudio,overscanned,audioLatencyMs,true,true);
    }
    public ReceiverOptions(String name,int port,int width,int height,int fps,boolean lowLatency,int cushionMs,int percentile,
                           boolean requirePin,boolean allowNewConnections,boolean usbOnly,boolean advertiseVideo,
                           boolean advertiseMirroring,boolean advertiseAudio,boolean overscanned,int audioLatencyMs,
                           boolean alacEnabled,boolean aacEnabled) {
        this(name,port,width,height,fps,lowLatency,cushionMs,percentile,requirePin,allowNewConnections,usbOnly,
            advertiseVideo,advertiseMirroring,advertiseAudio,overscanned,audioLatencyMs,alacEnabled,aacEnabled,0);
    }
    public ReceiverOptions(String name,int port,int width,int height,int fps,boolean lowLatency,int cushionMs,int percentile,
                           boolean requirePin,boolean allowNewConnections,boolean usbOnly,boolean advertiseVideo,
                           boolean advertiseMirroring,boolean advertiseAudio,boolean overscanned,int audioLatencyMs,
                           boolean alacEnabled,boolean aacEnabled,int outputBufferFrames) {
        this(name,port,width,height,fps,lowLatency,cushionMs,percentile,requirePin,allowNewConnections,usbOnly,
            advertiseVideo,advertiseMirroring,advertiseAudio,overscanned,audioLatencyMs,alacEnabled,aacEnabled,outputBufferFrames,false);
    }
    public ReceiverOptions(String name,int port,int width,int height,int fps,boolean lowLatency,int cushionMs,int percentile,
                           boolean requirePin,boolean allowNewConnections,boolean usbOnly,boolean advertiseVideo,
                           boolean advertiseMirroring,boolean advertiseAudio,boolean overscanned,int audioLatencyMs,
                           boolean alacEnabled,boolean aacEnabled,int outputBufferFrames,boolean scheduledOutputBufferRelease) {
        this(name,port,width,height,fps,lowLatency,cushionMs,percentile,requirePin,allowNewConnections,usbOnly,
            advertiseVideo,advertiseMirroring,advertiseAudio,overscanned,audioLatencyMs,alacEnabled,aacEnabled,
            outputBufferFrames,scheduledOutputBufferRelease,LegacyAudioDecoderPolicy.DEFAULT);
    }
    public ReceiverOptions(String name,int port,int width,int height,int fps,boolean lowLatency,int cushionMs,int percentile,
                           boolean requirePin,boolean allowNewConnections,boolean usbOnly,boolean advertiseVideo,
                           boolean advertiseMirroring,boolean advertiseAudio,boolean overscanned,int audioLatencyMs,
                           boolean alacEnabled,boolean aacEnabled,int outputBufferFrames,boolean scheduledOutputBufferRelease,
                           LegacyAudioDecoderPolicy audioDecoderPolicy) {
        this(name,port,width,height,fps,lowLatency,cushionMs,percentile,requirePin,allowNewConnections,usbOnly,
            advertiseVideo,advertiseMirroring,advertiseAudio,overscanned,audioLatencyMs,alacEnabled,aacEnabled,
            outputBufferFrames,scheduledOutputBufferRelease,audioDecoderPolicy,LegacyVideoDecoderPolicy.DEFAULT);
    }
    public ReceiverOptions(String name,int port,int width,int height,int fps,boolean lowLatency,int cushionMs,int percentile,
                           boolean requirePin,boolean allowNewConnections,boolean usbOnly,boolean advertiseVideo,
                           boolean advertiseMirroring,boolean advertiseAudio,boolean overscanned,int audioLatencyMs,
                           boolean alacEnabled,boolean aacEnabled,int outputBufferFrames,boolean scheduledOutputBufferRelease,
                           LegacyAudioDecoderPolicy audioDecoderPolicy,LegacyVideoDecoderPolicy videoDecoderPolicy) {
        this(name,port,width,height,fps,lowLatency,cushionMs,percentile,requirePin,allowNewConnections,usbOnly,
            advertiseVideo,advertiseMirroring,advertiseAudio,overscanned,audioLatencyMs,alacEnabled,aacEnabled,
            outputBufferFrames,scheduledOutputBufferRelease,audioDecoderPolicy,videoDecoderPolicy,"off");
    }
    private ReceiverOptions(String name,int port,int width,int height,int fps,boolean lowLatency,int cushionMs,int percentile,
                           boolean requirePin,boolean allowNewConnections,boolean usbOnly,boolean advertiseVideo,
                           boolean advertiseMirroring,boolean advertiseAudio,boolean overscanned,int audioLatencyMs,
                           boolean alacEnabled,boolean aacEnabled,int outputBufferFrames,boolean scheduledOutputBufferRelease,
                           LegacyAudioDecoderPolicy audioDecoderPolicy,LegacyVideoDecoderPolicy videoDecoderPolicy,String hevcMode) {
        if(!LegacyHevcPolicy.validMode(hevcMode))throw new IllegalArgumentException("Invalid HEVC setting");
        this.hevcMode=hevcMode;
        if (videoDecoderPolicy==null)throw new IllegalArgumentException("Missing video decoder policy");
        this.videoDecoderPolicy=videoDecoderPolicy;
        if (audioDecoderPolicy==null)throw new IllegalArgumentException("Missing audio decoder policy");
        this.audioDecoderPolicy=audioDecoderPolicy;
        if (!validName(name) || port < 1 || port > 65535) throw new IllegalArgumentException("Invalid receiver configuration");
        if(width<16 || width>4096 || height<16 || height>4096 || fps<1 || fps>240 ||
                cushionMs<0 || cushionMs>1000 || percentile<1 || percentile>100 || audioLatencyMs< -1 || audioLatencyMs>1000 || !LegacyAudioOutputPolicy.validRequest(outputBufferFrames))
            throw new IllegalArgumentException("Invalid media configuration");
        this.name=name; this.port=port;
        this.width=width;this.height=height;this.fps=fps;this.lowLatency=lowLatency;
        this.cushionMs=cushionMs;this.percentile=percentile;this.outputBufferFrames=outputBufferFrames;this.scheduledOutputBufferRelease=scheduledOutputBufferRelease;
        this.requirePin=requirePin;
        this.allowNewConnections=allowNewConnections;this.usbOnly=usbOnly;
        this.advertiseVideo=advertiseVideo;this.advertiseMirroring=advertiseMirroring;this.advertiseAudio=advertiseAudio;
        this.overscanned=overscanned;this.audioLatencyMs=audioLatencyMs;
        this.alacEnabled=alacEnabled;this.aacEnabled=aacEnabled;
    }
    public static boolean validHevcMode(String value) {return LegacyHevcPolicy.validMode(value);}
    public ReceiverOptions withHevcMode(String requested) {
        return new ReceiverOptions(name,port,width,height,fps,lowLatency,cushionMs,percentile,requirePin,allowNewConnections,usbOnly,
            advertiseVideo,advertiseMirroring,advertiseAudio,overscanned,audioLatencyMs,alacEnabled,aacEnabled,
            outputBufferFrames,scheduledOutputBufferRelease,audioDecoderPolicy,videoDecoderPolicy,requested);
    }
    public static boolean validName(String name) {
        if (name == null || name.getBytes(Charset.forName("UTF-8")).length > 63) return false;
        boolean visible=false;
        for (int i=0;i<name.length();i++) {
            if (Character.isISOControl(name.charAt(i))) return false;
            if (!Character.isWhitespace(name.charAt(i))) visible=true;
        }
        return visible;
    }
}
