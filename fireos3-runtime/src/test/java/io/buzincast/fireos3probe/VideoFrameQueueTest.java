package io.buzincast.fireos3probe;

import org.junit.Test;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

public class VideoFrameQueueTest {
    @Test public void pinDisplayAndTrustAreBoundedAndOwnedByOneSession() {
        VideoFrameQueue queue=new VideoFrameQueue();java.util.List<String> shown=new java.util.ArrayList<>();
        String key="A".repeat(43)+"=";
        queue.onDisplayPin("0007");queue.onRegisterClient(key);assertFalse(queue.onCheckRegister(key));
        queue.pin(shown::add);queue.onDisplayPin("0007");queue.onDisplayPin("12345");queue.onDisplayPin(null);queue.onDisplayPin("abcd");
        assertEquals(java.util.Arrays.asList("0007"),shown);
        queue.onRegisterClient("invalid");assertFalse(queue.onCheckRegister("invalid"));
        for(int i=0;i<17;i++)queue.onRegisterClient((char)('A'+i)+"A".repeat(42)+"=");
        assertTrue(queue.onCheckRegister(key));assertFalse(queue.onCheckRegister("Q"+"A".repeat(42)+"="));
        assertEquals(17,shown.size()); // One display and sixteen accepted registration callbacks.
        queue.close();assertFalse(queue.onCheckRegister(key));queue.onDisplayPin("1234");assertEquals(17,shown.size());
    }
    @Test public void admissionRunsWithoutHoldingDecoderLockAndRejectsClosedQueue() throws Exception {
        VideoFrameQueue queue=new VideoFrameQueue();
        java.util.concurrent.CountDownLatch entered=new java.util.concurrent.CountDownLatch(1),release=new java.util.concurrent.CountDownLatch(1);
        queue.admission(peer-> {
            entered.countDown();
            try {release.await(2,TimeUnit.SECONDS);}catch(InterruptedException error) {Thread.currentThread().interrupt();return false;}
            return true;
        });
        FutureTask<Boolean> result=new FutureTask<>(()->queue.onConnectionRequest("127.0.0.1"));
        Thread worker=new Thread(result);worker.start();
        try {
            assertTrue(entered.await(2,TimeUnit.SECONDS));queue.close();
        } finally {release.countDown();}
        assertFalse(result.get(2,TimeUnit.SECONDS));worker.join(2000);
        assertFalse(queue.onConnectionRequest("127.0.0.1"));
    }
    @Test public void connectionsTrackIdlePeersAndIgnoreLateCallbacksAfterClose() {
        VideoFrameQueue queue=new VideoFrameQueue();java.util.concurrent.atomic.AtomicInteger changes=new java.util.concurrent.atomic.AtomicInteger();
        queue.connections(changes::incrementAndGet);
        queue.onConnectionChanged(true);queue.onConnectionChanged(true);assertEquals(2,queue.connectionCount());
        queue.onConnectionChanged(false);assertEquals(1,queue.connectionCount());assertEquals(3,changes.get());
        queue.close();assertEquals(0,queue.connectionCount());
        queue.onConnectionChanged(true);queue.onConnectionChanged(false);assertEquals(0,queue.connectionCount());assertEquals(3,changes.get());
    }
    @Test public void telemetryCountsActualBoundedQueueOverflowAndResets() {
        VideoFrameQueue queue=new VideoFrameQueue();
        for(int i=0;i<=VideoFrameQueue.MAX_FRAMES;i++)queue.onVideoData(new byte[]{1},i,false);
        LegacyVideoStats.Snapshot full=queue.stats.snapshot(System.nanoTime());
        assertEquals(VideoFrameQueue.MAX_FRAMES+1,full.frames);
        assertEquals(VideoFrameQueue.MAX_FRAMES+1,full.drops);
        assertEquals(0,full.rendered);
        queue.onVideoReset();
        queue.stats.output(0,true,System.nanoTime());
        LegacyVideoStats.Snapshot cleared=queue.stats.snapshot(System.nanoTime());
        assertEquals(0,cleared.frames);assertEquals(0,cleared.drops);assertEquals(0,cleared.rendered);
        queue.close();
    }
    @Test public void encodedVideoChangesModeWithoutWaitingForADisplay() {
        java.util.List<Boolean> modes=new java.util.ArrayList<>();
        VideoFrameQueue queue=new VideoFrameQueue(null,null,modes::add);
        queue.onVideoData(new byte[]{1},0,false);
        queue.onVideoData(new byte[]{2},1,false);
        assertEquals(java.util.Arrays.asList(true),modes);
        queue.onVideoReset();queue.onVideoReset();
        assertEquals(java.util.Arrays.asList(true,false),modes);
        queue.onVideoData(new byte[]{3},2,false);queue.close();
        queue.onVideoData(new byte[]{4},3,false);queue.onVideoReset();
        assertEquals(java.util.Arrays.asList(true,false,true,false),modes);
    }
    @Test public void rejectedVideoCannotEnterMirrorMode() {
        java.util.List<Boolean> modes=new java.util.ArrayList<>();
        VideoFrameQueue queue=new VideoFrameQueue(null,null,modes::add);
        queue.onVideoData(null,0,false);queue.onVideoReset();
        queue.onVideoData(new byte[]{1},0,true);queue.onVideoReset();
        queue.onVideoData(new byte[]{1},-1,false);queue.onVideoReset();
        assertTrue(modes.isEmpty());
    }
    @Test public void buffersQuarterSecondOfSixtyFpsInOrder() throws Exception {
        VideoFrameQueue queue=new VideoFrameQueue();
        for(int i=0;i<15;i++)queue.onVideoData(new byte[]{(byte)i},i*1000000000L/60,false);
        for(int i=0;i<15;i++) {
            VideoFrameQueue.Frame frame=queue.take(0);
            assertEquals(i,frame.data[0]);assertEquals(i*1000000000L/60,frame.timeNs);
        }
        assertNull(queue.take(0));
    }
    @Test public void resetSeparatesSessionsAndDiscardsOldFrames() throws Exception {
        VideoFrameQueue queue = new VideoFrameQueue();
        queue.onVideoData(new byte[]{1}, 0, false);
        queue.onVideoReset();
        assertNull(queue.take(1));
        queue.onVideoData(new byte[]{2}, 1, false);
        VideoFrameQueue.Frame frame = queue.take(1);
        assertEquals(1,frame.generation);assertArrayEquals(new byte[]{2},frame.data);
    }
    @Test public void keepsFrameAndTimestampOrder() throws Exception {
        VideoFrameQueue queue = new VideoFrameQueue();
        queue.onVideoData(new byte[]{1}, 2000, false);
        queue.onVideoData(new byte[]{2}, 3000, false);
        VideoFrameQueue.Frame first = queue.take(1);
        assertArrayEquals(new byte[]{1}, first.data);
        assertEquals(2000, first.timeNs);
        assertEquals(3000, queue.take(1).timeNs);
        assertNull(queue.take(1));
    }

    @Test public void overflowFailsRatherThanContinuingWithCorruptVideo() throws Exception {
        VideoFrameQueue queue = new VideoFrameQueue();
        for (int i = 0; i <= VideoFrameQueue.MAX_FRAMES; i++) queue.onVideoData(new byte[]{1}, i, false);
        assertThrows(IllegalStateException.class, () -> queue.take(1));
    }

    @Test public void relayOverflowResumesAtIdrWithDroppedParameterSets() throws Exception {
        VideoFrameQueue queue = new VideoFrameQueue(true);
        byte[] configuration = java.util.HexFormat.of().parseHex(
            "000000016742c00ad9047b0110000003001000000300a0f12264800000000168cb83cb20");
        byte[] dependent = {0,0,1,0x61,1};
        byte[] idr = {0,0,1,0x65,1};
        queue.onVideoData(dependent,0,false);
        VideoFrameQueue.Frame inFlight = queue.take(0);
        queue.onVideoData(configuration,0,false);
        for (int i=1;i<=VideoFrameQueue.MAX_FRAMES;i++) queue.onVideoData(dependent,i,false);
        assertNull(queue.take(0));
        assertNotEquals(inFlight.relayEpoch,queue.relayEpoch());

        queue.onVideoData(idr,20,false);
        queue.onVideoData(dependent,21,false);
        VideoFrameQueue.Frame restart = queue.take(0);
        assertSame(idr,restart.data);
        assertEquals(20,restart.timeNs);
        assertEquals(queue.relayEpoch(),restart.relayEpoch);
        assertEquals(64,restart.recoveryConfig.width);
        assertEquals(48,restart.recoveryConfig.height);
        assertEquals(restart.relayEpoch,queue.take(0).relayEpoch);
        assertNull(queue.take(0));
    }

    @Test public void relayByteOverflowAdmitsAReplacementIdrAndKeepsHardLimit() throws Exception {
        VideoFrameQueue queue = new VideoFrameQueue(true);
        queue.onVideoData(new byte[VideoFrameQueue.MAX_BYTES],0,false);
        byte[] idr = {0,0,1,0x65,1};
        queue.onVideoData(idr,1,false);
        VideoFrameQueue.Frame restart = queue.take(0);
        assertSame(idr,restart.data);
        assertEquals(1,restart.relayEpoch);
        queue.onVideoData(new byte[VideoFrameQueue.MAX_BYTES+1],2,false);
        assertThrows(IllegalStateException.class, () -> queue.take(0));
    }

    @Test public void relayStallRetiresOldFramesAndCannotDiscardNewRecovery() throws Exception {
        VideoFrameQueue queue = new VideoFrameQueue(true);
        assertFalse(new VideoFrameQueue().recoverRelayStall(0));
        byte[] dependent = {0,0,1,0x61,1};
        byte[] idr = {0,0,1,0x65,1};
        queue.onVideoData(dependent,0,false);
        VideoFrameQueue.Frame stalled = queue.take(0);
        queue.onVideoData(dependent,1,false);
        assertTrue(queue.recoverRelayStall(stalled.relayEpoch));
        queue.onVideoData(dependent,2,false);
        assertNull(queue.take(0));

        queue.onVideoData(idr,3,false);
        assertTrue(queue.recoverRelayStall(stalled.relayEpoch));
        VideoFrameQueue.Frame resumed = queue.take(0);
        assertSame(idr,resumed.data);
        assertEquals(stalled.relayEpoch+1,resumed.relayEpoch);
    }

    @Test public void byteBudgetIsIndependentOfFrameCount() {
        VideoFrameQueue queue = new VideoFrameQueue();
        queue.onVideoData(new byte[VideoFrameQueue.MAX_BYTES], 0, false);
        queue.onVideoData(new byte[]{1}, 1, false);
        assertThrows(IllegalStateException.class, () -> queue.take(1));
    }

    @Test public void unsupportedCodecIsExplicit() {
        VideoFrameQueue queue = new VideoFrameQueue();
        queue.onVideoData(new byte[]{1}, 1, true);
        assertThrows(IllegalStateException.class, () -> queue.take(1));
    }

    @Test public void relaySurfaceHoldPreservesBoundedAvcAndCanCloseWithoutActivation() throws Exception {
        VideoFrameQueue queue=new VideoFrameQueue(true);
        queue.holdRelayOutput();
        byte[] frame={0,0,1,0x65,1};
        queue.onVideoData(frame,0,false);assertNull(queue.take(0));
        queue.activateRelayOutput();assertSame(frame,queue.take(0).data);
        queue.holdRelayOutput();queue.onVideoData(frame,1,false);
        FutureTask<VideoFrameQueue.Frame> pending=new FutureTask<>(()->queue.take(10000));
        new Thread(pending).start();queue.close();
        assertNull(pending.get(1,TimeUnit.SECONDS));
    }
    @Test public void closingWakesWaitingDecoderAndRejectsLateCallbacks() throws Exception {
        VideoFrameQueue queue = new VideoFrameQueue();
        FutureTask<VideoFrameQueue.Frame> read = new FutureTask<>(() -> queue.take(10000));
        new Thread(read).start();
        queue.close();
        assertNull(read.get(1, TimeUnit.SECONDS));
        queue.onVideoData(new byte[]{1}, 0, false);
        assertNull(queue.take(1));
    }
}
