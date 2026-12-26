package io.buzincast.fireos3probe;

/** Translate the current app's output-frame preference to a pre-AAudio AudioTrack allocation. */
public final class LegacyAudioOutputPolicy {
    public static final int MAX_REQUESTED_FRAMES=8192;
    public static final int DEFAULT_FRAMES=4410; // historical 100 ms at 44.1 kHz
    public static final int BYTES_PER_FRAME=4; // PCM16 stereo
    private LegacyAudioOutputPolicy() {}

    public static boolean validRequest(int frames) {return frames>=0 && frames<=MAX_REQUESTED_FRAMES;}

    /** Explicit requests take precedence. The platform minimum is never undercut. */
    public static int bufferBytes(int minimumBytes,int requestedFrames,boolean lowLatency) {
        if(minimumBytes<=0 || minimumBytes>Integer.MAX_VALUE-(BYTES_PER_FRAME-1) || !validRequest(requestedFrames))
            throw new IllegalArgumentException("Invalid AudioTrack buffer");
        int alignedMinimum=(minimumBytes+BYTES_PER_FRAME-1)/BYTES_PER_FRAME*BYTES_PER_FRAME;
        int requested=requestedFrames==0?(lowLatency?alignedMinimum:DEFAULT_FRAMES*BYTES_PER_FRAME):
            requestedFrames*BYTES_PER_FRAME;
        return Math.max(alignedMinimum,requested);
    }
}
