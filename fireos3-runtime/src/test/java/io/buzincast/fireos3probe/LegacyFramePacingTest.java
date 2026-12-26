package io.buzincast.fireos3probe;

import org.junit.Test;
import static org.junit.Assert.*;

public class LegacyFramePacingTest {
    @Test public void anchorsVideoOnlyToMonotonicTimeAndRetainsDeadlineDuringWait() {
        LegacyFramePacing p=new LegacyFramePacing();
        assertEquals(0,p.videoDelay(1000000000L,5000000000L));
        assertEquals(30000000L,p.videoDelay(1030000000L,5000000000L));
        assertEquals(10000000L,p.videoDelay(1030000000L,5020000000L));
        assertEquals(0,p.videoDelay(1030000000L,5030000000L));
        assertEquals(-10000000L,p.videoDelay(1060000000L,5070000000L));
    }
    @Test public void reanchorsOnForwardBackwardLateAndInvalidTimestamps() {
        LegacyFramePacing p=new LegacyFramePacing();
        assertEquals(0,p.videoDelay(1000000000L,5000000000L));
        assertEquals(0,p.videoDelay(2000000000L,5010000000L));
        assertEquals(0,p.videoDelay(1900000000L,5020000000L));
        assertEquals(0,p.videoDelay(1930000000L,5300000000L));
        assertEquals(0,p.videoDelay(Long.MAX_VALUE,5310000000L));
        assertEquals(0,p.videoDelay(0,5320000000L));
        assertEquals(0,p.videoDelay(1000000000L,5330000000L));
        p.reset();
        assertEquals(0,p.videoDelay(1030000000L,5330000000L));
    }
    @Test public void boundedLeadAndNativeReleaseAvailabilityAreApiSpecific() {
        assertFalse(LegacyFramePacing.nativeTimestampSupported(17));
        assertFalse(LegacyFramePacing.nativeTimestampSupported(20));
        assertTrue(LegacyFramePacing.nativeTimestampSupported(21));
        assertTrue(LegacyFramePacing.nativeTimestampSupported(22));
        assertEquals(0,LegacyFramePacing.leadNs(true,17));
        assertEquals(8000000L,LegacyFramePacing.leadNs(true,22));
        assertEquals(8000000L,LegacyFramePacing.leadNs(false,17));
        assertEquals(8000000L,LegacyFramePacing.leadNs(false,22));
    }
}
