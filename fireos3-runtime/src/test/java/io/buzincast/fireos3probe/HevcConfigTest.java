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
    @Test public void defaultQueueAndRelayRejectHevcWhileExplicitLocalQueueKeepsCodecFlag() throws Exception {
        VideoFrameQueue nativeQueue=new VideoFrameQueue();
        nativeQueue.onVideoData(annex(IDR),0,true);
        assertThrows(IllegalStateException.class,()->nativeQueue.take(0));
        VideoFrameQueue relay=new VideoFrameQueue(true);
        relay.onVideoData(annex(IDR),0,true);
        assertThrows(IllegalStateException.class,()->relay.take(0));
        assertThrows(IllegalArgumentException.class,()->new VideoFrameQueue(true,true));
        VideoFrameQueue preview=new VideoFrameQueue(false,true);
        preview.onVideoData(annex(IDR),0,true);
        assertTrue(preview.take(0).hevc);
        preview.onVideoData(annex(INTER),1,false);
        assertFalse(preview.take(0).hevc);
        preview.close();
    }
}
