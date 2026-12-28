package io.buzincast.fireos3probe;

/** Pure bounds for the Main 8-bit legacy receiver, before platform probing. */
final class LegacyHevcPolicy {
    private LegacyHevcPolicy() {}
    static boolean eligible(boolean requested,boolean mirroring,int sdk,int width,int height,int fps) {
        return requested && mirroring && sdk>=21 && width>=16 && height>=16 &&
            width<=1920 && height<=1920 && (long)width*height<=1920L*1080 && fps>=1 && fps<=60;
    }
    static boolean validMode(String mode) {
        return "off".equals(mode) || "auto".equals(mode) || "on".equals(mode);
    }
    /** Restrict automatic offers to known decoder families on legacy devices.
     * Explicit On may select other vendors but cannot override exclusions or mode checks. */
    static boolean permits(String mode,String name,int sdk,String hardware,String brand,boolean fireTv) {
        if(sdk<21 || name==null || name.isEmpty() || !validMode(mode) || "off".equals(mode))return false;
        String codec=name.toLowerCase(java.util.Locale.ROOT);
        boolean emulator="ranchu".equals(hardware) || "goldfish".equals(hardware) ||
            "cheets".equals(hardware) || "Android-x86".equals(brand);
        if(codec.contains("sw") || codec.startsWith("omx.ffmpeg") || codec.endsWith(".secure") ||
                codec.startsWith("omx.qcom.video.decoder.hevc"))return false;
        if(codec.startsWith("omx.google.") || codec.startsWith("c2.android."))return emulator;
        if("on".equals(mode))return true;
        return codec.startsWith("omx.exynos") || codec.startsWith("omx.hisi") ||
            fireTv && (codec.startsWith("omx.mtk") || codec.startsWith("omx.amlogic")) ||
            sdk>=28 && (codec.startsWith("omx.amlogic") || codec.startsWith("omx.realtek"));
    }
    static boolean codedSize(int width,int height,int fps) {
        return width>=16 && height>=16 && width<=1920 && height<=1920 &&
            (long)width*height<=1920L*1088 && fps>=1 && fps<=60;
    }
    static int aligned(int size,int alignment) {
        if(size<1 || size>1920 || alignment<1 || alignment>1920)return -1;
        long result=((size+(long)alignment-1)/alignment)*alignment;
        return result<=1920?(int)result:-1;
    }
}
