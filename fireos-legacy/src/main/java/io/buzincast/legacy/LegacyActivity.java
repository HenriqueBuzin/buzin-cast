package io.buzincast.legacy;

import android.app.Activity;
import io.buzincast.fireos3probe.LegacyDacp;
import io.buzincast.fireos3probe.LegacyMedia;
import io.buzincast.fireos3probe.LegacyUrlPlayer;
import android.graphics.Bitmap;
import android.widget.ImageView;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.os.IBinder;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.InputType;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.TextureView;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayDeque;
import java.util.Calendar;
import java.util.Locale;
import io.buzincast.media.DisplayFit;
import static io.buzincast.legacy.LegacyUi.*;

/** Native TV frontend for the same API17 receiver exercised by the separate probe APK. */
public final class LegacyActivity extends Activity implements PaletteHost {
    private Palette colors=DARK;
    @Override public Palette uiPalette() {return colors;}
    private LegacyDacp.State controlState=LegacyDacp.inactive();
    private LinearLayout senderControls;
    private LegacyVolumeRow receiverVolume,senderVolume;
    private LegacyUrlPlayer.State urlState;
    private LinearLayout urlControls;
    private TextView urlTime,urlTitle;
    private final LegacyVideoTimeline timeline=new LegacyVideoTimeline();
    private LegacySlider urlSeek;
    private final LegacyVideoOverlay overlay=new LegacyVideoOverlay();
    private final LegacyVideoScale videoScale=new LegacyVideoScale();
    private final Runnable overlayTick=this::drawOverlay;
    private LegacyVideoTouch videoTouch;
    private TextView seekFeedback;
    private long dragStart=-1;
    private int revealKey=-1;
    private boolean controlTouch;
    private boolean showRemaining;
    private TextView urlCaption;
    private long subtitleRequest;
    private static final int SUBTITLE_FILE=6509;
    private Button urlToggle,urlRewind,urlForward,urlSpeed,urlScale;
    private SpeedPanel speedPanel;
    private Button captureToggle;
    private TextView captureStatus;
    private LinearLayout captureLibrary;
    private String captureFilesKey;
    private LegacyMirrorCapture.State captureSnapshot;
    private TextView relayStatus,relayDetails,relayAddress;
    private Button relayListen,relayConnect,relayStop;
    private Button urlDownload,downloadCancel;
    private TextView downloadStatus;
    private LinearLayout downloadLibrary;
    private String downloadFilesKey;
    private LegacyMedia.State mediaState=LegacyMedia.inactive();
    private LinearLayout mediaPanel,connectionSteps;
    private TextView trackTitle,trackArtist,trackAlbum,trackTime,trackDuration;
    private ProgressBar trackProgress;
    private ImageView trackArtwork;
    private View emptyArtwork;
    private Bitmap shownArtwork;
    private final Runnable mediaTick=()-> {
        if(this.foreground && this.service!=null) {mediaState=this.service.mediaState();refreshMediaUi();}
    };
    private LegacyPreferences prefs;
    private final LegacySettingChanges.Listener settingsListener=this::externalSetting;
    private FrameLayout root,pane,videoLayer,previewFrame;
    private LinearLayout previewPanel;
    private Button previewFullscreen;
    private TextView idleCover,debugVideo,debugPage;
    private final LegacyPresentation presentation=new LegacyPresentation();
    private LinearLayout shell,sidebar;
    private TextureView texture;
    private LegacyReceiverService service;
    private LegacyReceiverService.State receiverState;
    private TextureTarget textureTarget;
    private final Object serviceOwner=new Object();
    private boolean bound;
    private TextView receiverStatus,receiverLabel,diagnosticView;
    private Button receiverToggle;
    private boolean toggleFilled;
    private final ServiceConnection connection=new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName component,IBinder binder) {
            service=((LegacyReceiverService.LocalBinder)binder).service();startIfNeeded();
        }
        @Override public void onServiceDisconnected(ComponentName component) {
            service=null;presentation.reset();running=busy=video=false;receiverState=null;urlState=null;controlState=LegacyDacp.inactive();mediaState=LegacyMedia.inactive();shell.setVisibility(View.VISIBLE);refreshReceiverUi();refreshUrlUi();layoutVideo();updateAwake();
        }
    };
    private LegacyCalibrationView calibration;
    private final ArrayDeque<String> events=new ArrayDeque<>();
    private final ArrayDeque<Modal> modals=new ArrayDeque<>();
    private Modal approvalModal;
    private long approvalId;
    private Modal pinModal;
    private String displayedPin;
    private Locale displayLocale;
    private Configuration displayConfiguration;
    private String destination="overview", shownName, lastFocus="nav-overview";
    private boolean foreground,desired,running,busy,video,networkWaiting,audioSuppressed;
    private int videoWidth,videoHeight;
    private String error;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state); applyEmulatorLocale();
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN,WindowManager.LayoutParams.FLAG_FULLSCREEN);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN|WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
        displayConfiguration=new Configuration(getResources().getConfiguration());
        displayLocale=displayConfiguration.locale;
        prefs=new LegacyPreferences(this); shownName=prefs.name();
        colors=resolvePalette(prefs.appearanceTheme(),displayConfiguration.uiMode);
        desired=state==null?prefs.autoStart():state.getBoolean("desired");
        subtitleRequest=state==null?0:state.getLong("subtitle_request");
        showRemaining=state!=null && state.getBoolean("url_remaining");
        root=new FrameLayout(this);root.setBackgroundColor(colors.background);
        // Keep one attached TextureView for the entire Activity: entering and
        // leaving fullscreen only moves/resizes its root-level layer.
        videoLayer=new FrameLayout(this);videoLayer.setBackgroundColor(0xff000000);
        texture=new TextureView(this);texture.setTag("url-video-surface");
        // Fit, original size and pinch can leave part of the black layer uncovered.
        texture.setOpaque(false);videoLayer.addView(texture,new FrameLayout.LayoutParams(-1,-1));
        // Never expose a retained frame from a previous sender during the
        // connecting state. The original decoder Surface remains attached.
        idleCover=text(this,getString(R.string.waiting_for_playback),14,VIDEO_MUTED,false);
        idleCover.setTag("idle-preview-cover");idleCover.setBackgroundColor(0xff000000);
        idleCover.setGravity(Gravity.CENTER);idleCover.setVisibility(View.GONE);
        videoLayer.addView(idleCover,new FrameLayout.LayoutParams(-1,-1));
        debugVideo=diagnosticOverlay("debug-video");debugVideo.setTextSize(10);
        FrameLayout.LayoutParams debugPosition=new FrameLayout.LayoutParams(-2,-2,Gravity.TOP|Gravity.START);
        debugPosition.setMargins(dp(this,8),dp(this,8),dp(this,8),dp(this,8));
        videoLayer.addView(debugVideo,debugPosition);
        installVideoGestures();
        root.addView(videoLayer,new FrameLayout.LayoutParams(-1,-1));
        root.getViewTreeObserver().addOnGlobalLayoutListener(this::layoutVideo);
        root.getViewTreeObserver().addOnScrollChangedListener(this::layoutVideo);
        texture.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override public void onSurfaceTextureAvailable(SurfaceTexture surface,int width,int height) { textureTarget=new TextureTarget(surface);startIfNeeded();fitVideo(); }
            @Override public void onSurfaceTextureSizeChanged(SurfaceTexture surface,int width,int height) { fitVideo(); }
            @Override public void onSurfaceTextureUpdated(SurfaceTexture surface) {}
            @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
                if(service!=null)service.showSurface(serviceOwner,null);
                if(textureTarget!=null && textureTarget.texture==surface) {textureTarget.destroyView();textureTarget=null;}
                else surface.release();
                return false;
            }
        });
        setContentView(root);buildShell();
        LegacySettingChanges.register(settingsListener);
        bound=bindService(new Intent(this,LegacyReceiverService.class),connection,Context.BIND_AUTO_CREATE);
        if(state!=null && state.containsKey("calibration_margin"))calibrate(state.getInt("calibration_margin"));
    }
    @Override protected void onResume() {
        super.onResume();refreshAppearanceIfIdle();foreground=true;LegacyReceiverService.dispatch(this,LegacyReceiverService.OPEN);startIfNeeded();
    }
    @Override protected void onStop() {
        cancelVolumeGestures();
        videoTouch.cancel();revealKey=-1;controlTouch=false;
        if(urlSeek!=null)urlSeek.cancel();
        if(speedPanel!=null)speedPanel.modal.dismiss();
        timeline.cancel();
        foreground=false;if(approvalModal!=null)approvalModal.dismiss();if(pinModal!=null)pinModal.dismiss();root.removeCallbacks(mediaTick);if(service!=null)service.detach(serviceOwner);video=false;updateAwake();
        overlay.update(null,false,false,false,0);
        root.removeCallbacks(overlayTick);
        super.onStop();
    }
    @Override protected void onDestroy() {
        LegacySettingChanges.unregister(settingsListener);
        if(isFinishing() && service!=null)service.endSubtitlePicker();
        if(service!=null)service.detach(serviceOwner);
        if(bound) {unbindService(connection);bound=false;}
        service=null;super.onDestroy();
    }
    @Override protected void onSaveInstanceState(Bundle state) {
        state.putBoolean("desired",desired);
        state.putBoolean("url_remaining",showRemaining);
        state.putLong("subtitle_request",subtitleRequest);
        if(calibration!=null)state.putInt("calibration_margin",calibration.margin());
        super.onSaveInstanceState(state);
    }
    @Override public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        int changes=displayConfiguration.diff(config);displayConfiguration=new Configuration(config);
        // A night-mode notification is not a layout change. Rebuilding here
        // would detach the originating control while a modal is open, and
        // unnecessarily reset focus even in an explicitly selected theme.
        if((changes&~ActivityInfo.CONFIG_UI_MODE)==0) {
            refreshAppearanceIfIdle();fitVideo();refreshUrlUi();return;
        }
        if(!config.locale.equals(displayLocale)) {
            while(!modals.isEmpty())modals.peekLast().dismiss();
            finishCalibration(false);displayLocale=config.locale;
            idleCover.setText(getString(R.string.waiting_for_playback));
            videoTouch.setContentDescription(getString(R.string.legacy_video_controls));
        }
        if(modals.isEmpty() && calibration==null) {
            colors=resolvePalette(prefs.appearanceTheme(),config.uiMode);root.setBackgroundColor(colors.background);
        }
        rebuildShellPreservingFocus();fitVideo();refreshUrlUi();
    }
    // This frontend targets pre-API21 Fire Sticks and their hardware Back key.
    // AndroidX's current activity stack cannot be linked on API17.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Override public void onBackPressed() {
        if(calibration!=null) {finishCalibration(false);return;}
        if(!modals.isEmpty()) {modals.peekLast().dismiss();return;}
        if(urlState!=null && service!=null) {service.stopUrl();return;}
        if (video) {
            presentation.exit();video=false;shell.setVisibility(View.VISIBLE);
            refreshMediaUi();layoutVideo();updateAwake();
            View enter=shell.findViewWithTag("video-fullscreen");if(enter!=null && enter.isShown())enter.requestFocus();
            return;
        }
        if (!destination.equals("overview")) { destination="overview";render();return; }
        super.onBackPressed();
    }
    private void senderCommand(LegacyDacp.Command command) {
        if(service!=null && (controlState.ready || urlState!=null))service.control(command,()-> {
            if(foreground && !isFinishing())Toast.makeText(this,R.string.error_label,Toast.LENGTH_SHORT).show();
        });
    }
    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        LegacyCalibrationView active=calibration;
        if(active!=null && active.handleRemoteKey(event))return true;
        int key=event.getKeyCode();
        boolean horizontal=key==KeyEvent.KEYCODE_DPAD_LEFT || key==KeyEvent.KEYCODE_DPAD_RIGHT;
        if(horizontal && event.getAction()==KeyEvent.ACTION_UP)overlay.releaseKey();
        if(key==revealKey) {
            if(event.getAction()==KeyEvent.ACTION_UP) {revealKey=-1;return true;}
            if(event.getRepeatCount()!=0)return true;
            revealKey=-1;
        }
        if(videoInteractive() && event.getAction()==KeyEvent.ACTION_DOWN) {
            boolean hidden=!overlay.visible();
            boolean center=key==KeyEvent.KEYCODE_DPAD_CENTER || key==KeyEvent.KEYCODE_ENTER || key==KeyEvent.KEYCODE_NUMPAD_ENTER;
            boolean vertical=key==KeyEvent.KEYCODE_DPAD_UP || key==KeyEvent.KEYCODE_DPAD_DOWN;
            boolean playerKey=center || vertical || horizontal || LegacyMediaKeys.handles(key) || key==KeyEvent.KEYCODE_SPACE;
            if(playerKey)videoTouch.cancel();
            if(hidden && horizontal) {
                int direction=key==KeyEvent.KEYCODE_DPAD_LEFT?-1:1;
                if(overlay.press(direction,event.getRepeatCount()!=0))videoStep(direction,false);
                return true;
            }
            if(playerKey) {
                overlay.reveal(SystemClock.uptimeMillis());drawOverlay();
                if(key==KeyEvent.KEYCODE_SPACE || hidden && (center || vertical)) {
                    // Never pass the release of a wake-up key to the newly focused button.
                    revealKey=key;
                    if(key==KeyEvent.KEYCODE_SPACE && event.getRepeatCount()==0)toggleUrlPlayback();
                    return true;
                }
            }
        }
        return super.dispatchKeyEvent(event);
    }
    @Override public boolean onKeyDown(int key,KeyEvent event) {
        if(urlState!=null && key==KeyEvent.KEYCODE_MEDIA_STOP) {if(event.getRepeatCount()==0 && service!=null)service.stopUrl();return true;}
        if((controlState.ready || urlState!=null) && LegacyMediaKeys.handles(key)) {
            LegacyDacp.Command command=LegacyMediaKeys.command(key,true,event.getRepeatCount(),senderPlaying());
            if(command!=null)senderCommand(command);return true;
        }
        return super.onKeyDown(key,event);
    }
    @Override public boolean onKeyUp(int key,KeyEvent event) {
        if(urlState!=null && key==KeyEvent.KEYCODE_MEDIA_STOP)return true;
        if((controlState.ready || urlState!=null) && LegacyMediaKeys.handles(key)) {
            LegacyDacp.Command command=LegacyMediaKeys.command(key,false,event.getRepeatCount(),senderPlaying());
            if(command!=null)senderCommand(command);
            return true;
        }
        return super.onKeyUp(key,event);
    }
    private void startIfNeeded() {
        if(!foreground || service==null)return;
        service.attach(serviceOwner,state-> {
            // A platform media button can arrive through the service without a window KeyEvent.
            boolean mediaKey=receiverState!=null && state.urlKeyRevision!=receiverState.urlKeyRevision &&
                state.url!=null && urlState!=null && state.url.itemId==urlState.itemId;
            receiverState=state;desired=state.desired;running=state.running;busy=state.busy;shownName=state.name;
            networkWaiting=state.networkWaiting;audioSuppressed=state.audioSuppressed;
            if(controlState.ready && !controlState.sameSender(state.controls))cancelVolumeGestures();
            controlState=state.controls;
            mediaState=state.media;
            urlState=state.url;
            error=state.failure==null?null:getString(state.urlError?R.string.error_label:R.string.error_starting_server);
            events.clear();events.addAll(state.events);
            video=presentation.update(state.video,state.url!=null,state.pin!=null,prefs.autoFullscreen());
            videoWidth=state.width;videoHeight=state.height;
            shell.setVisibility(video?View.GONE:View.VISIBLE);refreshReceiverUi();refreshUrlUi();refreshCaptureUi();refreshDownloadUi();refreshRelayUi();layoutVideo();fitVideo();updateAwake();
            if(mediaKey && videoInteractive()) {
                videoTouch.cancel();
                overlay.reveal(SystemClock.uptimeMillis());drawOverlay();
            }
            refreshApproval(state.approval);
            if(state.approval==null || state.pin==null)refreshPin(state.pin);
        });
        if(textureTarget!=null)service.showSurface(serviceOwner,textureTarget);
        service.endSubtitlePicker();
    }
    private void toggleReceiver() {
        if(busy && !desired)return;
        desired=!desired;busy=true;refreshReceiverUi();
        LegacyReceiverService.dispatch(this,desired?LegacyReceiverService.START:LegacyReceiverService.STOP);
    }
    private void refreshApproval(io.github.jqssun.airplay.media.ConnectionApproval.Request request) {
        if(request!=null && approvalModal!=null && approvalId==request.getId())return;
        if(approvalModal!=null) {
            Modal previous=approvalModal;approvalModal=null;previous.onDismiss=null;previous.dismiss();
        }
        if(request==null || !foreground)return;
        approvalId=request.getId();Modal modal=dialog();approvalModal=modal;
        LinearLayout body=dialogBody(modal,-2);
        addSpaced(body,text(this,getString(R.string.connection_approval_title),22,colors.text,true),-2);
        addSpaced(body,text(this,request.getProtocol()+" · "+request.getPeer(),18,colors.text,false),-2);
        addSpaced(body,text(this,getString(R.string.connection_approval_help),14,colors.muted,false),-2);
        Button allow=button(this,R.string.btn_allow,false,()->answerApproval(modal,request.getId(),true));allow.setTag("approval-allow");addSpaced(body,allow,-2);
        Button decline=button(this,R.string.connection_decline,false,()->answerApproval(modal,request.getId(),false));decline.setTag("approval-decline");addSpaced(body,decline,-2);
        modal.onDismiss=()-> {
            if(approvalModal!=modal)return;approvalModal=null;
            if(service!=null)service.answerApproval(request.getId(),false);
        };
        show(modal);decline.requestFocus();
    }
    private void refreshPin(String code) {
        if(code!=null && pinModal!=null && code.equals(displayedPin))return;
        if(pinModal!=null) {Modal previous=pinModal;pinModal=null;previous.onDismiss=null;previous.dismiss();}
        if(code==null || !foreground)return;
        displayedPin=code;Modal modal=dialog();pinModal=modal;LinearLayout body=dialogBody(modal,-2);
        addSpaced(body,text(this,getString(R.string.dialog_pin_title),22,colors.text,true),-2);
        TextView digits=text(this,code,48,colors.text,true);digits.setTag("pin-code");digits.setGravity(Gravity.CENTER);addSpaced(body,digits,-2);
        Button close=button(this,R.string.btn_ok,true,modal::dismiss);close.setTag("pin-close");addSpaced(body,close,-2);
        modal.onDismiss=()-> {if(pinModal==modal) {pinModal=null;if(service!=null)service.dismissPin();}};
        show(modal);close.requestFocus();
    }
    private void answerApproval(Modal modal,long id,boolean allow) {
        if(approvalModal!=modal)return;
        approvalModal=null;modal.onDismiss=null;modal.dismiss();
        if(service!=null)service.answerApproval(id,allow);
    }
    private void externalSetting(String key,boolean restart) {
        if(isFinishing())return;
        if("server_name".equals(key))shownName=prefs.name();
        // Keep transient sender controls intact when a live setting changes.
        if("settings".equals(destination) || "developer_options".equals(key))render();
        else refreshReceiverUi();
        fitVideo();layoutVideo();updateAwake();
    }
    private void restart() {
        shownName=prefs.name();render();LegacyReceiverService.dispatch(this,LegacyReceiverService.RESTART);
    }
    private String statusLabel() {
        if(networkWaiting)return getString(R.string.network_waiting);
        return error!=null?error:getString(busy?R.string.waiting_for_connection:running?R.string.buzin_ready:R.string.buzin_stopped);
    }
    private void styleReceiverStatus(TextView status) {
        boolean failed=error!=null&&!networkWaiting,ready=running&&!busy&&!networkWaiting&&!failed;
        int color=failed?colors.error:ready?colors.accent:colors.muted;
        if(status.getBackground()!=null&&status.getCurrentTextColor()==color)return;
        status.setTextColor(color);
        status.setBackground(shape(this,failed?colors.errorPanel:ready?colors.accentPanel:colors.card,
            failed?colors.errorOutline:ready?colors.accent:colors.outline,1,18));
    }
    private boolean senderPlaying() {return (urlState==null?controlState.playing:urlState.playing) && !audioSuppressed;}
    private boolean videoInteractive() {
        return foreground && service!=null && video && urlState!=null && urlState.phase==LegacyUrlPlayer.Phase.READY &&
            modals.isEmpty() && calibration==null;
    }
    private void toggleUrlPlayback() {
        if(videoInteractive())service.toggleUrl(serviceOwner,urlState,!senderPlaying());
    }
    private int scaleLabel() {
        switch(videoScale.mode()) {
            case STRETCH:return R.string.scale_stretch;
            case CROP:return R.string.scale_crop;
            case HUNDRED_PERCENT:return R.string.scale_hundred_percent;
            default:return R.string.scale_best_fit;
        }
    }
    private void nextVideoScale() {
        if(!videoInteractive())return;
        videoTouch.cancel();
        long now=SystemClock.uptimeMillis();
        videoScale.next(now);overlay.reveal(now);
        urlScale.setText(scaleLabel());fitVideo();drawOverlay();
    }
    private void videoStep(int direction,boolean tap) {
        if(!videoInteractive() || !timeline.enabled())return;
        long now=SystemClock.uptimeMillis();
        long position=timeline.step(direction,SystemClock.elapsedRealtime());
        if(position>=0)scrub(position);
        overlay.seek(direction,tap,timeline.shown(),now);
        drawOverlay();
    }
    private void installVideoGestures() {
        videoTouch=new LegacyVideoTouch(this,new LegacyVideoTouch.Sink() {
            @Override public void toggle() {
                if(!videoInteractive())return;
                overlay.toggle(SystemClock.uptimeMillis());drawOverlay();
            }
            @Override public void doubleTap(int direction) {
                if(!videoInteractive() || urlState.durationMs<=0)return;
                if(direction==0)toggleUrlPlayback();else videoStep(direction,true);
            }
            @Override public void drag(float dx) {
                if(!videoInteractive() || !timeline.enabled())return;
                if(dragStart<0)dragStart=timeline.shown();
                long position=timeline.drag(dragStart,dx);
                if(position<0)return;
                scrub(position);
                overlay.drag(dragStart,position,SystemClock.uptimeMillis());drawOverlay();
            }
            @Override public void finishDrag(boolean committed) {
                if(dragStart<0)return;
                dragStart=-1;
                if(committed)timeline.release(SystemClock.elapsedRealtime());
                else {timeline.cancel();overlay.clearFeedback();}
                drawUrlTime();drawOverlay();
            }
            @Override public void zoom(float factor) {
                if(!videoInteractive())return;
                videoScale.zoom(factor,urlState.durationMs);
                if(videoScale.zooming()) {overlay.clearFeedback();fitVideo();drawOverlay();}
            }
            @Override public void finishZoom() {videoScale.finishZoom();drawOverlay();}
        });
        videoTouch.setTag("url-video-touch");
        videoTouch.setContentDescription(getString(R.string.legacy_video_controls));
        videoTouch.setVisibility(View.GONE);
        videoLayer.addView(videoTouch,new FrameLayout.LayoutParams(-1,-1));
        seekFeedback=text(this,"",20,VIDEO_WHITE,true);seekFeedback.setTag("url-seek-feedback");
        seekFeedback.setBackground(shape(this,0xd9252525,DARK.accent,1,16));
        seekFeedback.setPadding(dp(this,20),dp(this,12),dp(this,20),dp(this,12));
        seekFeedback.setVisibility(View.GONE);
        videoLayer.addView(seekFeedback,new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER));
    }
    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        int action=event.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN && videoInteractive() && overlay.visible()) {
            Rect bounds=new Rect();
            controlTouch=urlControls.getGlobalVisibleRect(bounds) && bounds.contains((int)event.getRawX(),(int)event.getRawY());
            if(controlTouch) {videoTouch.cancel();overlay.touch(true,SystemClock.uptimeMillis());drawOverlay();}
        }
        boolean handled=super.dispatchTouchEvent(event);
        if(controlTouch && (action==MotionEvent.ACTION_CANCEL || action==MotionEvent.ACTION_UP)) {
            controlTouch=false;overlay.touch(false,SystemClock.uptimeMillis());drawOverlay();
        }
        return handled;
    }
    private void captionMargin() {
        FrameLayout.LayoutParams params=(FrameLayout.LayoutParams)urlCaption.getLayoutParams();
        int margin=urlControls.getVisibility()==View.VISIBLE?urlControls.getHeight()+dp(this,28):dp(this,32);
        if(params.bottomMargin!=margin) {params.bottomMargin=margin;urlCaption.setLayoutParams(params);}
    }
    private void drawOverlay() {
        if(urlControls==null)return;
        root.removeCallbacks(overlayTick);
        long now=SystemClock.uptimeMillis();
        boolean picture=urlState!=null && video && urlState.phase==LegacyUrlPlayer.Phase.READY;
        boolean busy=!modals.isEmpty() || videoTouch.dragging() || videoScale.zooming() || urlSeek.dragging ||
            urlDownload!=null && service!=null && service.downloads().busy();
        overlay.update(urlState==null?null:urlState.itemId,picture,picture && urlState.playing,busy,now);
        boolean wasVisible=urlControls.getVisibility()==View.VISIBLE;
        boolean visible=overlay.visible();
        videoTouch.setVisibility(picture?View.VISIBLE:View.GONE);
        videoTouch.setFocusableInTouchMode(!visible && picture);
        videoTouch.setFocusable(!visible && picture);
        urlControls.setVisibility(visible?View.VISIBLE:View.GONE);
        captionMargin();
        if(modals.isEmpty() && calibration==null) {
            if(visible && !wasVisible) {
                if(urlToggle.isEnabled())urlToggle.requestFocus();else urlControls.findViewWithTag("url-stop").requestFocus();
            } else if(!visible && picture && !videoTouch.hasFocus())videoTouch.requestFocus();
        }
        long scaleDeadline=videoScale.deadline(now);
        boolean feedback=picture && (overlay.feedback() || scaleDeadline!=0 || videoScale.zooming()) && modals.isEmpty();
        if(feedback && videoScale.zooming())seekFeedback.setText(videoScale.percent()+"%");
        else if(feedback && !overlay.feedback())seekFeedback.setText(scaleLabel());
        else if(feedback) {
            long seconds=overlay.offset()/1000;
            String label="\u202a"+(seconds>0?"+":"")+seconds+" s · "+LegacyVideoTimeline.clock(overlay.target())+"\u202c";
            if(!label.contentEquals(seekFeedback.getText()))seekFeedback.setText(label);
        }
        seekFeedback.setVisibility(feedback?View.VISIBLE:View.GONE);
        long deadline=overlay.nextDeadline();
        if(scaleDeadline!=0 && (deadline==0 || scaleDeadline<deadline))deadline=scaleDeadline;
        if(deadline!=0 && foreground)root.postDelayed(overlayTick,Math.max(1,deadline-now));
    }
    private void drawUrlTime() {
        String time=timeline.time(showRemaining);
        if(!time.contentEquals(urlTime.getText()))urlTime.setText(time);
        int level=timeline.progress();
        if(level!=urlSeek.getProgress())urlSeek.setProgress(level);
    }
    private void scrub(long target) {
        if(target<0)return;
        if(foreground && service!=null && modals.isEmpty())service.scrubUrl(serviceOwner,urlState,target);
        else timeline.cancel();
        drawUrlTime();
    }
    private void syncUrlTime() {
        LegacyUrlPlayer.State item=urlState;
        boolean reset=item==null?timeline.update(null,0,0,false,0):
            timeline.update(item.itemId,item.durationMs,item.positionMs,item.seekable,android.os.SystemClock.elapsedRealtime());
        if(reset) {urlSeek.cancel();videoTouch.cancel();}
        if(item!=null && !timeline.enabled() && urlSeek.hasFocus())urlToggle.requestFocus();
        urlSeek.setEnabled(timeline.enabled());
        urlSeek.setAlpha(timeline.enabled()?1f:.55f);
        urlTime.setEnabled(item!=null && item.durationMs>0);
        drawUrlTime();
    }
    private void refreshUrlUi() {
        if(urlControls==null) {
            urlControls=column(this);urlControls.setTag("url-controls");urlControls.setClickable(true);
            urlControls.setPadding(dp(this,16),dp(this,8),dp(this,16),dp(this,8));urlControls.setBackgroundColor(0xee252525);
            LinearLayout summary=new LinearLayout(this);summary.setGravity(Gravity.CENTER_VERTICAL);urlControls.addView(summary);
            urlTime=text(this,"",13,VIDEO_WHITE,false);urlTime.setTag("url-time");focus(urlTime,false,DARK);
            urlTime.setPadding(dp(this,12),0,dp(this,12),0);urlTime.setGravity(Gravity.CENTER);
            urlTime.setOnClickListener(view->{showRemaining=!showRemaining;drawUrlTime();});
            summary.addView(urlTime,new LinearLayout.LayoutParams(-2,dp(this,44)));
            urlTitle=text(this,"",13,VIDEO_WHITE,true);urlTitle.setTag("url-title");
            urlTitle.setSingleLine();urlTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams titleSize=new LinearLayout.LayoutParams(0,-2,1);
            titleSize.setMarginStart(dp(this,16));summary.addView(urlTitle,titleSize);
            urlScale=button(this,R.string.scale_best_fit,false,this::nextVideoScale,DARK);
            urlScale.setTag("url-scale");urlScale.setSingleLine();urlScale.setEllipsize(android.text.TextUtils.TruncateAt.END);
            summary.addView(urlScale,new LinearLayout.LayoutParams(-2,dp(this,44)));
            urlSeek=new LegacySlider(this,LegacyVideoTimeline.MAX,DARK) {
                @Override void change(float fraction) {scrub(timeline.move(fraction));}
                @Override void step(int direction) {scrub(timeline.step(direction,android.os.SystemClock.elapsedRealtime()));}
                @Override void finished(boolean committed) {
                    if(committed)timeline.release(android.os.SystemClock.elapsedRealtime());else timeline.cancel();
                    drawUrlTime();
                }
                @Override CharSequence label() {return urlTime.getText();}
            };
            urlSeek.setTag("url-seek");urlSeek.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
            urlControls.addView(urlSeek,new LinearLayout.LayoutParams(-1,dp(this,44)));
            LinearLayout buttons=new LinearLayout(this);urlControls.addView(buttons);
            urlRewind=button(this,R.string.cd_rewind,false,()->senderCommand(LegacyDacp.Command.REWIND),DARK);urlRewind.setTag("url-rewind");
            urlToggle=button(this,R.string.cd_play_pause,false,()->senderCommand(senderPlaying()?LegacyDacp.Command.PAUSE:LegacyDacp.Command.PLAY),DARK);urlToggle.setTag("url-toggle");
            urlForward=button(this,R.string.cd_fast_forward,false,()->senderCommand(LegacyDacp.Command.FAST_FORWARD),DARK);urlForward.setTag("url-forward");
            urlSpeed=button(this,R.string.select_playback_speed,false,this::urlSpeedDialog,DARK);urlSpeed.setTag("url-speed");
            Button subtitles=button(this,R.string.subtitle_external,false,this::subtitleDialog,DARK);subtitles.setText("CC");subtitles.setTag("url-subtitles");subtitles.setContentDescription(getString(R.string.subtitle_external));
            Button stop=button(this,R.string.btn_stop,false,()-> {if(service!=null)service.stopUrl();},DARK);stop.setTag("url-stop");
            for(Button button:new Button[]{urlRewind,urlToggle,urlForward,urlSpeed,subtitles,stop})buttons.addView(button,new LinearLayout.LayoutParams(0,dp(this,48),1));
            if(BuildConfig.VIDEO_DOWNLOAD_ENABLED) {
                urlDownload=button(this,R.string.cd_download,false,()-> {
                    if(service==null)return;
                    if(service.downloads().busy())service.downloads().cancel();else service.download();refreshUrlUi();
                },DARK);urlDownload.setTag("url-download");buttons.addView(urlDownload,new LinearLayout.LayoutParams(0,dp(this,48),1));
            }
            FrameLayout.LayoutParams params=new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM);params.setMargins(dp(this,24),0,dp(this,24),dp(this,16));root.addView(urlControls,params);
            urlControls.setVisibility(View.GONE);
            urlCaption=text(this,"",22,VIDEO_WHITE,true);urlCaption.setTag("url-caption");urlCaption.setGravity(Gravity.CENTER);
            urlCaption.setPadding(dp(this,12),dp(this,8),dp(this,12),dp(this,8));urlCaption.setBackground(shape(this,0xbf000000,0,0,8));
            FrameLayout.LayoutParams captionParams=new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM);captionParams.setMargins(dp(this,48),0,dp(this,48),dp(this,180));root.addView(urlCaption,captionParams);
            urlControls.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->captionMargin());
            urlCaption.setVisibility(View.GONE);
        }
        videoScale.update(urlState==null?null:urlState.itemId);
        syncUrlTime();
        if(speedPanel!=null)speedPanel.sync();
        if(urlState==null) {
            urlTitle.setText("");urlTitle.setVisibility(View.GONE);
            urlCaption.setText("");urlCaption.setVisibility(View.GONE);
            if(urlControls.hasFocus() || videoTouch.hasFocus()) {View nav=shell.findViewWithTag("nav-overview");if(nav!=null)nav.requestFocus();}
            drawOverlay();return;
        }
        if(!urlState.title.contentEquals(urlTitle.getText()))urlTitle.setText(urlState.title);
        urlTitle.setVisibility(urlState.title.isEmpty()?View.GONE:View.VISIBLE);
        urlCaption.setText(urlState.caption);urlCaption.setVisibility(urlState.caption.isEmpty()?View.GONE:View.VISIBLE);
        urlControls.findViewWithTag("url-subtitles").setSelected(urlState.externalSubtitle);
        urlRewind.setText(R.string.cd_rewind);urlForward.setText(R.string.cd_fast_forward);
        ((Button)urlControls.findViewWithTag("url-stop")).setText(R.string.btn_stop);
        urlToggle.setText(senderPlaying()?"Ⅱ":"▶");urlToggle.setContentDescription(getString(R.string.cd_play_pause));
        urlSpeed.setText(String.format(Locale.getDefault(),"%.2f×",urlState.speed));urlSpeed.setContentDescription(getString(R.string.select_playback_speed));
        boolean ready=urlState.phase==LegacyUrlPlayer.Phase.READY;
        urlScale.setVisibility(ready && video?View.VISIBLE:View.GONE);
        String mode=getString(scaleLabel());
        if(!mode.contentEquals(urlScale.getText()))urlScale.setText(mode);
        if(urlDownload!=null && service!=null) {
            boolean downloading=service.downloads().busy();io.buzincast.fireos3probe.LegacyUrlDownload.State progress=service.downloads().state();
            urlDownload.setEnabled(downloading || ready && service.canDownload());
            urlDownload.setText(downloading?progress!=null && progress.progress>=0?progress.progress+"%":"■":"↓");
            urlDownload.setContentDescription(getString(downloading?R.string.cd_cancel_download:R.string.cd_download));
        }
        urlSpeed.setEnabled(ready);urlToggle.setEnabled(ready);urlRewind.setEnabled(urlState.seekable);urlForward.setEnabled(urlState.seekable);
        drawOverlay();
    }
    private void subtitleDialog() {
        if(service==null || urlState==null)return;
        Modal modal=dialog();LinearLayout outer=dialogBody(modal,Math.min(dp(this,400),Math.round(getResources().getDisplayMetrics().heightPixels*.85f)));
        addSpaced(outer,text(this,getString(R.string.subtitle_external),20,colors.text,true),-2);
        addSpaced(outer,text(this,getString(R.string.subtitle_picker_help),14,colors.muted,false),-2);
        Button choose=button(this,R.string.subtitle_choose_file,false,()-> {
            if(service==null)return;subtitleRequest=service.subtitleSession();
            service.beginSubtitlePicker(subtitleRequest);
            // ACTION_OPEN_DOCUMENT starts at API19. GET_CONTENT keeps the same
            // local-provider workflow available on the original API17 Stick.
            try {startActivityForResult(new Intent(Intent.ACTION_GET_CONTENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE),SUBTITLE_FILE);modal.dismiss();}
            catch(ActivityNotFoundException unavailable) {subtitleRequest=0;service.endSubtitlePicker();Toast.makeText(this,R.string.subtitle_picker_unavailable,Toast.LENGTH_LONG).show();}
        });choose.setTag("subtitle-choose");addSpaced(outer,choose,48);
        Button disable=button(this,R.string.subtitle_disable,false,()-> {if(service!=null)service.subtitle(null,service.subtitleSession());modal.dismiss();});disable.setTag("subtitle-disable");addSpaced(outer,disable,48);
        outer.addView(button(this,R.string.buzin_close,true,modal::dismiss));show(modal);choose.requestFocus();
    }
    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if(request==SUBTITLE_FILE && result==RESULT_OK && data!=null && data.getData()!=null && service!=null)service.subtitle(data.getData(),subtitleRequest);
        if(request==SUBTITLE_FILE)subtitleRequest=0;
    }
    private void urlSpeedDialog() {
        if(!foreground || service==null || urlState==null || urlState.phase!=LegacyUrlPlayer.Phase.READY || !modals.isEmpty())return;
        speedPanel=new SpeedPanel(urlState);
        speedPanel.open();
    }
    private final class SpeedPanel {
        final LegacyUrlPlayer.State owner;
        final Modal modal=dialog();
        final LegacyVideoSpeed speed=new LegacyVideoSpeed();
        final float[] rates=LegacyVideoSpeed.presets();
        final Button[] choices=new Button[rates.length];
        final Context context=LegacyActivity.this;
        final TextView value=text(context,"",20,colors.accent,true);
        final CheckBox silence=new CheckBox(context);
        final LegacySlider slider=new LegacySlider(context,LegacyVideoSpeed.RANGE) {
            @Override void step(int direction) {if(active() && speed.step(direction,now()))applyRate();}
            @Override void change(float fraction) {if(active() && speed.slide(fraction,now()))applyRate();}
            @Override void finished(boolean committed) {}
            @Override CharSequence label() {return value.getText();}
        };
        SpeedPanel(LegacyUrlPlayer.State owner) {this.owner=owner;}
        long now() {return android.os.SystemClock.elapsedRealtime();}
        boolean active() {return foreground && service!=null && !modal.dismissed && modals.peekLast()==modal;}
        void applyRate() {
            draw();
            service.localSpeed(serviceOwner,owner,speed.rate());
        }
        void select(float rate) {if(active() && speed.select(rate,now()))applyRate();}
        void sync() {
            if(urlState==null || urlState.itemId!=owner.itemId || urlState.phase!=LegacyUrlPlayer.Phase.READY) {
                modal.dismiss();return;
            }
            speed.update(urlState.speed,urlState.skipSilence,now());
            draw();
        }
        void draw() {
            String label=String.format(Locale.getDefault(),"%.2f×",speed.rate());
            if(!label.contentEquals(value.getText()))value.setText(label);
            if(slider.getProgress()!=speed.progress())slider.setProgress(speed.progress());
            silence.setChecked(speed.skip());
            for(int i=0;i<rates.length;i++)choices[i].setSelected(rates[i]==speed.rate());
        }
        Button stepButton(int direction) {
            Button step=button(context,R.string.select_playback_speed,false,()->slider.step(direction));
            step.setText(direction>0?"+":"−");step.setTextSize(20);
            step.setContentDescription(getString(R.string.select_playback_speed)+" "+step.getText());
            step.setTag(direction>0?"url-speed-increase":"url-speed-decrease");
            return step;
        }
        void open() {
            LinearLayout body=dialogBody(modal,Math.min(dp(context,460),Math.round(getResources().getDisplayMetrics().heightPixels*.9f)));
            addSpaced(body,text(context,getString(R.string.select_playback_speed),20,colors.text,true),-2);
            ScrollView scroll=new ScrollView(context);LinearLayout content=column(context);
            scroll.addView(content);body.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
            LinearLayout steps=new LinearLayout(context);
            steps.addView(stepButton(-1),dp(context,76),-1);
            value.setGravity(Gravity.CENTER);steps.addView(value,new LinearLayout.LayoutParams(0,-1,1));
            steps.addView(stepButton(1),dp(context,76),-1);addSpaced(content,steps,48);
            LinearLayout bar=new LinearLayout(context);
            slider.setContentDescription(getString(R.string.select_playback_speed));slider.setTag("url-speed-slider");
            bar.addView(slider,new LinearLayout.LayoutParams(0,-1,1));
            Button reset=button(context,R.string.cd_reset_speed,false,()->select(1));reset.setTag("url-speed-reset");
            bar.addView(reset,new LinearLayout.LayoutParams(0,-1,.55f));addSpaced(content,bar,48);
            View initial=slider;
            for(int start=0;start<rates.length;start+=6) {
                LinearLayout row=new LinearLayout(context);
                for(int i=start;i<rates.length && i<start+6;i++) {
                    float rate=rates[i];
                    Button choice=button(context,R.string.select_playback_speed,false,()->select(rate));
                    choice.setPadding(0,0,0,0);choice.setText(String.format(Locale.getDefault(),"%.2f×",rate));
                    choice.setTag("url-speed-"+rate);choices[i]=choice;
                    if(rate==owner.speed)initial=choice;
                    LinearLayout.LayoutParams cell=new LinearLayout.LayoutParams(0,-1,1);
                    cell.setMargins(dp(context,2),0,dp(context,2),0);row.addView(choice,cell);
                }
                addSpaced(content,row,48);
            }
            silence.setTag("url-skip-silence");silence.setText(R.string.skip_silence);
            silence.setTextColor(colors.text);focus(silence,false);
            silence.setOnClickListener(v-> {
                if(!active())return;
                speed.skip(silence.isChecked(),now());
                service.skipSilence(serviceOwner,owner,speed.skip());
            });
            addSpaced(content,silence,48);
            Button close=button(context,R.string.buzin_close,true,modal::dismiss);close.setTag("url-speed-close");
            body.addView(close);
            modal.onDismiss=()-> {if(speedPanel==this)speedPanel=null;};
            modal.show();sync();initial.requestFocus();
        }
    }
    private TextView hevcSettingTitle;
    private String hevcSettingLabel() {
        String requested=decoderRateLabel(prefs.hevcMode());
        String label=receiverState!=null && running && !busy?
            effectiveLabel(requested,getString(receiverState.hevcEnabled?R.string.chip_on:R.string.chip_off)):requested;
        return getString(R.string.setting_h265)+" · "+label;
    }
    // Runtime callbacks must not replace controls between ACTION_DOWN and UP.
    private void refreshReceiverUi() {
        if(hevcSettingTitle!=null)hevcSettingTitle.setText(hevcSettingLabel());
        refreshMediaUi();
        if(senderControls!=null) {
            if(!controlState.ready && senderControls.hasFocus()) {View nav=shell.findViewWithTag("nav-overview");if(nav!=null)nav.requestFocus();}
            senderControls.setVisibility(controlState.ready?View.VISIBLE:View.GONE);
            Button toggle=senderControls.findViewWithTag("sender-1");if(toggle!=null)toggle.setText(senderPlaying()?"Ⅱ":"▶");
        }
        refreshVolumeUi();
        if(receiverStatus!=null) {receiverStatus.setText(statusLabel());styleReceiverStatus(receiverStatus);}
        if(receiverLabel!=null)receiverLabel.setText(shownName);
        if(receiverToggle!=null) {
            receiverToggle.setText(desired?R.string.btn_stop:R.string.btn_start);receiverToggle.setEnabled(!busy || desired);
            if(toggleFilled!=!desired) {toggleFilled=!desired;focus(receiverToggle,toggleFilled);receiverToggle.setTextColor(toggleFilled?colors.onAccent:colors.text);}
        }
        if(diagnosticView!=null)diagnosticView.setText(diagnosticText(true));
    }
    private static String clock(long millis) {return io.leancast.domain.cast.OsdFormatter.INSTANCE.formatClock(millis);}
    private void cancelVolumeGestures() {
        if(receiverVolume!=null)receiverVolume.cancelGesture();
        if(senderVolume!=null)senderVolume.cancelGesture();
    }
    private void refreshVolumeUi() {
        if(receiverVolume==null || senderVolume==null)return;
        boolean visible=foreground && service!=null && receiverState!=null && receiverState.connections>0 &&
            !receiverState.alternatePlayback && !presentation.mirroring() && (audioPresentation() || controlState.ready);
        if(!visible && (receiverVolume.hasFocus() || senderVolume.hasFocus())) {
            View nav=shell.findViewWithTag("nav-overview");
            if(nav!=null)nav.requestFocus();
        } else if(visible && !controlState.ready && senderVolume.hasFocus()) {
            View bar=receiverVolume.findViewWithTag("volume-receiver");
            if(bar!=null)bar.requestFocus();
        }
        receiverVolume.setVisibility(visible?View.VISIBLE:View.GONE);
        senderVolume.setVisibility(visible?View.VISIBLE:View.GONE);
        receiverVolume.update(visible?receiverState.receiverLevel:0,visible);
        senderVolume.update(visible?receiverState.senderLevel:0,visible && controlState.ready);
    }
    private LegacyVolumeRow volumeRow(boolean sender) {
        return new LegacyVolumeRow(this,sender,new LegacyVolumeRow.Sink() {
            private void change(float level,int direction) {
                if(foreground && service!=null && (!sender || controlState.ready))
                    service.adjustVolume(controlState,sender,level,direction);
            }
            public void set(float level) {change(level,0);}
            public void step(int direction) {change(0,direction);}
        });
    }
    private boolean audioPresentation() {
        return mediaState.active || receiverState!=null && receiverState.connections>0 && receiverState.audioActive && !receiverState.alternatePlayback;
    }
    private boolean idleScreenPreview() {
        return receiverState!=null && receiverState.connections>0 && presentation.idlePreview(prefs.idlePreview(),running,
            receiverState.connections,audioPresentation(),receiverState.alternatePlayback,
            receiverState.pin!=null || receiverState.approval!=null);
    }
    private TextView diagnosticOverlay(String tag) {
        TextView overlay=text(this,"",12,VIDEO_WHITE,false);overlay.setTag(tag);
        overlay.setPadding(dp(this,8),dp(this,6),dp(this,8),dp(this,6));
        overlay.setBackground(shape(this,0xb0000000,0,0,8));
        overlay.setVisibility(View.GONE);return overlay;
    }
    private void refreshDiagnosticsUi(boolean inVideo) {
        LegacyDiagnostics sample=receiverState==null?null:receiverState.diagnostics;
        boolean enabled=prefs.debugEnabled() && sample!=null && sample.visible();
        if(debugVideo!=null) {
            debugVideo.setVisibility(enabled && inVideo?View.VISIBLE:View.GONE);
            if(enabled && inVideo) {
                String message=sample.text(this);
                if(!message.contentEquals(debugVideo.getText()))debugVideo.setText(message);
            }
        }
        if(debugPage!=null) {
            debugPage.setVisibility(enabled && !inVideo?View.VISIBLE:View.GONE);
            if(enabled && !inVideo) {
                String message=sample.text(this);
                if(!message.contentEquals(debugPage.getText()))debugPage.setText(message);
            }
        }
    }
    private void refreshMediaUi() {
        if(root!=null)root.removeCallbacks(mediaTick);
        if(mediaPanel==null)return;
        boolean mirror=presentation.mirroring(),idle=idleScreenPreview(),audio=audioPresentation();
        if(previewPanel!=null)previewPanel.setVisibility(mirror || idle?View.VISIBLE:View.GONE);
        if(previewFullscreen!=null) {
            if(!mirror && previewFullscreen.hasFocus()) {View nav=shell.findViewWithTag("nav-overview");if(nav!=null)nav.requestFocus();}
            previewFullscreen.setVisibility(mirror?View.VISIBLE:View.GONE);
        }
        mediaPanel.setVisibility(!mirror && audio?View.VISIBLE:View.GONE);
        connectionSteps.setVisibility(!mirror && !idle && !audio?View.VISIBLE:View.GONE);
        trackTitle.setText(mediaState.track.title.isEmpty()?getString(audio?R.string.unknown_track:R.string.waiting_for_playback):mediaState.track.title);
        trackArtist.setText(mediaState.track.artist);trackAlbum.setText(mediaState.track.album);
        trackArtist.setVisibility(mediaState.track.artist.isEmpty()?View.GONE:View.VISIBLE);
        trackAlbum.setVisibility(mediaState.track.album.isEmpty()?View.GONE:View.VISIBLE);
        trackArtwork.setContentDescription(mediaState.artwork==null?null:getString(R.string.cd_cover_art));
        trackTime.setText("\u202a"+clock(mediaState.positionMs)+"\u202c");
        trackDuration.setText("\u202a"+(audio && mediaState.durationMs<=0?"--:--":clock(mediaState.durationMs))+"\u202c");
        double elapsed=mediaState.durationMs>0?(double)mediaState.positionMs/mediaState.durationMs:0;
        trackProgress.setProgress((int)Math.round(trackProgress.getMax()*Math.min(1,Math.max(0,elapsed))));
        emptyArtwork.setVisibility(mediaState.artwork==null?View.VISIBLE:View.GONE);
        if(shownArtwork!=mediaState.artwork) {
            shownArtwork=mediaState.artwork;
            if(shownArtwork==null)trackArtwork.setImageDrawable(null);else trackArtwork.setImageBitmap(shownArtwork);
        }
        if(foreground && mediaState.active && mediaState.playing && mediaState.durationMs>0)root.postDelayed(mediaTick,500);
    }
    private void updateAwake() {
        if (calibration!=null || (foreground && receiverState!=null && receiverState.video && prefs.keepScreenOn())) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }
    @android.annotation.SuppressLint("RtlHardcoded")
    private void layoutVideo() {
        if(videoLayer==null || root==null || shell==null)return;
        int width=-1,height=-1,left=0,top=0;
        boolean idle=!video && idleScreenPreview();
        if(!video) {
            Rect visible=new Rect();
            // An overlay preview is only visible when its entire reserved area
            // is on screen. Avoid covering other scroll content on API17.
            if(previewFrame==null || !(presentation.mirroring() || idle) || !previewFrame.isShown() ||
                    !previewFrame.getGlobalVisibleRect(visible) || visible.width()!=previewFrame.getWidth() ||
                    visible.height()!=previewFrame.getHeight() || visible.isEmpty()) {
                idleCover.setVisibility(View.GONE);refreshDiagnosticsUi(false);videoAboveShell(false);return;
            }
            int[] slot=new int[2],window=new int[2];
            previewFrame.getLocationInWindow(slot);root.getLocationInWindow(window);
            left=slot[0]-window[0];top=slot[1]-window[1];
            width=previewFrame.getWidth();height=previewFrame.getHeight();
        }
        FrameLayout.LayoutParams params=(FrameLayout.LayoutParams)videoLayer.getLayoutParams();
        if(params.width!=width || params.height!=height || params.leftMargin!=left || params.topMargin!=top) {
            FrameLayout.LayoutParams next=new FrameLayout.LayoutParams(width,height,Gravity.TOP|Gravity.LEFT);
            next.leftMargin=left;next.topMargin=top;videoLayer.setLayoutParams(next);
        }
        idleCover.setVisibility(idle?View.VISIBLE:View.GONE);refreshDiagnosticsUi(true);
        videoAboveShell(true);fitVideo();
    }
    private void videoAboveShell(boolean above) {
        if((root.indexOfChild(videoLayer)>root.indexOfChild(shell))==above)return;
        // Keep the original surface alive, including when it is covered by the
        // settings page. API17 bringToFront changes drawing order, not parents.
        if(above)videoLayer.bringToFront();else shell.bringToFront();
        if(urlControls!=null)urlControls.bringToFront();
        if(urlCaption!=null)urlCaption.bringToFront();
        if(calibration!=null)calibration.bringToFront();
        for(Modal modal:modals)modal.layer.bringToFront();
        root.requestLayout();root.invalidate();
    }
    private void enterFullscreen() {
        if(!presentation.enter())return;
        video=true;shell.setVisibility(View.GONE);layoutVideo();updateAwake();
    }
    private void fitVideo() {
        int w=texture.getWidth(),h=texture.getHeight();if(w==0||h==0||videoWidth==0||videoHeight==0)return;
        RectF destination;
        if(urlState!=null) {
            LegacyVideoScale.Frame frame=videoScale.frame(w,h,videoWidth,videoHeight);
            if(frame==null)return;
            destination=new RectF(frame.x,frame.y,frame.x+frame.width,frame.y+frame.height);
        } else {
            DisplayFit.Viewport viewport=DisplayFit.INSTANCE.viewport(w,h,videoWidth,videoHeight,prefs.margin());
            destination=new RectF(viewport.getX(),viewport.getY(),viewport.getX()+viewport.getWidth(),viewport.getY()+viewport.getHeight());
        }
        Matrix fit=new Matrix();fit.setRectToRect(new RectF(0,0,w,h),destination,Matrix.ScaleToFit.FILL);
        texture.setTransform(fit);
    }
    private void record(String value) { if(events.size()==100)events.removeFirst();events.addLast(value); }

    private void buildShell() {
        if(shell!=null)root.removeView(shell);
        shell=new LinearLayout(this);shell.setOrientation(LinearLayout.HORIZONTAL);
        sidebar=column(this);sidebar.setPadding(dp(this,12),dp(this,20),dp(this,12),dp(this,12));sidebar.setBackgroundColor(colors.sidebar);
        shell.addView(sidebar,new LinearLayout.LayoutParams(dp(this,172),-1));
        pane=new FrameLayout(this);pane.setBackground(new GradientDrawableCompat());shell.addView(pane,new LinearLayout.LayoutParams(0,-1,1));
        root.addView(shell,0,new FrameLayout.LayoutParams(-1,-1));
        if(!modals.isEmpty() || calibration!=null)shell.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        render();shell.setVisibility(video?View.GONE:View.VISIBLE);layoutVideo();
    }
    // Selecting a different appearance is presentation-only: keep the same
    // Activity, attached texture, receiver connection and settings destination.
    private void selectAppearance(String mode) {
        prefs.appearanceTheme(mode);
        String target="appearance-theme-"+mode;lastFocus=target;
        if(!refreshAppearanceIfIdle())render();
        View selection=shell.findViewWithTag(target);if(selection!=null)selection.requestFocus();
        lastFocus=target;
    }
    private boolean refreshAppearanceIfIdle() {
        if(prefs==null || !modals.isEmpty() || calibration!=null)return false;
        Palette next=resolvePalette(prefs.appearanceTheme(),displayConfiguration.uiMode);
        if(colors==next)return false;
        colors=next;root.setBackgroundColor(colors.background);rebuildShellPreservingFocus();
        return true;
    }
    private void rebuildShellPreservingFocus() {
        // Capture the tag before removing the old view tree. A surviving
        // control (e.g. a video overlay or modal editor) keeps its own focus.
        View focused=getCurrentFocus(),shellFocus=shell==null?null:shell.findFocus();
        if(shellFocus!=null && shellFocus.getTag() instanceof String)lastFocus=(String)shellFocus.getTag();
        String previousFocus=lastFocus;
        buildShell();lastFocus=previousFocus;
        if(focused!=null && focused.isShown() && focused.isEnabled())focused.requestFocus();
        else if(modals.isEmpty() && calibration==null && shell.isShown()) {
            View selection=shell.findViewWithTag(previousFocus);if(selection!=null && selection.isEnabled())selection.requestFocus();
        }
    }
    private void render() {
        if(pane==null)return;
        captureToggle=null;captureStatus=null;captureLibrary=null;captureFilesKey=null;captureSnapshot=null;
        relayStatus=relayDetails=relayAddress=null;relayListen=relayConnect=relayStop=null;
        downloadStatus=null;downloadLibrary=null;downloadCancel=null;downloadFilesKey=null;
        receiverStatus=receiverLabel=diagnosticView=hevcSettingTitle=null;receiverToggle=null;
        cancelVolumeGestures();receiverVolume=senderVolume=null;senderControls=null;
        root.removeCallbacks(mediaTick);mediaPanel=connectionSteps=previewPanel=null;previewFullscreen=null;previewFrame=null;debugPage=null;shownArtwork=null;
        View previous=getCurrentFocus();if(previous!=null && previous.getTag() instanceof String)lastFocus=(String)previous.getTag();
        sidebar.removeAllViews();
        nav("overview",R.string.tab_overview);nav("tools",R.string.tab_tools);nav("settings",R.string.tab_settings);
        if(prefs.advanced())nav("logs",R.string.tab_logs);
        else if(destination.equals("logs"))destination="settings";
        pane.removeAllViews();
        if(destination.equals("overview"))overview();
        else if(destination.equals("settings"))settings();
        else if(destination.equals("tools"))tools();
        else diagnostics(false);
        if(calibration!=null)calibration.focusSave();
        else if(modals.isEmpty()) {
            View focused=shell.findViewWithTag(lastFocus);if(focused!=null && focused.isEnabled())focused.requestFocus();
        }
        layoutVideo();
    }
    private void nav(String key,int label) {
        Button button=button(this,label,false,()-> {destination=key;render();});button.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        button.setTag("nav-"+key);
        button.setSelected(destination.equals(key));addSpaced(sidebar,button,54);
    }
    private LinearLayout page(int title) {
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);
        LinearLayout body=column(this);body.setPadding(dp(this,28),dp(this,24),dp(this,28),dp(this,20));scroll.addView(body);
        pane.addView(scroll,new FrameLayout.LayoutParams(-1,-1));if(title!=0)addSpaced(body,text(this,getString(title),22,colors.text,true),-2);return body;
    }
    private void overview() {
        LinearLayout page=page(0);
        LinearLayout header=new LinearLayout(this);header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(new BrandMark(this),new LinearLayout.LayoutParams(dp(this,40),dp(this,40)));
        TextView appName=text(this,getString(R.string.app_name),20,colors.text,true);LinearLayout.LayoutParams appSize=new LinearLayout.LayoutParams(-2,-2);appSize.setMarginStart(dp(this,12));header.addView(appName,appSize);
        TextView status=text(this,statusLabel(),12,colors.muted,true);receiverStatus=status;status.setTag("receiver-status");
        styleReceiverStatus(status);
        status.setGravity(Gravity.CENTER);status.setIncludeFontPadding(false);status.setMinHeight(dp(this,36));
        status.setPadding(dp(this,16),dp(this,8),dp(this,16),dp(this,8));
        FrameLayout statusHolder=new FrameLayout(this);
        statusHolder.addView(status,new FrameLayout.LayoutParams(-2,-2,Gravity.END|Gravity.CENTER_VERTICAL));
        LinearLayout.LayoutParams statusSize=new LinearLayout.LayoutParams(0,-2,1);statusSize.setMarginStart(dp(this,14));header.addView(statusHolder,statusSize);addSpaced(page,header,-2);
        LinearLayout columns=new LinearLayout(this);columns.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout identity=column(this),steps=column(this);identity.setPaddingRelative(0,0,dp(this,24),0);steps.setPadding(dp(this,20),dp(this,18),dp(this,20),dp(this,18));
        FrameLayout right=new FrameLayout(this);
        columns.addView(identity,new LinearLayout.LayoutParams(0,-2,1.1f));columns.addView(right,new LinearLayout.LayoutParams(0,-2,1));
        right.addView(steps,new FrameLayout.LayoutParams(-1,-2));connectionSteps=steps;
        addSpaced(identity,text(this,getString(R.string.buzin_hero),32,colors.text,true),-2);
        addSpaced(identity,text(this,getString(R.string.buzin_hero_detail),14,colors.muted,false),-2);
        LinearLayout name=column(this);name.setBackground(shape(this,colors.accentPanel,colors.accent,1,18));name.setPadding(dp(this,18),dp(this,16),dp(this,18),dp(this,16));
        name.addView(text(this,getString(R.string.buzin_receiver_label),11,colors.accent,true));receiverLabel=text(this,shownName,24,colors.text,true);
        receiverLabel.setPadding(0,dp(this,3),0,dp(this,3));name.addView(receiverLabel);name.addView(text(this,getString(R.string.buzin_rename_hint),12,colors.muted,false));addSpaced(identity,name,-2);
        LinearLayout actions=new LinearLayout(this);
        Button toggle=button(this,desired?R.string.btn_stop:R.string.btn_start,!desired,this::toggleReceiver);toggle.setEnabled(!busy || desired);
        receiverToggle=toggle;toggleFilled=!desired;
        toggle.setTag("receiver-toggle");
        actions.addView(toggle,new LinearLayout.LayoutParams(-2,dp(this,46)));
        Button about=button(this,R.string.buzin_about,false,this::about);about.setTag("about");LinearLayout.LayoutParams a=new LinearLayout.LayoutParams(-2,dp(this,46));a.leftMargin=dp(this,10);actions.addView(about,a);identity.addView(actions);
        steps.setBackground(shape(this,colors.surface,colors.outline,1,22));addSpaced(steps,text(this,getString(R.string.buzin_connect_heading),18,colors.text,true),-2);
        int[] lines={R.string.buzin_step_wifi,R.string.buzin_step_mirror,R.string.buzin_step_choose};
        for(int i=0;i<lines.length;i++) {
            String number=String.format(Locale.getDefault(),"%02d  ",i+1);
            SpannableString step=new SpannableString(number+getString(lines[i]));
            step.setSpan(new ForegroundColorSpan(colors.accent),0,number.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            step.setSpan(new StyleSpan(android.graphics.Typeface.BOLD),0,number.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            TextView item=text(this,step,13,colors.muted,false);item.setPadding(dp(this,12),dp(this,7),dp(this,12),dp(this,7));
            item.setBackground(shape(this,colors.card,0,0,10));addSpaced(steps,item,-2);
        }
        mediaPanel=column(this);mediaPanel.setTag("now-playing");mediaPanel.setPadding(dp(this,20),dp(this,18),dp(this,20),dp(this,18));
        mediaPanel.setBackground(shape(this,colors.surface,colors.outline,1,22));
        FrameLayout cover=new FrameLayout(this);trackArtwork=new ImageView(this);trackArtwork.setScaleType(ImageView.ScaleType.FIT_CENTER);
        trackArtwork.setTag("track-artwork");cover.addView(trackArtwork,new FrameLayout.LayoutParams(-1,-1));
        emptyArtwork=new BrandMark(this);cover.addView(emptyArtwork,new FrameLayout.LayoutParams(-1,-1));
        mediaPanel.addView(cover,new LinearLayout.LayoutParams(dp(this,112),dp(this,112)));
        trackTitle=text(this,"",20,colors.text,true);trackTitle.setMaxLines(2);trackTitle.setTag("track-title");addSpaced(mediaPanel,trackTitle,-2);
        trackArtist=text(this,"",14,colors.accent,false);trackArtist.setMaxLines(1);trackArtist.setTag("track-artist");mediaPanel.addView(trackArtist);
        trackAlbum=text(this,"",13,colors.muted,false);trackAlbum.setMaxLines(1);trackAlbum.setTag("track-album");mediaPanel.addView(trackAlbum);
        // DACP reports elapsed time and supports held scans, but no absolute seek.
        LinearLayout timeline=new LinearLayout(this);timeline.setGravity(Gravity.CENTER_VERTICAL);
        trackTime=text(this,"",12,colors.muted,false);trackTime.setTag("track-time");timeline.addView(trackTime);
        trackProgress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        trackProgress.setTag("track-progress");trackProgress.setSaveEnabled(false);
        trackProgress.setIndeterminate(false);trackProgress.setMax(10000);
        trackProgress.setBackground(shape(this,colors.outline,0,0,3));
        trackProgress.setProgressDrawable(new android.graphics.drawable.ClipDrawable(
            shape(this,colors.accent,0,0,3),Gravity.START,android.graphics.drawable.ClipDrawable.HORIZONTAL));
        trackProgress.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams progressSize=new LinearLayout.LayoutParams(0,dp(this,5),1);
        progressSize.setMargins(dp(this,8),0,dp(this,8),0);timeline.addView(trackProgress,progressSize);
        trackDuration=text(this,"",12,colors.muted,false);trackDuration.setTag("track-duration");timeline.addView(trackDuration);
        mediaPanel.addView(timeline,new LinearLayout.LayoutParams(-1,-2));
        right.addView(mediaPanel,new FrameLayout.LayoutParams(-1,-2));
        previewPanel=column(this);previewPanel.setTag("video-preview-panel");
        previewPanel.setPadding(dp(this,12),dp(this,12),dp(this,12),dp(this,12));
        previewPanel.setBackground(shape(this,colors.surface,colors.outline,1,18));
        previewFrame=new FrameLayout(this);previewFrame.setTag("video-preview");previewFrame.setBackgroundColor(0xff000000);
        addSpaced(previewPanel,previewFrame,200);
        previewFullscreen=button(this,R.string.cd_fullscreen,false,this::enterFullscreen);previewFullscreen.setTag("video-fullscreen");
        addSpaced(previewPanel,previewFullscreen,48);
        right.addView(previewPanel,new FrameLayout.LayoutParams(-1,-2));refreshMediaUi();
        debugPage=diagnosticOverlay("debug-page");
        FrameLayout.LayoutParams diagnosticPosition=new FrameLayout.LayoutParams(-2,-2,Gravity.TOP|Gravity.START);
        diagnosticPosition.setMargins(dp(this,8),dp(this,8),dp(this,8),dp(this,8));
        right.addView(debugPage,diagnosticPosition);
        LinearLayout.LayoutParams columnSize=new LinearLayout.LayoutParams(-1,-2);columnSize.topMargin=dp(this,12);page.addView(columns,columnSize);
        senderControls=column(this);senderControls.setVisibility(controlState.ready?View.VISIBLE:View.GONE);
        LinearLayout transport=new LinearLayout(this);
        int[] labels={R.string.media_previous,R.string.cd_play_pause,R.string.media_next};
        LegacyDacp.Command[] commands={LegacyDacp.Command.PREVIOUS,null,
            LegacyDacp.Command.NEXT};
        for(int i=0;i<=labels.length;i++) {
            if(i==0 || i==labels.length) {
                LegacyScanButton scan=new LegacyScanButton(this,i==labels.length,command-> {
                    if(controlState.ready && urlState==null)senderCommand(command);
                });
                LinearLayout.LayoutParams scanSize=new LinearLayout.LayoutParams(dp(this,58),dp(this,54));
                scanSize.setMarginEnd(dp(this,8));transport.addView(scan,scanSize);
            }
            if(i==labels.length)break;
            final int index=i;Button control=button(this,labels[i],false,()->senderCommand(commands[index]==null?
                (senderPlaying()?LegacyDacp.Command.PAUSE:LegacyDacp.Command.PLAY):commands[index]));
            control.setTag("sender-"+i);
            if(i==1) {control.setText(senderPlaying()?"Ⅱ":"▶");control.setContentDescription(getString(R.string.cd_play_pause));}
            LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(0,dp(this,54),1);size.setMarginEnd(dp(this,8));transport.addView(control,size);
        }
        senderControls.addView(transport);page.addView(senderControls);
        receiverVolume=volumeRow(false);senderVolume=volumeRow(true);
        page.addView(receiverVolume,new LinearLayout.LayoutParams(-1,-2));
        page.addView(senderVolume,new LinearLayout.LayoutParams(-1,-2));
        refreshVolumeUi();
    }
    private void settings() {
        LinearLayout body=page(R.string.tab_settings);
        addSpaced(body,text(this,getString(R.string.setting_streaming_profile),18,colors.text,true),-2);
        addSpaced(body,text(this,getString(R.string.setting_streaming_profile_desc),12,colors.muted,false),-2);
        LinearLayout profiles=new LinearLayout(this);
        int[] labels={R.string.setting_profile_default,R.string.setting_profile_cinema,R.string.setting_profile_presentation,R.string.setting_profile_games};
        for(int i=0;i<labels.length;i++) {
            final String key=LegacyProfiles.KEYS[i];
            Button choice=button(this,labels[i],false,()-> {
                try {prefs.profile(key);restart();}catch(IllegalArgumentException | IllegalStateException unavailable) {
                    Toast.makeText(this,R.string.setting_profile_unavailable,Toast.LENGTH_LONG).show();
                }
            });choice.setTag("profile-"+i);choice.setSelected(prefs.profile().equals(key));
            LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(0,dp(this,50),1);size.setMargins(0,0,dp(this,8),0);profiles.addView(choice,size);
        }
        addSpaced(body,profiles,-2);
        LinearLayout name=row(this,getString(R.string.setting_server_name),prefs.name(),()->edit(false));name.setTag("server-name");addSpaced(body,name,-2);
        LinearLayout port=row(this,getString(R.string.setting_server_port),String.valueOf(prefs.port()),()->edit(true));port.setTag("server-port");addSpaced(body,port,-2);
        toggle(body,R.string.setting_auto_start,R.string.setting_auto_start_desc,"auto_start",prefs.autoStart());
        toggle(body,R.string.setting_run_in_background,R.string.setting_run_in_background_desc,"run_in_background",prefs.background());
        toggle(body,R.string.setting_boot_auto_start,R.string.setting_boot_auto_start_desc,"boot_auto_start",prefs.bootAutoStart());
        toggle(body,R.string.setting_network_recovery,R.string.setting_network_recovery_desc,"network_recovery",prefs.networkRecovery());
        displaySettings(body);
        toggle(body,R.string.setting_auto_fullscreen,R.string.setting_auto_fullscreen_desc,"auto_fullscreen",prefs.autoFullscreen());
        io.buzincast.fireos3probe.ReceiverOptions media=prefs.options();
        String size=media.width+"x"+media.height;
        String requested=prefs.resolution();
        LinearLayout resolution=row(this,getString(R.string.setting_resolution),
            effectiveLabel(resolutionLabel(requested),size)+" · "+getString(R.string.setting_resolution_desc),this::resolutionDialog);
        resolution.setTag("resolution");addSpaced(body,resolution,-2);
        LinearLayout fps=row(this,getString(R.string.setting_max_fps),effectiveLabel(String.valueOf(prefs.maxFps()),String.valueOf(media.fps))+
            " · "+getString(R.string.setting_max_fps_desc),()->numberDialog(R.string.setting_max_fps,"max-fps",prefs.maxFps(),
                new int[]{24,30,60,120},prefs::maxFps,this::restart));
        fps.setTag("max_fps");addSpaced(body,fps,-2);
        restartToggle(body,R.string.setting_overscanned,R.string.setting_overscanned_desc,"overscanned",prefs.overscanned());
        if(LegacyPreferences.HEVC_PREVIEW) {
            LinearLayout hevc=row(this,hevcSettingLabel(),getString(R.string.setting_h265_desc),
                ()->decoderChoiceDialog(R.string.setting_h265,"h265",prefs.hevcMode(),prefs::hevcMode));
            hevcSettingTitle=(TextView)hevc.getChildAt(0);
            hevc.setTag("h265");addSpaced(body,hevc,-2);
        }
        audioDecoderSetting(body,R.string.setting_sw_alac,"force_sw_alac",2);
        audioDecoderSetting(body,R.string.setting_sw_aac,"force_sw_aac",4);
        toggle(body,R.string.setting_sync_client_volume,R.string.setting_sync_client_volume_desc,"sync_client_volume",prefs.syncClientVolume());
        toggle(body,R.string.setting_keep_screen_on,R.string.setting_keep_screen_on_desc,"keep_screen_on",prefs.keepScreenOn());
        toggle(body,R.string.setting_fcast,R.string.setting_fcast_desc,"fcast_enabled",prefs.fcast());
        toggle(body,R.string.setting_dlna,R.string.setting_dlna_desc,"dlna_enabled",prefs.dlna());
        toggle(body,R.string.setting_castv2,R.string.setting_castv2_desc,"castv2_enabled",prefs.castV2());
        LinearLayout discovery=row(this,getString(R.string.setting_discovery),
            getString(prefs.usbOnly()?R.string.chip_usb_only:R.string.chip_all_networks),()-> {
                prefs.bool("usb_only",!prefs.usbOnly());render();
                LegacyReceiverService.dispatch(this,LegacyReceiverService.CONFIGURE);
            });
        discovery.setTag("usb_only");addSpaced(body,discovery,-2);
        addSpaced(body,text(this,getString(prefs.usbOnly()?R.string.setting_discovery_usb_desc:R.string.setting_discovery_all_desc),12,colors.muted,false),-2);
        toggle(body,R.string.setting_launch_on_connect,R.string.setting_launch_on_connect_desc,"launch_on_connect",prefs.launchOnConnect());
        toggle(body,R.string.setting_allow_new_conn,R.string.setting_allow_new_conn_desc,"allow_new_conn",prefs.allowNewConnections());
        toggle(body,R.string.setting_approve_connections,R.string.setting_approve_connections_desc,"approve_connections",prefs.approveConnections());
        toggle(body,R.string.setting_require_pin,R.string.setting_require_pin_desc,"require_pin",prefs.requirePin());
        toggle(body,R.string.setting_developer_options,R.string.setting_developer_options_desc,"developer_options",prefs.advanced());
        if(prefs.advanced()) {
            LinearLayout idle=row(this,getString(R.string.setting_idle_preview)+" · "+getString(prefs.idlePreview()?R.string.chip_on:R.string.chip_off),
                getString(R.string.setting_idle_preview_desc),()-> {prefs.bool("idle_preview",!prefs.idlePreview());render();});
            idle.setTag("idle_preview");addSpaced(body,idle,-2);
            diagnosticToggle(body,R.string.setting_debug_overlay,R.string.setting_debug_overlay_desc,"debug_enabled",prefs.debugEnabled());
            diagnosticToggle(body,R.string.setting_benchmark_log,R.string.setting_benchmark_log_desc,"benchmark_log",prefs.benchmarkLog());
            io.buzincast.fireos3probe.LegacyVideoDecoderPolicy decoder=prefs.videoDecoderPolicy();
            int sdk=android.os.Build.VERSION.SDK_INT;
            decoderSwitch(body,R.string.setting_enforce_sdr,R.string.setting_enforce_sdr_desc,"enforce_sdr",
                decoder.enforceSdr,io.buzincast.fireos3probe.LegacyVideoDecoderPolicy.supportsSdrTag(sdk));
            decoderSwitch(body,R.string.setting_key_allow_frame_drop,R.string.setting_key_allow_frame_drop_desc,"allow-frame-drop",
                decoder.allowFrameDrop,io.buzincast.fireos3probe.LegacyVideoDecoderPolicy.supportsFrameDrop(sdk));
            io.buzincast.fireos3probe.LegacyAudioDecoderPolicy audioDecoder=prefs.audioDecoderPolicy();
            decoderSwitch(body,R.string.setting_realtime_decoder_priority,R.string.setting_realtime_decoder_priority_desc,"priority",
                audioDecoder.realtimePriority,audioDecoder.supportsSystemDecoderPriority());
            boolean rateSupported=io.buzincast.fireos3probe.LegacyVideoDecoderPolicy.supportsOperatingRate(sdk);
            LinearLayout rate=row(this,getString(R.string.setting_operating_rate)+" · "+decoderRateLabel(decoder.operatingRate),
                getString(R.string.setting_operating_rate_desc)+" · "+getString(!rateSupported?R.string.legacy_decoder_hint_unavailable:
                    !"on".equals(decoder.operatingRate)?R.string.legacy_decoder_auto_default:R.string.legacy_decoder_hint_request),
                ()->decoderChoiceDialog(R.string.setting_operating_rate,"operating-rate",prefs.videoDecoderPolicy().operatingRate,prefs::operatingRate));
            rate.setTag("operating_rate");addSpaced(body,rate,-2);
            restartToggle(body,R.string.setting_scheduled_output_buffer_release,
                android.os.Build.VERSION.SDK_INT>=21?R.string.setting_scheduled_output_buffer_release_desc:R.string.legacy_software_frame_pacing_desc,
                "scheduled_output_buffer_release",prefs.scheduledOutputBufferRelease());
            restartToggle(body,R.string.setting_advertise_video,R.string.setting_advertise_video_desc,"advertise_video",prefs.advertiseVideo());
            restartToggle(body,R.string.setting_advertise_mirroring,R.string.setting_advertise_mirroring_desc,"advertise_mirroring",prefs.advertiseMirroring());
            restartToggle(body,R.string.setting_advertise_audio,R.string.setting_advertise_audio_desc,"advertise_audio",prefs.advertiseAudio());
            restartToggle(body,R.string.setting_alac,R.string.setting_alac_desc,"alac_enabled",prefs.alacEnabled());
            restartToggle(body,R.string.setting_aac,R.string.setting_aac_desc,"aac_enabled",prefs.aacEnabled());
            boolean delayEnabled=prefs.audioLatencyMs()>=0;
            LinearLayout delay=row(this,getString(R.string.setting_audio_delay)+" · "+getString(delayEnabled?R.string.chip_on:R.string.chip_off),
                getString(R.string.setting_audio_delay_desc),()-> {prefs.audioLatencyMs(delayEnabled?-1:250);restart();});
            delay.setTag("audio_latency_ms");addSpaced(body,delay,-2);
            if(delayEnabled) {
                LinearLayout value=row(this,getString(R.string.setting_audio_delay),getString(R.string.audio_delay_value,prefs.audioLatencyMs()),
                    ()->numberDialog(R.string.setting_audio_delay,"audio-delay",prefs.audioLatencyMs(),new int[]{0,250,500,1000},
                        amount->{if(amount<0)throw new IllegalArgumentException("Invalid audio delay");prefs.audioLatencyMs(amount);},this::restart));
                value.setTag("audio-latency-value");addSpaced(body,value,-2);
            }
            toggle(body,R.string.setting_audio_auto_buffer,R.string.setting_audio_auto_buffer_desc,"audio_auto_buffer",prefs.audioAutoBuffer());
            if(prefs.audioAutoBuffer()) {
                LinearLayout adaptive=row(this,getString(R.string.setting_audio_auto_buffer),adaptiveLabel(prefs.audioAdaptiveStep()),this::audioAdaptiveDialog);
                adaptive.setTag("audio_adaptive_step");addSpaced(body,adaptive,-2);
            } else {
                LinearLayout cushion=row(this,getString(R.string.setting_audio_cushion_ms),
                    prefs.audioCushion()+" ms · "+getString(R.string.setting_audio_cushion_ms_desc),
                    ()->numberDialog(R.string.setting_audio_cushion_ms,"audio-cushion",prefs.audioCushion(),
                        new int[]{20,40,80,150},prefs::audioCushion,this::configureMedia));
                cushion.setTag("audio_cushion_ms");addSpaced(body,cushion,-2);
            }
            audioOutputSettings(body);
        }
    }
    private void decoderSwitch(LinearLayout body,int title,int detail,String key,boolean requested,boolean supported) {
        LinearLayout control=row(this,getString(title)+" · "+getString(requested?R.string.chip_on:R.string.chip_off),
            getString(detail)+" · "+getString(supported?R.string.legacy_decoder_hint_request:R.string.legacy_decoder_hint_unavailable),
            ()-> {prefs.bool(key,!requested);restart();});
        control.setTag(key);addSpaced(body,control,-2);
    }
    private String decoderRateLabel(String value) {
        return getString("on".equals(value)?R.string.chip_on:"off".equals(value)?R.string.chip_off:R.string.chip_auto);
    }
    private interface DecoderChoice {void save(String value);}
    private void decoderChoiceDialog(int title,String tag,String current,DecoderChoice choice) {
        Modal dialog=dialog();LinearLayout outer=dialogBody(dialog,-2);
        addSpaced(outer,text(this,getString(title),18,colors.text,true),-2);
        Button selected=null;
        for(String value:new String[]{"auto","on","off"}) {
            Button option=button(this,title,false,()-> {
                choice.save(value);dialog.dismiss();restart();
            });
            option.setText(decoderRateLabel(value));option.setTag(tag+"-"+value);
            option.setSelected(value.equals(current));
            addSpaced(outer,option,48);if(option.isSelected())selected=option;
        }
        outer.addView(button(this,R.string.tv_edit_cancel,false,dialog::dismiss));show(dialog);
        if(selected!=null)selected.requestFocus();
    }
    private void audioDecoderSetting(LinearLayout body,int title,String key,int codec) {
        io.buzincast.fireos3probe.LegacyAudioDecoderPolicy policy=prefs.audioDecoderPolicy();
        boolean requested=policy.requestedSoftware(codec),effective=policy.effectiveSoftware(codec);
        LinearLayout row=row(this,getString(title),
            effectiveLabel(getString(requested?R.string.chip_on:R.string.chip_off),getString(effective?R.string.chip_on:R.string.chip_off))+
            " · "+getString(R.string.legacy_software_audio_required),()-> {
                prefs.bool(key,!requested);render();if(service!=null)service.refreshAudioDecoderPolicy();
            });
        row.setTag(key);addSpaced(body,row,-2);
    }
    private String outputBufferLabel(int requested,boolean lowLatency) {
        String value=requested==0?getString(R.string.chip_auto):String.valueOf(requested);
        try {
            int minimum=android.media.AudioTrack.getMinBufferSize(44100,android.media.AudioFormat.CHANNEL_OUT_STEREO,
                android.media.AudioFormat.ENCODING_PCM_16BIT);
            int frames=io.buzincast.fireos3probe.LegacyAudioOutputPolicy.bufferBytes(minimum,requested,lowLatency)/
                io.buzincast.fireos3probe.LegacyAudioOutputPolicy.BYTES_PER_FRAME;
            return effectiveLabel(value,String.valueOf(frames));
        } catch(RuntimeException unavailable) {return value;}
    }
    private void audioOutputSettings(LinearLayout body) {
        boolean low=prefs.lowLatency();int frames=prefs.outputBufferFrames();
        LinearLayout latency=row(this,getString(R.string.setting_low_latency)+" · "+getString(low?R.string.chip_on:R.string.chip_off),
            "AudioTrack · "+getString(R.string.setting_oboe_buffer_frames)+": "+outputBufferLabel(frames,low),
            ()-> {prefs.bool("low_latency",!prefs.lowLatency());configureAudioOutput();});
        latency.setTag("low_latency");addSpaced(body,latency,-2);
        LinearLayout output=row(this,getString(R.string.setting_oboe_buffer_frames),
            outputBufferLabel(frames,low)+" · "+getString(R.string.setting_oboe_buffer_frames_desc),
            ()->numberDialog(R.string.setting_oboe_buffer_frames,"audio-output",prefs.outputBufferFrames(),
                new int[]{0,1024,2048,4096,8192},prefs::outputBufferFrames,this::configureAudioOutput));
        output.setTag("oboe_buffer_frames");addSpaced(body,output,-2);
    }
    private void configureAudioOutput() {
        render();if(service!=null)service.refreshAudioOutput();
    }
    private static String effectiveLabel(String requested,String effective) {
        return effective.equals(requested)?effective:requested+" → "+effective;
    }
    private String marginLabel(int percent) {
        return percent==0?getString(R.string.chip_auto):percent+"%";
    }
    private void displaySettings(LinearLayout body) {
        addSpaced(body,text(this,getString(R.string.section_display),18,colors.text,true),-2);
        addSpaced(body,text(this,getString(R.string.setting_appearance_theme),15,colors.text,true),-2);
        LinearLayout appearances=new LinearLayout(this);
        String[] modes={"light","dark","system"};
        int[] labels={R.string.appearance_theme_light,R.string.appearance_theme_dark,R.string.appearance_theme_system};
        String current=prefs.appearanceTheme();
        for(int i=0;i<modes.length;i++) {
            String mode=modes[i];
            Button option=button(this,labels[i],false,()->selectAppearance(mode));
            option.setTag("appearance-theme-"+mode);option.setSelected(current.equals(mode));
            option.setMinWidth(0);option.setMinimumWidth(0);option.setPadding(dp(this,6),0,dp(this,6),0);
            LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(0,dp(this,48),1);size.setMarginEnd(dp(this,4));
            appearances.addView(option,size);
        }
        addSpaced(body,appearances,-2);
        Button calibrate=button(this,R.string.setting_calibrate_corners,false,()->calibrate(prefs.margin()));
        calibrate.setTag("calibration");addSpaced(body,calibrate,48);
        int selected=prefs.margin();
        TextView label=text(this,getString(R.string.setting_tv_margin)+" · "+marginLabel(selected),15,colors.text,true);
        label.setTag("tv-margin-value");addSpaced(body,label,-2);
        addSpaced(body,text(this,getString(R.string.setting_tv_margin_desc),12,colors.muted,false),-2);
        LinearLayout choices=new LinearLayout(this);
        for(int percent:new int[]{0,2,3,5,8}) {
            Button option=button(this,R.string.setting_tv_margin,false,()-> {
                prefs.margin(percent);fitVideo();
                // Do not CONFIGURE/restart the service for presentation-only changes.
                render();
                View selection=shell.findViewWithTag("tv-margin-"+percent);if(selection!=null)selection.requestFocus();
            });
            option.setTag("tv-margin-"+percent);option.setText(marginLabel(percent));option.setSelected(selected==percent);
            option.setMinWidth(0);option.setMinimumWidth(0);option.setPadding(dp(this,4),0,dp(this,4),0);
            LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(0,dp(this,48),1);
            size.setMarginEnd(dp(this,4));choices.addView(option,size);
        }
        addSpaced(body,choices,-2);
    }
    private String resolutionLabel(String value) {
        if(value.equals("auto"))return getString(R.string.chip_auto);
        if(value.equals("portrait"))return getString(R.string.chip_device_portrait);
        if(value.equals("landscape"))return getString(R.string.chip_device_landscape);
        return value;
    }
    private String adaptiveLabel(int step) {
        return getString(R.string.audio_adaptive_value,LegacyProfiles.PERCENTILES[step],
            getResources().getStringArray(R.array.audio_adaptive_step_names)[step]);
    }
    private void configureMedia() {
        render();LegacyReceiverService.dispatch(this,LegacyReceiverService.CONFIGURE);
    }
    private void audioAdaptiveDialog() {
        Modal dialog=dialog();LinearLayout outer=dialogBody(dialog,-2);
        addSpaced(outer,text(this,getString(R.string.setting_audio_auto_buffer),18,colors.text,true),-2);
        Button current=null;
        for(int i=0;i<LegacyProfiles.PERCENTILES.length;i++) {
            final int step=i;Button option=button(this,R.string.setting_audio_auto_buffer,false,()-> {
                prefs.audioAdaptiveStep(step);dialog.dismiss();configureMedia();
            });
            option.setText(adaptiveLabel(i));option.setTag("audio-adaptive-"+i);option.setSelected(i==prefs.audioAdaptiveStep());
            addSpaced(outer,option,48);if(i==prefs.audioAdaptiveStep())current=option;
        }
        outer.addView(button(this,R.string.tv_edit_cancel,false,dialog::dismiss));show(dialog);
        if(current!=null)current.requestFocus();
    }
    private EditText numberField(String tag,int value,int digits) {
        EditText input=new EditText(this);input.setSingleLine(true);styleEditor(input);input.setTextSize(18);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);input.setSelectAllOnFocus(true);
        input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(digits)});
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI);input.setText(String.valueOf(value));input.setTag(tag);
        return input;
    }
    // Modal editors keep the same platform keyboard dismissal as the port/name fields.
    private void showMediaEditor(Modal dialog,View focus) {
        show(dialog);dialog.keyboard=true;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE|WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        focus.requestFocus();
    }
    private interface NumberSetting {void set(int value);}
    private void numberDialog(int title,String tag,int value,int[] presets,NumberSetting setting,Runnable applied) {
        Modal dialog=dialog();LinearLayout body=dialogBody(dialog,-2);
        addSpaced(body,text(this,getString(title),20,colors.text,true),-2);
        LinearLayout choices=new LinearLayout(this);Button first=null;
        for(int preset:presets) {
            Button option=button(this,title,false,()-> {setting.set(preset);dialog.dismiss();applied.run();});
            option.setTag(tag+"-"+preset);option.setText(String.valueOf(preset));option.setSelected(value==preset);
            choices.addView(option,new LinearLayout.LayoutParams(0,dp(this,48),1));if(first==null)first=option;
        }
        addSpaced(body,choices,-2);
        EditText input=numberField(tag+"-input",value,10);addSpaced(body,input,54);
        Button save=button(this,R.string.tv_edit_save,true,()-> {
            try {setting.set(Integer.parseInt(input.getText().toString()));dialog.dismiss();applied.run();}
            catch(IllegalArgumentException invalid) {input.setError(getString(R.string.error_label));}
        });save.setTag(tag+"-save");addSpaced(body,save,48);
        body.addView(button(this,R.string.tv_edit_cancel,false,dialog::dismiss));
        showMediaEditor(dialog,first==null?input:first);
    }
    private void resolutionDialog() {
        Modal dialog=dialog();LinearLayout outer=dialogBody(dialog,Math.min(dp(this,460),Math.round(getResources().getDisplayMetrics().heightPixels*.92f)));
        ScrollView scroll=new ScrollView(this);LinearLayout body=column(this);scroll.addView(body);
        outer.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        addSpaced(body,text(this,getString(R.string.setting_resolution),20,colors.text,true),-2);
        LinearLayout symbolic=new LinearLayout(this);Button first=null;
        for(String key:new String[]{"auto","portrait","landscape"}) {
            Button option=button(this,R.string.setting_resolution,false,()-> {prefs.resolution(key);dialog.dismiss();restart();});
            option.setText(resolutionLabel(key));option.setTag("resolution-"+key);option.setSelected(key.equals(prefs.resolution()));
            symbolic.addView(option,new LinearLayout.LayoutParams(0,dp(this,48),1));if(first==null || option.isSelected())first=option;
        }
        addSpaced(body,symbolic,-2);
        LinearLayout choices=new LinearLayout(this);
        for(String preset:new String[]{"1280x720","1920x1080","3840x2160"}) {
            Button option=button(this,R.string.setting_resolution,false,()-> {prefs.resolution(preset);dialog.dismiss();restart();});
            option.setText(preset);option.setTag("resolution-"+preset);option.setSelected(preset.equals(prefs.resolution()));
            choices.addView(option,new LinearLayout.LayoutParams(0,dp(this,48),1));if(option.isSelected())first=option;
        }
        addSpaced(body,choices,-2);
        io.buzincast.fireos3probe.ReceiverOptions live=prefs.options();
        String[] requested=prefs.resolution().split("x");
        int w=live.width,h=live.height;
        if(requested.length==2) {w=Integer.parseInt(requested[0]);h=Integer.parseInt(requested[1]);}
        LinearLayout fields=new LinearLayout(this),widthColumn=column(this),heightColumn=column(this);
        fields.addView(widthColumn,new LinearLayout.LayoutParams(0,-2,1));fields.addView(heightColumn,new LinearLayout.LayoutParams(0,-2,1));
        widthColumn.addView(text(this,getString(R.string.setting_resolution_width),13,colors.muted,false));
        heightColumn.addView(text(this,getString(R.string.setting_resolution_height),13,colors.muted,false));
        EditText width=numberField("resolution-width",w,5),height=numberField("resolution-height",h,5);
        addSpaced(widthColumn,width,54);addSpaced(heightColumn,height,54);addSpaced(body,fields,-2);
        Button save=button(this,R.string.tv_edit_save,true,()-> {
            try {
                prefs.resolution(Integer.parseInt(width.getText().toString())+"x"+Integer.parseInt(height.getText().toString()));
                dialog.dismiss();restart();
            } catch(IllegalArgumentException invalid) {width.setError(getString(R.string.error_label));}
        });save.setTag("resolution-save");addSpaced(body,save,48);
        body.addView(button(this,R.string.tv_edit_cancel,false,dialog::dismiss));
        showMediaEditor(dialog,first==null?width:first);
    }
    private void restartToggle(LinearLayout body,int title,int detail,String key,boolean value) {
        LinearLayout row=row(this,getString(title)+" · "+getString(value?R.string.chip_on:R.string.chip_off),getString(detail),()-> {
            prefs.bool(key,!value);restart();
        });row.setTag(key);addSpaced(body,row,-2);
    }
    private void diagnosticToggle(LinearLayout body,int title,int detail,String key,boolean value) {
        LinearLayout control=row(this,getString(title)+" · "+getString(value?R.string.chip_on:R.string.chip_off),getString(detail),()-> {
            prefs.bool(key,!value);render();if(service!=null)service.refreshDiagnostics();
        });
        control.setTag(key);addSpaced(body,control,-2);
    }
    private void toggle(LinearLayout body,int title,int detail,String key,boolean value) {
        LinearLayout row=row(this,getString(title)+" \u00b7 "+getString(value?R.string.chip_on:R.string.chip_off),getString(detail),()-> {
            prefs.bool(key,!value);updateAwake();render();
            LegacyReceiverService.dispatch(this,LegacyReceiverService.CONFIGURE);
        });row.setTag(key);addSpaced(body,row,-2);
    }
    private void tools() {
        LinearLayout body=page(R.string.tab_tools);
        addSpaced(body,text(this,getString(R.string.tools_other_tv),20,colors.text,true),-2);
        addSpaced(body,text(this,getString(R.string.tools_relay_help),13,colors.muted,false),-2);
        relayAddress=text(this,"",13,colors.muted,false);addSpaced(body,relayAddress,-2);
        relayDetails=text(this,"",17,colors.text,true);relayDetails.setTag("relay-details");addSpaced(body,relayDetails,-2);
        relayStatus=text(this,"",13,colors.muted,false);relayStatus.setTag("relay-status");addSpaced(body,relayStatus,-2);
        relayListen=button(this,R.string.tools_relay_receive,false,()-> {if(service!=null)service.listenRelay();});relayListen.setTag("relay-listen");addSpaced(body,relayListen,-2);
        relayConnect=button(this,R.string.tools_relay_connect,false,this::relayConnectDialog);relayConnect.setTag("relay-connect");addSpaced(body,relayConnect,-2);
        relayStop=button(this,R.string.tools_relay_stop,false,()-> {if(service!=null)service.stopRelay();});relayStop.setTag("relay-stop");addSpaced(body,relayStop,-2);
        refreshRelayUi();
        if(BuildConfig.RECORDING_ENABLED) {
            addSpaced(body,text(this,getString(R.string.tools_record_title),20,colors.text,true),-2);
            addSpaced(body,text(this,getString(R.string.tools_record_help),13,colors.muted,false),-2);
            captureToggle=button(this,R.string.tools_record_prepare,false,()-> {
                if(service==null)return;
                if(service.capture().active())service.capture().stop();else service.capture().start();
                refreshCaptureUi();
            });captureToggle.setTag("capture-toggle");addSpaced(body,captureToggle,-2);
            captureStatus=text(this,"",13,colors.muted,false);captureStatus.setTag("capture-status");addSpaced(body,captureStatus,-2);
            addSpaced(body,text(this,getString(R.string.tools_recordings),18,colors.text,true),-2);
            Button refresh=button(this,R.string.tools_refresh,false,()-> {captureFilesKey=null;refreshCaptureUi();});refresh.setTag("capture-refresh");addSpaced(body,refresh,-2);
            captureLibrary=column(this);addSpaced(body,captureLibrary,-2);refreshCaptureUi();
        }
        if(BuildConfig.VIDEO_DOWNLOAD_ENABLED) {
            addSpaced(body,text(this,getString(R.string.tools_downloads),18,colors.text,true),-2);
            downloadStatus=text(this,"",13,colors.muted,false);downloadStatus.setTag("download-status");addSpaced(body,downloadStatus,-2);
            downloadCancel=button(this,R.string.cd_cancel_download,false,()-> {if(service!=null)service.downloads().cancel();});
            downloadCancel.setTag("download-cancel");addSpaced(body,downloadCancel,-2);
            Button refresh=button(this,R.string.tools_refresh,false,()-> {downloadFilesKey=null;refreshDownloadUi();});refresh.setTag("download-refresh");addSpaced(body,refresh,-2);
            downloadLibrary=column(this);addSpaced(body,downloadLibrary,-2);refreshDownloadUi();
        }
        LinearLayout calibrate=row(this,getString(R.string.tools_calibrate),getString(R.string.setting_tv_margin_desc),()->calibrate(prefs.margin()));
        calibrate.setTag("calibration");addSpaced(body,calibrate,-2);
        addSpaced(body,row(this,getString(R.string.tools_connection_diagnostics),null,()->diagnostics(true)),-2);
        addSpaced(body,row(this,getString(R.string.tools_native_open),getString(R.string.tools_native_help),()-> {
            try {startActivity(new Intent().setComponent(new ComponentName("com.amazon.cast.sink","com.amazon.cast.sink.DisplayMirroringSinkActivity")));}
            catch(ActivityNotFoundException unavailable){Toast.makeText(this,R.string.tools_native_unavailable,Toast.LENGTH_LONG).show();}
        }),-2);
    }
    private void refreshRelayUi() {
        if(relayStatus==null || service==null)return;
        io.github.jqssun.airplay.media.MirrorRelay.State state=service.relay().state();
        relayAddress.setText(receiverState==null || receiverState.address==null?"":getString(R.string.tools_this_tv_ip,receiverState.address));
        relayDetails.setText(state.getListening()?getString(R.string.tools_relay_details,state.getPort(),state.getCode()):"");
        relayStatus.setText(service.relay().message());relayListen.setEnabled(service.canListenRelay());relayConnect.setEnabled(service.canSendRelay());
        relayStop.setEnabled(service.relay().engaged());
    }
    private void relayConnectDialog() {
        Modal modal=dialog();LinearLayout outer=dialogBody(modal,Math.min(dp(this,500),Math.round(getResources().getDisplayMetrics().heightPixels*.9f)));
        addSpaced(outer,text(this,getString(R.string.tools_relay_connect),20,colors.text,true),-2);
        ScrollView scroll=new ScrollView(this);LinearLayout fields=column(this);scroll.addView(fields);outer.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        addSpaced(fields,text(this,getString(R.string.tools_relay_input_help),13,colors.muted,false),-2);
        EditText host=relayInput(fields,R.string.tools_other_tv_ip,InputType.TYPE_CLASS_PHONE,"relay-host");
        EditText port=relayInput(fields,R.string.tools_port,InputType.TYPE_CLASS_NUMBER,"relay-port");
        EditText code=relayInput(fields,R.string.tools_pairing_code,InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS,"relay-code");
        Button connect=button(this,R.string.tools_connect,true,()-> {
            if(service==null)return;
            String address=host.getText().toString().trim(),pairing=io.buzincast.media.SecureMirrorChannel.Companion.normalizeCode(code.getText().toString());
            if(address.isEmpty() || address.length()>253) {host.setError(getString(R.string.error_label));return;}
            int number;try {number=Integer.parseInt(port.getText().toString());if(number<1 || number>65535)throw new NumberFormatException();}
            catch(NumberFormatException invalid) {port.setError(getString(R.string.error_label));return;}
            if(!pairing.matches("[A-HJ-NP-Z2-9]{12}")) {code.setError(getString(R.string.error_label));return;}
            try {service.connectRelay(address,number,pairing);modal.dismiss();}
            catch(IllegalArgumentException | IllegalStateException unavailable) {host.setError(getString(R.string.error_label));}
        });connect.setTag("relay-submit");addSpaced(outer,connect,48);
        Button cancel=button(this,R.string.tv_edit_cancel,false,modal::dismiss);cancel.setTag("relay-cancel");addSpaced(outer,cancel,48);
        show(modal);
        modal.layer.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)-> {
            int height=Math.min(dp(this,500),Math.round((b-t)*.9f));
            FrameLayout.LayoutParams size=(FrameLayout.LayoutParams)modal.body.getLayoutParams();
            if(height>0 && size.height!=height) {size.height=height;modal.body.setLayoutParams(size);}
        });
        host.requestFocus();modal.keyboard=true;getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE|WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
    }
    private EditText relayInput(LinearLayout parent,int label,int type,String tag) {
        addSpaced(parent,text(this,getString(label),13,colors.muted,false),-2);EditText input=new EditText(this);
        input.setSingleLine();input.setTextSize(18);input.setInputType(type);input.setTag(tag);
        LegacyUi.focus(input,false);styleEditor(input);input.setContentDescription(getString(label));
        input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(label==R.string.tools_port?5:label==R.string.tools_pairing_code?32:253)});
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI);addSpaced(parent,input,48);return input;
    }
    private void refreshCaptureUi() {
        if(captureToggle==null || service==null)return;
        LegacyMirrorCapture capture=service.capture();LegacyMirrorCapture.State state=capture.state();
        if(state==captureSnapshot && captureFilesKey!=null)return;captureSnapshot=state;
        captureToggle.setEnabled(!state.finishing);
        captureToggle.setText(state.armed?R.string.tools_record_stop:R.string.tools_record_prepare);
        captureStatus.setText(state.message);
        java.io.File[] files=capture.files();StringBuilder key=new StringBuilder().append(capture.busy());
        for(java.io.File file:files)key.append('|').append(file.getName()).append(':').append(file.length());
        if(key.toString().equals(captureFilesKey))return;captureFilesKey=key.toString();captureLibrary.removeAllViews();
        if(files.length==0)captureLibrary.addView(text(this,getString(R.string.tools_recordings_empty),13,colors.muted,false));
        for(java.io.File file:files) {
            String name=file.getName();captureLibrary.addView(text(this,name+" · "+file.length()/1024+" KB",13,colors.text,false));
            LinearLayout actions=new LinearLayout(this);captureLibrary.addView(actions);
            Button play=button(this,R.string.tools_play,false,()->recordingAction(()->service.playRecording(name)));
            Button share=button(this,R.string.btn_export,false,()->recordingAction(()-> {
                Uri uri=androidx.core.content.FileProvider.getUriForFile(this,getPackageName()+".recordings",service.capture().file(name));
                shareLocal(uri,name,"video/x-matroska");
            }));
            Button delete=button(this,R.string.tools_delete,false,()->deleteRecording(name));
            play.setTag("capture-play:"+name);share.setTag("capture-share:"+name);delete.setTag("capture-delete:"+name);
            for(Button action:new Button[]{play,share,delete}) {action.setEnabled(!capture.busy());actions.addView(action,new LinearLayout.LayoutParams(0,dp(this,48),1));}
        }
    }
    private interface RecordingAction {void run() throws Exception;}
    private void shareLocal(Uri uri,String name,String mime) {
        Intent send=new Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM,uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        send.setClipData(android.content.ClipData.newRawUri(name,uri));startActivity(Intent.createChooser(send,getString(R.string.btn_export)));
    }
    private void refreshDownloadUi() {
        if(downloadStatus==null || service==null)return;
        LegacyDownloads downloads=service.downloads();downloadStatus.setText(downloads.message());
        downloadCancel.setVisibility(downloads.busy()?View.VISIBLE:View.GONE);
        io.buzincast.fireos3probe.LegacyUrlDownload.State state=downloads.state();
        String key=downloads.busy()+"|"+(state==null?"":state.phase)+"|"+(state==null || state.file==null?"":state.file.getName());
        if(key.equals(downloadFilesKey))return;downloadFilesKey=key;downloadLibrary.removeAllViews();
        java.io.File[] files=downloads.files();
        if(files.length==0)downloadLibrary.addView(text(this,getString(R.string.tools_downloads_empty),13,colors.muted,false));
        for(java.io.File file:files) {
            String name=file.getName();downloadLibrary.addView(text(this,name+" · "+file.length()/1024+" KB",13,colors.text,false));
            LinearLayout actions=new LinearLayout(this);downloadLibrary.addView(actions);
            Button play=button(this,R.string.tools_play,false,()->recordingAction(()->service.playDownload(name)));
            Button share=button(this,R.string.btn_export,false,()->recordingAction(()->shareLocal(
                androidx.core.content.FileProvider.getUriForFile(this,getPackageName()+".recordings",downloads.file(name)),name,"video/mp4")));
            Button delete=button(this,R.string.tools_delete,false,()->deleteDownload(name));
            play.setTag("download-play:"+name);share.setTag("download-share:"+name);delete.setTag("download-delete:"+name);
            for(Button action:new Button[]{play,share,delete}) {action.setEnabled(!downloads.busy());actions.addView(action,new LinearLayout.LayoutParams(0,dp(this,48),1));}
        }
    }
    private void deleteDownload(String name) {
        Modal modal=dialog();LinearLayout body=dialogBody(modal,dp(this,260));
        addSpaced(body,text(this,getString(R.string.tools_delete_download_confirm),20,colors.text,true),-2);
        addSpaced(body,text(this,name,13,colors.muted,false),-2);
        Button confirm=button(this,R.string.tools_delete,false,()-> {
            recordingAction(()->service.downloads().delete(name));modal.dismiss();downloadFilesKey=null;refreshDownloadUi();
        });confirm.setTag("download-delete-confirm");addSpaced(body,confirm,-2);
        Button cancel=button(this,android.R.string.cancel,false,modal::dismiss);addSpaced(body,cancel,-2);show(modal);cancel.requestFocus();
    }
    private void recordingAction(RecordingAction action) {
        try {if(service!=null)action.run();}
        catch(Exception error) {Toast.makeText(this,R.string.error_label,Toast.LENGTH_SHORT).show();}
    }
    private void deleteRecording(String name) {
        Modal modal=dialog();LinearLayout body=dialogBody(modal,dp(this,260));
        addSpaced(body,text(this,getString(R.string.tools_delete_confirm),20,colors.text,true),-2);
        addSpaced(body,text(this,name,13,colors.muted,false),-2);
        Button confirm=button(this,R.string.tools_delete,false,()-> {
            recordingAction(()->service.capture().delete(name));modal.dismiss();refreshCaptureUi();
        });confirm.setTag("capture-delete-confirm");addSpaced(body,confirm,-2);
        Button cancel=button(this,android.R.string.cancel,false,modal::dismiss);addSpaced(body,cancel,-2);show(modal);cancel.requestFocus();
    }
    private void calibrate(int margin) {
        if(calibration!=null)return;
        shell.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        calibration=new LegacyCalibrationView(this,margin,this::finishCalibration);
        root.addView(calibration,new FrameLayout.LayoutParams(-1,-1));
        calibration.focusSave();updateAwake();
    }
    private void finishCalibration(boolean save) {
        if(calibration==null)return;
        if(save)prefs.margin(calibration.margin());
        root.removeView(calibration);calibration=null;
        shell.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        // A saved custom margin must immediately update the Settings label and selection.
        if(save && destination.equals("settings"))render();
        View previous=shell.findViewWithTag("calibration");if(previous!=null)previous.requestFocus();
        refreshAppearanceIfIdle();
        fitVideo();updateAwake();
    }
    private String diagnosticText(boolean includeEvents) {
        StringBuilder value=new StringBuilder(getString(running?R.string.diag_receiver_running:R.string.diag_receiver_stopped));
        if(receiverState!=null && receiverState.address!=null) value.append("\n\n").append(getString(R.string.diag_tv_ip,receiverState.address))
                .append("\n").append(getString(R.string.diag_airplay,shownName,receiverState.port));
        if(includeEvents)for(String event:events)value.append("\n\n").append(event);
        return value.toString();
    }
    private void diagnostics(boolean modal) {
        if(modal)message(R.string.tools_connection_diagnostics,diagnosticText(false));
        else {diagnosticView=text(this,diagnosticText(true),14,colors.muted,false);page(R.string.tab_logs).addView(diagnosticView);}
    }
    private void edit(boolean port) {
        Modal dialog=dialog();LinearLayout body=dialogBody(dialog,-2);
        addSpaced(body,text(this,getString(port?R.string.setting_server_port:R.string.setting_server_name),20,colors.text,true),-2);
        EditText input=new EditText(this);input.setSingleLine();styleEditor(input);input.setTextSize(18);
        input.setInputType(port?InputType.TYPE_CLASS_NUMBER:InputType.TYPE_CLASS_TEXT);
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        input.setSelectAllOnFocus(true);
        input.setText(port?String.valueOf(prefs.port()):prefs.name());input.selectAll();addSpaced(body,input,54);
        addSpaced(body,button(this,R.string.tv_edit_save,true,()-> {
            try { if(port)prefs.port(Integer.parseInt(input.getText().toString()));else prefs.name(input.getText().toString());dialog.dismiss();restart(); }
            catch(IllegalArgumentException invalid){input.setError(getString(R.string.error_label));}
        }),48);
        body.addView(button(this,R.string.tv_edit_cancel,false,dialog::dismiss));show(dialog);input.requestFocus();
        dialog.keyboard=true;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE|WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        input.post(()-> {
            if(!dialog.dismissed && input.isShown() && input.hasFocus())
                ((InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).showSoftInput(input,InputMethodManager.SHOW_IMPLICIT);
        });
    }
    private void about() {
        Modal dialog=dialog();int height=Math.min(dp(this,540),Math.round(getResources().getDisplayMetrics().heightPixels*.92f));
        LinearLayout outer=dialogBody(dialog,height);ScrollView scroll=new ScrollView(this);LinearLayout card=column(this);
        card.setPadding(dp(this,14),dp(this,12),dp(this,14),dp(this,12));card.setBackground(shape(this,colors.surface,colors.outline,1,18));scroll.addView(card);
        outer.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout heading=new LinearLayout(this);heading.setGravity(Gravity.CENTER_VERTICAL);heading.setPaddingRelative(dp(this,12),dp(this,4),dp(this,12),dp(this,12));
        heading.addView(new BrandMark(this),new LinearLayout.LayoutParams(dp(this,48),dp(this,48)));
        LinearLayout names=column(this);names.setPaddingRelative(dp(this,12),0,0,0);names.addView(text(this,getString(R.string.app_name),22,colors.text,true));
        names.addView(text(this,getString(R.string.buzin_about_tagline),12,colors.muted,false));names.addView(text(this,getString(R.string.buzin_version,"\u202a"+BuildConfig.VERSION_NAME+"\u202c"),11,colors.accent,true));heading.addView(names,new LinearLayout.LayoutParams(0,-2,1));card.addView(heading);
        // A corporate signature, distinct from the BuzinCast product mark above.
        LinearLayout company=new LinearLayout(this);company.setOrientation(LinearLayout.HORIZONTAL);company.setGravity(Gravity.CENTER_VERTICAL);company.setPadding(dp(this,16),dp(this,10),dp(this,16),dp(this,10));company.setBackground(shape(this,colors.card,colors.outline,1,12));
        company.addView(text(this,getString(R.string.buzin_maintained_by),13,colors.muted,false),new LinearLayout.LayoutParams(0,-2,1));
        boolean compact=getResources().getDisplayMetrics().widthPixels<dp(this,420);
        int logoWidth=dp(this,compact?120:156),logoHeight=dp(this,compact?40:54);
        ImageView companyLogo=new ImageView(this);companyLogo.setImageResource(colors.light?R.drawable.buzin_solutions_logo_light_registered:R.drawable.buzin_solutions_logo_registered);
        companyLogo.setScaleType(ImageView.ScaleType.FIT_CENTER);companyLogo.setContentDescription("Buzin Solutions\u00ae");
        companyLogo.setFocusable(false);companyLogo.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        LinearLayout.LayoutParams companyLogoSize=new LinearLayout.LayoutParams(logoWidth,logoHeight);companyLogoSize.setMarginStart(dp(this,12));company.addView(companyLogo,companyLogoSize);
        LinearLayout.LayoutParams companySize=new LinearLayout.LayoutParams(-1,-2);companySize.setMargins(0,0,0,dp(this,8));card.addView(company,companySize);
        aboutLink(card,R.string.buzin_website,"buzin.solutions",()->open("https://buzin.solutions"));
        aboutLink(card,R.string.buzin_source,"GitHub \u00b7 HenriqueBuzin/buzin-cast",()->open("https://github.com/HenriqueBuzin/buzin-cast"));
        aboutLink(card,R.string.buzin_licenses,getString(R.string.buzin_licenses_detail),()->message(R.string.buzin_licenses,getString(R.string.buzin_credits)));
        TextView footer=text(this,"\u00a9 "+Calendar.getInstance().get(Calendar.YEAR)+" Buzin Solutions LTDA",10,colors.muted,false);footer.setGravity(Gravity.CENTER);footer.setPadding(0,dp(this,10),0,dp(this,10));outer.addView(footer);
        Button close=button(this,R.string.buzin_close,true,dialog::dismiss);outer.addView(close,new LinearLayout.LayoutParams(-1,dp(this,48)));show(dialog);close.requestFocus();
    }
    private void aboutLink(LinearLayout card,int title,String detail,Runnable click) {divider(card);LinearLayout row=row(this,getString(title),detail,click);focus(row,false,0,0);LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(-1,-2);size.setMargins(dp(this,4),dp(this,5),dp(this,4),dp(this,5));card.addView(row,size);}
    private void divider(LinearLayout body) {View line=new View(this);line.setBackgroundColor(colors.outline);body.addView(line,new LinearLayout.LayoutParams(-1,dp(this,1)));}
    private Modal dialog() {return new Modal();}
    private LinearLayout dialogBody(Modal dialog,int height) {
        LinearLayout body=column(this);body.setId(R.id.legacy_modal_panel);body.setPadding(dp(this,16),dp(this,16),dp(this,16),dp(this,16));body.setBackground(shape(this,colors.surface,colors.outline,1,24));dialog.body=body;dialog.height=height;return body;
    }
    private void show(Modal dialog) {dialog.show();}
    private final class Modal {
        LinearLayout body;FrameLayout layer;View previous;int height;boolean keyboard,dismissed;
        Runnable onDismiss;
        void show() {
            previous=getCurrentFocus();
            if(!modals.isEmpty())modals.peekLast().layer.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            shell.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            if(urlControls!=null)urlControls.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            layer=new FrameLayout(LegacyActivity.this);layer.setBackgroundColor(0x66000000);layer.setClickable(true);layer.setOnClickListener(v->dismiss());
            body.setClickable(true);
            int width=Math.min(dp(LegacyActivity.this,620),Math.round(getResources().getDisplayMetrics().widthPixels*.94f));
            FrameLayout.LayoutParams size=new FrameLayout.LayoutParams(width,height,Gravity.CENTER);layer.addView(body,size);
            root.addView(layer,new FrameLayout.LayoutParams(-1,-1));modals.addLast(this);
            if(urlState!=null) {overlay.releaseKey();videoTouch.cancel();drawOverlay();}
        }
        void dismiss() {
            if(dismissed)return;dismissed=true;
            if(keyboard) {
                // Hide while the editor still belongs to the window, then drop
                // its focus before detaching it. API17 can otherwise reopen its
                // extract keyboard after a later fullscreen/layout change.
                ((InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(layer.getWindowToken(),0);
                body.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
                body.clearFocus();
                getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN|WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
                getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
            }
            root.removeView(layer);modals.remove(this);
            if(modals.isEmpty())shell.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
            else modals.peekLast().layer.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
            if(modals.isEmpty() && urlControls!=null)urlControls.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
            View target=previous;
            if(target!=null && !target.isShown() && target.getTag() instanceof String && modals.isEmpty() && calibration==null)
                target=shell.findViewWithTag(target.getTag());
            if(target!=null && target.isShown() && target.isEnabled())target.requestFocus();
            if(onDismiss!=null)onDismiss.run();
            if(urlState!=null)drawOverlay();
            refreshAppearanceIfIdle();
        }
    }
    private void message(int title,String value) {
        Modal dialog=dialog();LinearLayout outer=dialogBody(dialog,Math.min(dp(this,500),Math.round(getResources().getDisplayMetrics().heightPixels*.9f)));
        addSpaced(outer,text(this,getString(title),20,colors.text,true),-2);ScrollView scroll=new ScrollView(this);scroll.addView(text(this,value,13,colors.muted,false));outer.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));Button close=button(this,R.string.buzin_close,true,dialog::dismiss);outer.addView(close);show(dialog);close.requestFocus();
    }
    private void open(String url) {try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(url)));}catch(ActivityNotFoundException unavailable){Toast.makeText(this,R.string.buzin_no_browser,Toast.LENGTH_SHORT).show();}}
    private void applyEmulatorLocale() {
        if (!BuildConfig.DEBUG || !(Build.HARDWARE.contains("goldfish") || Build.HARDWARE.contains("ranchu")))return;
        String tag=getIntent().getStringExtra("buzin_test_locale");if(tag==null || !tag.matches("[a-z]{2}(-[A-Z]{2})?"))return;
        String[] parts=tag.split("-");Locale locale=new Locale(parts[0],parts.length>1?parts[1]:"");Locale.setDefault(locale);
        Configuration config=new Configuration(getResources().getConfiguration());config.locale=locale;config.setLayoutDirection(locale);getResources().updateConfiguration(config,getResources().getDisplayMetrics());
    }
    private final class GradientDrawableCompat extends android.graphics.drawable.GradientDrawable {
        GradientDrawableCompat(){super(Orientation.TL_BR,new int[]{colors.gradient,colors.background});}
    }

}
