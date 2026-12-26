package io.buzincast.fireos3probe;

import org.junit.Test;
import static org.junit.Assert.*;
import java.util.Map;

public class LegacyVideoDecoderPolicyTest {
    @Test public void api17And22NeverPassUnsupportedCodecHints() {
        for(int sdk:new int[]{17,18,19,20,21,22})for(boolean sdr:new boolean[]{false,true})
        for(boolean drop:new boolean[]{false,true})for(boolean low:new boolean[]{false,true})
        for(String rate:new String[]{"auto","on","off"})
            assertTrue(new LegacyVideoDecoderPolicy(sdr,drop,rate).hints(sdk,low).isEmpty());
    }
    @Test public void requestsOnlyKeysAvailableAtEachApi() {
        for(int sdk=17;sdk<=36;sdk++)for(boolean sdr:new boolean[]{false,true})
        for(boolean drop:new boolean[]{false,true})for(boolean low:new boolean[]{false,true})
        for(String rate:new String[]{"auto","on","off"}) {
            Map<String,Integer> keys=new LegacyVideoDecoderPolicy(sdr,drop,rate).hints(sdk,low);
            assertEquals(sdk>=24 && sdr,keys.containsKey("color-transfer"));
            assertEquals(sdk>=24 && sdr,keys.containsKey("color-standard"));
            assertEquals(sdk>=24 && sdr,keys.containsKey("color-range"));
            if(sdk>=24 && sdr) {
                assertEquals(Integer.valueOf(3),keys.get("color-transfer"));
                assertEquals(Integer.valueOf(1),keys.get("color-standard"));
                assertEquals(Integer.valueOf(2),keys.get("color-range"));
            }
            assertEquals(sdk>=29,keys.containsKey("allow-frame-drop"));
            if(sdk>=29)assertEquals(Integer.valueOf(drop?1:0),keys.get("allow-frame-drop"));
            assertEquals(sdk>=23 && "on".equals(rate),keys.containsKey("operating-rate"));
            if(sdk>=23 && "on".equals(rate))assertEquals(Integer.valueOf(32767),keys.get("operating-rate"));
            assertEquals(sdk>=30 && low,keys.containsKey("low-latency"));
            if(sdk>=30 && low)assertEquals(Integer.valueOf(1),keys.get("low-latency"));
        }
    }
    @Test public void defaultAndInvalidRatePreserveCompatibleContract() {
        LegacyVideoDecoderPolicy policy=LegacyVideoDecoderPolicy.DEFAULT;
        assertTrue(policy.enforceSdr);assertTrue(policy.allowFrameDrop);assertEquals("auto",policy.operatingRate);
        assertFalse(LegacyVideoDecoderPolicy.validRate(null));
        assertFalse(LegacyVideoDecoderPolicy.validRate("maximum"));
        assertThrows(IllegalArgumentException.class,()->new LegacyVideoDecoderPolicy(true,true,"maximum"));
        assertThrows(UnsupportedOperationException.class,()->policy.hints(29,false).put("priority",0));
        assertTrue(LegacyAudioDecoderPolicy.DEFAULT.realtimePriority);
        assertFalse(new LegacyAudioDecoderPolicy(true,false,true).supportsSystemDecoderPriority());
        assertFalse(new LegacyAudioDecoderPolicy(true,false,false).supportsSystemDecoderPriority());
    }
}
