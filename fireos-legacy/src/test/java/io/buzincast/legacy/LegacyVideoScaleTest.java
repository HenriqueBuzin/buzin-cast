package io.buzincast.legacy;

import org.junit.Test;
import static org.junit.Assert.*;

public class LegacyVideoScaleTest {
    private final Object item=new Object();
    private final LegacyVideoScale video=new LegacyVideoScale();
    private static void check(LegacyVideoScale.Frame frame,float left,float top,float width,float height) {
        assertEquals(left,frame.x,.01);assertEquals(top,frame.y,.01);
        assertEquals(width,frame.width,.01);assertEquals(height,frame.height,.01);
    }
    @Test public void squareClipCyclesThroughAllFourModesOnTv() {
        video.update(item);
        check(video.frame(1280,720,64,64),280,0,720,720);
        video.next(10);
        check(video.frame(1280,720,64,64),0,0,1280,720);
        video.next(20);
        check(video.frame(1280,720,64,64),0,-280,1280,1280);
        video.next(30);
        check(video.frame(1280,720,64,64),608,328,64,64);
        video.next(40);
        assertEquals(LegacyVideoScale.Mode.BEST_FIT,video.mode());
        check(video.frame(1280,720,64,64),280,0,720,720);
    }
    @Test public void originalPixelsAndCropMayExtendOutsideTheWindow() {
        video.update(item);
        check(video.frame(720,1280,1920,1080),0,437.5f,720,405);
        video.next(1);video.next(2);
        check(video.frame(720,1280,1920,1080),-777.7778f,0,2275.5556f,1280);
        video.next(3);
        check(video.frame(720,1280,1920,1080),-600,100,1920,1080);
    }
    @Test public void oneSecondIndicatorRestartsOnChangeButNotOnPlayerTicks() {
        video.update(item);video.next(25);video.update(item);
        assertEquals(1025,video.deadline(1024));
        video.next(1024);
        assertEquals(2024,video.deadline(1025));
        assertEquals(0,video.deadline(2024));
        assertEquals(LegacyVideoScale.Mode.CROP,video.mode());
    }
    @Test public void zoomRequiresTimelineAndSaturatesAroundCenter() {
        video.update(item);
        video.zoom(2,0);video.zoom(2,-1);
        for(float f:new float[]{0,-1,Float.NaN,Float.POSITIVE_INFINITY})video.zoom(f,5000);
        assertFalse(video.zooming());
        assertEquals(100,video.percent());
        video.zoom(2,5000);video.zoom(3,5000);
        assertTrue(video.zooming());assertEquals(400,video.percent());
        check(video.frame(100,100,100,100),-150,-150,400,400);
        video.zoom(.01f,5000);video.finishZoom();
        assertFalse(video.zooming());assertEquals(25,video.percent());
        check(video.frame(100,100,100,100),37.5f,37.5f,25,25);
        video.next(10);
        assertEquals(100,video.percent());
    }
    @Test public void replacementOrStopResetsZoomModeAndIndicator() {
        video.update(item);video.next(50);video.zoom(1.5f,5000);video.update(item);
        assertEquals(150,video.percent());assertTrue(video.zooming());
        assertEquals(LegacyVideoScale.Mode.STRETCH,video.mode());
        video.update(new Object());
        assertEquals(100,video.percent());assertFalse(video.zooming());
        assertEquals(LegacyVideoScale.Mode.BEST_FIT,video.mode());
        assertEquals(0,video.deadline(60));
        video.next(70);video.update(null);video.next(80);video.zoom(3,5000);
        assertEquals(100,video.percent());
        assertEquals(LegacyVideoScale.Mode.BEST_FIT,video.mode());
        assertEquals(0,video.deadline(90));
        assertNull(video.frame(0,720,64,64));assertNull(video.frame(1280,720,0,0));
    }
}
