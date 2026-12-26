package io.buzincast.fireos3probe;

import org.junit.Test;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public class AudioOutputHandoffTest {
    @Test public void parkedBeforeWorkerStartCannotCreateOutput() {
        AudioOutputHandoff gate=new AudioOutputHandoff();AtomicInteger calls=new AtomicInteger();
        gate.park(calls::incrementAndGet);
        assertTrue(gate.parked());assertEquals(1,calls.get());
        gate.start();gate.released();assertEquals(1,calls.get());assertTrue(gate.parked());
        gate.resume();assertFalse(gate.parked());
    }
    @Test public void liveWorkerMustAcknowledgeAfterActualTrackRelease() {
        AudioOutputHandoff gate=new AudioOutputHandoff();AtomicInteger calls=new AtomicInteger();
        gate.start();gate.park(calls::incrementAndGet);gate.park(calls::incrementAndGet);
        assertTrue(gate.parked());assertEquals(0,calls.get());
        gate.released();assertEquals(2,calls.get());gate.released();assertEquals(2,calls.get());
    }
    @Test public void cancelledParkDoesNotAcknowledgeStaleOwner() {
        AudioOutputHandoff gate=new AudioOutputHandoff();AtomicInteger old=new AtomicInteger(),next=new AtomicInteger();
        gate.start();gate.park(old::incrementAndGet);gate.resume();gate.released();
        assertFalse(gate.parked());assertEquals(0,old.get());
        gate.park(next::incrementAndGet);gate.released();
        assertEquals(0,old.get());assertEquals(1,next.get());
    }
    @Test public void shutdownRetiresTheOutstandingRequestExactlyOnce() {
        AudioOutputHandoff gate=new AudioOutputHandoff();AtomicInteger calls=new AtomicInteger();
        gate.start();gate.park(calls::incrementAndGet);gate.stopped(true);
        assertEquals(1,calls.get());gate.released();assertEquals(1,calls.get());
        gate.park(calls::incrementAndGet);assertEquals(2,calls.get());
    }
    @Test public void uncertainTrackReleaseNeverAcknowledgesOwnershipTransfer() {
        AudioOutputHandoff gate=new AudioOutputHandoff();AtomicInteger calls=new AtomicInteger();
        gate.start();gate.park(calls::incrementAndGet);gate.stopped(false);
        gate.park(calls::incrementAndGet);gate.released();assertEquals(0,calls.get());
    }
}
