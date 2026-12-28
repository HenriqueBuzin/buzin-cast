package io.buzincast.legacy;

import io.buzincast.core.DeviceCapabilities;
import io.buzincast.fireos3probe.ReceiverOptions;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class LegacyMediaSettingsTest {
    private final DeviceCapabilities aftm=LegacyProfiles.documentedLegacyDevice("Amazon","AFTM");
    private ReceiverOptions read(Map<String,?> settings) {
        return LegacyMediaSettings.options(Collections.unmodifiableMap(settings),aftm,"TV",7000);
    }
    @Test public void hevcIsPreviewOnlyAndReadingNeverRepairsOrOverwritesMigratedValues() {
        Map<String,Object> settings=new HashMap<>();
        assertEquals("off",LegacyMediaSettings.hevcMode(settings));
        for(Object raw:new Object[]{"on","auto","off","ON","invalid",true,0,null}) {
            settings.put("h265",raw);
            settings.put("advertise_mirroring",false);
            Map<String,Object> before=new HashMap<>(settings);
            ReceiverOptions base=read(settings);
            String expected="on".equals(raw)?"on":"auto".equals(raw)?"auto":"off";
            ReceiverOptions preview=LegacyMediaSettings.applyHevc(base,settings,true);
            assertEquals(expected,preview.hevcMode);
            assertFalse(preview.advertiseMirroring);
            assertEquals("off",LegacyMediaSettings.applyHevc(preview,settings,false).hevcMode);
            assertEquals(before,settings);
        }
    }
    @Test public void symbolicResolutionDoesNotResetOtherMigratedSettings() {
        Map<String,Object> settings=new HashMap<>();
        settings.put("experience_profile","Jogos");
        settings.put("low_latency",true);
        settings.put("max_fps",60);
        settings.put("audio_auto_buffer",false);
        settings.put("audio_cushion_ms",73);
        settings.put("audio_adaptive_step",4);
        settings.put("allow_new_conn",false);
        settings.put("require_pin",true);
        settings.put("usb_only",true);
        for(String resolution:new String[]{"auto","portrait","landscape","3840x2160","invalid"}) {
            settings.put("resolution",resolution);
            Map<String,Object> original=new HashMap<>(settings);
            ReceiverOptions result=read(settings);
            assertEquals(1280,result.width);assertEquals(720,result.height);assertEquals(60,result.fps);
            assertTrue(result.lowLatency);assertEquals(73,result.cushionMs);assertEquals(99,result.percentile);
            assertFalse(result.allowNewConnections);assertTrue(result.requirePin);assertTrue(result.usbOnly);
            assertEquals(original,settings);
        }
    }
    @Test public void missingResolutionPreservesIndependentAudioAndConnectionOptions() {
        Map<String,Object> settings=new HashMap<>();
        settings.put("audio_auto_buffer",false);settings.put("audio_cushion_ms",120);
        settings.put("audio_adaptive_step",0);settings.put("allow_new_conn",false);
        ReceiverOptions result=read(settings);
        assertEquals(1920,result.width);assertEquals(1080,result.height);assertEquals(30,result.fps);
        assertEquals(120,result.cushionMs);assertEquals(80,result.percentile);assertFalse(result.allowNewConnections);
        assertFalse(settings.containsKey("resolution"));assertFalse(result.usbOnly);
    }
    @Test public void supportedExplicitSizesAndRatesRespectAftmLimits() {
        Map<String,Object> settings=new HashMap<>();
        settings.put("resolution","1280x720");settings.put("max_fps",60);
        assertEquals(60,read(settings).fps);assertEquals(1280,read(settings).width);
        settings.put("max_fps",24);assertEquals(24,read(settings).fps);
        settings.put("resolution","1920x1080");settings.put("max_fps",Integer.MAX_VALUE);
        assertEquals(1920,read(settings).width);assertEquals(30,read(settings).fps);
    }
    @Test public void invalidDisplayValuesUseModernDefaultsWithoutChangingTheStoredProfile() {
        Map<String,Object> settings=new HashMap<>();
        settings.put("experience_profile","Jogos");
        settings.put("resolution","1280x720");
        assertEquals(30,read(settings).fps);
        assertEquals(2,LegacyMediaSettings.margin(settings));
        for(Object raw:new Object[]{Integer.MIN_VALUE,-1,"60",true,60L,null}) {
            settings.put("max_fps",raw);
            settings.put("tv_margin",raw);
            Map<String,Object> before=new HashMap<>(settings);
            assertEquals(30,LegacyMediaSettings.maxFps(settings));
            assertEquals(30,read(settings).fps);
            assertEquals(2,LegacyMediaSettings.margin(settings));
            assertEquals(before,settings);
        }
        settings.put("max_fps",0);
        settings.put("tv_margin",11);
        assertEquals(30,read(settings).fps);
        assertEquals(2,LegacyMediaSettings.margin(settings));
    }
    @Test public void validDisplayRequestsStayDistinctFromHardwareLimits() {
        Map<String,Object> settings=new HashMap<>();
        settings.put("resolution","1280x720");
        for(int margin:new int[]{0,5,10})for(int fps:new int[]{1,30,60,Integer.MAX_VALUE}) {
            settings.put("max_fps",fps);
            settings.put("tv_margin",margin);
            assertEquals(margin,LegacyMediaSettings.margin(settings));
            assertEquals(Math.min(fps,60),read(settings).fps);
            assertEquals(fps,LegacyMediaSettings.maxFps(settings));
        }
    }
    @Test public void corruptFieldsFallBackIndependently() {
        Map<String,Object> settings=new HashMap<>();
        settings.put("experience_profile","Cinema");settings.put("audio_auto_buffer",false);
        settings.put("audio_cushion_ms",-100);settings.put("audio_adaptive_step",999);
        settings.put("max_fps","bad");settings.put("resolution","99999x99999");
        ReceiverOptions result=read(settings);
        assertEquals(80,result.cushionMs);assertEquals(99,result.percentile);assertEquals(30,result.fps);
        assertTrue(result.allowNewConnections);assertFalse(result.requirePin);
    }
    @Test public void manualCushionCannotSilentlyTurnAdaptiveModeBackOn() {
        Map<String,Object> settings=new HashMap<>();
        settings.put("audio_auto_buffer",false);settings.put("audio_cushion_ms",0);
        assertEquals(40,read(settings).cushionMs);
        settings.put("audio_cushion_ms",1);assertEquals(1,read(settings).cushionMs);
        settings.put("audio_cushion_ms",1000);assertEquals(1000,read(settings).cushionMs);
    }
    @Test public void preservesModernHardwareOutputPreferencesAndValidatesRanges() {
        Map<String,Object> settings=new HashMap<>();
        assertEquals(0,read(settings).outputBufferFrames);
        settings.put("oboe_buffer_frames",8192);settings.put("low_latency",true);
        assertEquals(8192,read(settings).outputBufferFrames);assertTrue(read(settings).lowLatency);
        settings.put("oboe_buffer_frames",-1);assertEquals(0,read(settings).outputBufferFrames);
        settings.put("oboe_buffer_frames",8193);assertEquals(0,read(settings).outputBufferFrames);
        settings.put("oboe_buffer_frames","4096");assertEquals(0,read(settings).outputBufferFrames);
        assertEquals("4096",settings.get("oboe_buffer_frames"));
    }
    @Test public void advancedDecoderPrefsPreserveModernKeysAndUnavailableEffectiveMode() {
        Map<String,Object> settings=new HashMap<>();
        ReceiverOptions defaults=read(settings);
        assertTrue(defaults.videoDecoderPolicy.enforceSdr);
        assertTrue(defaults.videoDecoderPolicy.allowFrameDrop);
        assertEquals("auto",defaults.videoDecoderPolicy.operatingRate);
        assertTrue(defaults.audioDecoderPolicy.realtimePriority);
        for(boolean value:new boolean[]{false,true})for(String rate:new String[]{"auto","on","off"}) {
            settings.put("enforce_sdr",value);settings.put("allow-frame-drop",!value);
            settings.put("priority",value);settings.put("operating_rate",rate);
            Map<String,Object> before=new HashMap<>(settings);
            ReceiverOptions applied=read(settings);
            assertEquals(value,applied.videoDecoderPolicy.enforceSdr);
            assertEquals(!value,applied.videoDecoderPolicy.allowFrameDrop);
            assertEquals(value,applied.audioDecoderPolicy.realtimePriority);
            assertEquals(rate,applied.videoDecoderPolicy.operatingRate);
            assertTrue(applied.videoDecoderPolicy.hints(17,true).isEmpty());
            assertTrue(applied.videoDecoderPolicy.hints(22,true).isEmpty());
            assertFalse(applied.audioDecoderPolicy.supportsSystemDecoderPriority());
            assertEquals(before,settings);
        }
        settings.put("enforce_sdr",0);settings.put("allow-frame-drop","false");
        settings.put("priority","false");settings.put("operating_rate","unknown");
        ReceiverOptions corrupt=read(settings);
        assertTrue(corrupt.videoDecoderPolicy.enforceSdr);assertTrue(corrupt.videoDecoderPolicy.allowFrameDrop);
        assertTrue(corrupt.audioDecoderPolicy.realtimePriority);assertEquals("auto",corrupt.videoDecoderPolicy.operatingRate);
        assertEquals("unknown",settings.get("operating_rate"));
    }
    @Test public void softwareDecoderPreferencesMatchModernDefaultsWithoutChangingEffectiveBackend() {
        Map<String,Object> settings=new HashMap<>();
        assertTrue(read(settings).audioDecoderPolicy.forceSwAlac);
        assertFalse(read(settings).audioDecoderPolicy.forceSwAac);
        for(boolean alac:new boolean[]{false,true})for(boolean aac:new boolean[]{false,true}) {
            settings.put("force_sw_alac",alac);settings.put("force_sw_aac",aac);
            Map<String,Object> before=new HashMap<>(settings);
            io.buzincast.fireos3probe.LegacyAudioDecoderPolicy policy=read(settings).audioDecoderPolicy;
            assertEquals(alac,policy.requestedSoftware(2));assertEquals(aac,policy.requestedSoftware(4));
            assertEquals(aac,policy.requestedSoftware(8));
            for(int codec:new int[]{2,4,8})assertTrue(policy.effectiveSoftware(codec));
            assertFalse(policy.effectiveSoftware(1));assertEquals(before,settings);
        }
        settings.put("force_sw_alac","false");settings.put("force_sw_aac",1);
        assertTrue(read(settings).audioDecoderPolicy.forceSwAlac);
        assertFalse(read(settings).audioDecoderPolicy.forceSwAac);
        assertEquals("false",settings.get("force_sw_alac"));assertEquals(1,settings.get("force_sw_aac"));
    }
    @Test public void alignedFramePacingDefaultsOffAndPreservesStoredPreference() {
        Map<String,Object> settings=new HashMap<>();
        assertFalse(read(settings).scheduledOutputBufferRelease);
        settings.put("scheduled_output_buffer_release",true);
        assertTrue(read(settings).scheduledOutputBufferRelease);
        settings.put("scheduled_output_buffer_release",false);
        assertFalse(read(settings).scheduledOutputBufferRelease);
        settings.put("scheduled_output_buffer_release","true");
        assertFalse(read(settings).scheduledOutputBufferRelease);
        assertEquals("true",settings.get("scheduled_output_buffer_release"));
    }
    @Test public void validatesModernResolutionKeysWithoutPromisingUnsupportedHardware() {
        for(String value:new String[]{"auto","portrait","landscape","1280x720","3840x2160","99999x99999"})
            assertTrue(LegacyMediaSettings.validResolution(value));
        for(String value:new String[]{"0x720","1280x0","-1x720","100000x720","junk","1280x720x60"})
            assertFalse(LegacyMediaSettings.validResolution(value));
    }
    @Test public void advertisementOptionsAndLatencyUseModernPreferenceKeys() {
        Map<String,Object> settings=new HashMap<>();
        ReceiverOptions defaults=read(settings);
        assertTrue(defaults.advertiseVideo);assertTrue(defaults.advertiseMirroring);assertTrue(defaults.advertiseAudio);
        assertFalse(defaults.overscanned);assertEquals(-1,defaults.audioLatencyMs);
        settings.put("advertise_video",false);settings.put("advertise_mirroring",false);settings.put("advertise_audio",false);
        settings.put("overscanned",true);settings.put("audio_latency_ms",0);
        ReceiverOptions hidden=read(settings);
        assertFalse(hidden.advertiseVideo);assertFalse(hidden.advertiseMirroring);assertFalse(hidden.advertiseAudio);
        assertTrue(hidden.overscanned);assertEquals(0,hidden.audioLatencyMs);
        settings.put("audio_latency_ms",1000);assertEquals(1000,read(settings).audioLatencyMs);
        settings.put("audio_latency_ms",1001);assertEquals(-1,read(settings).audioLatencyMs);
        settings.put("audio_latency_ms",-2);assertEquals(-1,read(settings).audioLatencyMs);
        settings.put("advertise_audio","bad");assertTrue(read(settings).advertiseAudio);
        assertFalse(read(settings).advertiseVideo);
    }
    @Test public void codecOfferPreferencesUseModernDefaultsAndNeverRewriteStoredValues() {
        Map<String,Object> settings=new HashMap<>();
        assertFalse(read(settings).alacEnabled);assertTrue(read(settings).aacEnabled);
        settings.put("alac_enabled",true);settings.put("aac_enabled",false);
        assertTrue(read(settings).alacEnabled);assertFalse(read(settings).aacEnabled);
        settings.put("alac_enabled",false);settings.put("advertise_audio",true);
        assertFalse(read(settings).alacEnabled);assertFalse(read(settings).aacEnabled);assertTrue(read(settings).advertiseAudio);
        Map<String,Object> original=new HashMap<>(settings);
        read(settings);assertEquals(original,settings);
        settings.put("alac_enabled","wrong");settings.put("aac_enabled",4);
        assertFalse(read(settings).alacEnabled);assertTrue(read(settings).aacEnabled);
    }
    @Test public void symbolicDisplayPolicyPreservesAllOtherReceiverOptions() {
        Map<String,Object> settings=new HashMap<>();
        settings.put("resolution","auto");settings.put("max_fps",24);settings.put("audio_latency_ms",500);
        settings.put("advertise_audio",false);settings.put("audio_auto_buffer",false);settings.put("audio_cushion_ms",75);
        Map<String,Object> original=new HashMap<>(settings);
        ReceiverOptions portrait=LegacyMediaSettings.options(settings,aftm,"TV",7000,
            new LegacyDisplayPolicy.Panel(1280,720,true),(w,h,f)->true);
        assertEquals(720,portrait.width);assertEquals(1280,portrait.height);assertEquals(24,portrait.fps);
        assertEquals(500,portrait.audioLatencyMs);assertFalse(portrait.advertiseAudio);assertEquals(75,portrait.cushionMs);
        ReceiverOptions landscape=LegacyMediaSettings.options(settings,aftm,"TV",7000,
            new LegacyDisplayPolicy.Panel(1280,720,false),(w,h,f)->true);
        assertEquals(1280,landscape.width);assertEquals(720,landscape.height);assertEquals(24,landscape.fps);
        assertEquals(original,settings);
    }
    @Test public void unknownHardwareKeepsConservativeFallbackWithoutResettingStoredProfile() {
        Map<String,Object> settings=Collections.<String,Object>singletonMap("experience_profile","Jogos");
        ReceiverOptions result=LegacyMediaSettings.options(settings,
                LegacyProfiles.documentedLegacyDevice("Other","Unknown"),"TV",7000);
        assertEquals(1280,result.width);assertEquals(720,result.height);assertEquals(30,result.fps);
        assertEquals("Jogos",settings.get("experience_profile"));
    }
}
