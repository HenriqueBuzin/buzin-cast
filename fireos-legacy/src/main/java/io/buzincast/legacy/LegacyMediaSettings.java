package io.buzincast.legacy;

import io.buzincast.core.*;
import io.buzincast.fireos3probe.ReceiverOptions;
import java.util.Map;

/** Resolve a safe effective mode without rewriting preferences from an earlier app. */
final class LegacyMediaSettings {
    static ReceiverOptions options(Map<String,?> settings,DeviceCapabilities capabilities,String name,int port) {
        return options(settings,capabilities,name,port,null,null);
    }
    static ReceiverOptions options(Map<String,?> settings,DeviceCapabilities capabilities,String name,int port,
                                   LegacyDisplayPolicy.Panel panel,LegacyDisplayPolicy.Support support) {
        QualityPlan plan=plan(settings,capabilities);
        VideoMode mode=plan.getMode();
        String resolution=string(settings,"resolution","");
        if(resolution.matches("[1-9][0-9]{0,4}x[1-9][0-9]{0,4}")) {
            String[] size=resolution.split("x");
            int width=Integer.parseInt(size[0]),height=Integer.parseInt(size[1]);
            // Only advertise explicit sizes confirmed by codec detection or the
            // documented AFTM limits. Leave unsupported/symbolic values intact.
            for(VideoMode candidate:capabilities.getModes()) {
                if(candidate.getWidth()==width && candidate.getHeight()==height &&
                        (mode.getWidth()!=width || mode.getHeight()!=height || mode.getFps()<candidate.getFps()))
                    mode=candidate;
            }
        }
        int requestedFps=maxFps(settings);
        int fps=Math.min(mode.getFps(),requestedFps);
        int width=mode.getWidth(),height=mode.getHeight();
        if(panel!=null && LegacyDisplayPolicy.symbolic(resolution)) {
            LegacyDisplayPolicy.Mode fallback=new LegacyDisplayPolicy.Mode(width,height,fps);
            java.util.ArrayList<LegacyDisplayPolicy.Mode> limits=new java.util.ArrayList<>();
            for(VideoMode candidate:capabilities.getModes())
                limits.add(new LegacyDisplayPolicy.Mode(candidate.getWidth(),candidate.getHeight(),candidate.getFps()));
            if(limits.isEmpty())limits.add(fallback);
            LegacyDisplayPolicy.Mode effective=LegacyDisplayPolicy.resolve(resolution,panel,requestedFps,
                limits.toArray(new LegacyDisplayPolicy.Mode[0]),fallback,support);
            width=effective.width;height=effective.height;fps=effective.fps;
        }
        int step=bounded(settings,"audio_adaptive_step",plan.getAdaptiveStep(),0,LegacyProfiles.PERCENTILES.length-1);
        int cushion=bounded(settings,"audio_cushion_ms",plan.getCushionMs(),1,1000);
        return new ReceiverOptions(name,port,width,height,fps,
            bool(settings,"low_latency",plan.getLowLatency()),
            bool(settings,"audio_auto_buffer",plan.getAutoBuffer())?0:cushion,
            LegacyProfiles.PERCENTILES[step],bool(settings,"require_pin",false),bool(settings,"allow_new_conn",true),bool(settings,"usb_only",false),
            bool(settings,"advertise_video",true),bool(settings,"advertise_mirroring",true),bool(settings,"advertise_audio",true),
            bool(settings,"overscanned",false),bounded(settings,"audio_latency_ms",-1,-1,1000),
            bool(settings,"alac_enabled",false),bool(settings,"aac_enabled",true),
            bounded(settings,"oboe_buffer_frames",0,0,io.buzincast.fireos3probe.LegacyAudioOutputPolicy.MAX_REQUESTED_FRAMES),
            bool(settings,"scheduled_output_buffer_release",false),audioDecoderPolicy(settings),videoDecoderPolicy(settings));
    }
    // Match Prefs.MAX_FPS and TV_MARGIN. A profile writes its FPS explicitly.
    // Apply hardware limits only to the effective mode, never to the stored request.
    static int maxFps(Map<String,?> settings) {
        return bounded(settings,"max_fps",30,1,Integer.MAX_VALUE);
    }
    static int margin(Map<String,?> settings) {
        return bounded(settings,"tv_margin",2,0,10);
    }
    static String hevcMode(Map<String,?> settings) {
        String requested=string(settings,"h265","off");
        return ReceiverOptions.validHevcMode(requested)?requested:"off";
    }
    static ReceiverOptions applyHevc(ReceiverOptions options,Map<String,?> settings,boolean preview) {
        return options.withHevcMode(preview?hevcMode(settings):"off");
    }
    static io.buzincast.fireos3probe.LegacyAudioDecoderPolicy audioDecoderPolicy(Map<String,?> settings) {
        return new io.buzincast.fireos3probe.LegacyAudioDecoderPolicy(
            bool(settings,"force_sw_alac",true),bool(settings,"force_sw_aac",false),bool(settings,"priority",true));
    }
    static io.buzincast.fireos3probe.LegacyVideoDecoderPolicy videoDecoderPolicy(Map<String,?> settings) {
        String rate=string(settings,"operating_rate","auto");
        return new io.buzincast.fireos3probe.LegacyVideoDecoderPolicy(bool(settings,"enforce_sdr",true),
            bool(settings,"allow-frame-drop",true),io.buzincast.fireos3probe.LegacyVideoDecoderPolicy.validRate(rate)?rate:"auto");
    }
    static QualityPlan plan(Map<String,?> settings,DeviceCapabilities capabilities) {
        try {return LegacyProfiles.choose(string(settings,"experience_profile",LegacyProfiles.KEYS[0]),capabilities);}
        catch(IllegalArgumentException | IllegalStateException unsupported) {return LegacyProfiles.choose(LegacyProfiles.KEYS[0],capabilities);}
    }
    static boolean validResolution(String value) {
        return value!=null && (value.equals("auto") || value.equals("portrait") || value.equals("landscape") ||
            value.matches("[1-9][0-9]{0,4}x[1-9][0-9]{0,4}"));
    }
    static String string(Map<String,?> settings,String key,String fallback) {
        Object value=settings.get(key);return value instanceof String?(String)value:fallback;
    }
    static int integer(Map<String,?> settings,String key,int fallback) {
        Object value=settings.get(key);return value instanceof Integer?(Integer)value:fallback;
    }
    static int bounded(Map<String,?> settings,String key,int fallback,int min,int max) {
        int value=integer(settings,key,fallback);return value>=min && value<=max?value:fallback;
    }
    static boolean bool(Map<String,?> settings,String key,boolean fallback) {
        Object value=settings.get(key);return value instanceof Boolean?(Boolean)value:fallback;
    }
}
