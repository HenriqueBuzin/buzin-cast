package io.buzincast.fireos3probe;
import org.junit.Test;
import static org.junit.Assert.*;

public class LegacyAudioOutputPolicyTest {
    @Test public void automaticKeepsHistoricalCapacityAndLowLatencyUsesDeviceMinimum() {
        assertEquals(17640,LegacyAudioOutputPolicy.bufferBytes(4096,0,false));
        assertEquals(4096,LegacyAudioOutputPolicy.bufferBytes(4096,0,true));
        assertEquals(20004,LegacyAudioOutputPolicy.bufferBytes(20001,0,false));
        assertEquals(20004,LegacyAudioOutputPolicy.bufferBytes(20001,0,true));
    }
    @Test public void manualFramesCannotUndercutDeviceMinimumAndOverrideLowLatency() {
        for(boolean low:new boolean[]{false,true}) {
            assertEquals(4096,LegacyAudioOutputPolicy.bufferBytes(4096,1,low));
            assertEquals(8192,LegacyAudioOutputPolicy.bufferBytes(4096,2048,low));
            assertEquals(32768,LegacyAudioOutputPolicy.bufferBytes(4096,8192,low));
        }
        assertEquals(40000,LegacyAudioOutputPolicy.bufferBytes(40000,8192,true));
    }
    @Test public void rejectsInvalidRequestsAndDriverResults() {
        for(int frames:new int[]{-1,8193,Integer.MAX_VALUE})
            assertThrows(IllegalArgumentException.class,()->LegacyAudioOutputPolicy.bufferBytes(4096,frames,false));
        for(int minimum:new int[]{0,-1,Integer.MAX_VALUE})
            assertThrows(IllegalArgumentException.class,()->LegacyAudioOutputPolicy.bufferBytes(minimum,0,true));
    }
}
