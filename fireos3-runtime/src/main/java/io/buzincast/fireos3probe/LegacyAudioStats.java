package io.buzincast.fireos3probe;

/** Snapshot of the native timeline/decoder; hardware xrun counters are not available on API17. */
public final class LegacyAudioStats {
    public final String codec,decoderBackend;
    public final int backlogMs,cushionMs;
    public final long trims,drops,silences,underruns,decodeMeanUs,decodeMaxUs,decodeHeld;
    LegacyAudioStats(int codec,long[] stats) {
        this.codec=codec==1?"PCM":codec==2?"ALAC":codec==4?"AAC-LC":codec==8?"AAC-ELD":"";
        decoderBackend=stats.length>11 && stats[11]==2?"FFmpeg":stats.length>11 && stats[11]==1?"PCM":"";
        cushionMs=(int)stats[2];backlogMs=(int)stats[3];
        trims=stats[4];drops=stats[5];silences=stats[6];underruns=stats[7];
        decodeMeanUs=stats[8];decodeMaxUs=stats[9];decodeHeld=stats[10];
    }
}
