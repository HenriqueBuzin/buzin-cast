package io.buzincast.fireos3probe;

import org.junit.Test;
import java.io.ByteArrayOutputStream;
import java.util.Base64;
import static org.junit.Assert.*;

/** Original 322x242, 8-bit color test encoded with x265; independent ffprobe
 * confirms coded size 336x256 and the visible conformance window. */
public class HevcConfigTest {
    private static final String VPS="QAEMAf//AWAAAAMAkAAAAwAAAwA8ugJA";
    private static final String SPS="QgEBAWAAAAMAkAAAAwAAAwA8oAqIBAcREZbpKTC8BaAgAAADACAAAAMDIQ==";
    private static final String PPS="RAHAc8CJ";
    private static final String IDR="KAGsdiQr/tyXYJ58Zad/ymfE0AAAAwAAAwAAAwAAAwAAAwAAAwAAAwAArYA=";
    private static final String INTER="AgHQCXiDsJgAAKiA";

    private static byte[] annex(String... nals) {
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        for(String nal:nals) {
            byte[] data=Base64.getDecoder().decode(nal);
            out.write(0);out.write(0);out.write(0);out.write(1);out.write(data,0,data.length);
        }
        return out.toByteArray();
    }
    @Test public void parseRealCroppedMainProfileAndCombinedCsd() {
        HevcConfig cfg=new HevcConfig.Collector().accept(annex(VPS,SPS,PPS,IDR));
        assertNotNull(cfg);assertEquals(322,cfg.width);assertEquals(242,cfg.height);
        assertEquals(336,cfg.codedWidth);assertEquals(256,cfg.codedHeight);
        assertArrayEquals(annex(VPS,SPS,PPS),cfg.codecSpecificData());
        assertTrue(cfg.matches(new HevcConfig.Collector().accept(cfg.codecSpecificData())));
    }
    @Test public void captureAddsAllParameterSetsWithinTheSharedPacketBudget() {
        HevcConfig config=new HevcConfig.Collector().accept(annex(VPS,SPS,PPS));
        assertArrayEquals(annex(VPS,SPS,PPS,IDR),config.capturePacket(annex(IDR)));
        assertArrayEquals(annex(VPS,SPS,PPS,INTER),config.capturePacket(annex(INTER)));
        int room=VideoFrameQueue.MAX_BYTES-config.codecSpecificData().length;
        assertEquals(VideoFrameQueue.MAX_BYTES,config.capturePacket(new byte[room]).length);
        assertNull(config.capturePacket(new byte[room+1]));
    }
    @Test public void splitConfigurationRequiresAllThreeSetsAndResetsBetweenStreams() {
        HevcConfig.Collector c=new HevcConfig.Collector();
        assertNull(c.accept(annex(VPS)));assertNull(c.accept(annex(SPS)));
        assertNull(c.accept(annex(INTER)));
        assertNotNull(c.accept(annex(PPS)));
        c.reset();assertNull(c.accept(annex(PPS)));assertNull(c.accept(annex(SPS)));
        assertNotNull(c.accept(annex(VPS)));
        c.reset();assertNull(c.accept(annex(IDR)));
    }
    @Test public void distinguishPicturesFromParameterSetsAndRandomAccess() {
        assertFalse(HevcConfig.containsPicture(annex(VPS,SPS,PPS)));
        assertFalse(HevcConfig.containsRandomAccess(annex(VPS,SPS,PPS)));
        assertTrue(HevcConfig.containsPicture(annex(INTER)));
        assertFalse(HevcConfig.containsRandomAccess(annex(INTER)));
        assertTrue(HevcConfig.containsRandomAccess(annex(IDR)));
        for(int nal=0;nal<64;nal++) {
            byte[] raw={0,0,1,(byte)(nal<<1),1,(byte)128};
            assertEquals(nal<32,HevcConfig.containsPicture(raw));
            assertEquals(nal>=16 && nal<=21,HevcConfig.containsRandomAccess(raw));
        }
    }
    @Test public void rejectMalformedHeadersTruncatedSpsAndOversizedSets() {
        assertThrows(IllegalArgumentException.class,()->HevcConfig.containsPicture(new byte[]{0,0,1,0,0}));
        assertThrows(IllegalArgumentException.class,()->HevcConfig.containsPicture(new byte[]{0,0,1,(byte)128,1}));
        assertThrows(IllegalArgumentException.class,()->HevcConfig.containsPicture(new byte[]{0,0,1,1,1}));
        for(int length=2;length<18;length++) {
            byte[] truncated=java.util.Arrays.copyOf(Base64.getDecoder().decode(SPS),length);
            String data=Base64.getEncoder().encodeToString(truncated);
            assertThrows(IllegalArgumentException.class,()->new HevcConfig.Collector().accept(annex(VPS,data,PPS)));
        }
        byte[] large=new byte[4097+4];large[3]=1;large[4]=64;large[5]=1;java.util.Arrays.fill(large,6,large.length,(byte)7);
        assertThrows(IllegalArgumentException.class,()->new HevcConfig.Collector().accept(large));
    }
    @Test public void relayRetainsSplitConfigAcrossOverflowStallAndSurfaceHold() throws Exception {
        VideoFrameQueue queue=new VideoFrameQueue(true,true);
        queue.holdRelayOutput();
        queue.onVideoData(annex(VPS),0,true);queue.onVideoData(annex(SPS),1,true);
        queue.onVideoData(annex(PPS),2,true);queue.onVideoData(annex(INTER),3,true);
        queue.onVideoData(annex(IDR),4,true);
        assertNull(queue.take(0));
        for(int i=0;i<VideoFrameQueue.MAX_FRAMES;i++)queue.onVideoData(annex(INTER),5+i,true);
        assertEquals(1,queue.relayEpoch());
        queue.onVideoData(annex(IDR),30,true);
        assertNull(queue.take(0));
        queue.activateRelayOutput();
        VideoFrameQueue.Frame recovered=queue.take(0);
        assertTrue(recovered.hevc);assertEquals(30,recovered.timeNs);assertEquals(1,recovered.relayEpoch);
        assertEquals(322,recovered.hevcRecoveryConfig.width);assertEquals(242,recovered.hevcRecoveryConfig.height);
        assertNull(recovered.recoveryConfig);
        assertArrayEquals(annex(VPS,SPS,PPS),recovered.hevcRecoveryConfig.codecSpecificData());
        HevcConfig.Collector restored=new HevcConfig.Collector();restored.restore(recovered.hevcRecoveryConfig);
        assertTrue(restored.complete());
        assertNull(restored.accept(annex(IDR)));
        assertTrue(queue.recoverRelayStall(recovered.relayEpoch));
        queue.onVideoData(annex(INTER),31,true);assertNull(queue.take(0));
        queue.onVideoData(annex(IDR),32,true);
        VideoFrameQueue.Frame restarted=queue.take(0);
        assertEquals(2,restarted.relayEpoch);
        assertTrue(restarted.hevcRecoveryConfig.matches(recovered.hevcRecoveryConfig));
        assertTrue(queue.recoverRelayStall(recovered.relayEpoch));
        queue.onVideoData(annex(INTER),33,true);
        assertNull(queue.take(0).hevcRecoveryConfig);
        queue.close();
    }
    @Test public void relayCodecSwitchCannotReuseEarlierHevcParameterSets() throws Exception {
        VideoFrameQueue queue=new VideoFrameQueue(true,true);
        queue.onVideoData(annex(VPS,SPS,PPS,IDR),0,true);
        VideoFrameQueue.Frame old=queue.take(0);assertNotNull(old.hevcRecoveryConfig);
        queue.onVideoData(new byte[]{0,0,1,0x65,1},1,false);
        queue.onVideoData(annex(IDR),2,true);
        assertNull(queue.take(0));
        queue.onVideoData(annex(VPS,SPS),3,true);
        queue.onVideoData(annex(IDR),4,true);assertNull(queue.take(0));
        queue.onVideoData(annex(PPS,IDR),5,true);
        VideoFrameQueue.Frame fresh=queue.take(0);
        assertEquals(old.generation+2,fresh.generation);
        assertEquals(old.relayEpoch+2,fresh.relayEpoch);
        assertNotNull(fresh.hevcRecoveryConfig);
        queue.onVideoReset();
        queue.onVideoData(annex(IDR),6,true);assertNull(queue.take(0));
        queue.close();
    }
    @Test public void relayByteOverflowAndChangedVpsRequireCurrentRecoveryConfiguration() throws Exception {
        VideoFrameQueue queue=new VideoFrameQueue(true,true);
        queue.onVideoData(annex(VPS,SPS,PPS,IDR),0,true);
        VideoFrameQueue.Frame original=queue.take(0);
        byte[] huge=new byte[VideoFrameQueue.MAX_BYTES];
        java.util.Arrays.fill(huge,(byte)0x55);
        byte[] inter=annex(INTER);System.arraycopy(inter,0,huge,0,inter.length);
        queue.onVideoData(huge,1,true);
        queue.onVideoData(annex(IDR),2,true);
        VideoFrameQueue.Frame recovered=queue.take(0);
        assertEquals(original.relayEpoch+1,recovered.relayEpoch);
        assertTrue(original.hevcRecoveryConfig.matches(recovered.hevcRecoveryConfig));
        queue.recoverRelayStall(recovered.relayEpoch);
        byte[] changed=annex(VPS);changed[changed.length-1]^=1;
        queue.onVideoData(changed,3,true);
        queue.onVideoData(annex(IDR),4,true);assertNull(queue.take(0));
        queue.onVideoData(annex(SPS,PPS),5,true);
        queue.onVideoData(annex(IDR),6,true);
        assertFalse(recovered.hevcRecoveryConfig.matches(queue.take(0).hevcRecoveryConfig));
        queue.close();
    }
    @Test public void relayRejectsMalformedHevcAndKeepsTheHardByteLimit() throws Exception {
        VideoFrameQueue queue=new VideoFrameQueue(true,true);
        queue.onVideoData(annex(VPS,SPS,PPS,IDR),0,true);
        queue.onVideoData(new byte[]{1,2,3,4,5},1,true);
        assertThrows(IllegalStateException.class,()->queue.take(0));
        queue.onVideoReset();
        queue.onVideoData(new byte[VideoFrameQueue.MAX_BYTES+1],2,true);
        assertThrows(IllegalStateException.class,()->queue.take(0));
        queue.close();
        assertThrows(IllegalArgumentException.class,()->HevcConfig.containsPicture(new byte[]{9,0,0,1,2,1}));
        assertThrows(IllegalArgumentException.class,()->HevcConfig.containsPicture(new byte[]{9,9,9}));
    }
    @Test public void defaultQueueAndRelayRejectHevcWhileExplicitLocalQueueKeepsCodecFlag() throws Exception {
        VideoFrameQueue nativeQueue=new VideoFrameQueue();
        nativeQueue.onVideoData(annex(IDR),0,true);
        assertThrows(IllegalStateException.class,()->nativeQueue.take(0));
        VideoFrameQueue relay=new VideoFrameQueue(true);
        relay.onVideoData(annex(IDR),0,true);
        assertThrows(IllegalStateException.class,()->relay.take(0));
        VideoFrameQueue preview=new VideoFrameQueue(false,true);
        preview.onVideoData(annex(IDR),0,true);
        assertTrue(preview.take(0).hevc);
        preview.onVideoData(annex(INTER),1,false);
        assertFalse(preview.take(0).hevc);
        preview.close();
    }
}
