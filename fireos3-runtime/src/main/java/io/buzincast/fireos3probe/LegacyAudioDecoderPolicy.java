package io.buzincast.fireos3probe;

/** Preserve the modern preference separately from the software-only legacy build. */
public final class LegacyAudioDecoderPolicy {
    public static final LegacyAudioDecoderPolicy DEFAULT=new LegacyAudioDecoderPolicy(true,false);
    public final boolean forceSwAlac,forceSwAac,realtimePriority;

    public LegacyAudioDecoderPolicy(boolean forceSwAlac,boolean forceSwAac) {
        this(forceSwAlac,forceSwAac,true);
    }
    public LegacyAudioDecoderPolicy(boolean forceSwAlac,boolean forceSwAac,boolean realtimePriority) {
        this.forceSwAlac=forceSwAlac;this.forceSwAac=forceSwAac;this.realtimePriority=realtimePriority;
    }
    /** KEY_PRIORITY is a system audio decoder hint. FFmpeg has no such key;
     * the existing audio worker thread priority remains separate. */
    public boolean supportsSystemDecoderPriority() {return false;}
    public boolean requestedSoftware(int codec) {
        return codec==2?forceSwAlac:(codec==4 || codec==8) && forceSwAac;
    }
    /** Like the current receiver below API23, never try the unstable native
     * codec factory. The legacy library is built without libmediandk. */
    public boolean effectiveSoftware(int codec) {
        return codec==2 || codec==4 || codec==8;
    }
}
