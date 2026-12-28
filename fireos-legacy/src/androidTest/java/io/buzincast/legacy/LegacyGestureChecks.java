package io.buzincast.legacy;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.content.res.Configuration;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import android.widget.SeekBar;
import java.io.ByteArrayOutputStream;
import java.net.Socket;
import java.net.SocketException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Platform-only instrumentation: AndroidX's current runner cannot run on API17. */
public final class LegacyGestureChecks extends Instrumentation {
    private Activity activity;
    void activeActivity(Activity current) {activity=current;}
    private boolean controls,metadata,systemMedia,url,fcast,dlna,nativeUrl,recording,download,downloadWebm,approval,pin,castV2,https,relay,relayApp,hevcTransport,discovery,mediaSettings,advertisement,orientation;
    private String downloadCaseTimeout;
    @Override public void onCreate(Bundle arguments) {
        androidx.multidex.MultiDex.installInstrumentation(getContext(),getTargetContext());
        systemMedia=arguments!=null && "system".equals(arguments.getString("checks"));
        url=arguments!=null && "url".equals(arguments.getString("checks"));
        fcast=arguments!=null && "fcast".equals(arguments.getString("checks"));
        dlna=arguments!=null && "dlna".equals(arguments.getString("checks"));
        nativeUrl=arguments!=null && "native_url".equals(arguments.getString("checks"));
        recording=arguments!=null && "recording".equals(arguments.getString("checks"));
        download=arguments!=null && "download".equals(arguments.getString("checks"));
        downloadCaseTimeout=download?arguments.getString("download_case_timeout"):null;
        downloadWebm=arguments!=null && "download_webm".equals(arguments.getString("checks"));
        approval=arguments!=null && "approval".equals(arguments.getString("checks"));
        pin=arguments!=null && "pin".equals(arguments.getString("checks"));
        castV2=arguments!=null && "castv2".equals(arguments.getString("checks"));
        https=arguments!=null && "https".equals(arguments.getString("checks"));
        relay=arguments!=null && "relay".equals(arguments.getString("checks"));
        orientation=arguments!=null && "orientation".equals(arguments.getString("checks"));
        advertisement=arguments!=null && "advertisement".equals(arguments.getString("checks"));
        mediaSettings=arguments!=null && "media_settings".equals(arguments.getString("checks"));
        discovery=arguments!=null && "discovery".equals(arguments.getString("checks"));
        relayApp=arguments!=null && "relay_app".equals(arguments.getString("checks"));
        hevcTransport=arguments!=null && "hevc_transport".equals(arguments.getString("checks"));
        metadata=systemMedia || arguments!=null && "metadata".equals(arguments.getString("checks"));
        controls=metadata || arguments!=null && "controls".equals(arguments.getString("checks"));
        super.onCreate(arguments);start();
    }
    @Override public void onStart() {
        Bundle result=new Bundle();int status=Activity.RESULT_OK;
        try {
            if(controls) {
                activity=LegacyControlScenario.run(this,metadata,systemMedia);result.putString("status","pass");
                result.putString("controls","native_rtsp_mdns_http_touch_media_keys_and_sender_replacement");
                if(!metadata)result.putString("sender_scan","touch_dpad_cancel_sender_replacement");
                if(!metadata)result.putString("volume_sliders","receiver_dpad_sender_feedback_touch_and_cancel");
                if(!metadata)result.putString("sender_volume","rtsp_android_stream_gain_toggle_dacp_feedback_and_mute_restore");
                if(metadata)result.putString("track_progress","native_position_pause_resume_and_sender_reset");
                if(metadata)result.putString("track_placeholders","cover_before_tags_unknown_duration_and_hour_clock");
                if(metadata)result.putString("metadata","synthetic_native_worker_packets_artwork_progress_pause_ui_and_sender_cleanup");
                if(systemMedia) {
                    result.putString("system_media","platform_metadata_artwork_background_keys_and_cleanup");
                    result.putString("plain_audio","native_decode_focus_without_metadata_idle_permanent_loss_and_explicit_restart");
                    result.putString("mirror_modes","three_headless_native_packet_rtsp_teardown_metadata_and_focus_cycles");
                }
            } else {
            activity=startActivitySync(new Intent().setClassName(getTargetContext(),"io.buzincast.legacy.LegacyActivity")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_CLEAR_TASK));
            awaitReceiver(true);
            if(orientation) {
                checkAppearanceConfiguration();
                result.putString("appearance_configuration","manual_and_auto_focus_modal_deferred_night_mode_same_receiver");
                LegacyOrientationScenario.check(this,activity);
                result.putString("orientation","rtsp_display_modes_live_orientation_same_native_receiver_and_surface");
            } else if(advertisement) {
                result.putString("hevc_setting",LegacyAdvertisementScenario.check(this,activity));
                result.putString("advertisement","wire_dnssd_and_native_info_advertisement_restart_and_sender_settings");
            } else if(mediaSettings) {
                LegacyMediaSettingsScenario.check(this,activity);
                result.putString("hevc_preview",io.buzincast.fireos3probe.LegacyHevcDecodeScenario.check(this));
                result.putString("hevc_relay",io.buzincast.fireos3probe.LegacyHevcDecodeScenario.checkRelay(this));
                result.putString("hevc_native",io.buzincast.fireos3probe.LegacyHevcDecodeScenario.checkNative(this,activity));
                result.putString("media_settings","manual_resolution_fps_live_audio_buffer_and_preserved_surface_fullscreen_live_picture_fit_calibration_connected_idle_preview_real_stream_diagnostics_live_hardware_output_buffer_aligned_frame_pacing_effective_software_audio_api_gated_decoder_hints_focus_safe_calibration_local_hevc");
            } else if(discovery) {
                LegacyDiscoveryScenario.check(this,activity);
                result.putString("settings_permission","android.permission.DUMP");
                result.putString("wifi_optional","installed_manifest_and_absent_service");
                result.putString("discovery","usb_no_fallback_wire_listener_retirement_and_launch_policy");
            } else if(hevcTransport) {
                LegacyHevcTransportScenario.check(this,activity,result);
                result.putString("hevc_scenario","authenticated_relay_codec_switch_avc_recovery_mkv_local_playback");
            } else if(relayApp) {
                LegacyRelayAppScenario.check(this,activity);
                result.putString("relay_app","tools_service_avc_pcm_surface_focus_native_capture_and_takeover");
            } else if(relay) {
                LegacyRelayScenario.check(this,activity);
                result.putString("relay","shared_channel_native_gcm_independent_peer_both_directions_and_bounds");
            } else if(https) {
                LegacyHttpsScenario.check(this,activity);
                result.putString("https","public_media_export_photos_and_certificate_rejection");
            } else if(castV2) {
                LegacyCastScenario.check(this,activity);
                result.putString("castv2","shared_tls12_dns_proto_media_approval_and_identity_lifecycle");
            } else if(pin) {
                LegacyPinScenario.check(this,activity);
                result.putString("pin","native_srp_proofs_ui_txt_background_disabled_and_stop");
            } else if(approval) {
                LegacyApprovalScenario.check(this,activity);
                result.putString("approval","native_fcast_dlna_allow_deny_timeout_stop_background_and_protocol_grants");
            } else if(downloadWebm) {
                LegacyDownloadScenario.checkWebm(this,activity);
                result.putString("download_webm","vp8_vorbis_to_avc_aac_local_playback");
            } else if(download) {
                LegacyDownloadScenario.check(this,activity,downloadCaseTimeout);
                result.putString("download",BuildConfig.VIDEO_DOWNLOAD_ENABLED?"mp4_hls_dash_multiperiod_bframes_cancel_local_library":"restricted_disabled");
                if(BuildConfig.VIDEO_DOWNLOAD_ENABLED)result.putString("download_conversion","codec_buffers_cropped_avc_aac_cancel_restart");
                if(BuildConfig.VIDEO_DOWNLOAD_ENABLED)result.putString("download_pcm","native_filter_channel_masks_chunking_and_bounds");
                if(BuildConfig.VIDEO_DOWNLOAD_ENABLED)result.putString("download_priming","measured_delay_edits_tail_offsets_gaps_and_periods");
            } else if(recording) {
                LegacyRecordingScenario.check(this,activity);
                result.putString("recording_notification",BuildConfig.RECORDING_ENABLED?
                    "armed_recording_stop_and_stale_action_retirement":"restricted_disabled");
                result.putString("recording",BuildConfig.RECORDING_ENABLED?"native_h264_pcm_mkv_local_play_export_delete":"restricted_disabled");
                if(BuildConfig.RECORDING_ENABLED)result.putString("audio_handoff","live_native_track_retired_local_play_native_pcm_restored");
            } else if(nativeUrl) {
                LegacyNativeUrlScenario.check(this,activity);
                result.putString("native_url","native_http_play_info_rate_seek_stop_and_lifecycle");
                result.putString("native_fcup","reverse_upgrade_playlists_local_hls_playback_and_controls");
                result.putString("native_url_audio","active_track_parked_during_url_restored_on_stop");
                result.putString("video_controls","loading_audio_focus_remote_keys_taps_drag_timeout_and_wire_position");
                result.putString("video_scale","centered_fit_stretch_crop_original_pinch_reset_and_timeout");
            } else if(dlna) {
                LegacyDlnaScenario.check(this,activity);
                result.putString("dlna","shared_soap_playback_photos_and_lifecycle");
                result.putString("dlna_position","paused_fractional_seek_relative_and_absolute_soap_position");
                result.putString("photo_safety","shared_heap_limits_redirect_validation_memory_only_cancelled_bitmap_recycled");
            } else if(fcast) {
                LegacyFcastScenario.check(this,activity);
                result.putString("fcast","shared_transport_dns_txt_tcp_http_controls_and_lifecycle");
                result.putString("url_title","fcast_embedded_title_and_untitled_replacement");
                result.putString("url_seek","paused_drag_dpad_clock_cancel_and_replacement");
                result.putString("url_options","paused_speed_steps_presets_silence_and_replacement");
                result.putString("url_reveal","hidden_until_ok_after_each_fcast_play");
            } else if(url) {
                LegacyUrlScenario.check(this,activity);
                result.putString("url_service","native_handoff_http_controls_error_recovery_and_cleanup");
                result.putString("post_url_audio","native_decode_focus_after_url_shutdown_in_same_process");
                result.putString("native_output","same_receiver_rtsp_surface_gate_and_native_audio_takeover");
                result.putString("subtitles","content_import_srt_vtt_pause_caption_disable_and_bounds");
                result.putString("url_selector","paused_selection_focus_back_and_close");
                result.putString("url_initial","hidden_paused_and_media_pause_reveal");
            } else {checkGesture(false);checkGesture(true);result.putString("gestures","touch_and_dpad_across_receiver_restart");}
            result.putString("status","pass");
            }
        } catch(Throwable failure) {android.util.Log.e("LegacyGestureChecks","Scenario failed",failure);status=Activity.RESULT_CANCELED;result.putString("status","failed");result.putString("error",failure.toString());}
        finally {
            try {
                ui(()-> {
                    if(activity!=null)control("nav-overview").performClick();
                    command("stop");
                });
                if(activity!=null) {awaitReceiver(false);ui(()->activity.finish());}
            } catch(Throwable cleanup) {status=Activity.RESULT_CANCELED;result.putString("cleanup_error",cleanup.toString());}
        }
        finish(status,result);
    }
    private View control(String tag) {
        View found=activity.findViewById(android.R.id.content).findViewWithTag(tag);
        if(found==null)throw new AssertionError("Missing control: "+tag);
        return found;
    }
    private void awaitReceiver(boolean running) {
        long deadline=SystemClock.elapsedRealtime()+20000;
        while(SystemClock.elapsedRealtime()<deadline) {
            AtomicBoolean ready=new AtomicBoolean();
            ui(()-> {
                // Keep the settings page open: callbacks must not remove its nav.
                Button toggle=(Button)control("receiver-toggle");
                int label=activity.getResources().getIdentifier(running?"btn_stop":"btn_start","string",activity.getPackageName());
                TextView state=(TextView)control("receiver-status");
                int status=activity.getResources().getIdentifier(running?"buzin_ready":"buzin_stopped","string",activity.getPackageName());
                ready.set(toggle.isEnabled() && toggle.getText().toString().equals(activity.getString(label)) && state.getText().toString().equals(activity.getString(status)));
            });
            if(ready.get())return;
            SystemClock.sleep(10);
        }
        throw new AssertionError("Receiver did not settle: "+running);
    }
    private void command(String action) {
        getTargetContext().startService(new Intent().setClassName(getTargetContext(),"io.buzincast.legacy.LegacyReceiverService").setAction(action));
    }
    private void checkGesture(boolean keyboard) throws Exception {
        ui(()->control("nav-settings").performClick());waitForIdleSync();
        int[] location=new int[2];
        ui(()-> {View target=control("nav-overview");target.requestFocus();target.getLocationOnScreen(location);
            location[0]+=target.getWidth()/2;location[1]+=target.getHeight()/2;});
        try(Socket previous=new Socket("127.0.0.1",7000)) {
            previous.setSoTimeout(20000);options(previous);
            long down=SystemClock.uptimeMillis();
            if(keyboard)sendKeySync(new KeyEvent(down,down,KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_DPAD_CENTER,0));
            else pointer(down,MotionEvent.ACTION_DOWN,location);
            ui(()->command("restart"));
            // The old connection must close before the new listener answers.
            try {if(previous.getInputStream().read()!=-1)throw new AssertionError("Old receiver socket did not close");}
            catch(SocketException closed) { /* A reset also proves retirement. */ }
            long deadline=SystemClock.elapsedRealtime()+20000;boolean restarted=false;
            while(SystemClock.elapsedRealtime()<deadline) {
                try(Socket next=new Socket("127.0.0.1",7000)) {next.setSoTimeout(2000);options(next);restarted=true;break;}
                catch(java.io.IOException starting) {SystemClock.sleep(20);}
            }
            if(!restarted)throw new AssertionError("Receiver did not restart while the gesture was held");
            if(keyboard)sendKeySync(new KeyEvent(down,SystemClock.uptimeMillis(),KeyEvent.ACTION_UP,KeyEvent.KEYCODE_DPAD_CENTER,0));
            else pointer(down,MotionEvent.ACTION_UP,location);
            waitForIdleSync();
            ui(()-> {if(!control("nav-overview").isSelected())throw new AssertionError("Gesture was lost across receiver restart");});
        }
        awaitReceiver(true);
    }
    // Simulate precisely the Configuration callbacks delivered to an Activity
    // with uiMode in configChanges; keep Fire OS global settings unchanged.
    private void checkAppearanceConfiguration() throws Exception {
        LegacyActivity legacy=(LegacyActivity)activity;
        Configuration original=new Configuration(activity.getResources().getConfiguration());
        Configuration day=new Configuration(original),night=new Configuration(original);
        day.uiMode=(day.uiMode&~Configuration.UI_MODE_NIGHT_MASK)|Configuration.UI_MODE_NIGHT_NO;
        night.uiMode=(night.uiMode&~Configuration.UI_MODE_NIGHT_MASK)|Configuration.UI_MODE_NIGHT_YES;
        LegacyPreferences prefs=new LegacyPreferences(activity);String mode=prefs.appearanceTheme();
        try(Socket continuous=new Socket("127.0.0.1",7000)) {
            continuous.setSoTimeout(10000);options(continuous,1);
            ui(()-> {control("nav-settings").performClick();control("appearance-theme-dark").performClick();});
            waitForIdleSync();
            ui(()-> {
                View target=control("appearance-theme-dark");target.requestFocus();
                for(Configuration config:new Configuration[]{night,day}) {
                    legacy.onConfigurationChanged(config);
                    if(legacy.uiPalette()!=LegacyUi.DARK || control("appearance-theme-dark")!=target || !target.hasFocus() || !"dark".equals(prefs.appearanceTheme()))
                        throw new AssertionError("Night mode changed a manually selected theme or detached its focused control");
                }
                control("appearance-theme-system").performClick();
            });
            waitForIdleSync();options(continuous,2);
            ui(()-> {
                View target=control("appearance-theme-system");target.requestFocus();
                if(legacy.uiPalette()!=LegacyUi.LIGHT)throw new AssertionError("Automatic theme did not follow day mode");
                legacy.onConfigurationChanged(night);
                if(legacy.uiPalette()!=LegacyUi.DARK || !control("appearance-theme-system").hasFocus())
                    throw new AssertionError("Automatic night mode lost the focused settings choice");
                control("nav-overview").performClick();
            });
            waitForIdleSync();options(continuous,3);
            ui(()-> {
                View trigger=control("about");trigger.requestFocus();trigger.performClick();
                View close=legacy.getCurrentFocus();
                if(!(close instanceof Button) || !((Button)close).getText().toString().equals(activity.getString(R.string.buzin_close)))
                    throw new AssertionError("About did not focus Close");
                legacy.onConfigurationChanged(day);
                if(legacy.uiPalette()!=LegacyUi.DARK || control("about")!=trigger || legacy.getCurrentFocus()!=close)
                    throw new AssertionError("Night mode interrupted the open modal or detached its originating control");
                legacy.onBackPressed();
            });
            waitForIdleSync();
            ui(()-> {
                if(legacy.uiPalette()!=LegacyUi.LIGHT || !control("about").hasFocus())
                    throw new AssertionError("Deferred appearance did not apply with focus restored after modal dismissal");
            });
            options(continuous,4);
        } finally {
            ui(()-> {
                if(legacy.findViewById(R.id.legacy_modal_panel)!=null)legacy.onBackPressed();
                control("nav-settings").performClick();control("appearance-theme-"+mode).performClick();
                legacy.onConfigurationChanged(original);control("nav-overview").performClick();
            });
            waitForIdleSync();
        }
    }
    private void options(Socket socket) throws Exception {
        options(socket,1);
    }
    private void options(Socket socket,int sequence) throws Exception {
        socket.getOutputStream().write(("OPTIONS * RTSP/1.0\r\nCSeq: "+sequence+"\r\nContent-Length: 0\r\n\r\n").getBytes("US-ASCII"));
        ByteArrayOutputStream response=new ByteArrayOutputStream();int matched=0;byte[] ending={13,10,13,10};
        while(matched<4 && response.size()<16384) {
            int value=socket.getInputStream().read();if(value<0)throw new java.io.IOException("RTSP closed before reply");
            response.write(value);matched=value==ending[matched]?matched+1:value==13?1:0;
        }
        String header=response.toString("US-ASCII");
        if(matched!=4 || !header.startsWith("RTSP/1.0 200 OK\r\n") || !java.util.regex.Pattern.compile("(?im)^CSeq:[ \\t]*"+sequence+"\\r?$").matcher(header).find())
            throw new java.io.IOException("RTSP did not answer the expected OPTIONS sequence "+sequence);
    }
    // Both LegacySlider implementations used here have their own touch handler
    // and no listener. Observe the samples actually delivered by the emulator.
    static void dragToMiddle(Instrumentation runner,Activity activity,String tag,float from) {
        int[] start=new int[2],near=new int[2],center=new int[2];
        StringBuilder samples=new StringBuilder();
        AtomicReference<SeekBar> captured=new AtomicReference<>();
        ui(runner,()-> {
            SeekBar bar=activity.findViewById(android.R.id.content).findViewWithTag(tag);
            if(bar==null || !bar.isEnabled() || !bar.isShown() || !activity.hasWindowFocus())
                throw new AssertionError("Slider unavailable: "+tag);
            int width=bar.getWidth()-bar.getPaddingLeft()-bar.getPaddingRight();
            if(width<=0 || bar.getHeight()==0)throw new AssertionError("Missing slider bounds: "+tag);
            bar.getLocationOnScreen(center);
            center[0]+=bar.getPaddingLeft()+Math.round(width*.5f);
            center[1]+=bar.getHeight()/2;
            int direction=bar.getLayoutDirection()==View.LAYOUT_DIRECTION_RTL?-1:1;
            start[0]=center[0]+direction*Math.round(width*(from-.5f));
            near[0]=center[0]+direction;
            start[1]=near[1]=center[1];
            captured.set(bar);
            bar.setOnTouchListener((view,event)-> {
                if(event.getActionMasked()==MotionEvent.ACTION_MOVE) {
                    samples.append(" x=").append(event.getX()).append(" raw=").append(event.getRawX())
                        .append(" width=").append(view.getWidth()).append(" padding=")
                        .append(view.getPaddingLeft()).append('/').append(view.getPaddingRight());
                }
                return false;
            });
        });
        long down=SystemClock.uptimeMillis();
        try {
            pointer(runner,down,MotionEvent.ACTION_DOWN,start);
            // Decelerate to a single pixel for the last move. A single long jump
            // may be resampled past the endpoint before the finger is released.
            SystemClock.sleep(80);
            pointer(runner,down,MotionEvent.ACTION_MOVE,near);
            runner.waitForIdleSync();
            SystemClock.sleep(60);
            pointer(runner,down,MotionEvent.ACTION_MOVE,center);
            runner.waitForIdleSync();
            ui(runner,()-> {
                SeekBar bar=captured.get();
                if(!bar.isPressed() || !bar.isShown() || Math.round(100f*bar.getProgress()/bar.getMax())!=50)
                    throw new AssertionError(tag+" expected held midpoint, got "+bar.getProgress()+"/"+bar.getMax()
                        +", pressed="+bar.isPressed()+", injected x="+start[0]+"->"+near[0]+"->"+center[0]+", delivered"+samples);
            });
        } finally {
            try {pointer(runner,down,MotionEvent.ACTION_UP,center);}
            finally {ui(runner,()->captured.get().setOnTouchListener(null));}
        }
    }
    private void ui(Runnable action) {ui(this,action);}
    private static void ui(Instrumentation runner,Runnable action) {
        AtomicReference<Throwable> failure=new AtomicReference<>();
        runner.runOnMainSync(()-> {try {action.run();}catch(Throwable error) {failure.set(error);}});
        if(failure.get()!=null)throw new AssertionError(failure.get());
    }
    private void pointer(long down,int action,int[] point) {pointer(this,down,action,point);}
    private static void pointer(Instrumentation runner,long down,int action,int[] point) {
        MotionEvent event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,point[0],point[1],0);
        try {runner.sendPointerSync(event);}finally {event.recycle();}
    }
}
