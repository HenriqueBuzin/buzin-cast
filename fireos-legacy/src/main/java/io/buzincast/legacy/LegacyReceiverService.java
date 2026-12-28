package io.buzincast.legacy;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioManager;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.KeyEvent;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import io.buzincast.fireos3probe.LegacyReceiverSession;
import io.buzincast.fireos3probe.LegacyNetwork;
import io.buzincast.fireos3probe.LegacyDacp;
import io.buzincast.fireos3probe.LegacyMedia;
import io.buzincast.fireos3probe.LegacyUrlPlayer;
import io.buzincast.fireos3probe.LegacyUrlRequest;
import io.buzincast.core.MediaRequest;
import io.buzincast.core.PlaybackInfo;
import io.buzincast.core.Protocol;
import io.buzincast.core.ReceiverPlaybackPort;
import io.github.jqssun.airplay.discovery.FCastReceiver;
import io.github.jqssun.airplay.discovery.DlnaReceiver;
import io.github.jqssun.airplay.discovery.CastV2Receiver;
import io.github.jqssun.airplay.media.PhotoActivity;
import io.github.jqssun.airplay.media.ConnectionApproval;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import kotlin.Unit;

/** Main-thread owner of the receiver. Native/codec work stays in runtime workers. */
public final class LegacyReceiverService extends Service {
    static final String OPEN="open",START="start",STOP="stop",RESTART="restart",CONFIGURE="configure",BOOT="boot",RELAY="relay";
    private static final int NOTIFICATION=17001;
    static final String STOP_CAPTURE="io.buzincast.legacy.STOP_CAPTURE";
    private static final String CHANNEL="buzin-legacy-receiver";
    interface Observer { void changed(State state); }
    static final class State {
        final boolean desired,running,busy,video,networkWaiting,audioSuppressed,audioActive,alternatePlayback,hevcEnabled;
        final String name,address,pin;
        final int port,width,height,connections,urlKeyRevision;
        final Exception failure;
        final List<String> events;
        final LegacyDacp.State controls;
        final float receiverLevel,senderLevel;
        final LegacyMedia.State media;
        final LegacyUrlPlayer.State url;
        final boolean urlError;
        final ConnectionApproval.Request approval;
        final LegacyDiagnostics diagnostics;
        State(LegacyReceiverService service) {
            approval=service.approval.getRequest().getValue();
            pin=service.pinCode;
            url=service.urlState();urlError=service.urlFailure!=null;urlKeyRevision=service.urlKeyRevision;
            desired=service.desired;running=service.running;busy=service.busy;
            io.buzincast.fireos3probe.LegacyRelayPlayback relay=service.relay==null?null:service.relay.playback();
            video=relay!=null && !relay.closed?relay.decodedFrames>0:url==null?service.video:url.width>0 && url.height>0;
            audioSuppressed=service.systemMedia.suppressed();
            LegacyReceiverSession receiver=service.stopping?null:service.session;
            hevcEnabled=receiver!=null && receiver.hevcEnabled();
            connections=receiver==null?0:receiver.connectionCount();
            audioActive=receiver!=null && receiver.audioActive();
            alternatePlayback=service.urlRequested || service.relay!=null && service.relay.receiving();
            networkWaiting=service.wanted() && service.reconnect.initialized() && !service.reconnect.online();
            name=service.name;failure=urlError?service.urlFailure:service.failure;
            width=relay!=null && !relay.closed?relay.width:url==null?service.width:url.width;height=relay!=null && !relay.closed?relay.height:url==null?service.height:url.height;
            address=service.session==null?(service.selectedNetwork==null?null:service.selectedNetwork.address.getHostAddress()):service.session.localAddress();
            port=service.session==null?0:service.session.listeningPort();
            controls=service.controlState();
            receiverLevel=service.volume.receiver();
            senderLevel=service.volume.client();
            media=service.mediaState();
            diagnostics=service.prefs.debugEnabled()?service.diagnostics():null;
            events=new ArrayList<>(service.events);
        }
    }
    final class LocalBinder extends Binder { LegacyReceiverService service() {return LegacyReceiverService.this;} }
    private final LocalBinder binder=new LocalBinder();
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ConnectionApproval approval=new ConnectionApproval(()-> {
        main.post(this::showApproval);
        return Unit.INSTANCE;
    });
    private void showApproval() {
        if(destroyed || approvalRequest()==null)return;
        publish();
        if(!visible)startActivity(new Intent(this,LegacyActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP));
    }
    private void launchReceiverIfRequested() {
        if(visible || !prefs.launchOnConnect())return;
        try {startActivity(new Intent(this,LegacyActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP));}
        catch(RuntimeException unavailable) {record("Launch receiver: "+unavailable.getClass().getSimpleName());}
    }
    ConnectionApproval.Request approvalRequest() {return approval.getRequest().getValue();}
    void answerApproval(long id,boolean allow) {approval.answer(id,allow);publish();}
    private boolean authorizeConnection(String protocol,String peer) {
        if(!prefs.approveConnections())return true;
        try {return approval.ask(protocol,peer);}
        finally {main.post(()-> {if(!destroyed)publish();});}
    }
    private final ArrayDeque<String> events=new ArrayDeque<>();
    private LegacyPreferences prefs;
    private final LegacySettingChanges.Listener settingsListener=this::externalSetting;
    private boolean approvalConfigured,pinConfigured,newConnectionConfigured,usbConfigured;
    private String pinCode;
    void dismissPin() {pinCode=null;publish();}
    private volatile LegacyReceiverSession session;
    private Object client;
    private Observer observer;
    private TextureTarget target;
    private PowerManager.WakeLock wakeLock;
    private final LegacyReconnect reconnect=new LegacyReconnect();
    private LegacyNetworkWatcher watcher;
    private LegacyNetwork selectedNetwork;
    private boolean recovering;
    private String notificationText;
    private LegacyMirrorCapture.State notifiedCapture;
    private PendingIntent captureStop;
    private final Runnable retry=this::reconcile;
    private final Runnable stable=()-> {if(this.running && !this.stopping)reconnect.resetRetries();};
    private boolean desired,running,busy,video,visible,opened,bootSession,promoted;
    private volatile boolean stopping,destroyed;
    private volatile int generation;
    private int width,height;
    private String name;
    private Exception failure;
    private Exception controlFailure;
    private Exception mediaFailure;
    private LegacySystemMedia systemMedia;
    private LegacyMirrorCapture capture;
    private LegacyRelay relay;
    private volatile boolean relayAvailable;
    private boolean relayOutput,relayPresented;
    private TextureTarget relayBoundTarget;
    private io.buzincast.fireos3probe.LegacyRelayPlayback relayBoundPlayback;
    private Exception relayFailure;
    LegacyRelay relay() {return relay;}
    boolean canListenRelay() {return relayAvailable && !busy && !stopping && (session==null || !session.mirroring() && !session.audioActive() && session.connectionCount()==0) && !relay.receiving();}
    boolean canSendRelay() {return relayAvailable && !busy && !stopping && !relay.receiving();}
    void listenRelay() {
        if(!canListenRelay())return;
        relay.listen();dispatch(this,RELAY);reconcile();
    }
    void connectRelay(String host,int port,String code) {
        if(!canSendRelay())throw new IllegalStateException("Receiver unavailable");
        relay.connect(host,port,code);dispatch(this,RELAY);reconcile();
    }
    void stopRelay() {relay.stop();reconcile();}
    private void relayChanged() {
        if(destroyed)return;
        io.buzincast.fireos3probe.LegacyRelayPlayback playback=relay.playback();
        if(playback!=null)playback.gain(systemGain);
        if(relay.engaged())acquireWakeLock();
        if(playback!=null && playback.failure!=null) {if(relayFailure!=playback.failure) {relayFailure=playback.failure;record("Relay output: "+playback.failure.getClass().getSimpleName());}relay.outputFailed();}
        if(relay.reap() && relayOutput) {relayOutput=false;relayBoundTarget=null;relayBoundPlayback=null;restoreNativeOutput();if(session==null && !urlRequested)releaseWakeLock();}
        if(relay.state().getReceiving()) {
            if(!relayPresented) {
                relayPresented=true;
                launchReceiverIfRequested();
            }
            relayOutput=true;prepareRelayOutput();
        } else relayPresented=false;
        reconcile();
        if(!relay.engaged() && session==null && !urlRequested)releaseWakeLock();
    }
    private void prepareRelayOutput() {
        if(relay.playback()==null)return;
        if(session!=null && parkedNative!=session) {
            if(detachingNative==session)return;
            LegacyReceiverSession previous=session;detachingNative=previous;int epoch=++outputEpoch;
            previous.audioFocusGain(0);
            previous.detachMediaOutput(()->main.post(()-> {
                if(destroyed || epoch!=outputEpoch)return;
                detachingNative=null;if(session==previous)parkedNative=previous;
                if(relay.state().getReceiving())bindSurface();
            }));return;
        }
        bindSurface();
    }
    private LegacyDownloads downloads;
    private LegacyUrlRequest currentUrlRequest;
    private io.buzincast.fireos3probe.LegacyUrlDownload.Phase downloadNotice;
    LegacyDownloads downloads() {return downloads;}
    boolean canDownload() {return BuildConfig.VIDEO_DOWNLOAD_ENABLED && urlRequested && currentUrlRequest!=null && !currentUrlRequest.localRecording;}
    void download() {
        if(!canDownload())return;downloads.start(currentUrlRequest);acquireWakeLock();reconcile();
    }
    void playDownload(String name) throws java.io.IOException {loadUrl(LegacyUrlRequest.downloaded(downloads.file(name)));}
    LegacyMirrorCapture capture() {return capture;}
    void playRecording(String name) throws java.io.IOException {
        loadUrl(LegacyUrlRequest.recording(capture.file(name)));
    }
    private LegacyUrlPlayer urlPlayer;
    private LegacyUrlRequest pendingUrl;
    private long urlGeneration;
    private long urlRequestEpoch;
    private long subtitlePicker;
    private final Runnable subtitlePickerTimeout=()-> {subtitlePicker=0;reconcile();};
    private final ExecutorService subtitleWorker=Executors.newSingleThreadExecutor(action->new Thread(action,"buzin-legacy-subtitles"));
    private int urlInstance;
    private boolean urlRequested,urlStopping,urlPlay=true;
    private int urlKeyRevision;
    private LegacyReceiverSession parkedNative,detachingNative;
    private int outputEpoch;
    private float systemGain,airplayGain=1;
    private LegacyVolumePolicy volume;
    private boolean diagnosticsScheduled;
    private final Runnable diagnosticsTick=new Runnable() {
        @Override public void run() {
            diagnosticsScheduled=false;
            if(destroyed)return;
            if(prefs.benchmarkLog()) {
                LegacyDiagnostics sample=diagnostics();
                if(sample.hasMedia()) {
                    String message=sample.benchmark();
                    android.util.Log.i("BENCHMARK",message);record(message);
                }
            }
            publish();
        }
    };
    LegacyDiagnostics diagnostics() {
        io.buzincast.fireos3probe.LegacyRelayPlayback playback=relay==null?null:relay.playback();
        LegacyReceiverSession receiver=stopping?null:session;
        boolean relayActive=playback!=null && !playback.closed;
        io.buzincast.fireos3probe.LegacyVideoStats.Snapshot videoStats=relayActive?playback.videoStats():
            receiver!=null && receiver.mirroring() && !urlRequested?receiver.videoStats():null;
        io.buzincast.fireos3probe.LegacyAudioStats audioStats=!relayActive && receiver!=null && !urlRequested?receiver.audioStats():null;
        int clients=relayActive?1:receiver==null?0:receiver.connectionCount();
        int receiverVolume=0,senderVolume=0;
        if(audioStats!=null) {
            AudioManager audio=(AudioManager)getSystemService(AUDIO_SERVICE);
            int max=Math.max(1,audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
            receiverVolume=Math.round(100f*audio.getStreamVolume(AudioManager.STREAM_MUSIC)/max);
            senderVolume=Math.round(100*volume.client());
        }
        return new LegacyDiagnostics(videoStats,audioStats,relayActive?playback.width:width,
            relayActive?playback.height:height,clients,receiverVolume,senderVolume);
    }
    void refreshDiagnostics() {if(!destroyed)publish();}
    void refreshAudioDecoderPolicy() {
        if(destroyed)return;
        if(session!=null && !stopping)session.configureAudioDecoderPolicy(prefs.audioDecoderPolicy());
        publish();
    }
    void refreshAudioOutput() {
        if(destroyed)return;
        if(session!=null && !stopping)session.configureAudioOutput(prefs.outputBufferFrames(),prefs.lowLatency());
        publish();
    }
    private void scheduleDiagnostics() {
        boolean active=relay.receiving() || !stopping && session!=null &&
            (session.connectionCount()>0 || session.mirroring() || session.audioActive());
        boolean needed=!destroyed && active && (prefs.benchmarkLog() || observer!=null && prefs.debugEnabled());
        if(needed && !diagnosticsScheduled) {diagnosticsScheduled=true;main.postDelayed(diagnosticsTick,1000);}
        else if(!needed && diagnosticsScheduled) {diagnosticsScheduled=false;main.removeCallbacks(diagnosticsTick);}
    }

    private LegacyDacp.State volumePeer=LegacyDacp.inactive();
    private final Runnable volumePoll=new Runnable() {
        @Override public void run() {
            if(destroyed || stopping || session==null || session.connectionCount()==0)return;
            float previous=volume.receiver();
            updateVolumeOwner();volume.poll(SystemClock.elapsedRealtime());
            if(previous!=volume.receiver() && observer!=null)publish();
            main.postDelayed(this,200);
        }
    };
    private boolean ownsAirplayVolume() {
        return !stopping && session!=null && session.connectionCount()>0 &&
            (!urlRequested || urlOwner==Protocol.AIRPLAY) && !relay.receiving();
    }
    private void updateVolumeOwner() {
        boolean active=ownsAirplayVolume();
        LegacyDacp.State next=active?session.controls():LegacyDacp.inactive();
        if(active && volumePeer.identified && !volumePeer.sameSender(next))volume.senderChanged();
        volumePeer=next;
        volume.connected(active);
    }
    void adjustVolume(LegacyDacp.State expected,boolean sender,float fraction,int direction) {
        if(!ownsAirplayVolume() || urlRequested || session.mirroring() || !visible || destroyed)return;
        updateVolumeOwner();
        if(sender) {
            if(!volumePeer.ready || !volumePeer.sameSender(expected) || !expected.ready)return;
            if(direction==0)volume.setClient(fraction,SystemClock.elapsedRealtime());
            else volume.stepClient(direction,SystemClock.elapsedRealtime());
        } else {
            AudioManager audio=(AudioManager)getSystemService(AUDIO_SERVICE);
            int stream=AudioManager.STREAM_MUSIC;
            try {
                int flags=audio.isWiredHeadsetOn() || audio.isBluetoothA2dpOn() || audio.isBluetoothScoOn()?AudioManager.FLAG_SHOW_UI:0;
                if(direction==0) {
                    int percent=Math.max(0,Math.min(100,Math.round(fraction*100)));
                    audio.setStreamVolume(stream,percent*audio.getStreamMaxVolume(stream)/100,flags);
                } else audio.adjustStreamVolume(stream,direction>0?AudioManager.ADJUST_RAISE:AudioManager.ADJUST_LOWER,flags);
            } catch(RuntimeException unavailable) {record("Receiver volume unavailable: "+unavailable.getClass().getSimpleName());}
            volume.poll(SystemClock.elapsedRealtime());
        }
        publish();
    }
    private void applyUrlGain() {
        if(urlPlayer!=null && !urlStopping)urlPlayer.gain(urlGain*(urlOwner==Protocol.AIRPLAY?airplayGain:1));
    }
    private void endVolume() {main.removeCallbacks(volumePoll);if(volume!=null)volume.connected(false);}
    private LegacyReceiverSession urlStreamSession,nativeUrlSession;
    private long urlStreamEpoch,nativeUrlToken;
    private float urlGain=1,urlSpeed=1;
    private Exception urlFailure;
    private Protocol urlOwner;
    private FCastReceiver fcast;
    private volatile int fcastEpoch;
    private boolean fcastClosing;
    private LegacyNetwork fcastNetwork;
    private String fcastName;
    private boolean fcastApproval;
    private DlnaReceiver dlna;
    private volatile int dlnaEpoch;
    private boolean dlnaClosing;
    private LegacyNetwork dlnaNetwork;
    private String dlnaName;
    private boolean dlnaApproval;
    private CastV2Receiver castV2;
    private volatile int castEpoch;
    private boolean castClosing,castApproval;
    private LegacyNetwork castNetwork;
    private String castName;
    private static final class NetworkState {
        final Protocol owner;
        final boolean active;
        final PlaybackInfo info;
        NetworkState(Protocol owner,boolean active,PlaybackInfo info) {this.owner=owner;this.active=active;this.info=info;}
    }
    private static final NetworkState EMPTY_NETWORK=new NetworkState(null,false,new PlaybackInfo(0,0,false,1,false,false));
    private volatile NetworkState networkState=EMPTY_NETWORK;
    private final ExecutorService protocolWorker=Executors.newSingleThreadExecutor(action->new Thread(action,"buzin-legacy-protocols"));
    LegacyUrlPlayer.State urlState() {
        if(!urlRequested || urlStopping || urlPlayer==null)return null;
        LegacyUrlPlayer.State state=urlPlayer.state();return state.generation==urlGeneration?state:null;
    }
    private LegacyUrlPlayer.State ownedUrl(Object owner,LegacyUrlPlayer.State expected) {
        if(destroyed || !visible || client!=owner || pendingUrl!=null || expected==null)return null;
        LegacyUrlPlayer.State current=urlState();
        return current!=null && current.phase==LegacyUrlPlayer.Phase.READY && current.itemId==expected.itemId?current:null;
    }
    void scrubUrl(Object owner,LegacyUrlPlayer.State expected,long positionMs) {
        LegacyUrlPlayer.State current=ownedUrl(owner,expected);
        if(current==null || !current.seekable || current.durationMs!=expected.durationMs)return;
        urlPlayer.scrub(expected,positionMs);
    }
    void toggleUrl(Object owner,LegacyUrlPlayer.State expected,boolean playing) {
        if(ownedUrl(owner,expected)!=null)control(playing?LegacyDacp.Command.PLAY:LegacyDacp.Command.PAUSE,null);
    }
    void localSpeed(Object owner,LegacyUrlPlayer.State expected,float rate) {
        if(ownedUrl(owner,expected)!=null)urlPlayer.localSpeed(expected,rate);
    }
    void skipSilence(Object owner,LegacyUrlPlayer.State expected,boolean enabled) {
        if(ownedUrl(owner,expected)!=null)urlPlayer.skipSilence(expected,enabled);
    }
    long subtitleSession() {return urlRequested && !urlStopping?urlRequestEpoch:0;}
    void beginSubtitlePicker(long expected) {
        if(expected==0 || expected!=subtitleSession())return;
        subtitlePicker=expected;main.removeCallbacks(subtitlePickerTimeout);main.postDelayed(subtitlePickerTimeout,5*60*1000);
    }
    void endSubtitlePicker() {if(subtitlePicker==0)return;subtitlePicker=0;main.removeCallbacks(subtitlePickerTimeout);reconcile();}
    void subtitle(android.net.Uri uri,long expected) {
        if(destroyed || expected==0 || expected!=subtitleSession() || urlPlayer==null)return;
        LegacyUrlPlayer owner=urlPlayer;long generation=urlGeneration;
        if(uri==null) {owner.subtitle(generation,null,null);return;}
        subtitleWorker.execute(()-> {
            try {
                kotlin.Pair<byte[],String> imported=LegacySubtitleImport.read(this,uri);
                main.post(()-> {if(!destroyed && expected==subtitleSession() && owner==urlPlayer)owner.subtitle(generation,imported.getFirst(),imported.getSecond());});
            }catch(Exception error) {
                main.post(()-> {if(!destroyed && expected==subtitleSession() && owner==urlPlayer)
                    android.widget.Toast.makeText(this,R.string.subtitle_load_failed,android.widget.Toast.LENGTH_LONG).show();});
            }
        });
    }
    LegacyMedia.State mediaState() {return urlRequested || relay!=null && relay.receiving() || session==null || stopping || session.mirroring()?LegacyMedia.inactive():session.media();}
    private LegacyDacp.State controlState() {return urlRequested || relay!=null && relay.receiving() || session==null || stopping || session.mirroring()?LegacyDacp.inactive():session.controls();}

    static void dispatch(Context context,String action) {
        Intent intent=new Intent(context,LegacyReceiverService.class).setAction(action);
        if(Build.VERSION.SDK_INT>=26)Api26.start(context,intent);else context.startService(intent);
    }
    @Override public void onCreate() {
        super.onCreate();prefs=new LegacyPreferences(this);name=prefs.name();
        approvalConfigured=prefs.approveConnections();
        pinConfigured=prefs.requirePin();newConnectionConfigured=prefs.allowNewConnections();usbConfigured=prefs.usbOnly();
        capture=new LegacyMirrorCapture(this,()->main.post(()-> {if(!destroyed)publish();}),BuildConfig.RECORDING_ENABLED);
        relay=new LegacyRelay(this,()->main.post(this::relayChanged),()-> {
            LegacyReceiverSession current=session;
            return relayAvailable && (current==null || !current.mirroring() && !current.audioActive() && current.connectionCount()==0);
        });
        downloads=new LegacyDownloads(this,()->main.post(()-> {
            if(destroyed)return;
            io.buzincast.fireos3probe.LegacyUrlDownload.State state=downloads.state();
            if(state!=null && downloadNotice!=state.phase) {
                downloadNotice=state.phase;
                if(state.phase==io.buzincast.fireos3probe.LegacyUrlDownload.Phase.SAVED || state.phase==io.buzincast.fireos3probe.LegacyUrlDownload.Phase.FAILED)
                    android.widget.Toast.makeText(this,downloads.message(),android.widget.Toast.LENGTH_LONG).show();
            }
            reconcile();
        }),BuildConfig.VIDEO_DOWNLOAD_ENABLED);
        AudioManager audio=(AudioManager)getSystemService(AUDIO_SERVICE);
        volume=new LegacyVolumePolicy(new LegacyVolumePolicy.Output() {
            public int index() {return audio.getStreamVolume(AudioManager.STREAM_MUSIC);}
            public int maximum() {return audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);}
            public void index(int value) {
                try {audio.setStreamVolume(AudioManager.STREAM_MUSIC,value,0);}
                catch(RuntimeException unavailable) {record("AirPlay volume unavailable: "+unavailable.getClass().getSimpleName());}
            }
            public void gain(float gain) {
                airplayGain=gain<0?1:gain;
                if(session!=null)session.clientVolumeGain(gain);
                applyUrlGain();
            }
            public boolean step(int direction) {
                LegacyReceiverSession current=session;
                return ownsAirplayVolume() && current.volumeStep(volumePeer,direction);
            }
        });
        volume.configure(prefs.syncClientVolume());
        systemMedia=new LegacySystemMedia(this,new LegacySystemMedia.Sink() {
            @Override public void command(LegacyDacp.Command command) {control(command,null);}
            @Override public void gain(float gain) {
                systemGain=gain;
                if(session!=null)session.audioFocusGain(urlRequested || relay.receiving()?0:gain);
                if(urlPlayer!=null && !urlStopping)urlPlayer.focusGain(gain);
                if(relay.playback()!=null)relay.playback().gain(gain);
            }
            @Override public void stopLocal() {stopUrl();}
            @Override public void failure(RuntimeException error) {record("System media: "+error.getClass().getSimpleName());}
            @Override public void changed() {publish();}
        });
        LegacySettingChanges.register(settingsListener);
    }
    static void mediaButton(Context context,KeyEvent event,int epoch) {
        Intent command=new Intent(context,LegacyReceiverService.class).setAction(Intent.ACTION_MEDIA_BUTTON)
            .putExtra(Intent.EXTRA_KEY_EVENT,event).putExtra("media_epoch",epoch);
        if(Build.VERSION.SDK_INT>=26)Api26.start(context,command);else context.startService(command);
    }
    @Override public void onConfigurationChanged(android.content.res.Configuration configuration) {
        super.onConfigurationChanged(configuration);
        updateAutomaticDisplay(configuration.orientation);
    }
    private void updateAutomaticDisplay(int orientation) {
        if(!running || stopping || session==null || !"auto".equals(prefs.resolution()))return;
        io.buzincast.fireos3probe.ReceiverOptions effective=prefs.options(orientation);
        if(session.updateDisplaySize(effective.width,effective.height,effective.fps))publish();
    }
    @Override public IBinder onBind(Intent intent) {return binder;}
    @Override public int onStartCommand(Intent intent,int flags,int startId) {
        // A stale notification can start a new service process. Never open a
        // receiver or change its saved start policy in response to a stop tap.
        String action=intent==null?null:intent.getAction();
        if(STOP_CAPTURE.equals(action) || intent!=null && "buzin-capture".equals(intent.getScheme())) {
            if(!promoted)stopSelfResult(startId);
            else if(BuildConfig.RECORDING_ENABLED && STOP_CAPTURE.equals(action) && notifiedCapture!=null &&
                    captureUri(notifiedCapture).equals(intent.getData()))
                capture.stopIfArmed(notifiedCapture.armId);
            return desired && (prefs.background() || bootSession)?START_STICKY:START_NOT_STICKY;
        }
        // Fulfil startForegroundService's deadline before doing network work.
        promote();
        if(action==null) {if(!opened) {desired=prefs.serviceRequested();bootSession=prefs.bootAutoStart();opened=true;}}
        else if(OPEN.equals(action)) {if(!opened) {desired=prefs.autoStart();opened=true;}}
        else if(RELAY.equals(action)) {opened=true;}
        else if(START.equals(action)) {desired=true;opened=true;failure=null;urlFailure=null;resetRetries();}
        else if(STOP.equals(action)) {pinCode=null;approval.close();desired=false;opened=true;bootSession=false;failure=null;urlFailure=null;downloads.cancel();relay.stop();stopUrl();}
        else if(BOOT.equals(action)) {desired=prefs.bootAutoStart();bootSession=desired;opened=true;}
        else if(RESTART.equals(action))restartReceiver();
        else if(CONFIGURE.equals(action))configureReceiver();
        else if(Intent.ACTION_MEDIA_BUTTON.equals(action)) {
            Object event=intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
            if(event instanceof KeyEvent && systemMedia.key((KeyEvent)event,intent.getIntExtra("media_epoch",-1)))urlKeyRevision++;
        }
        prefs.serviceRequested(desired);reconcile();
        return desired && (prefs.background() || bootSession)?START_STICKY:START_NOT_STICKY;
    }
    private void restartReceiver() {
        name=prefs.name();resetRetries();
        if(session!=null)stopNative();
    }
    private void configureReceiver() {
        approval.close();
        if(usbConfigured!=prefs.usbOnly()) {
            // An explicit discovery-mode change is not an unexpected network
            // failure: stop the old advertisement and start a fresh scan.
            usbConfigured=prefs.usbOnly();closeWatcher();failure=null;
            relay.stop();if(session!=null)stopNative();
            if(urlRequested)stopUrl();
        }
        if(approvalConfigured!=prefs.approveConnections() || pinConfigured!=prefs.requirePin() || newConnectionConfigured!=prefs.allowNewConnections()) {
            approvalConfigured=prefs.approveConnections();
            pinConfigured=prefs.requirePin();newConnectionConfigured=prefs.allowNewConnections();pinCode=null;
            if(session!=null)stopNative();
        } else if(wanted())approval.open();
        volume.configure(prefs.syncClientVolume());
        configureAudio();
    }
    private void configureAudio() {
        if(session!=null && !stopping) {
            io.buzincast.fireos3probe.ReceiverOptions options=prefs.options();
            session.configureAudioBuffer(options.cushionMs,options.percentile);
            session.configureAudioOutput(options.outputBufferFrames,options.lowLatency);
            session.configureAudioDecoderPolicy(options.audioDecoderPolicy);
        }
    }
    private void externalSetting(String key,boolean restart) {
        if(destroyed)return;
        // Access or discovery changes also retire clients and the old network
        // watcher. A live volume/buffer change must not revoke a pending approval.
        switch(key) {
            case "usb_only": case "approve_connections": case "allow_new_conn": case "require_pin":
                configureReceiver();
                break;
            case "sync_client_volume":
                volume.configure(prefs.syncClientVolume());
                publish();return;
            case "audio_auto_buffer": case "audio_adaptive_step": case "audio_cushion_ms":
            case "low_latency": case "oboe_buffer_frames": case "force_sw_alac": case "force_sw_aac":
                configureAudio();
                publish();return;
            case "run_in_background": case "network_recovery":
                break;
            default:
                if(!restart) {publish();return;}
                restartReceiver();
        }
        reconcile();
    }
    void attach(Object owner,Observer listener) {
        if(client!=owner) {target=null;bindSurface();}
        client=owner;observer=listener;visible=true;bootSession=false;reconcile();
    }
    void showSurface(Object owner,TextureTarget next) {
        if(client!=owner || target==next)return;
        target=next;bindSurface();
    }
    void control(LegacyDacp.Command command,Runnable failed) {
        if(urlRequested) {
            // URL seeks are discrete. A remote seek-key release must not acquire
            // audio focus or resume playback; RESUME belongs to native DACP.
            if(command==LegacyDacp.Command.RESUME || command==LegacyDacp.Command.NEXT || command==LegacyDacp.Command.PREVIOUS)return;
            if(pendingUrl!=null && (command==LegacyDacp.Command.PLAY || command==LegacyDacp.Command.PAUSE)) {
                if(!systemMedia.prepare(command)) {if(failed!=null)failed.run();return;}
                urlPlay=command==LegacyDacp.Command.PLAY;publish();return;
            }
            if(urlPlayer==null || urlStopping || !systemMedia.prepare(command)) {if(failed!=null)failed.run();return;}
            LegacyUrlPlayer.State state=urlState();
            switch(command) {
                case PLAY: urlPlayer.playing(true);break;
                case PAUSE: urlPlayer.playing(false);break;
                case FAST_FORWARD: case REWIND:
                    if(state!=null && state.durationMs>0)urlPlayer.seek(Math.min(LegacyUrlRequest.MAX_POSITION_MS,Math.min(state.durationMs,Math.max(0,state.positionMs+(command==LegacyDacp.Command.REWIND?-10000:10000)))));
                    break;
                case VOLUME_UP: case VOLUME_DOWN:
                    urlGain=Math.max(0,Math.min(1,urlGain+(command==LegacyDacp.Command.VOLUME_UP?.05f:-.05f)));applyUrlGain();break;
                default: break;
            }
            return;
        }
        if(session==null || stopping || session.mirroring())return;
        if(!systemMedia.prepare(command)) {if(failed!=null)failed.run();return;}
        int owner=generation;
        session.control(command,error->main.post(()-> {
            if(destroyed || owner!=generation || stopping)return;
            if(error!=null) {record("DACP "+command+": "+error.getClass().getSimpleName());if(failed!=null)failed.run();}
            publish();
        }));
    }
    void detach(Object owner) {
        if(client!=owner)return;
        client=null;observer=null;visible=false;target=null;bindSurface();reconcile();
    }
    private void bindSurface() {
        if(relayOutput) {
            if(relay.playback()!=null && (session==null || parkedNative==session)) {
                if(relayBoundPlayback==relay.playback() && relayBoundTarget==target)return;
                relayBoundPlayback=relay.playback();relayBoundTarget=target;
                if(target==null)relay.surface(null,null);else {TextureTarget owned=target;relay.surface(owned.acquire(),owned::retired);}
            }
            return;
        }
        if(urlRequested) {
            if(urlPlayer!=null && !urlStopping) {
                if(target==null)urlPlayer.surface(null,null);
                else {TextureTarget owned=target;urlPlayer.surface(owned.acquire(),owned::retired);}
            }
            return;
        }
        if(session==null)return;
        if(target==null)session.setVideoSurface(null,null);
        else {TextureTarget owned=target;session.setVideoSurface(owned.acquire(),owned::retired);}
    }
    private void prepareUrlOutput() {
        if(urlStopping)return;
        LegacyReceiverSession nativeOwner=session;
        if(nativeOwner!=null && parkedNative!=nativeOwner) {
            if(detachingNative==nativeOwner)return;
            detachingNative=nativeOwner;int owner=++outputEpoch;
            nativeOwner.audioFocusGain(0);
            nativeOwner.detachMediaOutput(()->main.post(()-> {
                if(destroyed || owner!=outputEpoch)return;
                detachingNative=null;
                if(session==nativeOwner)parkedNative=nativeOwner;
                if(urlRequested && !urlStopping)reconcile();
            }));
            return;
        }
        startPendingUrl();
    }
    private void restoreNativeOutput() {
        ++outputEpoch;parkedNative=detachingNative=null;
        if(session!=null) {session.audioFocusGain(systemGain);session.resumeMediaOutput();}
        bindSurface();
    }
    private boolean wanted() {return (desired || urlRequested || relay!=null && relay.engaged() || downloads!=null && downloads.active()) && (visible || prefs.background() || bootSession || subtitlePicker!=0);}
    /** Internal protocol entry point. Validate before disturbing the active receiver. */
    void loadUrl(LegacyUrlRequest request) {
        loadUrl(request,Protocol.LOCAL);
    }
    private void loadUrl(LegacyUrlRequest request,Protocol protocol) {
        if(request==null)throw new IllegalArgumentException("Missing media request");
        if(destroyed || !(visible || prefs.background() || subtitlePicker!=0))throw new IllegalStateException("Receiver is unavailable");
        relay.stop();
        currentUrlRequest=request;
        urlRequestEpoch++;pendingUrl=request;urlPlay=true;urlRequested=true;urlFailure=null;urlGain=urlSpeed=1;urlOwner=protocol;
        updateVolumeOwner();urlStreamSession=session;urlStreamEpoch=session==null?0:session.streamEpoch();
        if(protocol!=Protocol.LOCAL)launchReceiverIfRequested();
        reconcile();
    }
    private void startPendingUrl() {
        if(pendingUrl==null || urlStopping)return;
        if(urlPlayer==null) {
            final int owner=++urlInstance;
            urlPlayer=new LegacyUrlPlayer(this,state->main.post(()-> {
                if(destroyed || owner!=urlInstance)return;
                if(urlStopping) {
                    if(state.phase!=LegacyUrlPlayer.Phase.CLOSED)return;
                    urlPlayer=null;urlStopping=false;urlGeneration=0;
                    // Stop followed immediately by Play keeps only the latest
                    // validated request, without reattaching native output in between.
                    if(pendingUrl!=null && state.failure==null) {reconcile();return;}
                    pendingUrl=null;urlRequested=false;urlOwner=null;
                    restoreNativeOutput();if(session==null || stopping)releaseWakeLock();
                    if(state.failure!=null) {urlFailure=state.failure;desired=false;prefs.serviceRequested(false);}
                    reconcile();return;
                }
                if(state.generation!=urlGeneration)return;
                if(state.phase==LegacyUrlPlayer.Phase.FAILED) {
                    urlFailure=state.failure;record("URL player: "+state.failure.getClass().getSimpleName());
                    if(urlOwner==Protocol.FCAST && fcast!=null)fcast.playbackError(getString(R.string.error_label));
                    stopUrl();
                } else if(state.phase==LegacyUrlPlayer.Phase.ENDED) {
                    stopUrl();
                } else {
                    publish();
                }
            }));
            acquireWakeLock();urlPlayer.focusGain(systemGain);bindSurface();
        }
        LegacyUrlRequest request=pendingUrl;pendingUrl=null;
        applyUrlGain();urlGeneration=urlPlayer.load(request,urlPlay);urlPlayer.speed(urlSpeed);
    }
    void urlSpeed(float speed) {
        if(Float.isNaN(speed) || Float.isInfinite(speed) || speed<.25f || speed>4)throw new IllegalArgumentException("Invalid playback speed");
        if(!urlRequested)return;
        urlSpeed=speed;if(urlPlayer!=null && !urlStopping)urlPlayer.speed(speed);
    }
    void stopUrl() {
        pendingUrl=null;
        if(!urlRequested || urlStopping)return;
        if(urlPlayer==null) {urlRequested=false;urlOwner=null;restoreNativeOutput();reconcile();return;}
        urlStopping=true;urlPlayer.close();publish();
    }
    private void resetRetries() {main.removeCallbacks(retry);main.removeCallbacks(stable);reconnect.resetRetries();}
    private void closeWatcher() {
        main.removeCallbacks(retry);main.removeCallbacks(stable);
        if(watcher!=null) {watcher.close();watcher=null;}
        selectedNetwork=null;reconnect.clear();recovering=false;
    }
    private void networkChanged(String key,LegacyNetwork network) {
        boolean hadNetworkState=reconnect.initialized(),changed=reconnect.observe(key);
        selectedNetwork=network;
        if(!changed)return;
        resetRetries();failure=null;
        if(hadNetworkState) {
            relay.stop();
            recovering=desired || session!=null;record(getString(network==null?R.string.network_waiting:R.string.network_available));
            if(!prefs.usbOnly() && !prefs.networkRecovery() && (desired || session!=null)) {
                desired=false;prefs.serviceRequested(false);
                failure=new java.net.SocketException("Local network changed; start the receiver again");
            }
            if(session!=null)stopNative();
        }
        reconcile();
    }
    private void reconcile() {
        if(destroyed)return;
        if((visible || wanted()) && watcher==null)watcher=new LegacyNetworkWatcher(this,main,prefs.usbOnly(),this::networkChanged);
        if(desired && wanted() && reconnect.initialized() && !reconnect.online() && !prefs.usbOnly() && !prefs.networkRecovery()) {
            desired=false;prefs.serviceRequested(false);failure=new java.net.SocketException("No local network is available");
        }
        if(wanted()) {
            promote();
            if(session==null && desired) {
                busy=!reconnect.initialized();
                if(reconnect.canStart(SystemClock.elapsedRealtime()))startNative();
            }
            if(urlRequested && !relayOutput)prepareUrlOutput();
            else if(relayOutput && relay.state().getReceiving())prepareRelayOutput();
        } else {
            relay.stop();
            if(!visible)closeWatcher();
            if(urlRequested)stopUrl();
            else if(session!=null)stopNative();else {busy=false;demote();stopSelf();}
        }
        reconcileFcast();
        reconcileDlna();
        reconcileCast();
        publish();
    }
    private void reconcileFcast() {
        boolean enabled=wanted() && reconnect.online() && selectedNetwork!=null && !prefs.usbOnly() && prefs.fcast();
        if(fcast!=null && (!enabled || !selectedNetwork.equals(fcastNetwork) || !prefs.name().equals(fcastName) || prefs.approveConnections()!=fcastApproval)) {
            FCastReceiver previous=fcast;fcast=null;fcastClosing=true;fcastEpoch++;
            if(urlOwner==Protocol.FCAST)stopUrl();
            protocolWorker.execute(()-> {
                try {previous.close();}
                catch(RuntimeException error) {main.post(()-> {if(!destroyed)record("FCast shutdown: "+error.getClass().getSimpleName());});}
                finally {main.post(()-> {fcastClosing=false;if(!destroyed)reconcile();});}
            });
        }
        if(enabled && fcast==null && !fcastClosing) {
            int owner=++fcastEpoch;
            fcastNetwork=selectedNetwork;fcastName=prefs.name();
            fcastApproval=prefs.approveConnections();
            fcast=new FCastReceiver(this,new NetworkPlayback(Protocol.FCAST,owner),fcastName,message-> {
                // Shared transport log text may contain a LAN address; keep it out
                // of the diagnostics/screenshots exported from the app.
                main.post(()-> {if(!destroyed && owner==fcastEpoch && message.contains("failed"))record("FCast: "+getString(R.string.error_label));});
                return Unit.INSTANCE;
            },46899);
            fcast.start();
        }
    }
    private void reconcileDlna() {
        boolean enabled=wanted() && reconnect.online() && selectedNetwork!=null && !prefs.usbOnly() && prefs.dlna();
        if(dlna!=null && (!enabled || !selectedNetwork.equals(dlnaNetwork) || !prefs.name().equals(dlnaName) || prefs.approveConnections()!=dlnaApproval)) {
            DlnaReceiver previous=dlna;dlna=null;dlnaClosing=true;dlnaEpoch++;
            if(urlOwner==Protocol.DLNA)stopUrl();
            protocolWorker.execute(()-> {
                try {previous.close();}
                catch(RuntimeException error) {main.post(()-> {if(!destroyed)record("DLNA shutdown: "+error.getClass().getSimpleName());});}
                finally {main.post(()-> {dlnaClosing=false;if(!destroyed)reconcile();});}
            });
        }
        if(enabled && dlna==null && !dlnaClosing) {
            int owner=++dlnaEpoch;dlnaNetwork=selectedNetwork;dlnaName=prefs.name();
            dlnaApproval=prefs.approveConnections();
            dlna=new DlnaReceiver(this,new NetworkPlayback(Protocol.DLNA,owner),dlnaName,message-> {
                main.post(()-> {if(!destroyed && owner==dlnaEpoch && message.contains("failed"))record("DLNA: "+getString(R.string.error_label));});
                return Unit.INSTANCE;
            });
            dlna.start();
        }
    }
    private void reconcileCast() {
        boolean enabled=wanted() && reconnect.online() && selectedNetwork!=null && !prefs.usbOnly() && prefs.castV2();
        if(castV2!=null && (!enabled || !selectedNetwork.equals(castNetwork) || !prefs.name().equals(castName) || prefs.approveConnections()!=castApproval)) {
            CastV2Receiver previous=castV2;castV2=null;castClosing=true;castEpoch++;
            if(urlOwner==Protocol.CAST_V2)stopUrl();
            protocolWorker.execute(()-> {
                try {previous.close();}
                finally {main.post(()-> {castClosing=false;if(!destroyed)reconcile();});}
            });
        }
        if(enabled && castV2==null && !castClosing) {
            int owner=++castEpoch;castNetwork=selectedNetwork;castName=prefs.name();castApproval=prefs.approveConnections();
            CastV2Receiver current=new CastV2Receiver(this,new NetworkPlayback(Protocol.CAST_V2,owner),castName,message-> {
                main.post(()-> {if(!destroyed && owner==castEpoch && message.contains("failed"))record("Cast V2: "+getString(R.string.error_label));});
                return Unit.INSTANCE;
            });castV2=current;
            // API17 has no AndroidKeyStore. Generate/load its software identity off main.
            protocolWorker.execute(()-> {if(!destroyed && owner==castEpoch)current.start();});
        }
    }
    /** Commands run on main; transport workers read an immutable published snapshot. */
    private final class NetworkPlayback implements ReceiverPlaybackPort {
        private final int owner;
        private final Protocol kind;
        NetworkPlayback(Protocol kind,int owner) {this.kind=kind;this.owner=owner;}
        private boolean valid() {return !prefs.usbOnly() && owner==(kind==Protocol.FCAST?fcastEpoch:kind==Protocol.DLNA?dlnaEpoch:castEpoch);}
        private void current() {if(!valid() || destroyed)throw new IllegalStateException("Receiver was replaced");}
        private void owns(Protocol protocol) {
            current();if(protocol!=kind || urlOwner!=protocol || !urlRequested || urlStopping && pendingUrl==null)throw new IllegalStateException("No owned media is playing");
        }
        @Override public int getActiveConnections() {
            if(!valid())return 1;
            LegacyReceiverSession receiver=session;
            return receiver==null?0:Math.max(receiver.connectionCount(),
                receiver.mirroring() || receiver.audioActive() || receiver.media().active || receiver.controls().identified?1:0);
        }
        @Override public boolean getRelayReceiving() {return relay.receiving();}
        @Override public Protocol getMediaOwner() {return valid()?networkState.owner:null;}
        @Override public boolean getMediaActive() {return valid() && networkState.active;}
        @Override public PlaybackInfo getPlaybackInfo() {return valid()?networkState.info:EMPTY_NETWORK.info;}
        @Override public boolean authorize(String protocol,String peer) {
            if(!valid() || !(kind==Protocol.FCAST?prefs.fcast():kind==Protocol.DLNA?prefs.dlna():prefs.castV2()))return false;
            try {
                java.net.InetAddress address=java.net.InetAddress.getByName(peer);
                if(!address.isSiteLocalAddress() && !address.isLoopbackAddress())return false;
                return authorizeConnection(kind==Protocol.FCAST?"FCast":kind==Protocol.DLNA?"DLNA":"Cast V2",peer) && valid() && !destroyed;
            }
            catch(java.net.UnknownHostException invalid) {return false;}
        }
        @Override public void load(MediaRequest request) {
            current();if(request.getProtocol()!=kind || getActiveConnections()!=0)throw new IllegalStateException("Another receiver session is active");
            float seconds=request.getTime();
            if(Float.isNaN(seconds) || Float.isInfinite(seconds) || seconds<0 || seconds*1000.0>LegacyUrlRequest.MAX_POSITION_MS)throw new IllegalArgumentException("Unsupported media position");
            LegacyUrlRequest media=new LegacyUrlRequest(request.getLocation(),(long)(seconds*1000.0),request.getHeaders(),request.getMime());
            PhotoActivity.Companion.closePhoto();loadUrl(media,request.getProtocol());
        }
        @Override public void stop(Protocol protocol) {owns(protocol);stopUrl();}
        @Override public void playing(Protocol protocol,boolean playing) {owns(protocol);control(playing?LegacyDacp.Command.PLAY:LegacyDacp.Command.PAUSE,null);}
        @Override public void seek(Protocol protocol,float seconds) {
            owns(protocol);
            if(Float.isNaN(seconds) || Float.isInfinite(seconds) || seconds<0 || seconds*1000.0>LegacyUrlRequest.MAX_POSITION_MS)throw new IllegalArgumentException("Unsupported media position");
            long position=(long)(seconds*1000.0);
            if(pendingUrl!=null)pendingUrl=pendingUrl.withPosition(position);
            else if(urlPlayer!=null && !urlStopping)urlPlayer.seek(position);
        }
        @Override public void gain(Protocol protocol,float gain) {
            owns(protocol);
            if(Float.isNaN(gain) || Float.isInfinite(gain) || gain<0 || gain>1)throw new IllegalArgumentException("Invalid media gain");
            urlGain=gain;applyUrlGain();
        }
        @Override public void speed(Protocol protocol,float speed) {
            owns(protocol);
            urlSpeed(speed);
        }
        @Override public void photo(String location) {
            current();if(kind!=Protocol.DLNA || getActiveConnections()!=0)throw new IllegalStateException("Photo receiver is unavailable");
            String validated=new LegacyUrlRequest(location,0,null).location;
            stopUrl();
            startActivity(new Intent(LegacyReceiverService.this,PhotoActivity.class).putExtra("url",validated)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_SINGLE_TOP));
        }
    }
    private void startNative() {
        approval.open();volume.configure(prefs.syncClientVolume());
        main.removeCallbacks(retry);main.removeCallbacks(stable);
        busy=true;stopping=false;failure=null;name=prefs.name();final int owner=++generation;
        acquireWakeLock();
        session=new LegacyReceiverSession(this,null,prefs::identity,new LegacyReceiverSession.Listener() {
            private boolean connected;
            @Override public void pin(String code) {post(()-> {
                if(stopping || !prefs.requirePin())return;
                pinCode=code;publish();
                if(code!=null && !visible)startActivity(new Intent(LegacyReceiverService.this,LegacyActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP));
            });}
            @Override public boolean authorize(String peer) {
                return owner==generation && !stopping && !destroyed && authorizeConnection("AirPlay",peer)
                    && owner==generation && !stopping && !destroyed;
            }
            private void post(Runnable action) {main.post(()-> {if(!destroyed && owner==generation)action.run();});}
            @Override public void ready(String receiverName) {post(()-> {
                if(stopping)return;running=true;busy=false;name=receiverName;record(getString(R.string.diag_receiver_running));
                // A display change while DNS-SD was starting must not leave
                // the automatically selected mode stale for the next sender.
                updateAutomaticDisplay(getResources().getConfiguration().orientation);
                if(recovering) {record(getString(R.string.network_recovered));recovering=false;}
                main.removeCallbacks(stable);main.postDelayed(stable,30000);publish();
            });}
            @Override public void failed(Exception error) {post(()-> {
                if(stopping)return;
                pinCode=null;
                if(nativeUrlSession==session && urlOwner==Protocol.AIRPLAY)stopUrl();
                main.removeCallbacks(stable);failure=error;record(error.getClass().getSimpleName()+": "+error.getMessage());
                if(!prefs.networkRecovery() || error.getCause() instanceof LinkageError) {
                    desired=false;prefs.serviceRequested(false);main.removeCallbacks(retry);
                } else {
                    recovering=true;long delay=reconnect.failed(SystemClock.elapsedRealtime());
                    main.removeCallbacks(retry);if(delay>=0)main.postDelayed(retry,delay);
                }
                publish();
            });}
            @Override public void stopped() {post(()-> {
                pinCode=null;
                if(nativeUrlSession==session && urlOwner==Protocol.AIRPLAY)stopUrl();
                endVolume();session=null;parkedNative=detachingNative=null;++outputEpoch;
                running=busy=video=stopping=false;width=height=0;if(!urlRequested)releaseWakeLock();
                record(getString(R.string.server_stopped));reconcile();
            });}
            @Override public void videoStarted() {post(()-> {if(!stopping) {video=true;publish();}});}
            @Override public void videoStopped() {post(()-> {video=false;publish();});}
            @Override public void streamChanged() {post(()-> {
                if(stopping)return;
                boolean nowConnected=session!=null && session.connectionCount()>0;
                if(nowConnected && !connected)launchReceiverIfRequested();
                connected=nowConnected;
                if(relay.receiving() && session!=null && (session.mirroring() || session.audioActive() || session.connectionCount()>0))relay.stop();
                if(session!=null && (session.mirroring() || session.audioActive()))pinCode=null;
                if(urlRequested && session!=null && (session!=urlStreamSession || session.streamEpoch()>urlStreamEpoch) &&
                    (session.mirroring() || session.audioActive()))stopUrl();
                publish();
            });}
            @Override public void connectionChanged(int count) {post(()-> {
                if(stopping)return;
                if(count==0)endVolume();
                else if(count==1) {
                    updateVolumeOwner();main.removeCallbacks(volumePoll);main.post(volumePoll);
                }
                publish();
            });}
            @Override public void senderVolumeChanged(float db) {post(()-> {
                if(ownsAirplayVolume()) {updateVolumeOwner();volume.sender(db,SystemClock.elapsedRealtime());publish();}
            });}
            @Override public double senderVolumeQuery(double raw) {
                return owner==generation && !stopping && !destroyed?volume.query():raw;
            }
            @Override public boolean acceptsUrl() {return true;}
            @Override public void urlPlay(long token,LegacyUrlRequest request) {post(()-> {
                if(stopping || session==null || failure!=null || session.isClosed()) {if(session!=null)session.finishUrl(token);return;}
                nativeUrlSession=session;nativeUrlToken=token;
                pinCode=null;
                try {PhotoActivity.Companion.closePhoto();loadUrl(request,Protocol.AIRPLAY);}
                catch(RuntimeException error) {
                    session.finishUrl(token);nativeUrlToken=0;nativeUrlSession=null;
                    record("Native URL: "+error.getClass().getSimpleName());publish();
                }
            });}
            private boolean ownsNativeUrl(long token) {return !stopping && nativeUrlSession==session && nativeUrlToken==token && urlRequested && urlOwner==Protocol.AIRPLAY;}
            @Override public void urlSeek(long token,float seconds) {post(()-> {
                if(!ownsNativeUrl(token))return;
                long position=(long)(seconds*1000.0);
                if(pendingUrl!=null)pendingUrl=pendingUrl.withPosition(position);
                else if(urlPlayer!=null && !urlStopping)urlPlayer.seek(position);
            });}
            @Override public void urlRate(long token,float rate) {post(()-> {
                if(!ownsNativeUrl(token))return;
                if(rate>0)urlSpeed(rate);
                control(rate>0?LegacyDacp.Command.PLAY:LegacyDacp.Command.PAUSE,null);
            });}
            @Override public void urlStop(long token) {post(()-> {if(ownsNativeUrl(token))stopUrl();});}
            @Override public void videoSize(int w,int h) {post(()-> {if(!stopping) {width=w;height=h;publish();}});}
            @Override public void controlsChanged() {post(()-> {
                if(stopping)return;
                updateVolumeOwner();
                Exception current=session==null?null:session.controls().failure;
                if(current!=null && current!=controlFailure)record("DACP: "+current.getClass().getSimpleName());
                controlFailure=current;publish();
            });}
            @Override public void mediaChanged() {post(()-> {
                if(stopping)return;
                Exception current=mediaState().failure;
                if(current!=null && current!=mediaFailure)record("Metadata: "+current.getClass().getSimpleName());
                mediaFailure=current;publish();
            });}
        },prefs.options(),selectedNetwork);
        session.capture(new LegacyReceiverSession.Capture() {
            public boolean active() {return capture.active() || relay.active();}
            public void video(byte[] bytes,long pts,int width,int height,boolean hevc) {capture.video(bytes,pts,width,height,hevc);relay.video(bytes,pts,width,height,hevc);}
            public void audio(short[] pcm,int offset,int count,long pts) {capture.audio(pcm,offset,count,pts);relay.audio(pcm,offset,count,pts);}
            public void ended() {capture.ended();relay.ended();}
        });session.audioFocusGain(0);bindSurface();session.start();
    }
    private void stopNative() {pinCode=null;approval.close();main.removeCallbacks(stable);video=false;if(!stopping) {stopping=busy=true;endVolume();session.stop();}}
    private void record(String text) {if(events.size()==100)events.removeFirst();events.addLast(text);}
    private void publish() {
        relayAvailable=(visible || prefs.background() || bootSession) && reconnect.online() && !urlRequested && !destroyed && !stopping;
        LegacyUrlPlayer.State url=urlState();
        boolean mediaPending=urlRequested && (!urlStopping || pendingUrl!=null);
        if(nativeUrlSession!=null) {
            if(!mediaPending || urlOwner!=Protocol.AIRPLAY || nativeUrlSession!=session) {
                nativeUrlSession.finishUrl(nativeUrlToken);nativeUrlSession=null;nativeUrlToken=0;
            } else {
                nativeUrlSession.urlPlayback(nativeUrlToken,url==null?0:url.positionMs,url==null?0:url.durationMs,
                    url!=null && url.playing?url.speed:0,url!=null && url.phase==LegacyUrlPlayer.Phase.READY,url==null || url.buffering);
            }
        }
        PlaybackInfo info=url==null?new PlaybackInfo(0,0,false,urlSpeed,false,mediaPending):
            new PlaybackInfo(url.positionMs,url.durationMs,url.playing,url.speed,url.skipSilence,url.buffering);
        networkState=new NetworkState(mediaPending?urlOwner:null,mediaPending,info);
        boolean relayReceiving=relay.receiving();
        systemMedia.update(relayReceiving?LegacyMedia.inactive():mediaState(),relayReceiving?LegacyDacp.inactive():controlState(),relayReceiving || url!=null || running && !stopping && session!=null,
            relayReceiving || !urlRequested && session!=null && session.mirroring(),relayReceiving || session!=null && session.audioActive(),url);
        if(promoted) {
            LegacyMirrorCapture.State armed=armedCapture();
            if(armed!=notifiedCapture || !notificationBody(armed).equals(notificationText))
                ((NotificationManager)getSystemService(NOTIFICATION_SERVICE)).notify(NOTIFICATION,notification(armed));
        }
        if(observer!=null)observer.changed(new State(this));
        scheduleDiagnostics();
    }
    private void releaseWakeLock() {
        if(!destroyed && downloads!=null && downloads.active())return;
        if(!destroyed && relay!=null && relay.engaged())return;
        if(wakeLock!=null) {if(wakeLock.isHeld())wakeLock.release();wakeLock=null;}
    }
    @android.annotation.SuppressLint("WakelockTimeout")
    private void acquireWakeLock() {
        if(wakeLock==null) {
            PowerManager power=(PowerManager)getSystemService(POWER_SERVICE);
            wakeLock=power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"buzincast:legacy-receiver");wakeLock.setReferenceCounted(false);
        }
        if(!wakeLock.isHeld())wakeLock.acquire();
    }
    private LegacyMirrorCapture.State armedCapture() {
        LegacyMirrorCapture.State state=capture.state();
        return BuildConfig.RECORDING_ENABLED && state.armed?state:null;
    }
    private static android.net.Uri captureUri(LegacyMirrorCapture.State state) {
        // Intent extras alone do not distinguish PendingIntents.
        return android.net.Uri.fromParts("buzin-capture",state.armId,null);
    }
    private void clearCaptureAction() {
        if(captureStop!=null)captureStop.cancel();
        captureStop=null;notifiedCapture=null;
    }
    private String notificationBody(LegacyMirrorCapture.State armed) {
        if(armed!=null)return armed.message;
        if(pinCode!=null)return getString(R.string.notification_pin_text,pinCode);
        if(relay!=null && relay.engaged() && !relay.message().isEmpty())return relay.message();
        if(wanted() && reconnect.initialized() && !reconnect.online())return getString(R.string.network_waiting);
        if(failure!=null)return getString(R.string.error_starting_server);
        if(urlFailure!=null)return getString(R.string.error_label);
        if(urlRequested)return getString(R.string.waiting_for_playback);
        LegacyMedia.State media=mediaState();
        if(media.active) {
            String title=media.track.title.isEmpty()?getString(R.string.waiting_for_playback):media.track.title;
            return media.track.artist.isEmpty()?title:title+" · "+media.track.artist;
        }
        return getString(busy || !reconnect.initialized()?R.string.waiting_for_connection:R.string.notification_text);
    }
    private Notification notification(LegacyMirrorCapture.State armed) {
        Intent open=new Intent(this,LegacyActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int flags=PendingIntent.FLAG_UPDATE_CURRENT|(Build.VERSION.SDK_INT>=23?PendingIntent.FLAG_IMMUTABLE:0);
        PendingIntent content=PendingIntent.getActivity(this,0,open,flags);
        Notification.Builder builder=Build.VERSION.SDK_INT>=26?Api26.builder(this):new Notification.Builder(this);
        if(notifiedCapture!=null && (armed==null || !notifiedCapture.armId.equals(armed.armId)))clearCaptureAction();
        notifiedCapture=armed;
        if(armed!=null) {
            if(captureStop==null) {
                Intent stop=new Intent(this,LegacyReceiverService.class).setAction(STOP_CAPTURE).setData(captureUri(armed));
                captureStop=PendingIntent.getService(this,0,stop,flags);
            }
            builder.addAction(android.R.drawable.ic_media_pause,getString(R.string.tools_record_stop),captureStop);
        }
        notificationText=notificationBody(armed);
        int title=armed!=null?R.string.tools_record_title:pinCode==null?R.string.notification_title:R.string.notification_pin_title;
        return builder.setSmallIcon(R.mipmap.buzin_launcher).setContentTitle(getString(title))
            .setContentText(notificationText).setContentIntent(content).setOngoing(true).build();
    }
    private void promote() {
        if(promoted)return;Notification notification=notification(armedCapture());
        if(Build.VERSION.SDK_INT>=29)Api29.foreground(this,notification);else startForeground(NOTIFICATION,notification);
        promoted=true;
    }
    private void demote() {clearCaptureAction();if(promoted) {stopForeground(true);promoted=false;}}
    @Override public void onDestroy() {
        LegacySettingChanges.unregister(settingsListener);
        destroyed=true;main.removeCallbacks(diagnosticsTick);diagnosticsScheduled=false;endVolume();++outputEpoch;client=null;observer=null;target=null;closeWatcher();
        pinCode=null;
        approval.close();
        if(capture!=null)capture.close();
        if(relay!=null)relay.close();
        if(downloads!=null)downloads.close();
        if(systemMedia!=null)systemMedia.close();
        fcastEpoch++;
        dlnaEpoch++;castEpoch++;networkState=EMPTY_NETWORK;
        if(fcast!=null) {FCastReceiver previous=fcast;fcast=null;protocolWorker.execute(previous::close);}
        if(dlna!=null) {DlnaReceiver previous=dlna;dlna=null;protocolWorker.execute(previous::close);}
        if(castV2!=null) {CastV2Receiver previous=castV2;castV2=null;protocolWorker.execute(previous::close);}
        protocolWorker.shutdown();
        subtitleWorker.shutdownNow();
        main.removeCallbacks(subtitlePickerTimeout);
        urlInstance++;if(urlPlayer!=null) {urlStopping=true;urlPlayer.close();}
        if(session!=null)session.stop();releaseWakeLock();demote();super.onDestroy();
    }
    @android.annotation.TargetApi(26) private static final class Api26 {
        static void start(Context context,Intent intent) {context.startForegroundService(intent);}
        static Notification.Builder builder(Context context) {
            NotificationManager manager=(NotificationManager)context.getSystemService(NOTIFICATION_SERVICE);
            manager.createNotificationChannel(new NotificationChannel(CHANNEL,context.getString(R.string.notification_channel),NotificationManager.IMPORTANCE_LOW));
            return new Notification.Builder(context,CHANNEL);
        }
    }
    @android.annotation.TargetApi(29) private static final class Api29 {
        static void foreground(Service service,Notification notification) {
            service.startForeground(NOTIFICATION,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        }
    }
}
