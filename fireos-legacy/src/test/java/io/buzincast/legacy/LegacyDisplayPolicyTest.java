package io.buzincast.legacy;

import org.junit.Test;
import static org.junit.Assert.*;

public class LegacyDisplayPolicyTest {
    private static final LegacyDisplayPolicy.Mode HD=new LegacyDisplayPolicy.Mode(1280,720,30);
    private static final LegacyDisplayPolicy.Mode FULL_HD=new LegacyDisplayPolicy.Mode(1920,1080,30);
    private static final LegacyDisplayPolicy.Mode HD60=new LegacyDisplayPolicy.Mode(1280,720,60);
    private static final LegacyDisplayPolicy.Mode[] MODES={HD,FULL_HD,HD60};
    private static final LegacyDisplayPolicy.Panel PANEL=new LegacyDisplayPolicy.Panel(1280,720,false);
    private static LegacyDisplayPolicy.Mode mode(String key,LegacyDisplayPolicy.Panel display,int fps,LegacyDisplayPolicy.Support support) {
        return LegacyDisplayPolicy.resolve(key,display,fps,MODES,HD,support);
    }
    private static void assertMode(int w,int h,int fps,LegacyDisplayPolicy.Mode mode) {
        assertEquals(w,mode.width);assertEquals(h,mode.height);assertEquals(fps,mode.fps);
    }
    @Test public void automaticFollowsOrientationWithMeasuredDecoderSupport() {
        assertMode(1280,720,24,mode("auto",PANEL,24,(w,h,f)->true));
        assertMode(720,1280,24,mode("auto",new LegacyDisplayPolicy.Panel(1280,720,true),24,(w,h,f)->true));
    }
    @Test public void forcedModeIgnoresDeviceOrientation() {
        assertMode(720,1280,24,mode("portrait",PANEL,24,(w,h,f)->true));
        assertMode(1280,720,24,mode("landscape",new LegacyDisplayPolicy.Panel(720,1280,true),24,(w,h,f)->true));
    }
    @Test public void api17NeverAssumesSwappedDecoderBounds() {
        assertMode(606,1080,24,mode("portrait",PANEL,24,null));
        assertMode(1280,720,60,mode("landscape",PANEL,120,null));
    }
    @Test public void dynamicModeHonorsDecoderAndAlignmentInsteadOfPromisingUnsupportedRotation() {
        assertMode(606,1080,24,mode("portrait",PANEL,24,(w,h,f)->w<=1920 && h<=1080));
        assertMode(720,1280,24,mode("portrait",PANEL,24,(w,h,f)->w%16==0 && h%16==0));
        assertSame(HD,mode("portrait",PANEL,24,(w,h,f)->false));
    }
    @Test public void invalidDisplayAndUnsupportedModeFallBackWithoutChangingStoredKey() {
        assertSame(HD,mode("auto",new LegacyDisplayPolicy.Panel(0,0,false),24,null));
        assertSame(HD,mode("1280x720",PANEL,24,null));
        assertMode(1920,1080,30,mode("auto",new LegacyDisplayPolicy.Panel(3840,2160,false),120,null));
    }
}
