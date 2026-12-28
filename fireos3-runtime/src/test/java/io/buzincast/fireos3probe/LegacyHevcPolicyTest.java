package io.buzincast.fireos3probe;

import org.junit.Test;
import static org.junit.Assert.*;

public class LegacyHevcPolicyTest {
    @Test public void requiresExplicitRequestMirroringAndApi21() {
        assertFalse(LegacyHevcPolicy.eligible(false,true,22,1280,720,30));
        assertFalse(LegacyHevcPolicy.eligible(true,false,22,1280,720,30));
        assertFalse(LegacyHevcPolicy.eligible(true,true,17,1280,720,30));
        assertFalse(LegacyHevcPolicy.eligible(true,true,20,1280,720,30));
        assertTrue(LegacyHevcPolicy.eligible(true,true,21,1280,720,30));
        assertTrue(LegacyHevcPolicy.eligible(true,true,22,1080,1920,60));
    }
    @Test public void boundsDimensionsPixelsAndRate() {
        assertTrue(LegacyHevcPolicy.eligible(true,true,22,1920,1080,60));
        assertTrue(LegacyHevcPolicy.eligible(true,true,22,16,16,1));
        for(int[] mode:new int[][]{{15,16,30},{16,15,30},{1921,1080,30},{1080,1921,30},
                {1920,1081,30},{1280,720,0},{1280,720,61},{Integer.MAX_VALUE,1920,30},
                {1920,Integer.MAX_VALUE,30}}) {
            assertFalse(LegacyHevcPolicy.eligible(true,true,22,mode[0],mode[1],mode[2]));
        }
    }
    @Test public void alignsCodedDimensionsWithoutOverflow() {
        assertEquals(336,LegacyHevcPolicy.aligned(322,16));
        assertEquals(256,LegacyHevcPolicy.aligned(242,16));
        assertEquals(1920,LegacyHevcPolicy.aligned(1920,16));
        assertEquals(-1,LegacyHevcPolicy.aligned(1920,127));
        assertEquals(-1,LegacyHevcPolicy.aligned(0,16));
        assertEquals(-1,LegacyHevcPolicy.aligned(320,0));
        assertEquals(-1,LegacyHevcPolicy.aligned(320,Integer.MAX_VALUE));
        assertEquals(-1,LegacyHevcPolicy.aligned(Integer.MAX_VALUE,16));
    }
    @Test public void explicitRequestCopiesAllOtherReceiverOptions() throws Exception {
        ReceiverOptions source=new ReceiverOptions("Legacy TV",7001,720,1280,24,true,36,97,
            true,false,true,false,true,false,true,500,false,true,1024,true,
            new LegacyAudioDecoderPolicy(false,true,false),new LegacyVideoDecoderPolicy(false,false,"auto"));
        ReceiverOptions requested=source.withHevcRequested(true),disabled=requested.withHevcRequested(false);
        assertFalse(source.hevcRequested);assertTrue(requested.hevcRequested);assertFalse(disabled.hevcRequested);
        assertFalse(new ReceiverOptions("TV",7000).hevcRequested);
        for(java.lang.reflect.Field field:ReceiverOptions.class.getFields()) {
            if(!"hevcRequested".equals(field.getName())) {
                assertEquals(field.get(source),field.get(requested));
                assertEquals(field.get(source),field.get(disabled));
            }
        }
    }
}
