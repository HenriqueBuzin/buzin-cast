package io.buzincast.legacy;

import org.junit.Test;
import static org.junit.Assert.*;

public class LegacyPresentationTest {
    @Test public void disabledAutoModeAllowsManualFullscreenAndReturnToPreview() {
        LegacyPresentation p=new LegacyPresentation();
        assertFalse(p.update(true,false,false,false));assertTrue(p.mirroring());
        assertTrue(p.enter());assertTrue(p.update(true,false,false,false));
        p.exit();assertFalse(p.update(true,false,false,false));
        assertFalse(p.update(true,false,false,true)); // changing preference is not a new stream
        assertFalse(p.update(false,false,false,true));
        assertTrue(p.update(true,false,false,true)); // next stream
    }
    @Test public void pinAndUrlDoNotLeaveStaleFullscreenOrHideTheChallenge() {
        LegacyPresentation p=new LegacyPresentation();
        assertTrue(p.update(true,false,false,true));
        assertFalse(p.update(true,false,true,true));
        assertFalse(p.update(true,false,false,true));
        assertTrue(p.update(true,true,false,false));assertFalse(p.mirroring());
        assertFalse(p.enter());
        assertFalse(p.update(false,false,false,true));
        assertTrue(p.update(true,false,false,true));
        p.reset();assertFalse(p.mirroring());assertFalse(p.enter());
    }
    @Test public void connectionWithPinDoesNotAutoEnterAfterDismissal() {
        LegacyPresentation p=new LegacyPresentation();
        assertFalse(p.update(true,false,true,true));
        assertFalse(p.update(true,false,false,true));
        assertTrue(p.enter());
    }
}
