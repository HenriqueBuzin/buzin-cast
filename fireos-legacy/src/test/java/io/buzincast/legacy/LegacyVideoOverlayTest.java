package io.buzincast.legacy;

import org.junit.Test;
import static org.junit.Assert.*;

public class LegacyVideoOverlayTest {
    private final LegacyVideoOverlay controls=new LegacyVideoOverlay();
    private final Object item=new Object();

    @Test public void loadingAndAudioOnlyStayAccessibleUntilFirstVideoFrame() {
        controls.update(null,false,false,false,0);
        assertFalse(controls.visible());
        controls.update(item,false,false,false,5);
        assertTrue(controls.visible());
        controls.update(item,false,true,false,50000);
        assertTrue(controls.visible());
        assertEquals(0,controls.nextDeadline());
        controls.update(item,true,true,false,50001);
        assertFalse(controls.visible());
        controls.update(item,true,false,false,50002);
        assertFalse(controls.visible());
    }
    @Test public void snapshotsNeverExtendTheFourSecondDeadline() {
        controls.update(item,true,true,false,0);
        controls.reveal(50);
        for(long time=50;time<4050;time+=250) {
            controls.update(item,true,true,false,time);
            assertTrue(controls.visible());
            assertEquals(4050,controls.nextDeadline());
        }
        controls.update(item,true,true,false,4050);
        assertFalse(controls.visible());
        assertEquals(0,controls.nextDeadline());
        controls.update(item,true,true,false,10000);
        assertFalse(controls.visible());
    }
    @Test public void keyPressRestartsTheTimerAndPauseFreezesAnOpenPanel() {
        controls.update(item,true,true,false,0);
        controls.reveal(10);
        controls.reveal(4000);
        controls.expire(4010);
        assertTrue(controls.visible());
        controls.update(item,true,false,false,5000);
        assertEquals(0,controls.nextDeadline());
        controls.update(item,true,false,false,12000);
        assertTrue(controls.visible());
        controls.update(item,true,true,false,12010);
        assertEquals(16010,controls.nextDeadline());
        controls.expire(16010);
        assertFalse(controls.visible());
    }
    @Test public void touchAndModalOrDownloadEachHoldTheOpenControls() {
        controls.update(item,true,true,false,0);
        controls.toggle(1);
        controls.touch(true,3900);
        controls.update(item,true,true,false,5000);
        assertTrue(controls.visible());
        assertEquals(0,controls.nextDeadline());
        controls.touch(false,5100);
        assertEquals(9100,controls.nextDeadline());
        controls.update(item,true,true,true,6000);
        controls.update(item,true,true,true,20000);
        assertTrue(controls.visible());
        assertEquals(0,controls.nextDeadline());
        controls.update(item,true,true,false,20001);
        assertEquals(24001,controls.nextDeadline());
        controls.toggle(20002);
        assertFalse(controls.visible());
        assertEquals(0,controls.nextDeadline());
    }
    @Test public void replacementDiscardsFocusStateHeldTouchAndFeedback() {
        controls.update(item,true,true,false,0);
        controls.reveal(1);
        controls.touch(true,2);
        controls.seek(1,false,10000,3);
        Object next=new Object();
        controls.update(next,true,true,false,4);
        assertFalse(controls.visible());
        assertFalse(controls.feedback());
        controls.touch(false,5);
        assertFalse(controls.visible());
        controls.reveal(10);
        assertEquals(4010,controls.nextDeadline());
        controls.update(null,false,false,false,20);
        assertFalse(controls.visible());
        assertEquals(0,controls.nextDeadline());
    }
    @Test public void hiddenDpadSeeksAccumulateForOneSecondWithoutRevealingControls() {
        controls.update(item,true,false,false,0);
        controls.seek(1,false,11000,1);
        controls.seek(1,false,21000,501);
        assertTrue(controls.feedback());
        assertFalse(controls.visible());
        assertEquals(20000,controls.offset());
        assertEquals(21000,controls.target());
        controls.seek(-1,false,11000,601);
        assertEquals(10000,controls.offset());
        controls.expire(1600);
        assertTrue(controls.feedback());
        controls.expire(1601);
        assertFalse(controls.feedback());
        assertEquals(0,controls.nextDeadline());
    }
    @Test public void touchSeeksResetOnDirectionChangeAndExpireBeforeTheControls() {
        controls.update(item,true,true,false,0);
        controls.reveal(1);
        controls.seek(-1,true,10000,2);
        controls.seek(1,true,20000,3);
        assertEquals(10000,controls.offset());
        assertEquals(753,controls.nextDeadline());
        controls.expire(753);
        assertFalse(controls.feedback());
        assertEquals(4001,controls.nextDeadline());
        controls.drag(20000,15000,1000);
        assertEquals(-5000,controls.offset());
        assertEquals(15000,controls.target());
        controls.clearFeedback();
        assertEquals(4001,controls.nextDeadline());
    }

    @Test public void heldDirectionCannotSeekAcrossReplacementOrAnOpenPanel() {
        controls.update(item,true,false,false,0);
        assertTrue(controls.press(1,false));
        assertTrue(controls.press(1,true));
        assertFalse(controls.press(-1,true));
        controls.releaseKey();
        assertFalse(controls.press(1,true));
        assertTrue(controls.press(-1,false));
        controls.update(new Object(),true,false,false,200);
        assertFalse(controls.press(-1,true));
        assertTrue(controls.press(-1,false));
        controls.reveal(250);
        assertFalse(controls.press(-1,false));
        controls.toggle(300);
        assertFalse(controls.press(-1,true));
    }
}
