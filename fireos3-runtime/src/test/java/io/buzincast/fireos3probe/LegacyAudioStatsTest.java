package io.buzincast.fireos3probe;

import org.junit.Test;
import static org.junit.Assert.*;

public class LegacyAudioStatsTest {
    @Test public void mapsNativeTimelineAndDecodeCountersWithoutInventingHardwareXruns() {
        long[] values={100,200,40,28,3,4,5,6,100,200,1};
        LegacyAudioStats audio=new LegacyAudioStats(2,values);
        assertEquals("ALAC",audio.codec);assertEquals(40,audio.cushionMs);assertEquals(28,audio.backlogMs);
        assertEquals(3,audio.trims);assertEquals(4,audio.drops);assertEquals(5,audio.silences);assertEquals(6,audio.underruns);
        assertEquals(100,audio.decodeMeanUs);assertEquals(200,audio.decodeMaxUs);assertEquals(1,audio.decodeHeld);
        assertEquals("PCM",new LegacyAudioStats(1,values).codec);
        assertEquals("AAC-LC",new LegacyAudioStats(4,values).codec);
        assertEquals("AAC-ELD",new LegacyAudioStats(8,values).codec);
    }
}
