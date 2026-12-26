package io.github.jqssun.airplay.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.util.Log
import android.view.Surface
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.os.ConfigurationCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import androidx.media.app.NotificationCompat as MediaNotificationCompat
import io.github.jqssun.airplay.MainActivity
import io.github.jqssun.airplay.BuildConfig
import io.github.jqssun.airplay.media.*
import io.buzincast.media.MirrorPacket
import io.buzincast.core.*
import io.github.jqssun.airplay.Prefs
import io.github.jqssun.airplay.R
import io.github.jqssun.airplay.changes
import io.github.jqssun.airplay.get
import io.github.jqssun.airplay.hasLocalNetwork
import io.github.jqssun.airplay.observe
import io.github.jqssun.airplay.realDisplaySize
import io.github.jqssun.airplay.receiverDisplaySize
import io.github.jqssun.airplay.audio.DacpController
import io.github.jqssun.airplay.audio.DacpPlayer
import io.github.jqssun.airplay.audio.DmapParser
import io.github.jqssun.airplay.audio.TrackInfo
import io.github.jqssun.airplay.audio.VolumeBroadcast
import io.github.jqssun.airplay.bridge.LogListener
import io.github.jqssun.airplay.bridge.NativeBridge
import io.github.jqssun.airplay.bridge.RaopCallbackHandler
import io.github.jqssun.airplay.discovery.MdnsService
import io.github.jqssun.airplay.discovery.AirPlayReceiverAdapter
import io.github.jqssun.airplay.discovery.DlnaReceiver
import kotlinx.coroutines.Dispatchers
import io.github.jqssun.airplay.discovery.NsdServiceManager
import io.github.jqssun.airplay.discovery.UsbMdnsAdvertiser
import io.github.jqssun.airplay.download.VideoDownloader
import io.github.jqssun.airplay.renderer.AirPlayVideoPlayer
import io.github.jqssun.airplay.renderer.AudioRenderer
import io.github.jqssun.airplay.renderer.VideoRenderer
import io.github.jqssun.airplay.viewmodel.DebugInfo
import java.net.NetworkInterface
import java.security.SecureRandom
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch

typealias VideoPlaybackInfo = PlaybackInfo

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class AirPlayService : LifecycleService(), RaopCallbackHandler, LogListener {

    @Volatile private var nativeHandle = 0L
    @Volatile private var airPlayReceiver: AirPlayReceiverAdapter? = null
    private var networkRecovery: NetworkRecovery? = null
    private val _networkMessage = MutableStateFlow("")
    val networkMessage = _networkMessage.asStateFlow()
    val approval = ConnectionApproval { _mainHandler.post { launchMainActivity() } }
    fun onConnectionRequest(peer: String): Boolean = authorizeConnection("AirPlay", peer)
    fun authorizeConnection(protocol: String, peer: String): Boolean {
        if (!prefs[Prefs.APPROVE_CONNECTIONS]) return true
        if (peer in setOf("127.0.0.1", "::1")) return true
        return approval.ask(protocol,peer)
    }
    private var nsdManager: NsdServiceManager? = null
    private var usbAdvertiser: UsbMdnsAdvertiser? = null
    private var dlnaReceiver: DlnaReceiver? = null
    private var fcastReceiver: io.github.jqssun.airplay.discovery.FCastReceiver? = null
    private var castV2Receiver: io.github.jqssun.airplay.discovery.CastV2Receiver? = null
    private var receiverGroup = ReceiverGroup { log("Receiver lifecycle: ${it.message}") }
    private val sessions = SessionCoordinator()
    fun sessionSnapshot(): ReceiverSession? = sessions.snapshot()
    @Volatile private var mediaToken: SessionToken? = null
    @Volatile private var airplayToken: SessionToken? = null
    @Volatile private var relayToken: SessionToken? = null
    val networkPlaybackOwner: Protocol? get() = mediaToken?.takeIf(sessions::owns)?.protocol
    private val playbackPort = object : ReceiverPlaybackPort {
        override val activeConnections get() = _connectionCount.value
        override val relayReceiving get() = relay.state.value.receiving
        override val mediaOwner get() = networkPlaybackOwner
        override val mediaActive get() = _videoPlaybackActive.value
        override val playbackInfo get() = _videoPlaybackInfo.value
        override fun authorize(protocol: String, peer: String) = authorizeConnection(protocol, peer)
        override fun load(request: MediaRequest) = beginMedia(request)
        override fun stop(protocol: Protocol) { if (mediaOwner == protocol) _endVideoPlayback("$protocol stopped") }
        override fun playing(protocol: Protocol, playing: Boolean) { if (mediaOwner == protocol) airPlayVideoPlayer.setPlaying(playing, mediaToken) }
        override fun seek(protocol: Protocol, seconds: Float) { if (mediaOwner == protocol) airPlayVideoPlayer.scrub(seconds, mediaToken) }
        override fun gain(protocol: Protocol, gain: Float) { if (mediaOwner == protocol) airPlayVideoPlayer.setClientGain(gain, mediaToken) }
        override fun speed(protocol: Protocol, speed: Float) { if (mediaOwner == protocol) airPlayVideoPlayer.setSpeed(speed, mediaToken) }
        override fun photo(location: String) = showDlnaPhoto(location)
    }
    private fun claimAirPlay(kind: SessionKind) {
        val old = mediaToken
        if (old != null) _mainHandler.post { if (mediaToken == old) _endVideoPlayback("AirPlay took display") }
        if (airplayToken?.let(sessions::owns) != true || sessions.snapshot()?.kind != kind)
            airplayToken = sessions.claim(Protocol.AIRPLAY, kind, replace = true)
        airplayToken?.let { sessions.transition(it, SessionPhase.PLAYING) }
    }
    val capture by lazy { MirrorCapture(this, ::updateCaptureTap) }
    val relayPlayback by lazy { RelayPlayback(videoRenderer) { w, h ->
        if (relayToken?.let(sessions::owns) != true) relayToken = sessions.claim(Protocol.RELAY, SessionKind.MIRROR, true)
        relayToken?.let { sessions.transition(it, SessionPhase.PLAYING) }
        _videoAspect.value = w.toFloat() / h; _videoResolution.value = "${w}x${h}"; _mirroringActive.value = true
    } }
    val relay by lazy { MirrorRelay(this, ::updateCaptureTap,
        incoming = { packet -> relayPlayback.accept(packet) },
        ended = {
            // MirrorRelay orders packet delivery, retirement and replacement
            // on its monitor. Retire playback here, not in a deferred main
            // callback that could stop a newly authenticated relay.
            relayToken?.let(sessions::finish); relayToken = null
            val noAirplay = _connectionCount.value == 0
            relayPlayback.stop(stopVideo = noAirplay)
            if (noAirplay) _mirroringActive.value = false
        },
        canReceive = { !_videoPlaybackActive.value && _connectionCount.value == 0 }
    ) }
    @Volatile private var captureWidth = 0
    @Volatile private var captureHeight = 0
    @Volatile private var capturedSessionHadVideo = false
    private var relayPresented = false

    private fun updateCaptureTap() {
        _mainHandler.post {
            if (nativeHandle != 0L) NativeBridge.nativeSetCaptureEnabled(nativeHandle, capture.active() || relay.state.value.sending)
            if (relay.state.value.receiving && !relayPresented) {
                relayPresented = true
                if (shouldLaunchOnConnect()) launchMainActivity()
            } else if (!relay.state.value.receiving) relayPresented = false
            _updateMediaNotification()
        }
    }
    private fun publishMirror(packet: MirrorPacket) { capture.offer(packet); relay.offer(packet) }
    private fun finishCapturedMirror() {
        if (!capturedSessionHadVideo) return
        capturedSessionHadVideo = false
        capture.stop()
        relay.offer(MirrorPacket.End)
    }
    private var wakeLock: PowerManager.WakeLock? = null
    private var foregroundStarted = false
    private var lastOrientation = Configuration.ORIENTATION_UNDEFINED

    val videoRenderer = VideoRenderer(this)
    val audioRenderer = AudioRenderer()
    private val audioManager by lazy { getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val airPlayVideoPlayer by lazy { AirPlayVideoPlayer(this) }
    val videoDownloader by lazy { VideoDownloader(this) }

    // hls urls point at the native httpd, valid only while the session lives
    private val _videoLocation = MutableStateFlow<String?>(null)
    val videoLocation = _videoLocation.asStateFlow()

    private val prefs: SharedPreferences by lazy {
        getSharedPreferences(Prefs.NAME, Context.MODE_PRIVATE)
    }
    private val _serverState = MutableStateFlow(ServerState.STOPPED)
    val serverState = _serverState.asStateFlow()

    private val _connectionCount = MutableStateFlow(0)
    val connectionCount = _connectionCount.asStateFlow()

    private val _videoAspect = MutableStateFlow(16f / 9f)
    val videoAspect = _videoAspect.asStateFlow()

    private val _videoResolution = MutableStateFlow("")
    val videoResolution = _videoResolution.asStateFlow()

    private val _audioOnly = MutableStateFlow(false)
    val audioOnly = _audioOnly.asStateFlow()

    private val _videoPlaybackActive = MutableStateFlow(false)
    val videoPlaybackActive = _videoPlaybackActive.asStateFlow()

    private val _videoPlaybackInfo = MutableStateFlow(VideoPlaybackInfo())
    val videoPlaybackInfo = _videoPlaybackInfo.asStateFlow()

    // bumped per /play so the ui resets transport state on back-to-back plays too
    private val _videoPlaySeq = MutableStateFlow(0L)
    val videoPlaySeq = _videoPlaySeq.asStateFlow()

    private val _videoPlaybackAspect = MutableStateFlow(16f / 9f)
    val videoPlaybackAspect = _videoPlaybackAspect.asStateFlow()

    private val _videoPlaybackSize = MutableStateFlow<Pair<Int, Int>?>(null)
    val videoPlaybackSize = _videoPlaybackSize.asStateFlow()

    // container/manifest metadata
    private val _videoTitle = MutableStateFlow("")
    val videoTitle = _videoTitle.asStateFlow()

    // recent /playback-info polls with no playback = pending video; polls start ~1s before /play
    @Volatile private var _lastVideoPollAt = 0L
    @Volatile private var _videoPollSuppressed = false

    fun videoSessionPending(): Boolean =
        !_videoPlaybackActive.value && !_audioOnly.value && !_mirroringActive.value &&
            !_videoPollSuppressed &&
            SystemClock.elapsedRealtime() - _lastVideoPollAt < VIDEO_POLL_PENDING_TIMEOUT_MS

    // set once mirroring reports a real size; stops with session
    private val _mirroringActive = MutableStateFlow(false)
    val mirroringActive = _mirroringActive.asStateFlow()

    private val _trackInfo = MutableStateFlow(TrackInfo())
    val trackInfo = _trackInfo.asStateFlow()

    private val _positionMs = MutableStateFlow(0L)
    val positionMs = _positionMs.asStateFlow()

    private val _durationMs = MutableStateFlow(0L)
    val durationMs = _durationMs.asStateFlow()

    private val _playing = MutableStateFlow(true)
    val playing = _playing.asStateFlow()

    @Volatile private var _progressBaseMs = 0L
    @Volatile private var _progressBaseTime = 0L

    fun currentPositionMs(): Long {
        if (_progressBaseTime == 0L || !_playing.value) return _positionMs.value
        val elapsed = SystemClock.elapsedRealtime() - _progressBaseTime
        return (_progressBaseMs + elapsed).coerceIn(0, _durationMs.value)
    }

    var dacpController: DacpController? = null
        private set
    lateinit var dacpPlayer: DacpPlayer
        private set
    private val _mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var _coverArtBytes: ByteArray? = null
    private var mediaSession: MediaSessionCompat? = null
    private var mediaReceiver: BroadcastReceiver? = null
    private var volumeReceiver: BroadcastReceiver? = null
    @Volatile private var _syncClientVol = Prefs.SYNC_CLIENT_VOLUME.def
    private var _pendingServerVolEchoes = 0
    // senders park volume at -30 as route closes
    private var _serverPreZeroIdx = -1
    @Volatile private var _clientVol: Float? = null
    private var _clientVolTarget = -1f
    private var _clientVolHint = 0
    private var _clientVolDir = 0
    private var _clientVolSteps = 0
    private val _clientVolTimeout = Runnable { _clientVolDriveEnd() }

    var logCallback: ((String) -> Unit)? = null

    @Volatile private var _lastPin: String? = null
    var pinCallback: ((String?) -> Unit)? = null
        set(value) {
            field = value
            value?.invoke(_lastPin)
        }

    private fun log(msg: String) {
        Log.i(TAG, msg)
        logCallback?.invoke(msg)
    }

    override fun onLog(msg: String) {
        logCallback?.invoke(msg)
    }

    inner class LocalBinder : Binder() {
        val service: AirPlayService
            get() = this@AirPlayService
    }

    override fun onBind(intent: Intent): IBinder {
        super.onBind(intent)
        return LocalBinder()
    }

    override fun onCreate() {
        super.onCreate()
        networkRecovery = NetworkRecovery(this) { available ->
            _networkMessage.value = getString(if (available) R.string.network_available else R.string.network_waiting)
            if (available && prefs[Prefs.NETWORK_RECOVERY] && _serverState.value == ServerState.RUNNING && !prefs[Prefs.USB_ONLY]) {
                _networkMessage.value = getString(R.string.network_recovered)
                _restartServer()
            }
        }.also { it.start() }
        createNotificationChannel()
        dacpController = DacpController(this)
        dacpPlayer = DacpPlayer(
            mainLooper,
            dacp = { dacpController },
            snapshot = {
                DacpPlayer.Snapshot(
                    track = _trackInfo.value,
                    artworkData = _coverArtBytes,
                    durationMs = _durationMs.value,
                    playing = _playing.value,
                    active = _audioOnly.value && _connectionCount.value > 0,
                )
            },
            positionMs = ::currentPositionMs,
            setPlaying = ::_setPlaying,
        )
        mediaSession = MediaSessionCompat(this, "AirPlay").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() {
                    if (_videoPlaybackActive.value) {
                        airPlayVideoPlayer.setPlaying(true)
                        return
                    }
                    _setPlaying(true)
                    dacpController?.play()
                }
                override fun onPause() {
                    if (_videoPlaybackActive.value) {
                        airPlayVideoPlayer.setPlaying(false)
                        return
                    }
                    _setPlaying(false)
                    dacpController?.pause()
                }
                override fun onStop() {
                    if (_videoPlaybackActive.value) stopVideoPlayback()
                }
                override fun onFastForward() {
                    if (_videoPlaybackActive.value) airPlayVideoPlayer.seekBy(VIDEO_SEEK_STEP_MS)
                }
                override fun onRewind() {
                    if (_videoPlaybackActive.value) airPlayVideoPlayer.seekBy(-VIDEO_SEEK_STEP_MS)
                }
                override fun onSeekTo(pos: Long) {
                    if (_videoPlaybackActive.value) airPlayVideoPlayer.scrub(pos / 1000f)
                }
                override fun onSkipToNext() {
                    if (!_videoPlaybackActive.value) dacpController?.nextItem()
                }
                override fun onSkipToPrevious() {
                    if (!_videoPlaybackActive.value) dacpController?.prevItem()
                }
            })
        }
        mediaReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                when (intent.action) {
                    ACTION_PLAY_PAUSE -> togglePlayPause()
                    ACTION_NEXT -> dacpController?.nextItem()
                    ACTION_PREV -> dacpController?.prevItem()
                    ACTION_STOP_CAPTURE -> capture.stop()
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(ACTION_PLAY_PAUSE)
            addAction(ACTION_NEXT)
            addAction(ACTION_PREV)
            addAction(ACTION_STOP_CAPTURE)
        }
        ContextCompat.registerReceiver(this, mediaReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)

        volumeReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                if (intent.getIntExtra(VolumeBroadcast.EXTRA_STREAM_TYPE, -1) != AudioManager.STREAM_MUSIC) return
                val idx = intent.getIntExtra(VolumeBroadcast.EXTRA_VALUE, -1)
                val prev = intent.getIntExtra(VolumeBroadcast.EXTRA_PREV_VALUE, -1)
                if (idx < 0 || prev < 0 || idx == prev) return
                if (_pendingServerVolEchoes > 0) { _pendingServerVolEchoes--; return }
                if (!_syncClientVol || _connectionCount.value == 0) return
                val target = idx.toFloat() / _serverVolMax()
                Log.d(TAG, "receiver volume $prev -> $idx, sync sender to $target")
                _serverPreZeroIdx = -1
                _driveClientVol(target, if (idx > prev) 1 else -1)
            }
        }
        ContextCompat.registerReceiver(this, volumeReceiver, IntentFilter(VolumeBroadcast.ACTION),
            ContextCompat.RECEIVER_NOT_EXPORTED)

        airPlayVideoPlayer.onVideoSize = size@{ token, width, height, aspect ->
            if (mediaToken != token) return@size
            _videoPlaybackAspect.value = aspect
            _videoPlaybackSize.value = width to height
        }
        airPlayVideoPlayer.onTitle = { token, title -> if (mediaToken == token) _videoTitle.value = title ?: "" }
        airPlayVideoPlayer.onEnded = { token -> if (mediaToken == token) _endVideoPlayback("Video stopped (player)") }
        airPlayVideoPlayer.recoveryEnabled = { prefs[Prefs.NETWORK_RECOVERY] }
        airPlayVideoPlayer.onRecovery = { token, message -> if (mediaToken == token) {
            _networkMessage.value = message
            sessions.transition(token, if (message.isBlank()) SessionPhase.PLAYING else SessionPhase.RECOVERING)
        } }
        airPlayVideoPlayer.onError = { token, message -> if (mediaToken == token && token.protocol == Protocol.FCAST) fcastReceiver?.playbackError(message) }
        airPlayVideoPlayer.onPlaybackInfo = info@{ token, snapshot ->
            if (mediaToken != token && (snapshot.duration >= 0f || mediaToken != null)) return@info
            if (snapshot.ready) sessions.transition(token, SessionPhase.PLAYING)
            if (nativeHandle != 0L) {
                NativeBridge.nativeUpdatePlaybackInfo(nativeHandle, snapshot.position, snapshot.duration, snapshot.rate, snapshot.ready)
            }
            if (_videoPlaybackActive.value) {
                _updateVideoPlaybackState(snapshot.position, snapshot.rate)
                _videoPlaybackInfo.value = VideoPlaybackInfo(
                    positionMs = (snapshot.position * 1000).toLong(),
                    durationMs = if (snapshot.duration > 0f) (snapshot.duration * 1000).toLong() else 0L,
                    playing = snapshot.playWhenReady,
                    speed = snapshot.speed,
                    skipSilence = snapshot.skipSilence,
                    buffering = snapshot.buffering,
                )
            }
        }
        lifecycleScope.launch {
            prefs.audioConfigFlow()
                .debounce(AUDIO_CONFIG_DEBOUNCE_MS)
                .collect { audioRenderer.updateConfig(it) }
        }
        lifecycleScope.launch {
            prefs.observe { this[Prefs.TV_MARGIN] }.collect { videoRenderer.setMarginPercent(it) }
        }
        lifecycleScope.launch {
            prefs.observe { this[Prefs.SYNC_CLIENT_VOLUME] }.collect {
                _syncClientVol = it
                _clientVolDriveEnd()
                _applyClientVol()
            }
        }
        lifecycleScope.launch {
            prefs.changes()
                .filter { Prefs.all[it]?.restart == true }
                .debounce(SERVER_RESTART_DEBOUNCE_MS)
                .collect { _restartServer() }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_START_SERVER) {
            promoteToForeground()
            _startServer(ensureServiceStarted = false)
            if (_serverState.value != ServerState.RUNNING) stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    fun startServer() {
        _startServer(ensureServiceStarted = true)
    }

    private fun _startServer(ensureServiceStarted: Boolean) {
        approval.open()
        if (_serverState.value == ServerState.RUNNING) return
        receiverGroup = ReceiverGroup { log("Receiver lifecycle: ${it.message}") }
        if (!hasLocalNetwork()) {
            log("Local network permission denied")
            _failStart()
            return
        }
        val effectiveName = prefs[Prefs.SERVER_NAME]

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "airplay:server").apply { acquire() }

        nsdManager = NsdServiceManager(this).apply { acquireMulticastLock() }

        val hwAddr = getHwAddr()
        val keyFile = filesDir.resolve("airplay.pem").absolutePath
        val nohold = prefs[Prefs.ALLOW_NEW_CONN]
        val requirePin = prefs[Prefs.REQUIRE_PIN]

        // oboe's OpenSL ES backend (pre-AAudio devices, API < 27) can't discover native
        // rate / burst size itself; feed it AudioManager values so low-latency buffer
        // sizing works there
        // see: https://github.com/google/oboe/blob/main/docs/GettingStarted.md#obtaining-optimal-latency
        NativeBridge.nativeSetDefaultStreamValues(
            audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull() ?: 0,
            audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)?.toIntOrNull() ?: 0
        )
        val maxFps = prefs[Prefs.MAX_FPS]
        val advertiseVideo = prefs[Prefs.ADVERTISE_VIDEO]
        val advertiseMirroring = prefs[Prefs.ADVERTISE_MIRRORING]
        val advertiseAudio = prefs[Prefs.ADVERTISE_AUDIO]
        val requestedPort = prefs[Prefs.SERVER_PORT]
        val receiver = AirPlayReceiverAdapter(this,hwAddr,effectiveName,keyFile,nohold,requirePin,requestedPort) { handle ->
            nativeHandle = handle
            audioRenderer.attachEngine(nativeHandle)

            // apply settings from preferences
            val overscanned = prefs[Prefs.OVERSCANNED]
            val audioLatencyMs = prefs[Prefs.AUDIO_LATENCY_MS]
            val (reqW, reqH) = _displaySize(clamp = false)
            val h265 = videoRenderer.selectDecoders(reqW, reqH, maxFps, Prefs.forced(prefs[Prefs.H265]))
            val alac = prefs[Prefs.ALAC_ENABLED]
            val aac = prefs[Prefs.AAC_ENABLED]

            videoRenderer.enforceSdr = prefs[Prefs.ENFORCE_SDR]
            videoRenderer.keyAllowFrameDrop = prefs[Prefs.KEY_ALLOW_FRAME_DROP]
            videoRenderer.selector.maxOperatingRate = Prefs.forced(prefs[Prefs.OPERATING_RATE])
            videoRenderer.benchmarkLog = prefs[Prefs.BENCHMARK_LOG]
            videoRenderer.benchmarkLogCallback = { msg -> logCallback?.invoke(msg) }
            videoRenderer.scheduledOutputBufferRelease = prefs[Prefs.SCHEDULED_OUTPUT_BUFFER_RELEASE]
            NativeBridge.nativeSetH265Enabled(nativeHandle, h265)
            NativeBridge.nativeSetCodecs(nativeHandle, alac, aac)
            NativeBridge.nativeSetHlsEnabled(nativeHandle, advertiseVideo)
            NativeBridge.nativeSetLang(nativeHandle, ConfigurationCompat.getLocales(resources.configuration).toLanguageTags().replace(',', ':'))
            NativeBridge.nativeSetFeature(nativeHandle, NativeBridge.FT_MIRROR, advertiseMirroring)
            NativeBridge.nativeSetFeature(nativeHandle, NativeBridge.FT_AUDIO, advertiseAudio)
            NativeBridge.nativeSetPlist(nativeHandle, "maxFPS", maxFps)
            NativeBridge.nativeSetPlist(nativeHandle, "overscanned", if (overscanned) 1 else 0)
            if (audioLatencyMs >= 0) {
                NativeBridge.nativeSetPlist(nativeHandle, "audio_delay_micros", audioLatencyMs * 1000)
            }

            // set display params
            lastOrientation = resources.configuration.orientation
            val (w, h) = _displaySize()
            videoRenderer.setResolution(w, h)
            _videoResolution.value = "${w}x${h}"
            _videoAspect.value = w.toFloat() / h
            NativeBridge.nativeSetDisplaySize(nativeHandle, w, h, maxFps)
        }
        airPlayReceiver = receiver
        try { receiver.start() } catch (e: Exception) {
            log("AirPlay start failed: ${e.message}")
            _failStart()
            return
        }
        val port = receiver.port

        // register mdns services
        val raopTxt = NativeBridge.nativeGetRaopTxtRecords(nativeHandle) ?: emptyMap()
        val airplayTxt = NativeBridge.nativeGetAirplayTxtRecords(nativeHandle) ?: emptyMap()
        val raopName = NativeBridge.nativeGetRaopServiceName(nativeHandle) ?: "AirPlay"
        val resolvedName = NativeBridge.nativeGetServerName(nativeHandle) ?: effectiveName

        val services = buildList {
            if (advertiseAudio) add(MdnsService(raopName, "_raop._tcp", port, raopTxt))
            add(MdnsService(resolvedName, "_airplay._tcp", port, airplayTxt))
        }
        if (prefs[Prefs.USB_ONLY]) {
            usbAdvertiser = UsbMdnsAdvertiser(services) { iface, addr ->
                log(if (iface == null) "USB link down" else "USB link up on $iface (${addr?.hostAddress})")
            }.apply { start() }
        } else {
            nsdManager?.register(services)
        }

        _serverState.value = ServerState.RUNNING
        if (ensureServiceStarted) {
            ContextCompat.startForegroundService(this, Intent(this, AirPlayService::class.java))
        }
        promoteToForeground()
        log("Server started on port $port")
        if (prefs[Prefs.DLNA_ENABLED] && !prefs[Prefs.USB_ONLY]) {
            val receiver = DlnaReceiver(this, playbackPort, effectiveName, ::log)
            dlnaReceiver = receiver
            val group = receiverGroup
            lifecycleScope.launch(Dispatchers.IO) { group.start(receiver) }
        }
        if (prefs[Prefs.FCAST_ENABLED] && !prefs[Prefs.USB_ONLY]) {
            val receiver = io.github.jqssun.airplay.discovery.FCastReceiver(this, playbackPort, effectiveName, ::log)
            fcastReceiver = receiver
            val group = receiverGroup
            lifecycleScope.launch(Dispatchers.IO) { group.start(receiver) }
        }
        if (prefs[Prefs.CASTV2_ENABLED] && !prefs[Prefs.USB_ONLY]) {
            val receiver = io.github.jqssun.airplay.discovery.CastV2Receiver(this, playbackPort, effectiveName, ::log)
            castV2Receiver = receiver
            val group = receiverGroup
            lifecycleScope.launch(Dispatchers.IO) { group.start(receiver) }
        }
    }

    private fun _orientationFollowsDevice(): Boolean =
        prefs[Prefs.RESOLUTION] == Prefs.AUTO

    private fun _displaySize(clamp: Boolean = true): Pair<Int, Int> = receiverDisplaySize(
        prefs[Prefs.RESOLUTION],
        resources.configuration.orientation,
        realDisplaySize(),
        clamp,
        videoRenderer::maxResolution,
    )

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (newConfig.orientation == lastOrientation) return
        lastOrientation = newConfig.orientation
        if (nativeHandle == 0L || _serverState.value != ServerState.RUNNING) return
        if (!_orientationFollowsDevice()) return
        val (w, h) = _displaySize()
        NativeBridge.nativeSetDisplaySize(nativeHandle, w, h, prefs[Prefs.MAX_FPS])
        log("Advertising ${w}x${h} from next session")
    }

    private fun _failStart() {
        audioRenderer.detachEngine()
        // The adapter remains the sole owner even when configure/start fails.
        // Destroying nativeHandle here would leave its handle dangling for close().
        runCatching { airPlayReceiver?.close() }.onFailure { log("AirPlay failed-start cleanup: ${it.message}") }
        airPlayReceiver = null
        nativeHandle = 0L
        nsdManager?.release()
        nsdManager = null
        wakeLock?.release()
        wakeLock = null
        _serverState.value = ServerState.ERROR
        if (foregroundStarted) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            foregroundStarted = false
        }
    }

    fun stopServer() {
        _shutdown()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        foregroundStarted = false
        stopSelf()
    }

    private fun _restartServer() {
        if (_serverState.value != ServerState.RUNNING) return
        _shutdown()
        _startServer(ensureServiceStarted = false)
        if (_serverState.value != ServerState.RUNNING) stopSelf()
    }

    private fun _shutdown() {
        approval.close()
        capturedSessionHadVideo = false
        capture.stop()
        relay.stop()
        relayPlayback.stop()
        receiverGroup.close()
        dlnaReceiver = null
        fcastReceiver = null
        castV2Receiver = null
        sessions.reset(); mediaToken = null; airplayToken = null; relayToken = null
        audioRenderer.detachEngine()
        runCatching { airPlayReceiver?.close() }.onFailure { log("AirPlay close failed: ${it.message}") }
        airPlayReceiver = null
        nativeHandle = 0L
        dacpController?.reset()
        usbAdvertiser?.stop()
        usbAdvertiser = null
        nsdManager?.release()
        nsdManager = null
        wakeLock?.release()
        wakeLock = null
        videoRenderer.release()
        airPlayVideoPlayer.stop()
        mediaSession?.isActive = false
        _audioOnly.value = false
        _videoPlaybackActive.value = false
        _mirroringActive.value = false
        _videoPlaybackInfo.value = VideoPlaybackInfo()
        _lastVideoPollAt = 0
        _videoPollSuppressed = false
        _coverArtBytes = null
        _trackInfo.value = TrackInfo()
        _positionMs.value = 0
        _durationMs.value = 0
        _serverState.value = ServerState.STOPPED
        _connectionCount.value = 0
        _clientVol = null
        _clientVolDriveEnd()
        _applyClientVol()
        _refreshDacpPlayer()
        clearPin()
        log("Server stopped")
    }

    fun setVideoSurface(surface: Surface) {
        videoRenderer.setSurface(surface)
    }

    fun clearVideoSurface(surface: Surface) {
        videoRenderer.clearSurface(surface)
    }

    fun setVideoPlaybackSurface(surface: Surface) {
        airPlayVideoPlayer.setSurface(surface)
    }

    fun clearVideoPlaybackSurface(surface: Surface) {
        airPlayVideoPlayer.clearSurface(surface)
    }

    fun setVideoPlaying(playing: Boolean) {
        airPlayVideoPlayer.setPlaying(playing)
    }

    fun seekVideoTo(positionMs: Long) {
        airPlayVideoPlayer.scrub(positionMs / 1000f)
    }

    fun setVideoScrubbing(enabled: Boolean) {
        airPlayVideoPlayer.setScrubbing(enabled)
    }

    fun setVideoSpeed(speed: Float) {
        airPlayVideoPlayer.setSpeed(speed)
    }

    fun setVideoSkipSilence(enabled: Boolean) {
        airPlayVideoPlayer.setSkipSilence(enabled)
    }

    fun seekVideoBy(deltaMs: Long) {
        airPlayVideoPlayer.seekBy(deltaMs)
    }

    fun stopVideoPlayback() {
        _mainHandler.post {
            if (videoSessionPending()) {
                _videoPollSuppressed = true
            } else {
                _endVideoPlayback("Video stopped (local)")
            }
        }
    }

    fun downloadVideo() {
        if (!BuildConfig.VIDEO_DOWNLOAD_ENABLED) return
        _videoLocation.value?.let { videoDownloader.start(it) }
    }

    private fun _endVideoPlayback(message: String) {
        if (!_videoPlaybackActive.value) return
        // lingering polls after a stop must not bounce the UI back to a pending session
        _videoPollSuppressed = true
        _videoPlaybackActive.value = false
        val ending = mediaToken
        mediaToken = null
        ending?.let(sessions::finish)
        _networkMessage.value = ""
        airPlayVideoPlayer.stop(ending)
        if (!_audioOnly.value) mediaSession?.isActive = false
        log(message)
    }

    override fun onDestroy() {
        networkRecovery?.close()
        stopServer()
        dacpPlayer.release()
        mediaReceiver?.let {
            try { unregisterReceiver(it) } catch (_: Exception) {}
        }
        mediaReceiver = null
        volumeReceiver?.let {
            try { unregisterReceiver(it) } catch (_: Exception) {}
        }
        volumeReceiver = null
        dacpController?.release()
        dacpController = null
        mediaSession?.release()
        mediaSession = null
        super.onDestroy()
    }

    // RaopCallbackHandler (called from native threads)

    override fun onVideoData(data: ByteArray, ntpTimeNs: Long, isH265: Boolean) {
        if (captureWidth > 0 && captureHeight > 0 && (capture.active() || relay.state.value.sending)) {
            capturedSessionHadVideo = true
            publishMirror(MirrorPacket.Video(data, ntpTimeNs, captureWidth, captureHeight, isH265))
        }
        videoRenderer.feedFrame(data, ntpTimeNs, isH265)
    }

    override fun onAudioPcm(data: ByteArray, ntpTimeNs: Long, sampleRate: Int, channels: Int) {
        if (capture.active() || relay.state.value.sending) publishMirror(MirrorPacket.Audio(data, ntpTimeNs, sampleRate, channels))
    }

    override fun onVideoSessionPoll() {
        _lastVideoPollAt = SystemClock.elapsedRealtime()
    }

    // Native pointer values can be reused after a restart. Keep the actual
    // receiver identity as well as its handle with every queued video command.
    private fun postAirPlayCommand(command: () -> Unit) {
        val receiver = airPlayReceiver ?: return
        val handle = nativeHandle
        _mainHandler.post {
            if (handle != 0L && nativeHandle == handle && airPlayReceiver === receiver &&
                _serverState.value == ServerState.RUNNING) command()
        }
    }

    override fun onVideoPlay(location: String, startPositionSeconds: Float) {
        postAirPlayCommand {
            beginMedia(MediaRequest(location, Protocol.AIRPLAY, startPositionSeconds), launch = false)
        }
    }
    fun playLocalVideo(location: String) { beginMedia(MediaRequest(location, Protocol.LOCAL)) }
    private fun beginMedia(request: MediaRequest, launch: Boolean = true) {
        check(Looper.myLooper() == Looper.getMainLooper()) { "Media commands must run on main" }
        if (request.protocol !in setOf(Protocol.AIRPLAY, Protocol.LOCAL))
            check(_connectionCount.value == 0 && !relay.state.value.receiving) { "Another display session is active" }
        PhotoActivity.closePhoto()
        if (relay.state.value.receiving || relay.state.value.listening) relay.stop()
        val token = sessions.claim(request.protocol, SessionKind.MEDIA, replace = true)!!
        mediaToken = token
        _videoLocation.value = request.location
        _videoPlaySeq.value++
        _videoPollSuppressed = false
        _videoPlaybackInfo.value = VideoPlaybackInfo(positionMs = (request.time * 1000).toLong())
        _videoPlaybackAspect.value = 16f / 9f
        _videoPlaybackSize.value = null
        _videoTitle.value = ""
        _networkMessage.value = ""
        _videoPlaybackActive.value = true
        airPlayVideoPlayer.play(request.location, request.time, request.mime, request.headers, token,
            resetGain = request.protocol != Protocol.AIRPLAY)
        mediaSession?.isActive = true
        if (launch && shouldLaunchOnConnect()) launchMainActivity()
    }

    fun showDlnaPhoto(location: String) {
        stopVideoPlayback()
        _mainHandler.post {
            runCatching { startActivity(Intent(this, PhotoActivity::class.java).putExtra("url", location).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                .onFailure { log("Abra o app para receber a foto: ${it.message}") }
        }
    }

    override fun onVideoScrub(positionSeconds: Float) {
        withAirPlayVideo { airPlayVideoPlayer.scrub(positionSeconds, it) }
    }

    override fun onVideoRate(rate: Float) {
        withAirPlayVideo { airPlayVideoPlayer.setRate(rate, it) }
    }

    private fun withAirPlayVideo(command: (SessionToken) -> Unit) {
        // Resolve ownership in the same queue that processes onVideoPlay.
        postAirPlayCommand {
            val token = mediaToken?.takeIf { it.protocol == Protocol.AIRPLAY && sessions.owns(it) }
            if (token != null) command(token)
        }
    }

    override fun onVideoStop() {
        val target = mediaToken?.takeIf { it.protocol == Protocol.AIRPLAY }
        // A first Play may already be queued but have no published token.
        // Resolve that case on main, preserving the exact token when a
        // current AirPlay session already existed at callback time.
        postAirPlayCommand {
            val current = mediaToken?.takeIf { it.protocol == Protocol.AIRPLAY }
            if (current != null && (target == null || current == target))
                _endVideoPlayback("AirPlay Video stopped")
        }
    }

    override fun onAudioFormat(ct: Int, spf: Int, usingScreen: Boolean) {
        if (relay.state.value.receiving || relay.state.value.listening) relay.stop()
        clearPin()
        audioRenderer.start()
        audioRenderer.setFormat(ct, spf)
        if (!usingScreen) { claimAirPlay(SessionKind.AUDIO); _setPlaying(true) }
        if (!usingScreen && !_audioOnly.value) {
            // pure music streaming (not screen mirroring audio)
            _setAudioOnly(true)
        }
        log("Audio format: ct=$ct spf=$spf screen=$usingScreen")
    }

    override fun onVideoSize(srcW: Float, srcH: Float, w: Float, h: Float) {
        if (relay.state.value.receiving || relay.state.value.listening) relay.stop()
        clearPin()
        if (w > 0 && h > 0) {
            claimAirPlay(SessionKind.MIRROR)
            airplayToken?.let { sessions.transition(it, SessionPhase.PLAYING) }
            captureWidth = w.toInt(); captureHeight = h.toInt()
            _videoAspect.value = w / h
            _videoResolution.value = "${w.toInt()}x${h.toInt()}"
            videoRenderer.setResolution(w.toInt(), h.toInt())
            _mirroringActive.value = true
        }
        log("Video size: ${srcW}x${srcH} -> ${w}x${h}")
    }

    override fun onClientVolume(db: Float) {
        val frac = _dbToFrac(db)
        _clientVol = frac
        Log.d(TAG, "sender volume ${db}dB, frac $frac")
        _mainHandler.post {
            val driving = _clientVolTarget >= 0f
            if (driving) _clientVolStep()
            if (!driving || !_syncClientVol) _applyClientVol()
        }
    }

    override fun onClientVolumeQuery(): Float {
        val db = _fracToDb(_clientVolExpected())
        Log.d(TAG, "sender volume query -> ${db}dB")
        return db
    }

    private fun _clientVolExpected(): Float = if (_syncClientVol) _serverVolFrac() else _clientVol ?: 1f

    fun clientVolume(): Float = _clientVol ?: _clientVolExpected()

    // synced: receiver volume broadcast then drives sender
    fun setClientVolume(frac: Float) {
        if (_syncClientVol) {
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, _serverVolIdx(frac), 0)
            return
        }
        _driveClientVol(frac, if (frac > clientVolume()) 1 else -1)
    }

    private fun _applyClientVol() {
        val frac = _clientVol
        if (!_syncClientVol) {
            _setClientGain(_clientGain(frac ?: 1f))
            return
        }
        _setClientGain(1f)
        if (frac == null) return
        val cur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val idx = _serverVolIdx(frac)
        _serverPreZeroIdx = if (idx == 0) (if (_serverPreZeroIdx < 0) cur else _serverPreZeroIdx) else -1
        if (idx != cur) {
            _pendingServerVolEchoes++
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, idx, 0)
        }
    }

    private fun _setClientGain(gain: Float) {
        if (gain == audioRenderer.clientGain) return
        audioRenderer.setClientGain(gain)
        airPlayVideoPlayer.setClientGain(gain)
    }

    private fun _serverVolMax() = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    private fun _serverVolIdx(frac: Float) = (frac * _serverVolMax()).roundToInt()
    private fun _serverVolFrac() = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / _serverVolMax()

    private fun _driveClientVol(target: Float, hint: Int) {
        val active = _clientVolTarget >= 0f
        _clientVolTarget = target
        _clientVolHint = hint
        _clientVolDir = 0
        _clientVolSteps = 0
        if (!active) _clientVolStep()
    }

    private fun _clientVolStep() {
        _mainHandler.removeCallbacks(_clientVolTimeout)
        val target = _clientVolTarget
        if (target < 0f) return
        val frac = _clientVol
        val want = when {
            frac == null -> _clientVolHint
            abs(target - frac) <= CLIENT_VOL_EPS -> 0
            target > frac -> 1
            else -> -1
        }
        if (want == 0 || (_clientVolDir != 0 && want != _clientVolDir) || _clientVolSteps >= CLIENT_VOL_MAX_STEPS) {
            _clientVolDriveEnd()
            return
        }
        _clientVolDir = want
        _clientVolSteps++
        if (want > 0) dacpController?.volumeUp() else dacpController?.volumeDown()
        _mainHandler.postDelayed(_clientVolTimeout, CLIENT_VOL_TIMEOUT_MS)
    }

    private fun _clientVolDriveEnd() {
        _mainHandler.removeCallbacks(_clientVolTimeout)
        if (_clientVolTarget >= 0f) Log.d(TAG, "sender volume drive done: sender $_clientVol, target $_clientVolTarget")
        _clientVolTarget = -1f
        _clientVolDir = 0
    }

    override fun onConnectionInit() {
        val firstConnection = _connectionCount.value == 0
        _connectionCount.value++
        log("Sender connected (${_connectionCount.value})")
        if (firstConnection && shouldLaunchOnConnect()) launchMainActivity()
    }

    override fun onConnectionDestroy() {
        _connectionCount.value = (_connectionCount.value - 1).coerceAtLeast(0)
        if (_connectionCount.value == 0) {
            finishCapturedMirror()
            // clients may drop without POST /stop; must run before the poll-state reset
            val disconnected = mediaToken?.takeIf { it.protocol == Protocol.AIRPLAY }
            postAirPlayCommand {
                val current = mediaToken?.takeIf { it.protocol == Protocol.AIRPLAY }
                if (current != null && (current == disconnected ||
                        (disconnected == null && _connectionCount.value == 0))) {
                    _endVideoPlayback("AirPlay Video stopped (disconnect)")
                }
            }
            airplayToken?.let(sessions::finish); airplayToken = null
            // last client gone: release audio output devices to save power
            audioRenderer.stop()
            _audioOnly.value = false
            _lastVideoPollAt = 0
            _videoPollSuppressed = false
            _coverArtBytes = null
            _trackInfo.value = TrackInfo()
            _positionMs.value = 0
            _durationMs.value = 0
            dacpController?.reset()
            _clientVol = null
            _mainHandler.post {
                _clientVolDriveEnd()
                if (_serverPreZeroIdx >= 0) {
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, _serverPreZeroIdx, 0)
                    _serverPreZeroIdx = -1
                }
                _applyClientVol()
            }
            if (!_videoPlaybackActive.value) mediaSession?.isActive = false
            _refreshDacpPlayer()
            _updateMediaNotification()
        }
        log("Sender disconnected (${_connectionCount.value})")
    }

    override fun onConnectionReset(reason: Int) {
        log("Connection reset: $reason")
    }

    override fun onDisplayPin(pin: String) {
        if (_lastPin == pin) return
        _lastPin = pin
        pinCallback?.invoke(pin)
        _updateMediaNotification()
    }

    override fun onMetadata(data: ByteArray) {
        val map = DmapParser.parse(data)
        val info = TrackInfo.fromDmap(map, _trackInfo.value.coverArt)
        _trackInfo.value = info
        if (info.durationMs > 0) _durationMs.value = info.durationMs
        _updateMediaMetadata()
        _refreshDacpPlayer()
        log("Track: ${info.artist} - ${info.title}")
    }

    override fun onCoverArt(data: ByteArray) {
        val bmp = BitmapFactory.decodeByteArray(data, 0, data.size) ?: return
        _coverArtBytes = data
        _trackInfo.value = _trackInfo.value.copy(coverArt = bmp)
        _updateMediaMetadata()
        _refreshDacpPlayer()
    }

    override fun onProgress(start: Long, curr: Long, end: Long) {
        val rate = 44100.0
        val posMs = ((curr - start) / rate * 1000).toLong().coerceAtLeast(0)
        val durMs = ((end - start) / rate * 1000).toLong().coerceAtLeast(0)
        // pause/resume transitions emit degenerate progress; keep the last good value
        if (durMs <= 0) return
        _positionMs.value = posMs
        _durationMs.value = durMs
        _progressBaseMs = posMs
        _progressBaseTime = SystemClock.elapsedRealtime()
        _playing.value = true
        _updatePlaybackState()
        _refreshDacpPlayer()
    }

    override fun onAudioTeardown() {
        _setPlaying(false)
    }

    override fun onDacpId(dacpId: String, activeRemote: String) {
        dacpController?.update(dacpId, activeRemote)
        log("DACP: $dacpId")
    }

    override fun onMirrorRunning(running: Boolean) {
        if (running) videoRenderer.startSession() else {
            finishCapturedMirror()
            videoRenderer.stopSession()
            _mirroringActive.value = false
        }
        _setAudioOnly(!running)
    }

    private fun _setAudioOnly(audioOnly: Boolean) {
        val prev = _audioOnly.value
        _audioOnly.value = audioOnly
        _refreshDacpPlayer()
        if (audioOnly && !prev) {
            mediaSession?.isActive = true
            log("Audio mode")
        } else if (!audioOnly && prev) {
            mediaSession?.isActive = false
            _coverArtBytes = null
            _trackInfo.value = TrackInfo()
            _positionMs.value = 0
            _durationMs.value = 0
            _updateMediaNotification()
            log("Mirror mode")
        }
    }

    private fun _updateMediaMetadata() {
        val info = _trackInfo.value
        val builder = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, info.title)
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, info.artist)
            .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, info.album)
            .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, _durationMs.value)
        info.coverArt?.let { builder.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, it) }
        mediaSession?.setMetadata(builder.build())
        _updateMediaNotification()
    }

    fun togglePlayPause() {
        val nowPlaying = !_playing.value
        _setPlaying(nowPlaying)
        dacpController?.let { if (nowPlaying) it.play() else it.pause() }
    }

    private fun _setPlaying(playing: Boolean) {
        // Read the running position before changing the flag: otherwise a pause
        // returns the last sender report, and repeated play rewinds its anchor.
        val position = currentPositionMs()
        _positionMs.value = position
        _progressBaseMs = position
        _progressBaseTime = if (playing) SystemClock.elapsedRealtime() else 0L
        _playing.value = playing
        _refreshDacpPlayer()
        _updatePlaybackState()
    }

    private fun _updatePlaybackState() {
        // the sender's silent raop audio session must not overwrite video session state
        if (_videoPlaybackActive.value) return
        val isPlaying = _playing.value
        val pbState = if (isPlaying) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED
        val speed = if (isPlaying) 1f else 0f
        val state = PlaybackStateCompat.Builder()
            .setActions(
                PlaybackStateCompat.ACTION_PLAY or
                    PlaybackStateCompat.ACTION_PAUSE or
                    PlaybackStateCompat.ACTION_PLAY_PAUSE or
                    PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                    PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS
            )
            .setState(pbState, _positionMs.value, speed, SystemClock.elapsedRealtime())
            .build()
        mediaSession?.setPlaybackState(state)
        _updateMediaNotification()
    }

    // consumers extrapolate position from (position, speed, updateTime): push only discontinuities
    private fun _updateVideoPlaybackState(positionSeconds: Float, rate: Float) {
        val playing = rate > 0f
        val posMs = (positionSeconds * 1000).toLong()
        val now = SystemClock.elapsedRealtime()
        val expectedMs = _lastVideoStatePosMs +
            if (_lastVideoStateRate > 0f) ((now - _lastVideoStateAtMs) * _lastVideoStateRate).toLong() else 0L
        if (rate == _lastVideoStateRate && abs(posMs - expectedMs) < 1000) return
        _lastVideoStateRate = rate
        _lastVideoStatePosMs = posMs
        _lastVideoStateAtMs = now
        val state = PlaybackStateCompat.Builder()
            .setActions(
                PlaybackStateCompat.ACTION_PLAY or
                    PlaybackStateCompat.ACTION_PAUSE or
                    PlaybackStateCompat.ACTION_PLAY_PAUSE or
                    PlaybackStateCompat.ACTION_STOP or
                    PlaybackStateCompat.ACTION_FAST_FORWARD or
                    PlaybackStateCompat.ACTION_REWIND or
                    PlaybackStateCompat.ACTION_SEEK_TO
            )
            .setState(
                if (playing) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED,
                posMs,
                rate,
                now
            )
            .build()
        mediaSession?.setPlaybackState(state)
    }

    private var _lastVideoStateRate = -1f
    private var _lastVideoStatePosMs = 0L
    private var _lastVideoStateAtMs = 0L

    private fun _refreshDacpPlayer() {
        _mainHandler.post { dacpPlayer.refresh() }
    }

    private fun clearPin() {
        _lastPin = null
        pinCallback?.invoke(null)
        _updateMediaNotification()
    }

    fun collectDebugInfo() = DebugInfo(
        videoCodec = videoRenderer.codecName,
        videoRes = _videoResolution.value,
        videoFps = videoRenderer.fps,
        videoBitrate = videoRenderer.bitrateBps,
        videoFrames = videoRenderer.frameCount,
        droppedFrames = videoRenderer.droppedFrames,
        framePacingJitterUs = videoRenderer.framePacingJitterUs,
        audioCodec = audioRenderer.codecLabel,
        serverVolume = 100 * audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) / _serverVolMax(),
        clientVolume = (100 * clientVolume()).roundToInt(),
        audio = audioRenderer.audioDebug(),
        connections = _connectionCount.value,
    )

    // helpers

    internal class NetworkAddressSource(val name: String, val hardwareAddress: () -> ByteArray?)

    private fun getHwAddr(): ByteArray = selectReceiverHardwareAddress {
        NetworkInterface.getNetworkInterfaces()?.asSequence().orEmpty().map { iface ->
            NetworkAddressSource(iface.name, iface::getHardwareAddress)
        }
    }

    internal fun selectReceiverHardwareAddress(interfaces: () -> Sequence<NetworkAddressSource>): ByteArray {
        try {
            for (iface in interfaces()) {
                if (iface.name.startsWith("wlan") || iface.name.startsWith("eth")) {
                    val mac = iface.hardwareAddress()
                    if (isUsableMac(mac)) return mac!!
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to get hardware address", e)
        }

        // fall back to stable per-install random address
        return persistedRandomMac()
    }

    private fun isUsableMac(mac: ByteArray?): Boolean =
        mac != null && mac.size == 6 &&
            mac.any { it != 0.toByte() } &&
            !(mac[0] == 0x02.toByte() && mac.drop(1).all { it == 0.toByte() })

    private fun persistedRandomMac(): ByteArray {
        macFromString(prefs.getString(Prefs.FALLBACK_MAC_ADDRESS, null))
            ?.takeIf { isUsableMac(it) }?.let { return it }
        return randomAaiMac().also { mac ->
            prefs.edit().putString(Prefs.FALLBACK_MAC_ADDRESS, macToString(mac)).apply()
        }
    }

    // random locally-administered unicast MAC in AAI SLAP quadrant
    private fun randomAaiMac(): ByteArray {
        val mac = ByteArray(6).also { SecureRandom().nextBytes(it) }
        mac[0] = ((mac[0].toInt() and 0xF0) or 0x0A).toByte()
        return mac
    }

    private fun macToString(mac: ByteArray): String = mac.joinToString(":") { "%02x".format(it) }

    private fun macFromString(s: String?): ByteArray? {
        if (s == null || !MAC_ADDRESS_FORMAT.matches(s)) return null
        return s.split(':').map { it.toInt(16).toByte() }.toByteArray()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel),
            NotificationManager.IMPORTANCE_LOW
        )
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        return _buildMediaNotification()
    }

    private fun promoteToForeground() {
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        )
        foregroundStarted = true
    }

    private fun shouldLaunchOnConnect(): Boolean {
        return prefs[Prefs.LAUNCH_ON_CONNECT]
    }

    private fun _buildMediaNotification(): Notification {
        val intent = Intent(this, MainActivity::class.java)
        val pi = PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)
        val info = _trackInfo.value
        val isAudio = _audioOnly.value && info.title.isNotEmpty()

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(pi)
            .setOngoing(true)

        if (capture.state.value.armed) {
            builder.setContentTitle(getString(R.string.tools_record_title))
                .setContentText(capture.state.value.message)
                .addAction(android.R.drawable.ic_media_pause, getString(R.string.tools_record_stop), _mediaAction(ACTION_STOP_CAPTURE))
        } else if (isAudio) {
            builder.setContentTitle(info.title).setContentText(info.artist).setSubText(info.album)
            info.coverArt?.let { builder.setLargeIcon(it) }
            mediaSession?.sessionToken?.let { token ->
                builder.setStyle(
                    MediaNotificationCompat.MediaStyle()
                        .setMediaSession(token)
                        .setShowActionsInCompactView(0, 1, 2)
                )
                // transport action buttons
                builder.addAction(android.R.drawable.ic_media_previous, "Prev", _mediaAction(ACTION_PREV))
                builder.addAction(android.R.drawable.ic_media_pause, "Pause", _mediaAction(ACTION_PLAY_PAUSE))
                builder.addAction(android.R.drawable.ic_media_next, "Next", _mediaAction(ACTION_NEXT))
            }
        } else {
            if (_lastPin != null) {
                builder.setContentTitle(getString(R.string.notification_pin_title))
                    .setContentText(getString(R.string.notification_pin_text, _lastPin))
            } else {
                builder.setContentTitle(getString(R.string.notification_title))
                    .setContentText(getString(R.string.notification_text))
            }
        }
        return builder.build()
    }

    private fun launchMainActivity() {
        Handler(Looper.getMainLooper()).post {
            val launchIntent = Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            try {
                startActivity(launchIntent)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to launch activity", e)
            }
        }
    }

    private fun _mediaAction(action: String): PendingIntent {
        val intent = Intent(action).setPackage(packageName)
        return PendingIntent.getBroadcast(
            this,
            action.hashCode(),
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    private fun _updateMediaNotification() {
        if (_serverState.value != ServerState.RUNNING) return
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, _buildMediaNotification())
    }

    enum class ServerState {
        STOPPED,
        RUNNING,
        ERROR
    }

    companion object {
        private const val TAG = "AirPlayService"
        private val MAC_ADDRESS_FORMAT = Regex("[0-9a-fA-F]{2}(?::[0-9a-fA-F]{2}){5}")
        private const val CLIENT_VOL_EPS = 0.033f
        private const val CLIENT_VOL_MAX_STEPS = 32
        private const val CLIENT_VOL_TIMEOUT_MS = 800L
        private const val CHANNEL_ID = "airplay_service"
        private const val NOTIFICATION_ID = 1
        const val ACTION_PLAY_PAUSE = "io.github.jqssun.airplay.PLAY_PAUSE"
        const val ACTION_NEXT = "io.github.jqssun.airplay.NEXT"
        const val ACTION_PREV = "io.github.jqssun.airplay.PREV"
        const val ACTION_STOP_CAPTURE = "com.buzincast.tv.STOP_CAPTURE"
        const val ACTION_START_SERVER = "io.github.jqssun.airplay.START_SERVER"
        // shared with dpad/double-tap seeks
        const val VIDEO_SEEK_STEP_MS = 10_000L
        const val VIDEO_POLL_PENDING_TIMEOUT_MS = 3_000L

        private const val AUDIO_CONFIG_DEBOUNCE_MS = 500L
        private const val SERVER_RESTART_DEBOUNCE_MS = 500L

        // airplay volume is linear in dB along sender slider
        private fun _dbToFrac(db: Float) = if (db <= -144f) 0f else ((db + 30f) / 30f).coerceIn(0f, 1f)
        private fun _fracToDb(frac: Float) = if (frac <= 0f) -144f else -30f + 30f * frac
        private fun _clientGain(frac: Float) = if (frac <= 0f) 0f else 10f.pow(_fracToDb(frac) / 20f)
    }
}
