package io.buzincast.legacy;

import org.junit.Test;
import static org.junit.Assert.*;

public class LegacyVideoTimelineTest {
    private final LegacyVideoTimeline timeline=new LegacyVideoTimeline();
    private final Object item=new Object();

    @Test public void unknownDurationAndMissingItemRejectSeeks() {
        timeline.update(item,-1,65000,true,0);
        assertFalse(timeline.enabled());
        assertEquals(0,timeline.progress());
        assertEquals("\u202a1:05 / 0:00\u202c",timeline.time(true));
        assertEquals(-1,timeline.move(.5));
        timeline.update(item,0,0,true,1);
        assertEquals(-1,timeline.step(1,2));
        timeline.update(null,60000,30000,true,3);
        assertFalse(timeline.enabled());
        assertEquals(-1,timeline.move(.25));
        assertEquals(-1,timeline.step(-1,4));
    }

    @Test public void boundedPositionAndDragIgnoreNonFiniteAndDuplicateTargets() {
        timeline.update(item,3000,-100,true,0);
        assertTrue(timeline.enabled());
        assertEquals(0,timeline.shown());
        assertEquals(0,timeline.move(-.1));
        assertEquals(1000,timeline.move(1d/3));
        assertEquals(3333,timeline.progress());
        assertEquals(-1,timeline.move(.3334));
        assertEquals(-1,timeline.move(Double.NaN));
        assertEquals(-1,timeline.move(Double.POSITIVE_INFINITY));
        assertEquals(-1,timeline.move(Double.NEGATIVE_INFINITY));
        assertEquals(1000,timeline.shown());
        assertEquals(3000,timeline.move(1.5));
        assertEquals(10000,timeline.progress());
        timeline.cancel();
        assertEquals(0,timeline.shown());
        timeline.update(item,3000,3100,true,1);
        assertEquals(3000,timeline.shown());
    }

    @Test public void draggingKeepsPreviewUntilReleasedAndPlayerCatchesUp() {
        timeline.update(item,60000,1000,true,0);
        assertEquals(30000,timeline.move(.5));
        assertFalse(timeline.update(item,60000,29500,true,5000));
        assertEquals(30000,timeline.shown());
        assertEquals(5000,timeline.progress());
        timeline.release(5100);
        timeline.update(item,60000,27999,true,5200);
        assertEquals(30000,timeline.shown());
        timeline.update(item,60000,28000,true,5300);
        assertEquals(28000,timeline.shown());
    }

    @Test public void unresolvedSeekExpiresThreeSecondsAfterRelease() {
        timeline.update(item,60000,1000,true,0);
        timeline.move(.75);
        timeline.release(4000);
        timeline.update(item,60000,2000,true,6999);
        assertEquals(45000,timeline.shown());
        timeline.update(item,60000,3000,true,7000);
        assertEquals(3000,timeline.shown());
    }

    @Test public void replacementOfEqualDurationDiscardsGestureAndPendingPosition() {
        Object replacement=new Object();
        timeline.update(item,60000,1000,true,0);
        timeline.move(.75);
        assertTrue(timeline.update(replacement,60000,2000,true,1));
        timeline.release(2);
        assertEquals(2000,timeline.shown());
        assertEquals(12000,timeline.step(1,3));
        assertTrue(timeline.update(item,60000,3000,true,4));
        assertEquals(3000,timeline.shown());
    }

    @Test public void durationChangeAndRevokedSeekabilityCancelActiveTargets() {
        timeline.update(item,60000,1000,true,0);
        timeline.move(.5);
        assertTrue(timeline.update(item,40000,9000,true,1));
        assertEquals(9000,timeline.shown());
        timeline.step(1,2);
        assertTrue(timeline.update(item,40000,10000,false,3));
        assertEquals(10000,timeline.shown());
        assertEquals(-1,timeline.step(-1,4));
        assertEquals(-1,timeline.move(.75));
        assertTrue(timeline.update(item,40000,11000,true,5));
        assertEquals(1000,timeline.step(-1,6));
    }

    @Test public void remoteStepsAccumulateFromPreviewAndClampAtBothEnds() {
        timeline.update(item,24000,3000,true,0);
        assertEquals(-1,timeline.step(0,1));
        assertEquals(-1,timeline.step(2,2));
        assertEquals(13000,timeline.step(1,3));
        assertEquals(23000,timeline.step(1,4));
        assertEquals(24000,timeline.step(1,5));
        assertEquals(-1,timeline.step(1,6));
        assertEquals(14000,timeline.step(-1,7));
        assertEquals(4000,timeline.step(-1,8));
        assertEquals(0,timeline.step(-1,9));
        assertEquals(-1,timeline.step(-1,10));
    }

    @Test public void elapsedAndRemainingUseTheDisplayedPositionAndHourBoundary() {
        assertEquals("0:00",LegacyVideoTimeline.clock(-1));
        assertEquals("59:59",LegacyVideoTimeline.clock(3599999));
        assertEquals("1:00:00",LegacyVideoTimeline.clock(3600000));
        timeline.update(item,3661000,3601000,true,0);
        assertEquals("\u202a1:00:01 / 1:01:01\u202c",timeline.time(false));
        assertEquals("\u202a-1:00 / 1:01:01\u202c",timeline.time(true));
        timeline.move(0);
        assertEquals("\u202a-1:01:01 / 1:01:01\u202c",timeline.time(true));
        timeline.move(1);
        assertEquals("\u202a-0:00 / 1:01:01\u202c",timeline.time(true));
    }

    @Test public void surfaceDragUsesTotalDisplacementWithFiftyMillisecondsPerPixel() {
        assertEquals(-1,timeline.drag(1000,100));
        timeline.update(item,40000,10000,true,0);
        assertEquals(15000,timeline.drag(10000,100));
        assertEquals(-1,timeline.drag(10000,100));
        assertEquals(5000,timeline.drag(10000,-100));
        assertEquals(0,timeline.drag(10000,-300));
        assertEquals(40000,timeline.drag(10000,900));
        assertEquals(-1,timeline.drag(10000,Float.NaN));
        assertEquals(-1,timeline.drag(10000,Float.POSITIVE_INFINITY));
        assertEquals(40000,timeline.shown());
        timeline.cancel();
        assertEquals(10000,timeline.shown());
    }
}
