package io.buzincast.fireos3probe;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Immutable modern decoder preferences; do not pass unavailable MediaFormat
 * keys into legacy codecs. String keys avoid linking newer platform fields. */
public final class LegacyVideoDecoderPolicy {
    public static final LegacyVideoDecoderPolicy DEFAULT=new LegacyVideoDecoderPolicy(true,true,"auto");
    public final boolean enforceSdr,allowFrameDrop;
    public final String operatingRate;

    public LegacyVideoDecoderPolicy(boolean enforceSdr,boolean allowFrameDrop,String operatingRate) {
        if(!validRate(operatingRate))throw new IllegalArgumentException("Invalid decoder operating rate");
        this.enforceSdr=enforceSdr;this.allowFrameDrop=allowFrameDrop;this.operatingRate=operatingRate;
    }
    public static boolean validRate(String rate) {
        return "auto".equals(rate) || "on".equals(rate) || "off".equals(rate);
    }
    public static boolean supportsSdrTag(int sdk) {return sdk>=24;}
    public static boolean supportsFrameDrop(int sdk) {return sdk>=29;}
    public static boolean supportsOperatingRate(int sdk) {return sdk>=23;}
    /** These are configuration requests, not proof the hardware honors them.
     * Auto keeps the safe platform default: the legacy runtime lacks the
     * current receiver's validated GPU/codec-specific auto-rate inventory. */
    public Map<String,Integer> hints(int sdk,boolean lowLatency) {
        Map<String,Integer> keys=new LinkedHashMap<>();
        if(enforceSdr && supportsSdrTag(sdk)) {
            keys.put("color-standard",1); // BT.709
            keys.put("color-range",2); // limited
            keys.put("color-transfer",3); // SDR video
        }
        if(supportsFrameDrop(sdk))keys.put("allow-frame-drop",allowFrameDrop?1:0);
        if(supportsOperatingRate(sdk) && "on".equals(operatingRate))keys.put("operating-rate",(int)Short.MAX_VALUE);
        if(lowLatency && sdk>=30)keys.put("low-latency",1);
        return Collections.unmodifiableMap(keys);
    }
}
