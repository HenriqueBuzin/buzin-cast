package io.buzincast.fireos3probe;

/** Pure bounds for the Main 8-bit legacy receiver, before platform probing. */
final class LegacyHevcPolicy {
    private LegacyHevcPolicy() {}
    static boolean eligible(boolean requested,boolean mirroring,int sdk,int width,int height,int fps) {
        return requested && mirroring && sdk>=21 && width>=16 && height>=16 &&
            width<=1920 && height<=1920 && (long)width*height<=1920L*1080 && fps>=1 && fps<=60;
    }
    static int aligned(int size,int alignment) {
        if(size<1 || size>1920 || alignment<1 || alignment>1920)return -1;
        long result=((size+(long)alignment-1)/alignment)*alignment;
        return result<=1920?(int)result:-1;
    }
}
