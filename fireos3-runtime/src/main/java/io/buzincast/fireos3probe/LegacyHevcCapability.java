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
}
