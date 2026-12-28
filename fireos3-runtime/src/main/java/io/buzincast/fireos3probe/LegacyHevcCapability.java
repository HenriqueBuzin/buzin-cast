package io.buzincast.fireos3probe;

import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.os.Build;

/** Inventory gate, not certification of a hardware decoder or every resolution. */
final class LegacyHevcCapability {
    private LegacyHevcCapability() {}
    static boolean decoderAvailable() {
        if(Build.VERSION.SDK_INT<21)return false;
        try {
            for(int i=0;i<MediaCodecList.getCodecCount();i++) {
                MediaCodecInfo info=MediaCodecList.getCodecInfoAt(i);
                if(!info.isEncoder())for(String mime:info.getSupportedTypes())
                    if("video/hevc".equalsIgnoreCase(mime))return true;
            }
        } catch(RuntimeException unavailable) {
            // Broken vendor codec inventories must not enable HEVC.
            return false;
        }
        return false;
    }
    /** Select a specific Main decoder for the advertised mode. Never infer
     * native support merely from the MIME inventory used by the relay. */
    static String nativeDecoder(boolean requested,boolean mirroring,int width,int height,int fps) {
        if(!LegacyHevcPolicy.eligible(requested,mirroring,Build.VERSION.SDK_INT,width,height,fps))return null;
        return Api21.find(null,width,height,fps);
    }
    static boolean supportsNativeDecoder(String name,int width,int height,int fps) {
        return name!=null && LegacyHevcPolicy.eligible(true,true,Build.VERSION.SDK_INT,width,height,fps) &&
            Api21.find(name,width,height,fps)!=null;
    }
    @android.annotation.TargetApi(21)
    private static final class Api21 {
        static String find(String required,int width,int height,int fps) {
            try {
                for(int i=0;i<MediaCodecList.getCodecCount();i++)try {
                    MediaCodecInfo info=MediaCodecList.getCodecInfoAt(i);
                    if(info.isEncoder() || required!=null && !required.equals(info.getName()))continue;
                    for(String mime:info.getSupportedTypes()) {
                        if(!"video/hevc".equalsIgnoreCase(mime))continue;
                        MediaCodecInfo.CodecCapabilities caps=info.getCapabilitiesForType(mime);
                        boolean main=false;
                        for(MediaCodecInfo.CodecProfileLevel profile:caps.profileLevels)
                            if(profile.profile==MediaCodecInfo.CodecProfileLevel.HEVCProfileMain)main=true;
                        if(!main)continue;
                        MediaCodecInfo.VideoCapabilities video=caps.getVideoCapabilities();
                        if(video==null)continue;
                        int w=LegacyHevcPolicy.aligned(width,video.getWidthAlignment());
                        int h=LegacyHevcPolicy.aligned(height,video.getHeightAlignment());
                        if(w>0 && h>0 && (long)w*h<=1920L*1088 && video.areSizeAndRateSupported(w,h,fps))
                            return info.getName();
                    }
                } catch(RuntimeException badCodec) {
                    // A broken vendor component cannot authorize the offer.
                }
            } catch(RuntimeException unavailable) {
                return null;
            }
            return null;
        }
    }

}
