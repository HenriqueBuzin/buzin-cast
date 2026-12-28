package io.buzincast.legacy;

import org.junit.Test;
import static org.junit.Assert.*;

public class LegacyVideoSpeedTest {
    private final LegacyVideoSpeed speed=new LegacyVideoSpeed();

    @Test public void preservesOldShortcutsAndIncludesAllCurrentPresets() {
        float[] expected={.2f,.25f,.5f,.75f,1,1.25f,1.5f,2,2.5f,3,3.5f,4};
        float[] choices=LegacyVideoSpeed.presets();
        assertEquals(expected.length,choices.length);
        for(int i=0;i<choices.length;i++) {
            assertEquals(expected[i],choices[i],0);
            assertTrue(speed.select(choices[i],i));
            assertEquals(Math.round(expected[i]*100)-20,speed.progress());
        }
    }
    @Test public void remoteStepsPreserveQuarterOffsetsAndStopAtBounds() {
        speed.update(1.25f,false,0);
        assertTrue(speed.step(1,1));
        assertEquals(1.35f,speed.rate(),0);
        for(int i=0;i<30;i++)speed.step(-1,2);
        assertEquals(0,speed.progress());
        assertFalse(speed.step(-1,3));
        for(int i=0;i<38;i++)assertTrue(speed.step(1,4));
        assertEquals(4,speed.rate(),0);
        assertFalse(speed.step(1,5));
        assertEquals(LegacyVideoSpeed.RANGE,speed.progress());
    }
    @Test public void dragSnapsToTenthsAndSuppressesDuplicateCommands() {
        assertTrue(speed.slide(0,0));
        assertEquals(.2f,speed.rate(),0);
        assertFalse(speed.slide(.01f,1));
        assertTrue(speed.slide(.5f,2));
        assertEquals(2.1f,speed.rate(),0);
        assertTrue(speed.slide(1,3));
        assertEquals(4,speed.rate(),0);
    }
    @Test public void invalidInputNeverMovesTheSelector() {
        for(float bad:new float[]{Float.NaN,Float.POSITIVE_INFINITY,Float.NEGATIVE_INFINITY,-.01f,4.1f}) {
            assertFalse(speed.select(bad,1));
            assertFalse(speed.slide(bad,1));
            speed.update(bad,false,2);
        }
        assertFalse(speed.select(.19f,3));
        assertFalse(speed.step(0,4));
        assertFalse(speed.step(2,5));
        assertEquals(1,speed.rate(),0);
    }
    @Test public void repeatsAccumulateWhileOldPlaybackStatesAreInFlight() {
        speed.step(1,1);
        speed.update(1,false,2);
        speed.step(1,3);
        speed.update(1.1f,false,4);
        assertEquals(1.2f,speed.rate(),0);
        speed.update(1.2f,false,5);
        speed.update(.75f,false,6);
        assertEquals(.75f,speed.rate(),0);
    }
    @Test public void silenceAndSpeedAreConfirmedIndependentlyAndExpire() {
        speed.skip(true,100);
        speed.select(2,200);
        speed.update(1,false,599);
        assertTrue(speed.skip());
        assertEquals(2,speed.rate(),0);
        speed.update(1,false,600);
        assertFalse(speed.skip());
        assertEquals(2,speed.rate(),0);
        speed.update(1,true,700);
        assertTrue(speed.skip());
        assertEquals(1,speed.rate(),0);
    }
}
