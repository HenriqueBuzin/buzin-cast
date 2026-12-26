package io.buzincast.fireos3probe;

import org.junit.Test;
import static org.junit.Assert.*;

public class ReceiverOptionsTest {
    @Test public void pinIsExplicitAndDisabledInExistingConstructors() {
        assertFalse(new ReceiverOptions("TV",7000).requirePin);
        assertFalse(new ReceiverOptions("TV",7000,1280,720,30,false,20,95).requirePin);
        assertTrue(new ReceiverOptions("TV",7000,1280,720,30,false,20,95,true).requirePin);
    }
    @Test public void senderReplacementDefaultsToEnabledButCanBeDisabled() {
        assertTrue(new ReceiverOptions("TV",7000).allowNewConnections);
        assertTrue(new ReceiverOptions("TV",7000,1280,720,30,false,20,95,true).allowNewConnections);
        ReceiverOptions config=new ReceiverOptions("TV",7000,1280,720,30,false,20,95,true,false);
        assertFalse(config.allowNewConnections);assertTrue(config.requirePin);
    }
    @Test public void validatesMediaBoundsBeforeCrossingJni() {
        ReceiverOptions config=new ReceiverOptions("TV",7000,1920,1080,30,false,0,99);
        assertEquals(1920,config.width);assertEquals(0,config.cushionMs);assertEquals(99,config.percentile);
        assertThrows(IllegalArgumentException.class,()->new ReceiverOptions("TV",7000,0,720,30,false,20,95));
        assertThrows(IllegalArgumentException.class,()->new ReceiverOptions("TV",7000,1280,720,0,false,20,95));
        assertThrows(IllegalArgumentException.class,()->new ReceiverOptions("TV",7000,1280,720,30,false,-1,95));
        assertThrows(IllegalArgumentException.class,()->new ReceiverOptions("TV",7000,1280,720,30,false,20,101));
    }
    @Test public void senderOptionsRemainIndependentWithBoundedReportedLatency() {
        ReceiverOptions defaults=new ReceiverOptions("TV",7000);
        assertTrue(defaults.advertiseVideo);assertTrue(defaults.advertiseMirroring);assertTrue(defaults.advertiseAudio);
        assertFalse(defaults.overscanned);assertEquals(-1,defaults.audioLatencyMs);
        ReceiverOptions hidden=new ReceiverOptions("TV",7000,1280,720,30,false,40,95,false,true,false,false,true,false,true,0);
        assertFalse(hidden.advertiseVideo);assertTrue(hidden.advertiseMirroring);assertFalse(hidden.advertiseAudio);
        assertTrue(hidden.overscanned);assertEquals(0,hidden.audioLatencyMs);
        assertThrows(IllegalArgumentException.class,()->new ReceiverOptions("TV",7000,1280,720,30,false,40,95,false,true,false,true,true,true,false,-2));
        assertThrows(IllegalArgumentException.class,()->new ReceiverOptions("TV",7000,1280,720,30,false,40,95,false,true,false,true,true,true,false,1001));
    }
    @Test public void codecOffersStayIndependentOfAudioAdvertisement() {
        ReceiverOptions defaults=new ReceiverOptions("TV",7000);
        assertTrue(defaults.alacEnabled);assertTrue(defaults.aacEnabled);
        ReceiverOptions aac=new ReceiverOptions("TV",7000,1280,720,30,false,40,95,false,true,false,
            true,true,true,false,-1,false,true);
        assertFalse(aac.alacEnabled);assertTrue(aac.aacEnabled);assertTrue(aac.advertiseAudio);
        ReceiverOptions none=new ReceiverOptions("TV",7000,1280,720,30,false,40,95,false,true,false,
            true,true,true,false,-1,false,false);
        assertFalse(none.alacEnabled);assertFalse(none.aacEnabled);assertTrue(none.advertiseAudio);
    }
    @Test public void rejectsBlankAndControlCharacters() {
        assertFalse(ReceiverOptions.validName("")); assertFalse(ReceiverOptions.validName("\u2003"));
        assertFalse(ReceiverOptions.validName("TV\nRoom")); assertFalse(ReceiverOptions.validName(null));
    }
    @Test public void appliesDnsUtf8ByteLimit() {
        assertTrue(ReceiverOptions.validName("á".repeat(31)+"a"));
        assertFalse(ReceiverOptions.validName("á".repeat(32)));
        assertTrue(ReceiverOptions.validName("Buzin テレビ"));
    }
    @Test public void preservesPortAndNameAndRejectsOutOfRange() {
        ReceiverOptions config=new ReceiverOptions("Buzin Cast",7000);
        assertEquals(7000,config.port); assertEquals("Buzin Cast",config.name);
        assertThrows(IllegalArgumentException.class,()->new ReceiverOptions("TV",0));
        assertThrows(IllegalArgumentException.class,()->new ReceiverOptions("TV",65536));
    }
}
