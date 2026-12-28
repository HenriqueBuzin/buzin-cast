package io.buzincast.legacy;

import android.content.Context;
import android.content.SharedPreferences;
import io.buzincast.fireos3probe.LegacyAirPlayIdentity;
import io.buzincast.fireos3probe.ReceiverOptions;
import io.buzincast.core.*;

/** Same stable preference keys as the main app; UI labels are never persisted as keys. */
final class LegacyPreferences {
    private final SharedPreferences preferences;
    private final DeviceCapabilities capabilities;
    private final Context context;
    private final LegacyDisplayPolicy.Support displayProbe;
    LegacyPreferences(Context context) {
        this.context=context.getApplicationContext();
        preferences=context.getSharedPreferences("settings",Context.MODE_PRIVATE);capabilities=LegacyCapabilities.read();
        displayProbe=LegacyCapabilities.dynamicProbe();
    }
    String profile() {
        String key=preferences.getString("experience_profile",LegacyProfiles.KEYS[0]);return LegacyProfiles.valid(key)?key:LegacyProfiles.KEYS[0];
    }
    void profile(String key) {
        QualityPlan plan=LegacyProfiles.choose(key,capabilities);VideoMode mode=plan.getMode();
        preferences.edit().putString("experience_profile",key).putString("resolution",mode.getWidth()+"x"+mode.getHeight())
            .putInt("max_fps",mode.getFps()).putString("h265","off").putBoolean("low_latency",plan.getLowLatency())
            .putBoolean("audio_auto_buffer",plan.getAutoBuffer()).putInt("audio_cushion_ms",plan.getCushionMs())
            .putInt("audio_adaptive_step",plan.getAdaptiveStep()).putBoolean("sync_client_volume",true).apply();
    }
    String name() {
        String value=preferences.getString("server_name","Buzin Cast");
        return ReceiverOptions.validName(value)?value:"Buzin Cast";
    }
    int port() { int value=preferences.getInt("server_port",7000); return value>0 && value<=65535?value:7000; }
    String resolution() {
        String value=LegacyMediaSettings.string(preferences.getAll(),"resolution","");
        if(LegacyMediaSettings.validResolution(value))return value;
        ReceiverOptions effective=options();return effective.width+"x"+effective.height;
    }
    void resolution(String value) {
        if(!LegacyMediaSettings.validResolution(value))throw new IllegalArgumentException("Invalid resolution");
        preferences.edit().putString("resolution",value).apply();
    }
    int maxFps() {return LegacyMediaSettings.maxFps(preferences.getAll());}
    void maxFps(int value) {
        if(value<1)throw new IllegalArgumentException("Invalid FPS");
        preferences.edit().putInt("max_fps",value).apply();
    }
    boolean audioAutoBuffer() {
        java.util.Map<String,?> values=preferences.getAll();
        return LegacyMediaSettings.bool(values,"audio_auto_buffer",LegacyMediaSettings.plan(values,capabilities).getAutoBuffer());
    }
    int audioCushion() {
        java.util.Map<String,?> values=preferences.getAll();
        return LegacyMediaSettings.bounded(values,"audio_cushion_ms",LegacyMediaSettings.plan(values,capabilities).getCushionMs(),1,1000);
    }
    void audioCushion(int value) {
        if(value<1 || value>1000)throw new IllegalArgumentException("Invalid audio cushion");
        preferences.edit().putInt("audio_cushion_ms",value).apply();
    }
    int audioAdaptiveStep() {
        java.util.Map<String,?> values=preferences.getAll();
        return LegacyMediaSettings.bounded(values,"audio_adaptive_step",LegacyMediaSettings.plan(values,capabilities).getAdaptiveStep(),0,LegacyProfiles.PERCENTILES.length-1);
    }
    void audioAdaptiveStep(int value) {
        if(value<0 || value>=LegacyProfiles.PERCENTILES.length)throw new IllegalArgumentException("Invalid adaptive step");
        preferences.edit().putInt("audio_adaptive_step",value).apply();
    }
    int outputBufferFrames() {
        return LegacyMediaSettings.bounded(preferences.getAll(),"oboe_buffer_frames",0,0,
            io.buzincast.fireos3probe.LegacyAudioOutputPolicy.MAX_REQUESTED_FRAMES);
    }
    void outputBufferFrames(int value) {
        if(!io.buzincast.fireos3probe.LegacyAudioOutputPolicy.validRequest(value))
            throw new IllegalArgumentException("Invalid hardware buffer");
        preferences.edit().putInt("oboe_buffer_frames",value).apply();
    }
    boolean lowLatency() {
        java.util.Map<String,?> settings=preferences.getAll();
        return LegacyMediaSettings.bool(settings,"low_latency",LegacyMediaSettings.plan(settings,capabilities).getLowLatency());
    }
    io.buzincast.fireos3probe.LegacyAudioDecoderPolicy audioDecoderPolicy() {return LegacyMediaSettings.audioDecoderPolicy(preferences.getAll());}
    io.buzincast.fireos3probe.LegacyVideoDecoderPolicy videoDecoderPolicy() {return LegacyMediaSettings.videoDecoderPolicy(preferences.getAll());}
    static final boolean HEVC_PREVIEW=BuildConfig.DEBUG && BuildConfig.HEVC_PREVIEW;
    String hevcMode() {return LegacyMediaSettings.hevcMode(preferences.getAll());}
    void hevcMode(String value) {
        if(!HEVC_PREVIEW || !ReceiverOptions.validHevcMode(value))throw new IllegalArgumentException("Invalid HEVC mode");
        preferences.edit().putString("h265",value).apply();
    }
    void operatingRate(String rate) {
        if(!io.buzincast.fireos3probe.LegacyVideoDecoderPolicy.validRate(rate))throw new IllegalArgumentException("Invalid decoder rate");
        preferences.edit().putString("operating_rate",rate).apply();
    }
    boolean syncClientVolume() {return LegacyMediaSettings.bool(preferences.getAll(),"sync_client_volume",true);}
    boolean alacEnabled() {return LegacyMediaSettings.bool(preferences.getAll(),"alac_enabled",false);}
    boolean aacEnabled() {return LegacyMediaSettings.bool(preferences.getAll(),"aac_enabled",true);}
    boolean advertiseVideo() {return LegacyMediaSettings.bool(preferences.getAll(),"advertise_video",true);}
    boolean advertiseMirroring() {return LegacyMediaSettings.bool(preferences.getAll(),"advertise_mirroring",true);}
    boolean advertiseAudio() {return LegacyMediaSettings.bool(preferences.getAll(),"advertise_audio",true);}
    boolean overscanned() {return LegacyMediaSettings.bool(preferences.getAll(),"overscanned",false);}
    int audioLatencyMs() {return LegacyMediaSettings.bounded(preferences.getAll(),"audio_latency_ms",-1,-1,1000);}
    void audioLatencyMs(int value) {
        if(value< -1 || value>1000)throw new IllegalArgumentException("Invalid audio delay");
        preferences.edit().putInt("audio_latency_ms",value).apply();
    }
    boolean autoFullscreen() {return preferences.getBoolean("auto_fullscreen",true);}
    String appearanceTheme() {
        String mode=LegacyMediaSettings.string(preferences.getAll(),"appearance_theme","dark");
        return validAppearanceTheme(mode)?mode:"dark";
    }
    void appearanceTheme(String mode) {
        if(!validAppearanceTheme(mode))throw new IllegalArgumentException("Invalid appearance theme");
        preferences.edit().putString("appearance_theme",mode).apply();
    }
    private static boolean validAppearanceTheme(String mode) {
        return "light".equals(mode) || "dark".equals(mode) || "system".equals(mode);
    }
    boolean autoStart() { return preferences.getBoolean("auto_start",true); }
    boolean background() {return preferences.getBoolean("run_in_background",true);}
    boolean fcast() {return preferences.getBoolean("fcast_enabled",false);}
    boolean dlna() {return preferences.getBoolean("dlna_enabled",false);}
    boolean castV2() {return preferences.getBoolean("castv2_enabled",false);}
    boolean approveConnections() {return preferences.getBoolean("approve_connections",false);}
    boolean usbOnly() {return preferences.getBoolean("usb_only",false);}
    boolean launchOnConnect() {return preferences.getBoolean("launch_on_connect",true);}
    boolean allowNewConnections() {return preferences.getBoolean("allow_new_conn",true);}
    boolean requirePin() {return preferences.getBoolean("require_pin",false);}
    boolean networkRecovery() {return preferences.getBoolean("network_recovery",true);}
    boolean bootAutoStart() {return preferences.getBoolean("boot_auto_start",false);}
    boolean serviceRequested() {return preferences.getBoolean("legacy_service_requested",false);}
    void serviceRequested(boolean value) {preferences.edit().putBoolean("legacy_service_requested",value).apply();}
    boolean keepScreenOn() { return preferences.getBoolean("keep_screen_on",true); }
    boolean advanced() { return preferences.getBoolean("developer_options",false); }
    boolean scheduledOutputBufferRelease() {return LegacyMediaSettings.bool(preferences.getAll(),"scheduled_output_buffer_release",false);}
    boolean idlePreview() {return LegacyMediaSettings.bool(preferences.getAll(),"idle_preview",false);}
    boolean debugEnabled() {return LegacyMediaSettings.bool(preferences.getAll(),"debug_enabled",false);}
    boolean benchmarkLog() {return LegacyMediaSettings.bool(preferences.getAll(),"benchmark_log",false);}
    int margin() {return LegacyMediaSettings.margin(preferences.getAll());}
    void margin(int value) {
        if(value<0 || value>10)throw new IllegalArgumentException("Invalid TV margin");
        preferences.edit().putInt("tv_margin",value).apply();
    }
    void name(String value) { new ReceiverOptions(value,port()); preferences.edit().putString("server_name",value).apply(); }
    void port(int value) { new ReceiverOptions(name(),value); preferences.edit().putInt("server_port",value).apply(); }
    void bool(String key,boolean value) { preferences.edit().putBoolean(key,value).apply(); }
    ReceiverOptions options() {
        return options(context.getResources().getConfiguration().orientation);
    }
    ReceiverOptions options(int orientation) {
        java.util.Map<String,?> values=preferences.getAll();
        LegacyDisplayPolicy.Panel panel=null;
        if(LegacyDisplayPolicy.symbolic(LegacyMediaSettings.string(values,"resolution",""))) {
            android.graphics.Point size=new android.graphics.Point();
            android.view.WindowManager windows=(android.view.WindowManager)context.getSystemService(Context.WINDOW_SERVICE);
            if(windows!=null)windows.getDefaultDisplay().getRealSize(size);
            if(size.x<16 || size.y<16) {
                android.util.DisplayMetrics metrics=context.getResources().getDisplayMetrics();size.x=metrics.widthPixels;size.y=metrics.heightPixels;
            }
            boolean portrait=orientation==android.content.res.Configuration.ORIENTATION_PORTRAIT ||
                orientation==android.content.res.Configuration.ORIENTATION_UNDEFINED && size.y>size.x;
            panel=new LegacyDisplayPolicy.Panel(size.x,size.y,portrait);
        }
        ReceiverOptions options=LegacyMediaSettings.options(values,capabilities,name(),port(),panel,displayProbe);
        return LegacyMediaSettings.applyHevc(options,values,HEVC_PREVIEW);
    }
    LegacyAirPlayIdentity identity() throws java.io.IOException {
        String saved=LegacyMediaSettings.string(preferences.getAll(),"fallback_mac_address",null);
        return LegacyAirPlayIdentity.resolve(context.getFilesDir(),saved,
            value->preferences.edit().putString("fallback_mac_address",value).apply());
    }
}
