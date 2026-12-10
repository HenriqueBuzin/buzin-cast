package io.buzincast.fireos3probe;

import java.nio.ByteBuffer;
import org.junit.Test;
import static org.junit.Assert.*;

public class LegacyYuv420FrameTest {
    @Test public void copiesPlanarAndInterleavedCroppedRowsAndKeepsPaddingOnReuse() {
        LegacyYuv420Frame frame=new LegacyYuv420Frame(4,4,2);
        byte[] expected={
            24,25,16,16,30,31,16,16,16,16,16,16,16,16,16,16,
            80,(byte)128,(byte)128,(byte)128,120,(byte)128,(byte)128,(byte)128
        };
        for(boolean planar:new boolean[]{true,false}) {
            ByteBuffer source=ByteBuffer.allocateDirect(2+6*4*3/2);
            source.put(2+2*6+2,(byte)24);
            source.put(2+2*6+3,(byte)25);
            source.put(2+3*6+2,(byte)30);
            source.put(2+3*6+3,(byte)31);
            int chroma=2+24;
            source.put(chroma+(planar?4:8),(byte)80);
            source.put(chroma+(planar?10:9),(byte)120);
            source.position(2);

            ByteBuffer target=ByteBuffer.allocateDirect(25);
            target.put((byte)7);
            assertEquals(24,frame.copy(source,target,2,2,6,4,2,2,planar));
            assertEquals(25,target.position());
            target.flip();
            assertEquals(7,target.get());
            byte[] actual=new byte[24];
            target.get(actual);
            assertArrayEquals(expected,actual);
        }
    }
}
