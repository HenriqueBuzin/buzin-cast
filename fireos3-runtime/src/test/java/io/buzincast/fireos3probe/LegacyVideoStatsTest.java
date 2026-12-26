package io.buzincast.fireos3probe;

import org.junit.Test;
import static org.junit.Assert.*;

public class LegacyVideoStatsTest {
    @Test public void countsEncodedRateAndRealOutputIntervals() {
        LegacyVideoStats stats=new LegacyVideoStats();
        for(int i=0;i<30;i++)stats.input(0,1000,i*33_333_333L,false);
        stats.output(0,true,10_000_000L);
        stats.output(0,true,40_000_000L);
        stats.output(0,true,80_000_000L);
        stats.output(0,false,90_000_000L);
        stats.discarded(0,2);
        LegacyVideoStats.Snapshot sample=stats.snapshot(1_000_000_000L);
        assertEquals(30,sample.frames);assertEquals(30,sample.fps);assertEquals(240_000,sample.bitrateBps);
        assertEquals(3,sample.rendered);assertEquals(3,sample.drops);assertEquals(5_000,sample.jitterUs);
        assertEquals(0,stats.snapshot(2_000_000_000L).fps);
    }
    @Test public void reportsAcceptedCodecWithoutLeakingPreviousGeneration() {
        LegacyVideoStats stats=new LegacyVideoStats();
        stats.input(0,100,1,true);
        assertTrue(stats.snapshot(2).hevc);
        stats.input(0,100,3,false);
        assertFalse(stats.snapshot(4).hevc);
        stats.input(0,100,5,true);
        stats.reset(1);
        stats.input(0,100,6,true);
        assertFalse(stats.snapshot(7).hevc);
        stats.input(1,100,8,true);
        assertTrue(stats.snapshot(9).hevc);
    }
    @Test public void resetRejectsOldDecoderCallbacksAndDiscardsIdleIntervals() {
        LegacyVideoStats stats=new LegacyVideoStats();
        stats.input(0,100,0,false);stats.output(0,true,100);
        stats.reset(1);
        stats.output(0,true,200);stats.discarded(0,5);stats.input(0,100,300,false);
        assertEquals(0,stats.snapshot(400).frames);assertEquals(0,stats.snapshot(400).rendered);
        assertEquals(0,stats.snapshot(400).drops);
        stats.input(1,100,500,false);
        stats.output(1,true,600);
        stats.output(1,true,30_000_600);
        stats.output(1,true,2_000_000_000L);
        stats.output(1,true,2_030_000_000L);
        assertEquals(0,stats.snapshot(2_100_000_000L).jitterUs);
        assertEquals(4,stats.snapshot(2_100_000_000L).rendered);
    }
}
