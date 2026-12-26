package io.buzincast.fireos3probe;

/** Snapshot of the native timeline/decoder; hardware xrun counters are not available on API17. */
public final class LegacyAudioStats {
    public final String codec;
    public final int backlogMs,cushionMs;
    public final long trims,drops,silences,underruns,decodeMeanUs,decodeMaxUs,decodeHeld;
    LegacyAudioStats(int codec,long[] stats) {
        this.codec=codec==1?"PCM":codec==2?"ALAC":codec==4?"AAC-LC":codec==8?"AAC-ELD":"";
        cushionMs=(int)stats[2];backlogMs=(int)stats[3];
        trims=stats[4];drops=stats[5];silences=stats[6];underruns=stats[7];
        decodeMeanUs=stats[8];decodeMaxUs=stats[9];decodeHeld=stats[10];
    }
}
