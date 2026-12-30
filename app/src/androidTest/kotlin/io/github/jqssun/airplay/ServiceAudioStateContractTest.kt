package io.github.jqssun.airplay

import android.app.Application
import android.app.Notification
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.media.AudioManager
import android.net.Uri
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaControllerCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.content.FileProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelStore
import androidx.media.app.NotificationCompat.MediaStyle
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.buzincast.core.AsyncLogStore
import io.buzincast.core.MediaRequest
import io.buzincast.core.Protocol
import io.buzincast.core.ReceiverPlaybackPort
import io.buzincast.core.SessionKind
import io.buzincast.core.SessionPhase
import io.buzincast.core.SessionToken
import io.buzincast.media.FCastFrame
import io.buzincast.media.MirrorPacket
import io.buzincast.media.MirrorPacketCodec
import io.buzincast.media.SecureMirrorChannel
import io.github.jqssun.airplay.service.AirPlayService
import io.github.jqssun.airplay.audio.DacpController
import io.github.jqssun.airplay.audio.VolumeBroadcast
import io.github.jqssun.airplay.discovery.FCastReceiver
import io.github.jqssun.airplay.discovery.MdnsService
import io.github.jqssun.airplay.media.ExternalSubtitles
import io.github.jqssun.airplay.media.MirrorCapture
import io.github.jqssun.airplay.media.MirrorRelay
import io.github.jqssun.airplay.media.PhotoActivity
import io.github.jqssun.airplay.renderer.AudioRenderer
import io.github.jqssun.airplay.renderer.AudioConfig
import io.github.jqssun.airplay.renderer.PlaybackSnapshot
import io.github.jqssun.airplay.viewmodel.MainViewModel
import io.leancast.app.Net
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicInteger

/** Real bound service and MediaSession contracts. Each case leaves the receiver stopped. */
@RunWith(AndroidJUnit4::class)
class ServiceAudioStateContractTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val mediaSessionField by lazy {
        AirPlayService::class.java.getDeclaredField("mediaSession").apply { isAccessible = true }
    }
    private lateinit var service: AirPlayService
    private lateinit var mediaSession: MediaSessionCompat
    private lateinit var controller: MediaControllerCompat
    private lateinit var connection: ServiceConnection
    private var binding = false
    private var originalApproval: Boolean? = null
    private var originalApprovalPresent = false
    private val publishedPlayback = AtomicReference<PlaybackStateCompat?>()
    private val callback = object : MediaControllerCompat.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackStateCompat?) {
            publishedPlayback.set(state)
        }
    }

    private fun main(block: () -> Unit) = instrumentation.runOnMainSync(block)
    private fun playback() = requireNotNull(publishedPlayback.get()) { "No published playback state" }
    private fun metadata() = requireNotNull(controller.metadata) { "No published metadata" }
    private fun withoutAutoLaunch(block: () -> Unit) {
        val prefs = context.getSharedPreferences(Prefs.NAME, Context.MODE_PRIVATE)
        val key = Prefs.LAUNCH_ON_CONNECT.key
        val original = prefs.takeIf { it.contains(key) }?.let(Prefs.LAUNCH_ON_CONNECT::read)
        assertTrue(prefs.edit().putBoolean(key, false).commit())
        try {
            block()
        } finally {
            val editor = prefs.edit()
            if (original == null) editor.remove(key) else editor.putBoolean(key, original)
            assertTrue(editor.commit())
        }
    }

    private fun await(message: String, timeoutMs: Long = 15_000, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            Thread.sleep(25)
        }
        fail(message)
    }

    @Before fun bindStoppedService() {
        val prefs = context.getSharedPreferences(Prefs.NAME, 0)
        originalApprovalPresent = prefs.contains(Prefs.APPROVE_CONNECTIONS.key)
        originalApproval = Prefs.APPROVE_CONNECTIONS.read(prefs)
        val connected = CountDownLatch(1)
        val value = AtomicReference<AirPlayService?>()
        connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                value.set((binder as? AirPlayService.LocalBinder)?.service)
                connected.countDown()
            }
            override fun onServiceDisconnected(name: ComponentName?) {}
        }
        binding = context.bindService(Intent(context, AirPlayService::class.java), connection, Context.BIND_AUTO_CREATE)
        assertTrue("Service binding rejected", binding)
        assertTrue("Service binder did not arrive", connected.await(15, TimeUnit.SECONDS))
        service = requireNotNull(value.get()) { "Unexpected service binder" }
        main {
            assertEquals(AirPlayService.ServerState.STOPPED, service.serverState.value)
            mediaSession = requireNotNull(mediaSessionField.get(service) as? MediaSessionCompat)
            controller = MediaControllerCompat(context, mediaSession.sessionToken)
            controller.registerCallback(callback, Handler(Looper.getMainLooper()))
        }
    }

    @After fun destroyServiceAndRestore() {
        try {
            if (::service.isInitialized) main {
                if (::controller.isInitialized) controller.unregisterCallback(callback)
                service.pinCallback = null
                assertEquals("Audio-state contract left a receiver running", AirPlayService.ServerState.STOPPED,
                    service.serverState.value)
            }
        } finally {
            if (binding) {
                context.unbindService(connection)
                context.stopService(Intent(context, AirPlayService::class.java))
                binding = false
            }
            if (::service.isInitialized) await("Bound service did not reach DESTROYED") {
                var destroyed = false
                main { destroyed = service.lifecycle.currentState == Lifecycle.State.DESTROYED }
                destroyed
            }
            originalApproval?.let {
                val prefs = context.getSharedPreferences(Prefs.NAME, 0)
                val editor = prefs.edit()
                if (originalApprovalPresent) editor.putBoolean(Prefs.APPROVE_CONNECTIONS.key, it)
                else editor.remove(Prefs.APPROVE_CONNECTIONS.key)
                assertTrue("Preference restoration did not flush", editor.commit())
            }
            if (runCatching { Class.forName("org.jacoco.agent.rt.RT") }.isSuccess) DebugCoverage.dump(context)
        }
    }

    @Test fun occupiedReceiverPortCanBeRetriedAfterItIsReleased() = withoutAutoLaunch {
        val prefs = context.getSharedPreferences(Prefs.NAME, Context.MODE_PRIVATE)
        val portKey = Prefs.SERVER_PORT.key
        val usbKey = Prefs.USB_ONLY.key
        val audioKey = Prefs.ADVERTISE_AUDIO.key
        val benchmarkKey = Prefs.BENCHMARK_LOG.key
        val nameKey = Prefs.SERVER_NAME.key
        val originalPort = prefs.takeIf { it.contains(portKey) }?.let(Prefs.SERVER_PORT::read)
        val originalUsbMode = prefs.takeIf { it.contains(usbKey) }?.let(Prefs.USB_ONLY::read)
        val originalAudio = prefs.takeIf { it.contains(audioKey) }?.let(Prefs.ADVERTISE_AUDIO::read)
        val originalBenchmark = prefs.takeIf { it.contains(benchmarkKey) }?.let(Prefs.BENCHMARK_LOG::read)
        val originalName = prefs.getString(nameKey, null)
        val loopback = InetAddress.getByName("127.0.0.1")
        fun isListening(port: Int) = runCatching {
            Socket(loopback, port).use { it.isConnected }
        }.getOrDefault(false)

        try {
            val port = ServerSocket(0, 1, loopback).use { occupied ->
                assertTrue(prefs.edit().putInt(portKey, occupied.localPort).putBoolean(usbKey, true)
                    .putBoolean(benchmarkKey, true).putString(nameKey, "   ").commit())
                ContextCompat.startForegroundService(context, Intent(context, AirPlayService::class.java)
                    .setAction(AirPlayService.ACTION_START_SERVER))
                await("The automatic start did not report the occupied port") {
                    service.serverState.value == AirPlayService.ServerState.ERROR
                }
                occupied.localPort
            }

            main {
                service.startServer()
                assertEquals(AirPlayService.ServerState.RUNNING, service.serverState.value)
                service.startServer()
                assertEquals(AirPlayService.ServerState.RUNNING, service.serverState.value)
            }
            await("Receiver did not listen on the released port") { isListening(port) }
            main {
                val renderer = service.videoRenderer
                assertTrue("Receiver did not enable benchmark logs", renderer.benchmarkLog)
                val originalLogCallback = service.logCallback
                val lines = mutableListOf<String>()
                try {
                    val sample = byteArrayOf(0, 0, 0, 1, 0x61)
                    service.logCallback = null
                    renderer.feedFrame(sample, 0, isH265 = false)
                    service.logCallback = { lines += it }
                    val window = renderer.javaClass.getDeclaredField("_lastStatReset").apply { isAccessible = true }
                    window.setLong(renderer, 0)
                    renderer.feedFrame(sample, 1, isH265 = false)
                    val line = lines.single { it.startsWith("fps=") }
                    assertTrue("Benchmark message omitted the receiver resolution: $line",
                        line.endsWith("res=${service.videoResolution.value}"))
                } finally {
                    service.logCallback = originalLogCallback
                }
            }

            val replacementPort = ServerSocket(0, 1, loopback).use { occupied ->
                assertTrue(prefs.edit().putInt(portKey, occupied.localPort).putBoolean(audioKey, false).commit())
                await("Changing to a busy port did not report a receiver error") {
                    service.serverState.value == AirPlayService.ServerState.ERROR
                }
                assertFalse("The old port remained open after the failed restart", isListening(port))
                occupied.localPort
            }

            main { service.startServer() }
            await("Receiver did not recover on the replacement port") { isListening(replacementPort) }
            assertEquals(AirPlayService.ServerState.RUNNING, service.serverState.value)
            main {
                val advertiser = requireNotNull(AirPlayService::class.java.getDeclaredField("usbAdvertiser")
                    .apply { isAccessible = true }.get(service))
                val published = advertiser.javaClass.getDeclaredField("services").apply { isAccessible = true }
                    .get(advertiser) as List<*>
                assertEquals(listOf("_airplay._tcp" to replacementPort),
                    published.filterIsInstance<MdnsService>().map { it.type to it.port })
                assertEquals(Prefs.SERVER_NAME.def, published.filterIsInstance<MdnsService>().single().name)

                @Suppress("UNCHECKED_CAST")
                val linkChanged = advertiser.javaClass.getDeclaredField("onLink").apply { isAccessible = true }
                    .get(advertiser) as (String?, Inet4Address?) -> Unit
                val originalLogCallback = service.logCallback
                val linkMessages = mutableListOf<String>()
                try {
                    service.logCallback = { message ->
                        if (message.startsWith("USB link ")) linkMessages += message
                    }
                    linkChanged("usb0", InetAddress.getByName("192.0.2.4") as Inet4Address)
                    linkChanged(null, null)
                    assertEquals(listOf("USB link up on usb0 (192.0.2.4)", "USB link down"), linkMessages)
                } finally {
                    service.logCallback = originalLogCallback
                }
            }
        } finally {
            main { service.stopServer() }
            val restore = prefs.edit()
            if (originalPort == null) restore.remove(portKey) else restore.putInt(portKey, originalPort)
            if (originalUsbMode == null) restore.remove(usbKey) else restore.putBoolean(usbKey, originalUsbMode)
            if (originalAudio == null) restore.remove(audioKey) else restore.putBoolean(audioKey, originalAudio)
            if (originalBenchmark == null) restore.remove(benchmarkKey) else restore.putBoolean(benchmarkKey, originalBenchmark)
            if (originalName == null) restore.remove(nameKey) else restore.putString(nameKey, originalName)
            assertTrue(restore.commit())
        }
    }

    @Test fun androidServiceDestructionClosesTheActiveReceiverAndMediaSession() = withoutAutoLaunch {
        val prefs = context.getSharedPreferences(Prefs.NAME, Context.MODE_PRIVATE)
        val portKey = Prefs.SERVER_PORT.key
        val originalPort = prefs.takeIf { it.contains(portKey) }?.let(Prefs.SERVER_PORT::read)
        val loopback = InetAddress.getByName("127.0.0.1")
        val port = ServerSocket(0, 1, loopback).use { it.localPort }
        val sessionDestroyed = CountDownLatch(1)
        val sessionCallback = object : MediaControllerCompat.Callback() {
            override fun onSessionDestroyed() { sessionDestroyed.countDown() }
        }

        try {
            assertTrue(prefs.edit().putInt(portKey, port).commit())
            main {
                controller.registerCallback(sessionCallback, Handler(Looper.getMainLooper()))
                service.startServer()
                assertEquals(AirPlayService.ServerState.RUNNING, service.serverState.value)
            }
            Socket(loopback, port).use { assertTrue(it.isConnected) }
            context.unbindService(connection)
            binding = false
            assertTrue("Android did not stop the started service",
                context.stopService(Intent(context, AirPlayService::class.java)))

            assertTrue("The receiver kept its media session after Android stopped the service",
                sessionDestroyed.await(10, TimeUnit.SECONDS))
            await("Android did not destroy the receiver service") {
                var destroyed = false
                main { destroyed = service.lifecycle.currentState == Lifecycle.State.DESTROYED }
                destroyed
            }
            assertEquals(AirPlayService.ServerState.STOPPED, service.serverState.value)
            assertThrows(java.net.ConnectException::class.java) { Socket(loopback, port).close() }
        } finally {
            main {
                if (binding) service.stopServer()
                controller.unregisterCallback(sessionCallback)
            }
            val restore = prefs.edit()
            if (originalPort == null) restore.remove(portKey) else restore.putInt(portKey, originalPort)
            assertTrue(restore.commit())
        }
    }

    @Test fun audioCodecChangesUpdateTheirLabelsAndStopClearsTheLastCodec() = withoutAutoLaunch {
        val renderer = service.audioRenderer
        try {
            main {
                service.startServer()
                assertEquals(AirPlayService.ServerState.RUNNING, service.serverState.value)
                for ((codec, samples, label) in listOf(
                    Triple(AudioRenderer.CT_ALAC, 352, "ALAC"),
                    Triple(AudioRenderer.CT_AAC_LC, 1024, "AAC-LC"),
                    Triple(AudioRenderer.CT_AAC_ELD, 480, "AAC-ELD"),
                    Triple(99, 480, "?"),
                )) {
                    service.onAudioFormat(codec, samples, usingScreen = true)
                    assertEquals(label, renderer.codecLabel)
                }
            }
        } finally {
            main { service.stopServer() }
        }
        assertEquals("", renderer.codecLabel)
    }

    @Test fun pauseFreezesExtrapolatedPositionAndResumeContinuesFromIt() {
        main { service.onProgress(0, 44100, 44100 * 60L) }
        await("Position did not extrapolate from the sender report") { service.currentPositionMs() >= 1300 }
        var frozen = -1L
        main {
            val started = SystemClock.elapsedRealtime()
            val before = service.currentPositionMs()
            service.onAudioTeardown()
            val finished = SystemClock.elapsedRealtime()
            frozen = service.currentPositionMs()
            assertFalse(service.playing.value)
            assertTrue("Pause rewound from $before to $frozen", frozen >= before)
            assertTrue("Pause moved beyond elapsed time", frozen <= before + finished - started + 1)
            assertEquals(frozen, service.positionMs.value)
        }
        await("Pause did not reach the real media session") {
            publishedPlayback.get()?.let { it.state == PlaybackStateCompat.STATE_PAUSED && it.position == frozen } == true
        }
        Thread.sleep(150)
        assertEquals("Paused position continued advancing", frozen, service.currentPositionMs())
        main { service.togglePlayPause() }
        assertTrue(service.playing.value)
        await("Resume did not continue from frozen position") { service.currentPositionMs() >= frozen + 150 }
    }

    @Test fun repeatedRemotePlayDoesNotRewindPositionOrItsPublishedAnchor() {
        main { service.onProgress(0, 44100, 44100 * 60L) }
        await("Initial progress was not published") {
            publishedPlayback.get()?.let { it.state == PlaybackStateCompat.STATE_PLAYING && it.position == 1000L } == true
        }
        await("Position did not advance") { service.currentPositionMs() >= 1300 }
        var before = -1L
        var updated = -1L
        main {
            before = service.currentPositionMs()
            updated = playback().lastPositionUpdateTime
            controller.transportControls.play()
        }
        await("Remote play did not publish a new state") {
            publishedPlayback.get()?.let { it.lastPositionUpdateTime > updated } == true
        }
        assertTrue(service.playing.value)
        assertEquals(PlaybackStateCompat.STATE_PLAYING, playback().state)
        assertTrue("Remote play published a stale position", playback().position >= before)
        assertTrue("Remote play rewound the extrapolation", service.currentPositionMs() >= before)
    }

    @Test fun degenerateProgressKeepsPausedStateAndCurrentPositionClampsToDuration() {
        main {
            service.onProgress(44100, 0, 44100 * 3L)
            assertEquals(0L, service.positionMs.value)
            assertEquals(2000L, service.durationMs.value)
            service.onProgress(0, 44100 * 9L, 44100 * 2L)
            assertEquals(2000L, service.currentPositionMs())
            service.onAudioTeardown()
            val position = service.positionMs.value
            val duration = service.durationMs.value
            assertTrue("Pausing moved position outside the duration", position in 0..duration)
            service.onProgress(100, 200, 100)
            service.onProgress(100, 200, 0)
            assertFalse("Degenerate progress resumed playback", service.playing.value)
            assertEquals(position, service.positionMs.value)
            assertEquals(duration, service.durationMs.value)
        }
    }

    private fun item(tag: String, payload: ByteArray): ByteArray =
        tag.toByteArray(Charsets.US_ASCII) + ByteBuffer.allocate(4).putInt(payload.size).array() + payload
    private fun text(tag: String, value: String) = item(tag, value.toByteArray(Charsets.UTF_8))

    private fun coverPng(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(color)
            ByteArrayOutputStream().use { stream ->
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
                stream.toByteArray()
            }
        } finally { bitmap.recycle() }
    }

    @Test fun metadataAndLosslessArtReachTheRealMediaSessionAndSurvivePartialMetadata() {
        val data = item("mlit", text("minm", "First title") + text("asar", "Artist") +
            text("asal", "Album") + text("asgn", "Genre") + item("astm", ByteBuffer.allocate(4).putInt(9000).array()))
        val color = Color.rgb(22, 180, 70)
        val png = coverPng(color)
        lateinit var cover: Bitmap
        main {
            service.onMetadata(data)
            service.onCoverArt(png)
            assertEquals("First title", service.trackInfo.value.title)
            assertEquals("Artist", service.trackInfo.value.artist)
            assertEquals("Album", service.trackInfo.value.album)
            assertEquals("Genre", service.trackInfo.value.genre)
            assertEquals(9000L, service.durationMs.value)
            cover = requireNotNull(service.trackInfo.value.coverArt)
            assertEquals(color, cover.getPixel(4, 4))
        }
        await("Metadata/artwork were not published to the media session") {
            controller.metadata?.let {
                it.getString(MediaMetadataCompat.METADATA_KEY_TITLE) == "First title" &&
                    it.getBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART) != null
            } == true
        }
        assertEquals(9000L, metadata().getLong(MediaMetadataCompat.METADATA_KEY_DURATION))
        assertEquals(color, requireNotNull(metadata().getBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART)).getPixel(4, 4))
        main {
            service.onCoverArt(byteArrayOf(1, 2, 3))
            assertSame("Invalid artwork replaced the valid image", cover, service.trackInfo.value.coverArt)
            service.onMetadata(item("mlit", text("minm", "Second title")))
            assertEquals("Partial metadata discarded duration", 9000L, service.durationMs.value)
            assertSame("Partial metadata discarded artwork", cover, service.trackInfo.value.coverArt)
        }
        await("Partial metadata was not published") {
            controller.metadata?.getString(MediaMetadataCompat.METADATA_KEY_TITLE) == "Second title"
        }
    }

    @Test fun duplicatePinsAreCoalescedButChangedPinsReachTheConsumer() {
        val pins = mutableListOf<String?>()
        main {
            service.pinCallback = { pins.add(it) }
            assertEquals("New listener must receive the current empty PIN", listOf<String?>(null), pins)
            service.onDisplayPin("1234")
            service.onDisplayPin("1234")
            service.onDisplayPin("5678")
            assertEquals(listOf(null, "1234", "5678"), pins)
            val replacement = mutableListOf<String?>()
            service.pinCallback = { replacement.add(it) }
            assertEquals(listOf("5678"), replacement)
        }
    }

    @Test fun mirrorAudioKeepsTheMediaSessionInactiveAndDropsThePreviousTrack() {
        main {
            val emptyTrack = service.trackInfo.value
            val title = "Track before mirroring"
            service.onAudioFormat(2, 352, false)
            service.onMetadata(item("mlit", text("minm", title)))
            service.onProgress(0, 44100, 44100 * 60L)
            assertTrue(service.audioOnly.value)
            assertTrue(mediaSession.isActive)
            assertEquals(title, service.trackInfo.value.title)
            assertTrue(service.positionMs.value > 0)
            assertTrue(service.durationMs.value > 0)

            service.onMirrorRunning(true)
            try {
                assertFalse(service.audioOnly.value)
                assertFalse(mediaSession.isActive)
                assertEquals(emptyTrack, service.trackInfo.value)
                assertEquals(0L, service.positionMs.value)
                assertEquals(0L, service.durationMs.value)
                assertEquals(0L, service.currentPositionMs())

                service.onAudioFormat(2, 352, true)
                assertFalse(service.audioOnly.value)
                assertFalse(mediaSession.isActive)
                assertEquals(emptyTrack, service.trackInfo.value)
            } finally {
                service.onMirrorRunning(false)
            }
            assertTrue(service.audioOnly.value)
            assertTrue(mediaSession.isActive)
            service.onMirrorRunning(false)
            assertTrue(mediaSession.isActive)
            assertEquals(emptyTrack, service.trackInfo.value)
        }
    }

    @Test fun standaloneAudioClosesAnIdleRelayAndKeepsItsSessionWhenFormatIsRepeated() = withoutAutoLaunch {
        main {
            service.relay.listen()
            assertTrue(service.relay.state.value.listening)
            service.onConnectionInit()
            try {
                service.onDisplayPin("1234")
                val pins = mutableListOf<String?>()
                service.pinCallback = { pins.add(it) }

                service.onAudioFormat(2, 352, false)
                val session = requireNotNull(service.sessionSnapshot())
                assertEquals(Protocol.AIRPLAY, session.token.protocol)
                assertEquals(SessionKind.AUDIO, session.kind)
                assertEquals(SessionPhase.PLAYING, session.phase)
                assertEquals(listOf("1234", null), pins)
                assertFalse(service.relay.state.value.listening)
                assertTrue(service.audioOnly.value)
                assertTrue(mediaSession.isActive)

                service.onMetadata(item("mlit", text("minm", "Current track")))
                val progressAt = SystemClock.elapsedRealtime()
                service.onProgress(0, 44100, 44100 * 60L)
                service.onAudioFormat(2, 352, false)
                assertEquals(session, service.sessionSnapshot())
                assertEquals("Current track", service.trackInfo.value.title)
                val maximumPosition = 1000L + (SystemClock.elapsedRealtime() - progressAt)
                assertTrue("The new format reset or jumped the playback position",
                    service.positionMs.value in 1000L..maximumPosition)
                assertEquals(60000L, service.durationMs.value)
                assertEquals(listOf("1234"), pins.filterNotNull())
                assertNull(pins.last())
                assertTrue(mediaSession.isActive)
            } finally {
                service.onConnectionDestroy()
            }
        }
    }

    @Test fun mirrorSizeRejectsInvalidDimensionsAndUpdatesAnOwnedSession() = withoutAutoLaunch {
        main {
            val initialResolution = service.videoResolution.value
            val initialAspect = service.videoAspect.value
            for ((width, height) in listOf(0f to 1080f, 1920f to 0f)) {
                service.onVideoSize(1920f, 1080f, width, height)
                assertNull(service.sessionSnapshot())
                assertFalse(service.mirroringActive.value)
                assertEquals(initialResolution, service.videoResolution.value)
                assertEquals(initialAspect, service.videoAspect.value, 0f)
            }

            service.relay.listen()
            assertTrue(service.relay.state.value.listening)
            service.onConnectionInit()
            service.onDisplayPin("1234")
            val pins = mutableListOf<String?>()
            service.pinCallback = { pins.add(it) }
            service.onMirrorRunning(true)
            service.onVideoSize(1920f, 1080f, 1280f, 720f)
            val first = requireNotNull(service.sessionSnapshot())
            assertEquals(Protocol.AIRPLAY, first.token.protocol)
            assertEquals(SessionKind.MIRROR, first.kind)
            assertEquals(SessionPhase.PLAYING, first.phase)
            assertFalse(service.relay.state.value.listening)
            assertEquals(listOf("1234", null), pins)
            assertTrue(service.mirroringActive.value)
            assertEquals("1280x720", service.videoResolution.value)

            service.onVideoSize(1080f, 1920f, 720f, 1280f)
            assertEquals(first.token, service.sessionSnapshot()?.token)
            assertEquals("720x1280", service.videoResolution.value)
            assertEquals(720f / 1280f, service.videoAspect.value, 0f)
            service.onMirrorRunning(false)
            service.onConnectionDestroy()
            assertFalse(service.mirroringActive.value)
            assertNull(service.sessionSnapshot())
        }
    }

    @Test fun onlyTheFinalSenderDisconnectClearsSharedAudioState() = withoutAutoLaunch {
        main {
            service.onConnectionInit()
            service.onConnectionInit()
            service.onAudioFormat(2, 352, false)
            service.onMetadata(item("mlit", text("minm", "Shared audio")))
            service.onProgress(0, 44100, 44100 * 60L)
            val session = requireNotNull(service.sessionSnapshot())
            assertEquals(SessionKind.AUDIO, session.kind)
            assertEquals(SessionPhase.PLAYING, session.phase)
            assertEquals(2, service.connectionCount.value)

            // A native reset notification is diagnostic; it must not tear down
            // the shared audio state before the corresponding disconnect.
            val originalLog = service.logCallback
            val resetLogs = mutableListOf<String>()
            try {
                service.logCallback = { resetLogs += it }
                service.onConnectionReset(17)
                assertEquals(listOf("Connection reset: 17"), resetLogs)
                assertEquals(2, service.connectionCount.value)
                assertEquals(session, service.sessionSnapshot())
                assertEquals("Shared audio", service.trackInfo.value.title)
                assertTrue(mediaSession.isActive)
            } finally {
                service.logCallback = originalLog
            }

            service.onConnectionDestroy()
            assertEquals(1, service.connectionCount.value)
            assertEquals(session, service.sessionSnapshot())
            assertEquals("Shared audio", service.trackInfo.value.title)
            assertEquals(1000L, service.positionMs.value)
            assertEquals(60000L, service.durationMs.value)
            assertTrue(service.audioOnly.value)
            assertTrue(mediaSession.isActive)

            service.onConnectionDestroy()
            assertEquals(0, service.connectionCount.value)
            assertNull(service.sessionSnapshot())
            assertEquals("", service.trackInfo.value.title)
            assertEquals(0L, service.positionMs.value)
            assertEquals(0L, service.durationMs.value)
            assertFalse(service.audioOnly.value)
            assertFalse(mediaSession.isActive)
        }
    }

    @Test fun stoppingPendingVideoKeepsSenderPollsFromReopeningIt() = withoutAutoLaunch {
        main {
            service.onVideoSessionPoll()
            assertTrue("The poll did not enter the pending playback state", service.videoSessionPending())
            service.stopVideoPlayback()
        }
        instrumentation.waitForIdleSync()
        main {
            service.onVideoSessionPoll()
            assertFalse("A new poll reopened the pending state after Stop", service.videoSessionPending())
            assertFalse(service.videoPlaybackActive.value)
        }

        withLocalVideoFixture { location ->
            main {
                service.playLocalVideo(location)
                assertTrue("An explicit media load was blocked after Stop", service.videoPlaybackActive.value)
                service.stopVideoPlayback()
            }
            await("The explicit video did not stop") { !service.videoPlaybackActive.value }
        }
    }

    @Test fun queuedAirPlayCommandsRespectPlaybackReplacementAndReceiverShutdown() = withoutAutoLaunch {
        val prefs = context.getSharedPreferences(Prefs.NAME, Context.MODE_PRIVATE)
        val portKey = Prefs.SERVER_PORT.key
        val usbKey = Prefs.USB_ONLY.key
        val originalPort = prefs.takeIf { it.contains(portKey) }?.let(Prefs.SERVER_PORT::read)
        val originalUsbMode = prefs.takeIf { it.contains(usbKey) }?.let(Prefs.USB_ONLY::read)
        val port = ServerSocket(0).use { it.localPort }
        assertTrue(prefs.edit().putInt(portKey, port).putBoolean(usbKey, true).commit())
        try {
            withLocalVideoFixture("playback/remote-seek.mp4") { location ->
                main {
                    service.startServer()
                    assertEquals(AirPlayService.ServerState.RUNNING, service.serverState.value)
                    service.onVideoPlay(location, 4f)
                }
                await("An active receiver did not handle the AirPlay video request") {
                    service.videoPlaybackActive.value && service.sessionSnapshot()?.token?.protocol == Protocol.AIRPLAY
                }
                assertEquals(location, service.videoLocation.value)
                val first = requireNotNull(service.sessionSnapshot()).token

                main {
                    // The second load is queued, so Stop still captures the first session.
                    service.onVideoPlay(location, 6f)
                    service.onVideoStop()
                }
                main {
                    val replacement = requireNotNull(service.sessionSnapshot()).token
                    assertEquals(Protocol.AIRPLAY, replacement.protocol)
                    assertNotEquals(first, replacement)
                    assertTrue("Stop for the old session ended the replacement", service.videoPlaybackActive.value)
                }

                main {
                    service.onVideoPlay(location, 8f)
                    service.stopServer()
                }
                main {
                    assertEquals(AirPlayService.ServerState.STOPPED, service.serverState.value)
                    assertFalse("The queued request reopened playback after shutdown", service.videoPlaybackActive.value)
                    assertNull(service.sessionSnapshot())
                }
            }
        } finally {
            main { service.stopServer() }
            val restore = prefs.edit()
            if (originalPort == null) restore.remove(portKey) else restore.putInt(portKey, originalPort)
            if (originalUsbMode == null) restore.remove(usbKey) else restore.putBoolean(usbKey, originalUsbMode)
            assertTrue(restore.commit())
        }
    }

    @Test fun queuedAirPlayFirstPlayCanBeStoppedOrDisconnectedBeforeDispatch() = withoutAutoLaunch {
        val prefs = context.getSharedPreferences(Prefs.NAME, Context.MODE_PRIVATE)
        val portKey = Prefs.SERVER_PORT.key
        val usbKey = Prefs.USB_ONLY.key
        val originalPort = prefs.takeIf { it.contains(portKey) }?.let(Prefs.SERVER_PORT::read)
        val originalUsbMode = prefs.takeIf { it.contains(usbKey) }?.let(Prefs.USB_ONLY::read)
        val port = ServerSocket(0).use { it.localPort }
        assertTrue(prefs.edit().putInt(portKey, port).putBoolean(usbKey, true).commit())
        try {
            withLocalVideoFixture("playback/remote-seek.mp4") { location ->
                main {
                    service.startServer()
                    assertEquals(AirPlayService.ServerState.RUNNING, service.serverState.value)
                    service.onConnectionInit()
                    assertNull(service.sessionSnapshot())
                }
                val initialSeq = service.videoPlaySeq.value
                main {
                    service.onVideoPlay(location, 0f)
                    service.onVideoStop()
                    assertEquals(initialSeq, service.videoPlaySeq.value)
                }
                main {
                    assertEquals("The first queued load must actually execute", initialSeq + 1, service.videoPlaySeq.value)
                    assertFalse("Stop before token publication was lost", service.videoPlaybackActive.value)
                    assertNull(service.sessionSnapshot())
                    service.onVideoSessionPoll()
                    assertFalse(service.videoSessionPending())
                }

                main {
                    service.onVideoPlay(location, 0f)
                    service.onConnectionDestroy()
                    assertEquals(0, service.connectionCount.value)
                }
                main {
                    assertEquals(initialSeq + 2, service.videoPlaySeq.value)
                    assertFalse("Disconnect before token publication was lost", service.videoPlaybackActive.value)
                    assertNull(service.sessionSnapshot())
                }

                main {
                    service.onConnectionInit()
                    service.onVideoPlay(location, 0f)
                }
                await("A fresh sender could not start after queued teardown") {
                    service.networkPlaybackOwner == Protocol.AIRPLAY && service.videoPlaybackActive.value
                }
                main {
                    assertEquals(initialSeq + 3, service.videoPlaySeq.value)
                    assertEquals(1, service.connectionCount.value)
                    service.onVideoStop()
                }
                await("The new session could not stop normally") {
                    !service.videoPlaybackActive.value && service.sessionSnapshot() == null
                }
                main { service.onConnectionDestroy() }
            }
        } finally {
            main { service.stopServer() }
            val restore = prefs.edit()
            if (originalPort == null) restore.remove(portKey) else restore.putInt(portKey, originalPort)
            if (originalUsbMode == null) restore.remove(usbKey) else restore.putBoolean(usbKey, originalUsbMode)
            assertTrue(restore.commit())
        }
    }

    private fun withLocalVideoFixture(asset: String = "download/sample.mp4", block: (String) -> Unit) {
        val file = File.createTempFile("service-video-", ".mp4", context.cacheDir)
        try {
            instrumentation.context.assets.open(asset).use { input -> file.outputStream().use(input::copyTo) }
            block(Uri.fromFile(file).toString())
        } finally {
            service.stopVideoPlayback()
            instrumentation.waitForIdleSync()
            assertTrue(file.delete())
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test fun externalSubtitleUsesTheBoundPlayerAndKeepsItOnImportFailure() = withoutAutoLaunch {
        val sandbox = File(context.cacheDir, "model-subtitle-${System.nanoTime()}").apply { mkdirs() }
        val isolated = object : ContextWrapper(context) {
            override fun getFilesDir() = sandbox
            override fun getCacheDir() = sandbox
        }
        val app = object : Application() { init { attachBaseContext(isolated) } }
        val input = File.createTempFile("service-subtitle-", ".vtt", context.cacheDir)
        val imported = File(sandbox, "external-subtitle.vtt")
        val store = ViewModelStore()
        lateinit var model: MainViewModel
        val renderer = service.airPlayVideoPlayer
        val playerField = renderer.javaClass.getDeclaredField("player").apply { isAccessible = true }
        fun captions() = (playerField.get(renderer) as? ExoPlayer)
            ?.currentMediaItem?.localConfiguration?.subtitleConfigurations
        val title = "BuzinCast subtitle contract"
        val vtt = "WEBVTT\n\n00:00:00.000 --> 00:00:01.000\n$title\n"
        try {
            input.writeText("\uFEFF$vtt")
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", input)
            withLocalVideoFixture { location ->
                main {
                    model = MainViewModel(app)
                    store.put("subtitle", model)
                    model.subtitle(uri)
                    model.bindService(service)
                    service.playLocalVideo(location)
                    service.setVideoPlaying(false)
                    model.subtitle(uri)
                }
                await("The imported subtitle did not reach the active player") {
                    var installed = false
                    main { installed = captions()?.singleOrNull()?.uri == Uri.fromFile(imported) }
                    installed
                }
                assertEquals(vtt, imported.readText())
                val invalidUri = Uri.parse("https://example.test/remote.vtt")
                val existingFailures = model.logs.value.count { it.contains("Subtitle load failed:") }
                main { model.subtitle(invalidUri) }
                await("The invalid subtitle did not report an import failure") {
                    model.logs.value.count { it.contains("Subtitle load failed:") } > existingFailures
                }
                main {
                    assertEquals("text/vtt", captions()?.single()?.mimeType)
                    model.subtitle(null)
                }
                await("Removing the subtitle did not update the active player") {
                    var cleared = false
                    main { cleared = captions()?.isEmpty() == true }
                    cleared
                }
                fun importAcrossTransition(name: String, before: () -> Unit = {}, after: () -> Unit = {}) {
                    val edited = vtt.replace(title, name)
                    input.writeText(edited)
                    val allowRead = CompletableDeferred<Unit>()
                    lateinit var importJob: Job
                    main {
                        before()
                        importJob = requireNotNull(model.subtitle(uri) { selected ->
                            allowRead.await()
                            ExternalSubtitles.import(app, selected)
                        })
                        after()
                    }
                    instrumentation.waitForIdleSync()
                    allowRead.complete(Unit)
                    runBlocking { withTimeout(15_000) { importJob.join() } }
                    assertEquals("The import did not finish for $name", edited, imported.readText())
                    instrumentation.waitForIdleSync()
                }

                importAcrossTransition("Detached receiver", after = { model.unbindService() })
                main {
                    assertTrue(requireNotNull(captions()).isEmpty())
                    model.bindService(service)
                }
                val previousSession = service.videoPlaySeq.value
                importAcrossTransition("Replaced session", after = {
                    service.playLocalVideo(location)
                    service.setVideoPlaying(false)
                })
                main {
                    assertTrue(service.videoPlaySeq.value > previousSession)
                    assertTrue(requireNotNull(captions()).isEmpty())
                }
                // The stop is queued before the import dispatches to the file reader.
                importAcrossTransition("Stopped session", before = { service.stopVideoPlayback() })
                assertFalse(service.videoPlaybackActive.value)

            }
        } finally {
            main { store.clear() }
            input.delete()
            sandbox.deleteRecursively()
        }
    }

    @Test fun playbackDownloadRespectsEditionAndCancelsBeforePublication() = withoutAutoLaunch {
        val store = ViewModelStore()
        val handler = Handler(Looper.getMainLooper())
        val settled = CountDownLatch(1)
        val observedProgress = AtomicReference<Int?>()
        val overlayTicks = AtomicReference<Pair<Long, Long>>()
        try {
            withLocalVideoFixture { location ->
                main {
                    val model = MainViewModel(context.applicationContext as android.app.Application)
                    store.put("download", model)
                    model.bindService(service)
                    service.playLocalVideo(location)
                    service.setVideoPlaying(false)
                    model.updateFromService()
                    val initialTick = model.videoOverlayTick.value
                    model.toggleVideoDownload()
                    handler.post {
                        model.updateFromService()
                        val progress = model.videoDownloadProgress.value
                        observedProgress.set(progress)
                        if (progress != null) model.toggleVideoDownload()
                        overlayTicks.set(initialTick to model.videoOverlayTick.value)
                        handler.post { settled.countDown() }
                    }
                }
                assertTrue("Download checks did not run on the player thread", settled.await(10, TimeUnit.SECONDS))
                val (initial, final) = requireNotNull(overlayTicks.get())
                if (BuildConfig.VIDEO_DOWNLOAD_ENABLED) {
                    assertNotNull("The download action did not start an export", observedProgress.get())
                    assertEquals(initial + 2, final)
                } else {
                    assertNull("The regional edition started an export", observedProgress.get())
                    assertEquals(initial + 1, final)
                }
                assertNull("The download action did not cancel the export", service.videoDownloader.progress.value)
            }
        } finally {
            service.videoDownloader.cancel()
            main { store.clear() }
        }
    }

    @Test fun airplayMirroringReleasesThePreviousLocalPlaybackWithoutDroppingMirrorOwnership() = withoutAutoLaunch {
        withLocalVideoFixture { location ->
            main {
                service.playLocalVideo(location)
                service.setVideoPlaying(false)
                assertTrue(service.videoPlaybackActive.value)
                assertEquals(Protocol.LOCAL, service.networkPlaybackOwner)
                service.onConnectionInit()
                service.onMirrorRunning(true)
                service.onVideoSize(1920f, 1080f, 1280f, 720f)
                assertEquals(Protocol.AIRPLAY, service.sessionSnapshot()?.token?.protocol)
                assertEquals(SessionKind.MIRROR, service.sessionSnapshot()?.kind)
            }
            await("Previous local player did not release") { !service.videoPlaybackActive.value }
            main {
                assertNull(service.networkPlaybackOwner)
                assertEquals(SessionKind.MIRROR, service.sessionSnapshot()?.kind)
                assertTrue(service.mirroringActive.value)
                assertFalse(mediaSession.isActive)
                service.onMirrorRunning(false)
                service.onConnectionDestroy()
                assertNull(service.sessionSnapshot())
            }
        }
    }

    private fun sendRelayVideo(channel: SecureMirrorChannel, width: Int, height: Int, timestamp: Long) {
        // Non-keyframe NAL exercises routing and size changes without a rendering surface.
        val packet = MirrorPacket.Video(byteArrayOf(0, 0, 0, 1, 1, 0), timestamp, width, height, false)
        channel.send(MirrorPacketCodec.encode(packet))
        await("Relay did not present ${width}x$height video") {
            service.mirroringActive.value && service.videoResolution.value == "${width}x$height"
        }
    }

    @Test fun authenticatedRelayOwnsTheMirrorUntilItsEndPacket() = withoutAutoLaunch {
        main { service.relay.listen() }
        withAuthenticatedRelayPeer(service.relay.state.value) { channel ->
            sendRelayVideo(channel, 640, 360, 1_000_000_000)
            val session = requireNotNull(service.sessionSnapshot())
            assertEquals(Protocol.RELAY, session.token.protocol)
            assertEquals(SessionKind.MIRROR, session.kind)
            assertEquals(SessionPhase.PLAYING, session.phase)
            val portField = AirPlayService::class.java.getDeclaredField("playbackPort").apply { isAccessible = true }
            val playback = portField.get(service) as ReceiverPlaybackPort
            main {
                assertTrue(playback.relayReceiving)
                assertThrows(IllegalStateException::class.java) {
                    playback.load(MediaRequest("file:///unused-relay-owner-test.mp4", Protocol.FCAST))
                }
                assertFalse(playback.mediaActive)
                assertEquals(session, service.sessionSnapshot())
            }

            sendRelayVideo(channel, 360, 640, 1_033_000_000)
            assertEquals(session, service.sessionSnapshot())
            assertEquals(360f / 640f, service.videoAspect.value, 0f)

            channel.send(MirrorPacketCodec.encode(MirrorPacket.End))
            await("Relay end did not release display and session ownership") {
                !service.relay.state.value.receiving && !service.mirroringActive.value && service.sessionSnapshot() == null
            }
        }
    }

    @Test fun localPlaybackClosesRelayListeningAndReplacesAnIncomingMirror() = withoutAutoLaunch {
        withLocalVideoFixture { location ->
            main { service.relay.listen() }
            val listening = service.relay.state.value
            assertTrue(listening.listening)
            val listener = MirrorRelay::class.java.getDeclaredField("server").apply { isAccessible = true }
                .get(service.relay) as ServerSocket
            assertEquals(listening.port, listener.localPort)
            assertFalse(listener.isClosed)
            assertThrows(IllegalStateException::class.java) { service.playLocalVideo(location) }
            assertEquals(listening, service.relay.state.value)
            assertNull(service.sessionSnapshot())
            main { service.playLocalVideo(location) }
            await("Local playback did not close the relay listener") {
                !service.relay.state.value.listening && service.networkPlaybackOwner == Protocol.LOCAL
            }
            // The OS can reuse the advertised port. Verify the original listener was closed.
            assertTrue("Local playback left the original relay socket open", listener.isClosed)
            assertThrows(SocketException::class.java) { listener.accept().close() }
            service.stopVideoPlayback()
            await("Initial local playback did not end") { service.sessionSnapshot() == null }

            main { service.relay.listen() }
            withAuthenticatedRelayPeer(service.relay.state.value) { channel ->
                sendRelayVideo(channel, 640, 360, 1_000_000_000)
                val mirror = requireNotNull(service.sessionSnapshot())
                assertEquals(Protocol.RELAY, mirror.token.protocol)
                main { service.playLocalVideo(location) }
                await("Local playback did not replace the incoming mirror") {
                    !service.relay.state.value.receiving && !service.mirroringActive.value
                }
                val playback = requireNotNull(service.sessionSnapshot())
                assertEquals(Protocol.LOCAL, playback.token.protocol)
                assertEquals(SessionKind.MEDIA, playback.kind)
                assertTrue(service.videoPlaybackActive.value)
                assertEquals(location, service.videoLocation.value)
            }
        }
    }

    @Test fun mirrorCallbacksForwardAudioAndSizedVideoBeforeEndingTheRelay() = withoutAutoLaunch {
        val packets = LinkedBlockingQueue<MirrorPacket>()
        val peer = MirrorRelay(context, {}, { packets.add(it) }, {}, { true })
        val pcm = byteArrayOf(1, 0, 2, 0, 3, 0, 4, 0)
        val configuredVideo = byteArrayOf(0, 0, 0, 1, 0x65, 0x01)
        try {
            peer.listen()
            val destination = peer.state.value
            assertTrue(destination.listening)
            main {
                service.onAudioPcm(pcm, 900, 48_000, 2)
                service.relay.connect(requireNotNull(Net.lanIpv4()), destination.port, destination.code)
            }
            val connecting = context.getString(R.string.relay_connecting)
            // The receiver and sender derive keys concurrently on the emulator.
            await("The service relay did not authenticate to the peer", timeoutMs = 45_000) {
                val sender = service.relay.state.value
                val receiver = peer.state.value
                check(sender.sending || sender.message == connecting) {
                    "Relay sender stopped: ${sender.message}; peer: ${receiver.message}"
                }
                sender.sending && receiver.receiving
            }
            main {
                service.onMirrorRunning(false)
                assertTrue("A stop before any video closed the relay", service.relay.state.value.sending)
                // The receiver must see the audio first. A video callback before
                // dimensions are known must not emit an unusable video packet.
                service.onVideoData(byteArrayOf(0, 0, 0, 1, 0x65, 0x00), 1_000, false)
                service.onAudioPcm(pcm, 2_000, 48_000, 2)
                service.onVideoSize(640f, 480f, 640f, 480f)
                service.onVideoData(configuredVideo, 3_000, false)
            }
            val audio = packets.poll(10, TimeUnit.SECONDS)
            assertTrue("Expected the audio frame first, received $audio", audio is MirrorPacket.Audio)
            audio as MirrorPacket.Audio
            assertArrayEquals(pcm, audio.data)
            assertEquals(2_000L, audio.ptsNs)
            assertEquals(48_000, audio.sampleRate)
            assertEquals(2, audio.channels)

            val video = packets.poll(10, TimeUnit.SECONDS)
            assertTrue("Expected the configured video frame, received $video", video is MirrorPacket.Video)
            video as MirrorPacket.Video
            assertArrayEquals(configuredVideo, video.data)
            assertEquals(3_000L, video.ptsNs)
            assertEquals(640, video.width)
            assertEquals(480, video.height)
            assertFalse(video.hevc)

            main { service.onMirrorRunning(false) }
            val ended = context.getString(R.string.relay_ended)
            await("The mirror stop did not end the authenticated relay gracefully") {
                val sender = service.relay.state.value
                val receiver = peer.state.value
                !sender.sending && !receiver.receiving && sender.message == ended && receiver.message == ended
            }
        } finally {
            main { service.relay.stop() }
            peer.stop()
        }
    }

    @Test fun airPlayMirrorWithoutARelayPeerFollowsEditionRecordingPolicy() = withoutAutoLaunch {
        withIsolatedModel { model ->
            val h264 = context.assets.open("mirror/sample.h264").use { it.readBytes() }
            val pcm = ByteArray(64) { (it * 29 + 11).toByte() }
            val capture = service.capture
            val previousFiles = capture.directory.listFiles().orEmpty().toSet()
            try {
                main {
                    model.bindService(service)
                    assertFalse(service.relay.state.value.sending)
                    service.onConnectionInit()
                    service.onMirrorRunning(true)
                    model.toggleRecording()
                    assertEquals(BuildConfig.RECORDING_ENABLED, capture.state.value.armed)
                    service.onVideoSize(64f, 48f, 64f, 48f)
                    service.onVideoData(h264, 1_000_000_000L, false)
                    assertTrue(service.mirroringActive.value)
                }
                if (BuildConfig.RECORDING_ENABLED) {
                    await("AirPlay keyframe did not start recording") { capture.state.value.recording }
                }
                main {
                    service.onAudioPcm(pcm, 1_060_000_000L, 44_100, 2)
                    service.onMirrorRunning(false)
                    service.onConnectionDestroy()
                }
                await("AirPlay mirror did not finalize the recording") { !capture.state.value.armed }
                assertFalse(service.relay.state.value.sending)
                val newFiles = capture.directory.listFiles().orEmpty().filter { it !in previousFiles }
                if (!BuildConfig.RECORDING_ENABLED) {
                    assertFalse(capture.state.value.recording)
                    assertTrue("A recording was saved in the restricted edition", newFiles.isEmpty())
                    return@withIsolatedModel
                }
                val recording = newFiles.single()
                assertEquals(context.getString(R.string.capture_saved_file, recording.name), capture.state.value.message)
                val bytes = recording.readBytes()
                assertTrue("The AirPlay PCM callback did not reach the saved recording",
                    (0..bytes.size - pcm.size).any { offset ->
                        pcm.indices.all { index -> bytes[offset + index] == pcm[index] }
                    })
            } finally {
                capture.close()
                capture.directory.listFiles().orEmpty().filter { it !in previousFiles }.forEach { it.delete() }
            }
        }
    }

    @Test fun relaySessionReplacementRetiresPlaybackBeforePublishingTheNewListener() = withoutAutoLaunch {
        try {
            main { service.relay.listen() }
            withAuthenticatedRelayPeer(service.relay.state.value) { first ->
                sendRelayVideo(first, 640, 360, 1_000_000_000)
                val retired = requireNotNull(service.sessionSnapshot()).token
                assertEquals(Protocol.RELAY, retired.protocol)
                main {
                    service.relay.listen()
                    // This assertion runs before any deferred main callbacks.
                    // The previous relay must already have relinquished playback.
                    assertTrue(service.relay.state.value.listening)
                    assertNull("Old relay ownership outlived its listener", service.sessionSnapshot())
                    assertFalse("Old mirror is still active after retirement", service.mirroringActive.value)
                }
                withAuthenticatedRelayPeer(service.relay.state.value) { second ->
                    sendRelayVideo(second, 360, 640, 2_000_000_000)
                    val active = requireNotNull(service.sessionSnapshot())
                    assertEquals(Protocol.RELAY, active.token.protocol)
                    assertNotEquals(retired, active.token)
                    main {
                        assertEquals(active, service.sessionSnapshot())
                        assertTrue(service.mirroringActive.value)
                        assertTrue(service.relay.state.value.receiving)
                    }
                    second.send(MirrorPacketCodec.encode(MirrorPacket.End))
                    await("Replacement relay did not retire its own playback") {
                        !service.relay.state.value.receiving && !service.mirroringActive.value &&
                            service.sessionSnapshot() == null
                    }
                }
            }
        } finally {
            main { service.relay.stop() }
        }
    }

    @Test fun relayTeardownDoesNotClearTheAirPlayMirrorThatReplacedIt() = withoutAutoLaunch {
        main { service.relay.listen() }
        withAuthenticatedRelayPeer(service.relay.state.value) { channel ->
            sendRelayVideo(channel, 640, 360, 1_000_000_000)
            val relayToken = requireNotNull(service.sessionSnapshot()).token
            assertEquals(Protocol.RELAY, relayToken.protocol)
            main {
                service.onConnectionInit()
                service.onMirrorRunning(true)
                service.onVideoSize(1920f, 1080f, 1280f, 720f)
            }
            main {
                val airplay = requireNotNull(service.sessionSnapshot())
                assertEquals(Protocol.AIRPLAY, airplay.token.protocol)
                assertNotEquals(relayToken, airplay.token)
                assertFalse(service.relay.state.value.receiving)
                assertTrue(service.mirroringActive.value)
                assertEquals("1280x720", service.videoResolution.value)
                service.onMirrorRunning(false)
                service.onConnectionDestroy()
                assertNull(service.sessionSnapshot())
            }
        }
    }

    @Test fun relayRejectsPeersUntilLocalPlaybackAndTheAirPlayConnectionHaveEnded() = withoutAutoLaunch {
        withLocalVideoFixture { location ->
            fun assertPeerRejected() {
                val listener = service.relay.state.value
                assertTrue(listener.listening)
                Socket("127.0.0.1", listener.port).use { peer ->
                    peer.soTimeout = 5_000
                    assertEquals("Busy service sent pairing data", -1, peer.getInputStream().read())
                }
                assertEquals(listener, service.relay.state.value)
            }

            main {
                service.playLocalVideo(location)
                service.setVideoPlaying(false)
                service.relay.listen()
            }
            val local = requireNotNull(service.sessionSnapshot())
            assertEquals(Protocol.LOCAL, local.token.protocol)
            assertPeerRejected()
            assertEquals(local.token, service.sessionSnapshot()?.token)
            assertTrue(service.videoPlaybackActive.value)
            service.stopVideoPlayback()
            await("Local playback did not end") { service.sessionSnapshot() == null }

            main {
                service.onConnectionInit()
                service.onAudioFormat(2, 352, false)
                service.relay.listen()
            }
            val airplay = requireNotNull(service.sessionSnapshot())
            assertEquals(Protocol.AIRPLAY, airplay.token.protocol)
            assertEquals(SessionKind.AUDIO, airplay.kind)
            assertPeerRejected()
            assertEquals(airplay, service.sessionSnapshot())
            assertEquals(1, service.connectionCount.value)
            main { service.onConnectionDestroy() }

            withAuthenticatedRelayPeer(service.relay.state.value) { channel ->
                sendRelayVideo(channel, 640, 360, 1_000_000_000)
                assertEquals(Protocol.RELAY, service.sessionSnapshot()?.token?.protocol)
                channel.send(MirrorPacketCodec.encode(MirrorPacket.End))
                await("Admitted relay did not release display ownership") { service.sessionSnapshot() == null }
            }
        }
    }

    @Test fun mirrorTakeoverStopsThePreviousLocalVideoAndKeepsTheMirrorOwner() = withoutAutoLaunch {
        withLocalVideoFixture { location ->
            lateinit var mirror: SessionToken
            main {
                service.playLocalVideo(location)
                service.setVideoPlaying(false)
                assertTrue(service.videoPlaybackActive.value)
                assertEquals(Protocol.LOCAL, service.networkPlaybackOwner)
                service.onConnectionInit()
                service.onMirrorRunning(true)
                service.onVideoSize(1280f, 720f, 1280f, 720f)
                val session = requireNotNull(service.sessionSnapshot())
                assertEquals(SessionKind.MIRROR, session.kind)
                assertEquals(Protocol.AIRPLAY, session.token.protocol)
                mirror = session.token
            }
            try {
                await("The mirror did not retire the previous video") { !service.videoPlaybackActive.value }
                main {
                    assertNull(service.networkPlaybackOwner)
                    assertEquals(mirror, service.sessionSnapshot()?.token)
                    assertTrue(service.mirroringActive.value)
                    assertEquals("1280x720", service.videoResolution.value)
                    assertFalse(mediaSession.isActive)
                }
            } finally {
                main {
                    service.onMirrorRunning(false)
                    service.onConnectionDestroy()
                }
            }
            assertFalse(service.mirroringActive.value)
            assertNull(service.sessionSnapshot())
        }
    }

    @Test fun queuedMirrorTakeoverDoesNotStopNewerLocalPlayback() = withoutAutoLaunch {
        withLocalVideoFixture { location ->
            lateinit var successor: SessionToken
            main {
                service.playLocalVideo(location)
                val original = requireNotNull(service.sessionSnapshot()).token
                service.onConnectionInit()
                service.onMirrorRunning(true)
                service.onVideoSize(1920f, 1080f, 1280f, 720f)
                assertEquals(Protocol.AIRPLAY, service.sessionSnapshot()?.token?.protocol)
                service.onMirrorRunning(false)
                service.playLocalVideo(location)
                service.setVideoPlaying(false)
                val replacement = requireNotNull(service.sessionSnapshot()).token
                assertNotEquals(original, replacement)
                successor = replacement
            }
            main {
                service.onConnectionDestroy()
                assertEquals(Protocol.LOCAL, service.networkPlaybackOwner)
                assertEquals(successor, service.sessionSnapshot()?.token)
                assertTrue(service.videoPlaybackActive.value)
            }
        }
    }

    private fun replaceLocalPlayback(location: String): Pair<SessionToken, SessionToken> {
        service.playLocalVideo(location)
        val stale = requireNotNull(service.sessionSnapshot()).token
        service.playLocalVideo(location)
        val current = requireNotNull(service.sessionSnapshot()).token
        assertNotEquals(stale, current)
        return stale to current
    }

    @Test fun playbackErrorsOnlyReachTheCurrentFCastOwner() = withoutAutoLaunch {
        val receiverField = AirPlayService::class.java.getDeclaredField("fcastReceiver").apply { isAccessible = true }
        val portField = AirPlayService::class.java.getDeclaredField("playbackPort").apply { isAccessible = true }
        val playback = portField.get(service) as ReceiverPlaybackPort
        val previousReceiver = receiverField.get(service)
        val preferences = context.getSharedPreferences(Prefs.NAME, Context.MODE_PRIVATE)
        assertTrue(preferences.edit().putBoolean(Prefs.APPROVE_CONNECTIONS.key, false).commit())
        val diagnostics = java.util.concurrent.CopyOnWriteArrayList<String>()

        FCastReceiver(context, playback, "Error forwarding fixture", { diagnostics += it }, requestedPort = 0).use { receiver ->
            receiver.start()
            assertTrue(diagnostics.toString(), receiver.listeningPort > 0)
            Socket(requireNotNull(Net.lanIpv4()), receiver.listeningPort).use { socket ->
                socket.soTimeout = 5_000
                val input = socket.getInputStream()
                assertEquals(11, FCastFrame.readFrom(input)?.opcode)
                // Version is sent immediately before readyClient is published.
                // A real ping/pong proves the receiver has entered its command
                // loop before triggering playback callbacks from Android main.
                FCastFrame(12).writeTo(socket.getOutputStream())
                assertTrue("FCast did not become ready for playback errors",
                    generateSequence { FCastFrame.readFrom(input) }.take(12).any { it.opcode == 13 })
                withLocalVideoFixture { location ->
                    try {
                        main {
                            receiverField.set(service, receiver)
                            val player = service.airPlayVideoPlayer
                            val fail = requireNotNull(player.onError)
                            service.playLocalVideo(location)
                            player.setPlaying(false)
                            val local = requireNotNull(service.sessionSnapshot()).token
                            fail(local, "Local errors do not belong to the FCast client")

                            playback.load(MediaRequest(location, Protocol.FCAST))
                            player.setPlaying(false)
                            val current = requireNotNull(service.sessionSnapshot()).token
                            assertEquals(Protocol.FCAST, current.protocol)
                            fail(local, "Stale errors must be ignored")
                            receiverField.set(service, null)
                            fail(current, "Receiver is unavailable")
                            receiverField.set(service, receiver)
                            fail(current, "Current FCast playback error")
                        }
                        // The receiver sends errors on one executor. The first
                        // error must be the one for the current connected owner.
                        val error = generateSequence { FCastFrame.readFrom(input) }
                            .take(12).firstOrNull { it.opcode == 9 }
                        assertEquals("Current FCast playback error",
                            JSONObject(requireNotNull(error).body).getString("message"))
                        FCastFrame(12).writeTo(socket.getOutputStream())
                        assertTrue(generateSequence { FCastFrame.readFrom(input) }
                            .take(12).any { it.opcode == 13 })
                    } finally {
                        main { receiverField.set(service, previousReceiver) }
                    }
                }
            }
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test fun fcastSocketRejectsOccupiedScreensAndRecoversRealPlayback() = withoutAutoLaunch {
        val portField = AirPlayService::class.java.getDeclaredField("playbackPort").apply { isAccessible = true }
        val playback = portField.get(service) as ReceiverPlaybackPort
        val preferences = context.getSharedPreferences(Prefs.NAME, Context.MODE_PRIVATE)
        assertTrue(Prefs.APPROVE_CONNECTIONS.write(preferences, false))
        val diagnostics = java.util.concurrent.CopyOnWriteArrayList<String>()
        val bytes = instrumentation.context.assets.open("playback/remote-seek.mp4").use { it.readBytes() }
        val httpRequests = AtomicInteger()
        val executor = Executors.newSingleThreadExecutor()
        try {
            ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { source ->
                val http = executor.submit {
                    try {
                        while (!source.isClosed) source.accept().use { client ->
                            client.soTimeout = 5_000
                            val request = client.getInputStream().bufferedReader(Charsets.US_ASCII)
                            check(request.readLine()?.startsWith("GET /video.mp4 ") == true)
                            val range = generateSequence { request.readLine()?.takeIf(String::isNotEmpty) }
                                .toList().firstOrNull { it.startsWith("Range: bytes=", ignoreCase = true) }
                                ?.substringAfter('=')?.split('-', limit = 2)
                            val start = range?.first()?.toInt() ?: 0
                            val end = range?.getOrNull(1)?.takeIf(String::isNotEmpty)?.toInt()
                                ?.coerceAtMost(bytes.lastIndex) ?: bytes.lastIndex
                            check(start in bytes.indices && end in start..bytes.lastIndex)
                            val length = end - start + 1
                            httpRequests.incrementAndGet()
                            val headers = buildString {
                                append(if (range == null) "HTTP/1.1 200 OK\r\n" else "HTTP/1.1 206 Partial Content\r\n")
                                append("Content-Type: video/mp4\r\nAccept-Ranges: bytes\r\n")
                                if (range != null) append("Content-Range: bytes $start-$end/${bytes.size}\r\n")
                                append("Content-Length: $length\r\nConnection: close\r\n\r\n")
                            }
                            // The player may cancel an in-flight transfer when
                            // seeking or stopping. The next range is independent.
                            try {
                                client.getOutputStream().apply {
                                    write(headers.toByteArray(Charsets.US_ASCII))
                                    write(bytes, start, length)
                                    flush()
                                }
                            } catch (_: SocketException) {}
                        }
                    } catch (failure: SocketException) {
                        if (!source.isClosed) throw failure
                    }
                }
                try {
                    FCastReceiver(context, playback, "Occupied display fixture", { diagnostics += it }, requestedPort = 0).use { receiver ->
                        receiver.start()
                        assertTrue(diagnostics.toString(), receiver.listeningPort > 0)
                        Socket(requireNotNull(Net.lanIpv4()), receiver.listeningPort).use { socket ->
                            socket.soTimeout = 5_000
                            val input = socket.getInputStream()
                            val output = socket.getOutputStream()
                            assertEquals(11, FCastFrame.readFrom(input)?.opcode)
                            val load = FCastFrame(1, JSONObject().put("url", "http://127.0.0.1:${source.localPort}/video.mp4")
                                .put("container", "video/mp4").toString())
                            fun expectBlocked() {
                                load.writeTo(output)
                                val reply = generateSequence { FCastFrame.readFrom(input) }.take(12).firstOrNull { it.opcode == 9 }
                                assertEquals("Another screen session is active", JSONObject(requireNotNull(reply).body).getString("message"))
                                FCastFrame(12).writeTo(output)
                                assertTrue("The rejected command closed the FCast connection",
                                    generateSequence { FCastFrame.readFrom(input) }.take(12).any { it.opcode == 13 })
                                assertEquals("An occupied display opened the media URL", 0, httpRequests.get())
                                assertFalse(playback.mediaActive)
                            }

                            main {
                                service.onConnectionInit()
                                service.onAudioFormat(2, 352, false)
                            }
                            try {
                                val airplay = requireNotNull(service.sessionSnapshot())
                                assertEquals(Protocol.AIRPLAY, airplay.token.protocol)
                                assertEquals(1, playback.activeConnections)
                                expectBlocked()
                                assertEquals(airplay, service.sessionSnapshot())
                            } finally {
                                main { service.onConnectionDestroy() }
                            }

                            main { service.relay.listen() }
                            withAuthenticatedRelayPeer(service.relay.state.value) { channel ->
                                sendRelayVideo(channel, 640, 360, 1_000_000_000)
                                val relay = requireNotNull(service.sessionSnapshot())
                                assertEquals(Protocol.RELAY, relay.token.protocol)
                                assertTrue(playback.relayReceiving)
                                expectBlocked()
                                assertEquals(relay, service.sessionSnapshot())
                                channel.send(MirrorPacketCodec.encode(MirrorPacket.End))
                                await("Relay did not relinquish the screen") {
                                    !playback.relayReceiving && service.sessionSnapshot() == null
                                }
                            }

                            // Reuse the same live socket and the exact same
                            // request, now with the display free. The real
                            // receiver must route the HTTP source to ExoPlayer.
                            load.writeTo(output)
                            await("The FCast URL did not reach a ready real player") {
                                if (http.isDone) http.get()
                                playback.mediaOwner == Protocol.FCAST && playback.mediaActive &&
                                    playback.playbackInfo.let { it.playing && !it.buffering && it.durationMs >= 30_000 }
                            }
                            assertTrue("The real player never requested the HTTP asset", httpRequests.get() > 0)
                            val token = requireNotNull(service.sessionSnapshot()).token
                            FCastFrame(2).writeTo(output)
                            await("The FCast pause did not reach the real player") { !playback.playbackInfo.playing }
                            FCastFrame(5, JSONObject().put("time", 15).toString()).writeTo(output)
                            await("The FCast seek did not reach the paused service snapshot") {
                                playback.playbackInfo.positionMs == 15_000L && !playback.playbackInfo.playing
                            }
                            val engineField = service.airPlayVideoPlayer.javaClass.getDeclaredField("player").apply { isAccessible = true }
                            main {
                                val engine = engineField.get(service.airPlayVideoPlayer) as ExoPlayer
                                assertFalse(engine.playWhenReady)
                                assertEquals(15_000L, engine.currentPosition)
                                assertEquals(token, service.sessionSnapshot()?.token)
                            }
                            FCastFrame(4).writeTo(output)
                            await("FCast STOP did not release ownership") {
                                !playback.mediaActive && playback.mediaOwner == null && service.sessionSnapshot() == null
                            }
                        }
                    }
                } finally {
                    main { service.relay.stop(); service.stopVideoPlayback() }
                    source.close()
                    http.get(10, TimeUnit.SECONDS)
                }
            }
        } finally {
            executor.shutdownNow()
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test fun competingNetworkProtocolsCannotControlTheActivePlayer() = withoutAutoLaunch {
        val portField = AirPlayService::class.java.getDeclaredField("playbackPort").apply { isAccessible = true }
        val playback = portField.get(service) as ReceiverPlaybackPort
        val player = service.airPlayVideoPlayer
        val playerField = player.javaClass.getDeclaredField("player").apply { isAccessible = true }
        val owner = Protocol.CAST_V2
        val competitor = Protocol.DLNA

        withLocalVideoFixture("playback/remote-seek.mp4") { location ->
            main {
                service.onConnectionInit()
                try {
                    assertThrows(IllegalStateException::class.java) { playback.load(MediaRequest(location, owner)) }
                    assertFalse(playback.mediaActive)
                } finally {
                    service.onConnectionDestroy()
                }
            }
            main {
                service.relay.listen()
                assertTrue("The idle relay did not open a listener", service.relay.state.value.listening)
                playback.load(MediaRequest(location, owner))
                playback.playing(owner, false)
                assertFalse("Starting network playback left an idle relay listener open", service.relay.state.value.listening)
            }
            await("The network video did not become ready and paused") {
                playback.mediaActive && playback.playbackInfo.let { !it.playing && !it.buffering && it.durationMs >= 30_000 }
            }
            var initialPosition = 0L
            main {
                val engine = playerField.get(player) as ExoPlayer
                initialPosition = engine.currentPosition
                playback.playing(competitor, true)
                playback.seek(competitor, 15f)
                playback.gain(competitor, 0.25f)
                playback.speed(competitor, 2f)
                playback.stop(competitor)
            }
            main {
                assertEquals(owner, playback.mediaOwner)
                val engine = playerField.get(player) as ExoPlayer
                assertFalse(engine.playWhenReady)
                assertEquals(initialPosition, engine.currentPosition)
                assertEquals(1f, engine.volume, 0f)
                assertEquals(1f, engine.playbackParameters.speed, 0f)
                playback.seek(owner, 15f)
                playback.gain(owner, 0.25f)
                playback.speed(owner, 2f)
            }
            await("The owner could not seek its network video") { playback.playbackInfo.positionMs == 15_000L }
            main {
                val engine = playerField.get(player) as ExoPlayer
                assertFalse(engine.playWhenReady)
                assertEquals(0.25f, engine.volume, 0f)
                assertEquals(2f, engine.playbackParameters.speed, 0f)
                playback.stop(owner)
                assertFalse(playback.mediaActive)
                assertNull(playback.mediaOwner)
            }
        }
    }

    @Test fun dlnaPhotoReplacesVideoAndTheNextVideoClosesTheViewer() = withoutAutoLaunch {
        val portField = AirPlayService::class.java.getDeclaredField("playbackPort").apply { isAccessible = true }
        val playback = portField.get(service) as ReceiverPlaybackPort
        val pixels = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val encoded = try {
            pixels.eraseColor(Color.RED)
            ByteArrayOutputStream().apply {
                assertTrue(pixels.compress(Bitmap.CompressFormat.PNG, 100, this))
            }.toByteArray()
        } finally { pixels.recycle() }

        PhotoViewerContractTest.Server(encoded, encoded).use { server ->
            withLocalVideoFixture { location ->
                val monitor = instrumentation.addMonitor(PhotoActivity::class.java.name, null, false)
                try {
                    val url = server.url("/photo?i=0")
                    main {
                        service.playLocalVideo(location)
                        assertTrue(playback.mediaActive)
                        playback.photo(url)
                    }
                    val photo = requireNotNull(instrumentation.waitForMonitorWithTimeout(monitor, 10_000)) {
                        "DLNA did not open the photo viewer"
                    }
                    await("The photo viewer did not render the received image") {
                        var loaded = false
                        main {
                            val description = photo.getString(R.string.photo_position, 1, 1)
                            val matches = arrayListOf<android.view.View>()
                            photo.window.decorView.findViewsWithText(matches, description, android.view.View.FIND_VIEWS_WITH_TEXT)
                            loaded = matches.isNotEmpty()
                        }
                        loaded
                    }
                    main {
                        assertEquals(url, photo.intent.getStringExtra("url"))
                        assertFalse(playback.mediaActive)
                        assertNull(playback.mediaOwner)
                        service.playLocalVideo(location)
                        playback.playing(Protocol.LOCAL, false)
                    }
                    await("Starting video again did not close the photo viewer") {
                        var closed = false
                        main { closed = photo.isDestroyed && !PhotoActivity.isVisible() }
                        closed
                    }
                    assertTrue(playback.mediaActive)
                    assertEquals(Protocol.LOCAL, playback.mediaOwner)
                } finally {
                    instrumentation.removeMonitor(monitor)
                    PhotoActivity.closePhoto()
                }
            }
        }
    }

    @Test fun sizeTitleAndEndCallbacksOnlyAffectTheirOwnPlayer() = withoutAutoLaunch {
        withLocalVideoFixture { location ->
            main {
                val (stale, current) = replaceLocalPlayback(location)
                val player = service.airPlayVideoPlayer
                val size = requireNotNull(player.onVideoSize)
                val title = requireNotNull(player.onTitle)
                val ended = requireNotNull(player.onEnded)
                size(current, 640, 480, 4f / 3f)
                title(current, "Current video")

                size(stale, 1920, 1080, 16f / 9f)
                title(stale, "Replaced video")
                ended(stale)
                assertEquals(640 to 480, service.videoPlaybackSize.value)
                assertEquals(4f / 3f, service.videoPlaybackAspect.value, 0f)
                assertEquals("Current video", service.videoTitle.value)
                assertTrue(service.videoPlaybackActive.value)
                assertEquals(current, service.sessionSnapshot()?.token)

                title(current, null)
                assertEquals("", service.videoTitle.value)
                ended(current)
                assertFalse(service.videoPlaybackActive.value)
                assertNull(service.sessionSnapshot())
            }
        }
    }

    @Test fun recoveryAndPlaybackSnapshotsIgnoreReplacedPlayerTokens() = withoutAutoLaunch {
        withLocalVideoFixture { location ->
            main {
                val (stale, current) = replaceLocalPlayback(location)
                val player = service.airPlayVideoPlayer
                val recovery = requireNotNull(player.onRecovery)
                val publish = requireNotNull(player.onPlaybackInfo)
                val buffering = PlaybackSnapshot(2.5f, -1f, 0f, false, true, buffering = true)
                recovery(current, "Waiting for playback")
                assertEquals(SessionPhase.RECOVERING, service.sessionSnapshot()?.phase)
                publish(current, buffering)
                assertEquals(0L, service.videoPlaybackInfo.value.durationMs)
                assertTrue(service.videoPlaybackInfo.value.buffering)

                val ready = PlaybackSnapshot(3.5f, 12.5f, 1.25f, true, true, speed = 1.25f, skipSilence = true)
                publish(stale, ready)
                publish(stale, buffering.copy(position = 9f))
                recovery(stale, "")
                assertEquals(2500L, service.videoPlaybackInfo.value.positionMs)
                assertEquals("Waiting for playback", service.networkMessage.value)
                assertEquals(SessionPhase.RECOVERING, service.sessionSnapshot()?.phase)

                publish(current, ready)
                recovery(current, "")
                val published = service.videoPlaybackInfo.value
                assertEquals(3500L, published.positionMs)
                assertEquals(12500L, published.durationMs)
                assertEquals(1.25f, published.speed, 0f)
                assertTrue(published.playing)
                assertTrue(published.skipSilence)
                assertFalse(published.buffering)
                assertEquals("", service.networkMessage.value)
                assertEquals(SessionPhase.PLAYING, service.sessionSnapshot()?.phase)

                requireNotNull(player.onEnded)(current)
                publish(current, buffering.copy(position = 0f))
                assertFalse(service.videoPlaybackActive.value)
                assertEquals(published, service.videoPlaybackInfo.value)
                assertNull(service.sessionSnapshot())
            }
        }
    }

    @Suppress("DEPRECATION", "UNCHECKED_CAST")
    @Test fun notificationTracksPinAudioAndRecordingWithWorkingStopAction() {
        val builder = AirPlayService::class.java.getDeclaredMethod("buildNotification").apply { isAccessible = true }
        fun notification() = builder.invoke(service) as Notification
        fun title(value: Notification) = value.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        fun actions(value: Notification) = value.actions.orEmpty().map { it.title.toString() }
        fun recordingNotification(state: MirrorCapture.State): PendingIntent {
            val recording = notification()
            assertEquals(context.getString(R.string.tools_record_title), title(recording))
            assertEquals(state.message, recording.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
            assertEquals(listOf(context.getString(R.string.tools_record_stop)), actions(recording))
            assertNull(MediaStyle.getMediaSession(recording))
            return recording.actions.single().actionIntent
        }
        var stopCapture: PendingIntent? = null
        val artwork = coverPng(Color.rgb(22, 180, 70))

        main {
            val idle = notification()
            assertEquals(context.getString(R.string.notification_title), title(idle))
            assertNotNull(idle.contentIntent)
            assertTrue(idle.flags and Notification.FLAG_ONGOING_EVENT != 0)
            assertTrue(actions(idle).isEmpty())

            val pin = "4321"
            service.onDisplayPin(pin)
            val pairing = notification()
            assertEquals(context.getString(R.string.notification_pin_title), title(pairing))
            assertEquals(context.getString(R.string.notification_pin_text, pin),
                pairing.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())

            service.onAudioFormat(2, 352, false)
            assertEquals(context.getString(R.string.notification_title), title(notification()))
            service.onMetadata(item("mlit", text("minm", "Notification track") +
                text("asar", "Notification artist") + text("asal", "Notification album")))
            val playing = notification()
            assertEquals("Notification track", title(playing))
            assertEquals("Notification artist", playing.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
            assertEquals("Notification album", playing.extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString())
            assertEquals(mediaSession.sessionToken, MediaStyle.getMediaSession(playing))
            assertEquals(listOf("Prev", "Pause", "Next"), actions(playing))
            service.onCoverArt(artwork)
            val withArtwork = notification()
            assertEquals("Notification track", title(withArtwork))
            assertNotNull(if (Build.VERSION.SDK_INT >= 23) withArtwork.getLargeIcon() else withArtwork.largeIcon)

            val sessionWithoutToken = object : MediaSessionCompat(context, "notification-contract") {
                var hideToken = false
                override fun getSessionToken(): MediaSessionCompat.Token? =
                    if (hideToken) null else super.getSessionToken()
            }
            try {
                // A session can be absent, or its adapter can fail to supply the token.
                sessionWithoutToken.hideToken = true
                for (unavailable in listOf(null, sessionWithoutToken)) {
                    mediaSessionField.set(service, unavailable)
                    val withoutControls = notification()
                    assertEquals("Notification track", title(withoutControls))
                    assertNull(MediaStyle.getMediaSession(withoutControls))
                    assertTrue(actions(withoutControls).isEmpty())
                }
            } finally {
                mediaSessionField.set(service, mediaSession)
                sessionWithoutToken.release()
            }

            if (BuildConfig.RECORDING_ENABLED) {
                service.capture.start()
                assertTrue("Recording did not arm on the test device", service.capture.state.value.armed)
                stopCapture = recordingNotification(service.capture.state.value)
            } else {
                // Exercise presentation with an in-memory snapshot in the regional APK.
                val field = MirrorCapture::class.java.getDeclaredField("mutable").apply { isAccessible = true }
                val state = field.get(service.capture) as MutableStateFlow<MirrorCapture.State>
                val original = state.value
                val armed = MirrorCapture.State(armed = true, message = "Recording notification fixture")
                try {
                    assertFalse(service.capture.active())
                    state.value = armed
                    stopCapture = recordingNotification(armed)
                    assertFalse(service.capture.active())
                } finally {
                    state.value = original
                }
                assertEquals("Notification track", title(notification()))
            }
        }
        // A pending action can outlive the notification that created it. On a
        // recording-disabled edition this must leave the live audio untouched.
        val delivered = CountDownLatch(1)
        requireNotNull(stopCapture).send(context, 0, null,
            { _, _, _, _, _ -> delivered.countDown() }, Handler(Looper.getMainLooper()))
        assertTrue("The notification stop action did not complete", delivered.await(10, TimeUnit.SECONDS))
        if (BuildConfig.RECORDING_ENABLED) {
            await("The notification's stop action did not disarm capture") { !service.capture.state.value.armed }
        }
        main {
            assertFalse(service.capture.active())
            assertFalse(service.capture.state.value.armed)
            assertTrue(service.audioOnly.value)
            assertEquals("Notification track", title(notification()))
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test fun boundMedia3PlayerConfirmsCommandsWithTheCurrentSender() = withoutAutoLaunch {
        val field = AirPlayService::class.java.getDeclaredField("dacpController").apply { isAccessible = true }
        val previous = service.dacpController
        val gate = CountDownLatch(1)
        DacpHttpContractTest.Sender(firstResponseGate = gate).use { sender ->
            val dacp = DacpController { _, listener ->
                listener.onServiceResolved(NsdServiceInfo().apply {
                    host = InetAddress.getByName("127.0.0.1")
                    port = sender.port
                })
            }
            val player = service.dacpPlayer
            try {
                main {
                    field.set(service, dacp)
                    service.onConnectionInit()
                    service.onDacpId("bound-player", "first-token")
                    service.onAudioFormat(2, 352, false)
                    service.onMetadata(item("mlit", text("minm", "Bound player")))
                    service.onProgress(0, 44_100L, 44_100L * 60)
                }
                // Let the service's posted Media3 refresh run before sending commands.
                main {
                    assertEquals("Bound player", player.mediaMetadata.title.toString())
                    assertEquals(60_000L, player.duration)
                    assertTrue(player.isPlaying)
                    player.pause()
                }
                assertTrue("The bound player did not request a pause", sender.received.await(5, TimeUnit.SECONDS))
                assertTrue("The receiver confirmed a pause before the sender replied", service.playing.value)
                gate.countDown()
                await("The confirmed pause did not reach both receiver and media session") {
                    var paused = false
                    main {
                        paused = !player.playWhenReady && player.currentPosition == service.positionMs.value &&
                            !service.playing.value && publishedPlayback.get()?.state == PlaybackStateCompat.STATE_PAUSED
                    }
                    paused
                }
                main {
                    service.onDacpId("replacement", "second-token")
                    player.play()
                }
                await("The replacement sender did not confirm play") {
                    service.playing.value && publishedPlayback.get()?.state == PlaybackStateCompat.STATE_PLAYING
                }
                main {
                    assertTrue(player.isPlaying)
                    player.seekToNextMediaItem()
                }
                // A final command on the same executor fences the asynchronous skip.
                dacp.playResume().get(5, TimeUnit.SECONDS)
                assertEquals(listOf("pause", "play", "nextitem", "playresume"),
                    sender.requests.map { it.first().split(' ')[1].substringAfterLast('/') })
                sender.requests.forEachIndexed { index, headers ->
                    val token = if (index == 0) "first-token" else "second-token"
                    assertTrue(headers.any { it.equals("Active-Remote: $token", ignoreCase = true) })
                }
                main { service.onConnectionDestroy() }
                await("The disconnected sender kept its Media3 playlist") {
                    var retired = false
                    main { retired = !dacp.ready && player.mediaItemCount == 0 && !player.isPlaying }
                    retired
                }
            } finally {
                gate.countDown()
                main {
                    if (service.connectionCount.value > 0) service.onConnectionDestroy()
                    field.set(service, previous)
                    dacp.release()
                }
            }
        }
    }

    @Test fun rejectedActivityLaunchKeepsApprovalPendingAndReportsThePhotoFailure() {
        val attempts = LinkedBlockingQueue<Intent>()
        val messages = LinkedBlockingQueue<String>()
        val restricted = object : ContextWrapper(context) {
            override fun startActivity(intent: Intent) {
                attempts.add(Intent(intent))
                throw ActivityNotFoundException("No activity available")
            }
        }
        // Exercise the actual posted launch handlers with a private base context.
        // No component is disabled and the framework-owned service is never reattached.
        lateinit var receiver: AirPlayService
        main {
            receiver = AirPlayService()
            ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
                .apply { isAccessible = true }.invoke(receiver, restricted)
            receiver.logCallback = { messages.add(it) }
        }
        val worker = Executors.newSingleThreadExecutor()
        try {
            val peer = "192.0.2.9"
            val response = worker.submit<Boolean> { receiver.approval.ask("AirPlay", peer) }
            val launch = requireNotNull(attempts.poll(5, TimeUnit.SECONDS)) { "Approval launch missing" }
            assertEquals(ComponentName(context, MainActivity::class.java), launch.component)
            assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT, launch.flags)
            val photo = "http://127.0.0.1/blocked-photo.jpg"
            main { receiver.showDlnaPhoto(photo) }
            val viewer = requireNotNull(attempts.poll(5, TimeUnit.SECONDS)) { "Photo launch missing" }
            assertEquals(ComponentName(context, PhotoActivity::class.java), viewer.component)
            assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, viewer.flags)
            assertEquals(photo, viewer.getStringExtra("url"))
            assertEquals("Abra o app para receber a foto: No activity available", messages.poll(5, TimeUnit.SECONDS))
            val pending = requireNotNull(receiver.approval.request.value)
            assertEquals(peer, pending.peer)
            assertFalse("A rejected activity launch answered the request", response.isDone)
            receiver.approval.answer(pending.id, false)
            assertFalse(response.get(5, TimeUnit.SECONDS))
            assertNull(receiver.approval.request.value)
            assertTrue(attempts.isEmpty())
        } finally {
            receiver.approval.close()
            worker.shutdownNow()
            assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS))
            main { receiver.logCallback = null }
        }
    }

    @Test fun missingMediaAdaptersKeepAudioStateAndConnectionCleanupWorking() = withoutAutoLaunch {
        val field = AirPlayService::class.java.getDeclaredField("dacpController").apply { isAccessible = true }
        val previous = service.dacpController
        main {
            try {
                field.set(service, null)
                mediaSessionField.set(service, null)
                service.onConnectionInit()
                service.onDacpId("offline", "unavailable")
                service.onAudioFormat(2, 352, false)
                service.onMetadata(item("mlit", text("minm", "Disconnected controls")))
                service.onProgress(0, 44_100L * 5, 44_100L * 60)
                service.onAudioTeardown()
                assertTrue(service.audioOnly.value)
                assertFalse(service.playing.value)
                assertEquals("Disconnected controls", service.trackInfo.value.title)
                assertTrue(service.currentPositionMs() in 5_000L..60_000L)
                assertEquals(SessionKind.AUDIO, service.sessionSnapshot()?.kind)
                service.onMirrorRunning(true)
                assertFalse(service.audioOnly.value)
                assertEquals("", service.trackInfo.value.title)
                service.onMirrorRunning(false)
                assertTrue(service.audioOnly.value)
                service.onConnectionDestroy()
                assertEquals(0, service.connectionCount.value)
                assertFalse(service.audioOnly.value)
                assertNull(service.sessionSnapshot())
                assertFalse(mediaSession.isActive)
            } finally {
                field.set(service, previous)
                mediaSessionField.set(service, mediaSession)
                if (service.connectionCount.value > 0) service.onConnectionDestroy()
            }
        }
    }

    @Test fun notificationActionsControlTheConnectedAudioSender() = withoutAutoLaunch {
        val field = AirPlayService::class.java.getDeclaredField("dacpController").apply { isAccessible = true }
        val builder = AirPlayService::class.java.getDeclaredMethod("buildNotification").apply { isAccessible = true }
        val previous = service.dacpController
        DacpHttpContractTest.Sender().use { sender ->
            val dacp = DacpController { _, listener ->
                listener.onServiceResolved(NsdServiceInfo().apply {
                    host = InetAddress.getByName("127.0.0.1")
                    port = sender.port
                })
            }
            try {
                lateinit var actions: List<Notification.Action>
                main {
                    field.set(service, dacp)
                    service.onDacpId("notification-fixture", "notification-contract")
                    service.onAudioFormat(2, 352, false)
                    service.onMetadata(item("mlit", text("minm", "Notification controls fixture")))
                    val notification = builder.invoke(service) as Notification
                    actions = notification.actions.orEmpty().toList()
                }
                assertTrue(dacp.ready)
                assertEquals(listOf("Prev", "Pause", "Next"), actions.map { it.title.toString() })

                fun sendAction(index: Int, expected: List<String>) {
                    actions[index].actionIntent.send()
                    await("Audio sender did not receive notification commands $expected") {
                        sender.requests.map { it.first().split(' ')[1].substringAfterLast('/') } == expected
                    }
                }

                sendAction(0, listOf("previtem"))
                sendAction(1, listOf("previtem", "pause"))
                assertFalse(service.playing.value)
                sendAction(2, listOf("previtem", "pause", "nextitem"))
                sendAction(1, listOf("previtem", "pause", "nextitem", "play"))
                assertTrue(service.playing.value)
                assertTrue(sender.requests.all { request ->
                    request.any { it.equals("Active-Remote: notification-contract", ignoreCase = true) }
                })

                // Exercise the notification receiver with no sender controller.
                main { field.set(service, null) }
                for (index in listOf(0, 2, 1)) {
                    val delivered = CountDownLatch(1)
                    actions[index].actionIntent.send(context, 0, null,
                        { _, _, _, _, _ -> delivered.countDown() }, Handler(Looper.getMainLooper()))
                    assertTrue("Stale notification action ${actions[index].title} did not complete",
                        delivered.await(10, TimeUnit.SECONDS))
                }
                await("The local playback action did not toggle without a sender") { !service.playing.value }
                dacp.playResume().get(5, TimeUnit.SECONDS)
                assertEquals(listOf("previtem", "pause", "nextitem", "play", "playresume"),
                    sender.requests.map { it.first().split(' ')[1].substringAfterLast('/') })
            } finally {
                main {
                    field.set(service, previous)
                    dacp.release()
                }
            }
        }
    }

    @Test fun disabledApprovalAndBothLoopbackAddressesBypassThePrompt() {
        val prefs = context.getSharedPreferences(Prefs.NAME, 0)
        main {
            Prefs.APPROVE_CONNECTIONS.write(prefs, false)
            assertTrue(service.authorizeConnection("DLNA", "192.0.2.10"))
            Prefs.APPROVE_CONNECTIONS.write(prefs, true)
            assertTrue(service.authorizeConnection("AirPlay", "127.0.0.1"))
            assertTrue(service.authorizeConnection("AirPlay", "::1"))
        }
    }

    @Test fun advertisedDisplaySizeUsesTheSelectedOrientationAndDecoderBounds() {
        val prefs = context.getSharedPreferences(Prefs.NAME, Context.MODE_PRIVATE)
        val resolution = Prefs.RESOLUTION
        val original = prefs.getString(resolution.key, null)
        val displaySize = AirPlayService::class.java.getDeclaredMethod("_displaySize", Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }
        val followsDevice = AirPlayService::class.java.getDeclaredMethod("_orientationFollowsDevice")
            .apply { isAccessible = true }
        fun size(clamp: Boolean) = displaySize.invoke(service, clamp)

        main {
            val (width, height) = service.realDisplaySize()
            assertTrue(width > 0 && height > 0)
            val (shortEdge, longEdge) = listOf(width, height).sorted()
            val portrait = shortEdge to longEdge
            val landscape = longEdge to shortEdge
            val automatic = if (service.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT) {
                portrait
            } else {
                landscape
            }
            try {
                assertTrue(resolution.write(prefs, Prefs.PORTRAIT))
                assertEquals(portrait, size(true))
                assertEquals(portrait, size(false))
                assertEquals(false, followsDevice.invoke(service))

                assertTrue(resolution.write(prefs, Prefs.LANDSCAPE))
                assertEquals(landscape, size(true))
                assertEquals(landscape, size(false))
                assertEquals(false, followsDevice.invoke(service))

                assertTrue(resolution.write(prefs, Prefs.AUTO))
                assertEquals(automatic, size(false))
                assertEquals(minOf(automatic.first, 1920) to minOf(automatic.second, 1080), size(true))
                assertEquals(true, followsDevice.invoke(service))

                assertTrue(resolution.write(prefs, "8000x7000"))
                assertEquals(8000 to 7000, size(false))
                assertEquals(1920 to 1080, size(true))
                assertEquals(false, followsDevice.invoke(service))

                assertTrue(resolution.write(prefs, "640x480"))
                assertEquals(640 to 480, size(true))
                assertTrue(resolution.write(prefs, "8000x480"))
                assertEquals(1920 to 480, size(true))
                assertTrue(resolution.write(prefs, "640x7000"))
                assertEquals(640 to 1080, size(true))
            } finally {
                val restore = prefs.edit()
                if (original == null) restore.remove(resolution.key) else restore.putString(resolution.key, original)
                assertTrue(restore.commit())
            }
        }
    }

    @Test fun automaticDisplaySizingHandlesPhysicalPanelsInEitherOrientation() {
        val landscape = 1920 to 1080
        val portrait = 1080 to 1920
        val square = 1080 to 1080
        fun size(panel: Pair<Int, Int>, orientation: Int) =
            receiverDisplaySize(Prefs.AUTO, orientation, panel, clamp = false) {
                error("Unclamped display sizing must not query decoder capabilities")
            }

        for (panel in listOf(landscape, portrait)) {
            assertEquals(landscape, size(panel, Configuration.ORIENTATION_LANDSCAPE))
            assertEquals(portrait, size(panel, Configuration.ORIENTATION_PORTRAIT))
        }
        assertEquals(square, size(square, Configuration.ORIENTATION_LANDSCAPE))
        assertEquals(square, size(square, Configuration.ORIENTATION_PORTRAIT))
    }

    @Test fun networkIdentityKeepsValidPreferencesAndReplacesInvalidFallbackAddresses() {
        val prefs = context.getSharedPreferences(Prefs.NAME, Context.MODE_PRIVATE)
        val key = Prefs.FALLBACK_MAC_ADDRESS
        val saved = prefs.getString(key, null)
        val read = AirPlayService::class.java.getDeclaredMethod("persistedRandomMac").apply { isAccessible = true }
        fun fallback() = read.invoke(service) as ByteArray

        main {
            try {
                val valid = "02:01:AB:CD:EF:FF"
                assertTrue(prefs.edit().putString(key, valid).commit())
                assertArrayEquals(byteArrayOf(2, 1, -85, -51, -17, -1), fallback())
                assertEquals(valid, prefs.getString(key, null))

                for (invalid in listOf(null, "00:00:00:00:00:00", "02:00:00:00:00:00", "12:34:56:78:9a",
                    "12:34:56:78:9a:100", "1:34:56:78:9a:bc", "12:34:56:78:9a:zz")) {
                    assertTrue(prefs.edit().putString(key, invalid).commit())
                    val generated = fallback()
                    assertEquals(6, generated.size)
                    assertEquals(0x0a, generated[0].toInt() and 0x0f)
                    val stored = prefs.getString(key, null)
                    assertEquals(generated.joinToString(":") { "%02x".format(it) }, stored)
                    assertArrayEquals(generated, fallback())
                    assertEquals(stored, prefs.getString(key, null))
                }
            } finally {
                assertTrue(prefs.edit().putString(key, saved).commit())
            }
        }
    }

    @Test fun receiverRejectsMissingAndPlaceholderHardwareAddresses() {
        val method = AirPlayService::class.java.getDeclaredMethod("isUsableMac", ByteArray::class.java)
            .apply { isAccessible = true }
        for (invalid in listOf(null, ByteArray(5), ByteArray(6), byteArrayOf(2, 0, 0, 0, 0, 0))) {
            assertEquals(false, method.invoke(service, invalid))
        }
        assertEquals(true, method.invoke(service, byteArrayOf(2, 0, 0, 0, 0, 1)))
        assertEquals(true, method.invoke(service, byteArrayOf(-86, -69, -52, -35, -18, -1)))
    }

    @Test fun receiverSelectsTheFirstUsableWifiOrEthernetAddress() {
        val wifi = byteArrayOf(6, 1, 2, 3, 4, 5)
        val ethernet = byteArrayOf(10, 5, 4, 3, 2, 1)
        val loopback = AirPlayService.NetworkAddressSource("lo") { throw AssertionError("Read loopback hardware address") }
        val placeholder = AirPlayService.NetworkAddressSource("wlan0") { byteArrayOf(2, 0, 0, 0, 0, 0) }
        val validWifi = AirPlayService.NetworkAddressSource("wlan1") { wifi }
        val validEthernet = AirPlayService.NetworkAddressSource("eth0") { ethernet }
        val unread = AirPlayService.NetworkAddressSource("eth1") { throw AssertionError("Read address beyond the first usable one") }
        main {
            assertArrayEquals(ethernet, service.selectReceiverHardwareAddress {
                sequenceOf(loopback, placeholder, validEthernet, unread)
            })
            assertArrayEquals(wifi, service.selectReceiverHardwareAddress { sequenceOf(loopback, validWifi, unread) })
        }
    }

    @Test fun missingOrInaccessibleNetworkInterfacesReuseTheSavedReceiverAddress() {
        val prefs = context.getSharedPreferences(Prefs.NAME, Context.MODE_PRIVATE)
        val key = Prefs.FALLBACK_MAC_ADDRESS
        val saved = prefs.getString(key, null)
        val fallback = "0a:01:02:03:04:05"
        val expected = byteArrayOf(10, 1, 2, 3, 4, 5)
        main {
            try {
                assertTrue(prefs.edit().putString(key, fallback).commit())
                assertArrayEquals(expected, service.selectReceiverHardwareAddress { emptySequence() })
                assertArrayEquals(expected, service.selectReceiverHardwareAddress {
                    sequenceOf(AirPlayService.NetworkAddressSource("wlan0") { null })
                })
                assertArrayEquals(expected, service.selectReceiverHardwareAddress { throw SocketException("Enumeration failed") })
                assertArrayEquals(expected, service.selectReceiverHardwareAddress {
                    sequenceOf(AirPlayService.NetworkAddressSource("eth0") { throw SocketException("Address inaccessible") })
                })
                assertEquals(fallback, prefs.getString(key, null))
            } finally {
                assertTrue(prefs.edit().putString(key, saved).commit())
            }
        }
    }

    @Test fun audioScanDispatchesBothDirectionsAndResumesThroughTheBoundSender() {
        val field = AirPlayService::class.java.getDeclaredField("dacpController").apply { isAccessible = true }
        val originalDacp = service.dacpController
        val store = ViewModelStore()
        lateinit var model: MainViewModel
        DacpHttpContractTest.Sender().use { sender ->
            val dacp = DacpController { _, listener ->
                listener.onServiceResolved(NsdServiceInfo().apply {
                    host = InetAddress.getByName("127.0.0.1")
                    port = sender.port
                })
            }
            try {
                main {
                    model = MainViewModel(context.applicationContext as android.app.Application)
                    store.put("audio-scan", model)
                    field.set(service, null)
                    model.bindService(service)
                    model.audioScanBegin(true)
                    model.audioScanEnd()
                    field.set(service, dacp)
                    service.onDacpId("scan-fixture", "scan-contract")
                }
                instrumentation.waitForIdleSync()
                assertTrue(dacp.ready)
                main {
                    model.audioScanBegin(true)
                    model.audioScanEnd()
                    model.audioScanBegin(false)
                    model.audioScanEnd()
                    model.unbindService()
                    model.audioScanBegin(true)
                    model.audioScanEnd()
                }
                // Drain the controller queue before checking that absent and detached
                // controller calls sent no extra request.
                dacp.playResume().get(5, TimeUnit.SECONDS)
                val recorded = sender.requests.toList()
                assertEquals(listOf("beginff", "playresume", "beginrew", "playresume", "playresume"),
                    recorded.map { it.first().split(' ')[1].substringAfterLast('/') })
                assertTrue(recorded.all { headers ->
                    headers.any { it.equals("Active-Remote: scan-contract", ignoreCase = true) }
                })
            } finally {
                main {
                    field.set(service, originalDacp)
                    dacp.release()
                    store.clear()
                }
            }
        }
    }

    private fun withIsolatedModel(block: (MainViewModel) -> Unit) {
        val root = File(context.cacheDir, "service-model-${System.nanoTime()}").apply { check(mkdirs()) }
        val prefs = context.getSharedPreferences("service-model-contract", Context.MODE_PRIVATE)
        assertTrue(prefs.edit().clear().commit())
        val appContext = object : ContextWrapper(context) {
            override fun getFilesDir() = root
            override fun getSharedPreferences(name: String, mode: Int) = prefs
        }
        val app = object : Application() { init { attachBaseContext(appContext) } }
        val store = ViewModelStore()
        var model: MainViewModel? = null
        try {
            main {
                model = MainViewModel(app).also { store.put("service-model", it) }
            }
            block(requireNotNull(model))
        } finally {
            val logs = model?.let {
                MainViewModel::class.java.getDeclaredField("logStore").apply { isAccessible = true }
                    .get(it) as AsyncLogStore
            }
            main {
                model?.unbindService()
                store.clear()
            }
            assertTrue(logs?.awaitClosed() != false)
            assertTrue(prefs.edit().clear().commit())
            assertTrue(root.deleteRecursively())
        }
    }

    @Test fun relayModelIgnoresDetachedRequestsAndRecoversFromInvalidPorts() = withIsolatedModel { model ->
        val address = requireNotNull(Net.lanIpv4())
        val receiver = MirrorRelay(context, {}, {}, {}, { true })
        val invalidPortMessage = "Retransmissão:"
        try {
            main {
                model.connectRelay(address, 0, "ABCDEFGHIJKL")
                assertFalse(service.relay.state.value.sending)
                model.bindService(service)
                model.connectRelay(address, 0, "ABCDEFGHIJKL")
            }
            await("The invalid bound port was not logged") {
                model.logs.value.any { invalidPortMessage in it }
            }
            assertFalse(service.relay.state.value.sending)
            receiver.listen()
            val peer = receiver.state.value
            main { model.connectRelay(" $address ", peer.port, peer.code) }
            await("The trimmed local address did not pair successfully", 45_000) {
                service.relay.state.value.sending && receiver.state.value.receiving
            }
            main { model.updateFromService() }
            assertTrue(model.relayState.value.sending)
            assertEquals(1, model.logs.value.count { invalidPortMessage in it })
        } finally {
            main { service.relay.stop() }
            receiver.stop()
        }
    }

    @Test fun debugSnapshotUpdatesOnlyWhileDiagnosticsAreEnabled() = withoutAutoLaunch {
        val renderer = service.videoRenderer
        val reportWindow = renderer.javaClass.getDeclaredField("_lastStatReset").apply { isAccessible = true }
        withIsolatedModel { model ->
            lateinit var enabled: StateFlow<Boolean>
            main {
                model.bindService(service)
                enabled = model.pref(Prefs.DEBUG_ENABLED)
                assertFalse(enabled.value)
                service.onConnectionInit()
                reportWindow.setLong(renderer, 0L)
                service.onVideoData(ByteArray(1_000), 0L, false)
                reportWindow.setLong(renderer, 0L)
                service.onVideoData(ByteArray(2_000), 33_000_000L, false)
            }
            try {
                main {
                    model.updateFromService()
                    assertEquals(1, model.connectionCount.value)
                    assertEquals(0, model.debugInfo.value.connections)
                    assertEquals(0L, model.debugInfo.value.videoBitrate)
                    model.set(Prefs.DEBUG_ENABLED, true)
                }
                await("The diagnostic preference was not enabled") { enabled.value }
                main {
                    model.updateFromService()
                    assertEquals(service.collectDebugInfo(), model.debugInfo.value)
                    assertEquals(1, model.debugInfo.value.connections)
                    assertEquals(8_000L, model.debugInfo.value.videoBitrate)
                    assertEquals(0L, model.debugInfo.value.framePacingJitterUs)
                    model.set(Prefs.DEBUG_ENABLED, false)
                }
                await("The diagnostic preference was not disabled") { !enabled.value }
            } finally {
                main { service.onConnectionDestroy() }
            }
            main {
                reportWindow.setLong(renderer, 0L)
                service.onVideoData(ByteArray(500), 66_000_000L, false)
                assertEquals(16_000L, service.collectDebugInfo().videoBitrate)
                model.updateFromService()
                assertEquals(0, model.connectionCount.value)
                assertEquals(1, model.debugInfo.value.connections)
                assertEquals(8_000L, model.debugInfo.value.videoBitrate)
            }
        }
    }

    @Test fun relayListeningRequiresAnIdleBoundReceiver() {
        @Suppress("UNCHECKED_CAST")
        fun <T> flow(name: String): MutableStateFlow<T> =
            AirPlayService::class.java.getDeclaredField(name).apply { isAccessible = true }
                .get(service) as MutableStateFlow<T>
        val connections = flow<Int>("_connectionCount")
        val video = flow<Boolean>("_videoPlaybackActive")
        val store = ViewModelStore()
        main {
            val model = MainViewModel(context.applicationContext as android.app.Application)
            store.put("relay-listener", model)
            val initialConnections = connections.value
            val initialVideo = video.value
            try {
                assertEquals(0, initialConnections)
                assertFalse(initialVideo)
                model.listenRelay()
                assertFalse(service.relay.state.value.listening)

                model.bindService(service)
                connections.value = 1
                model.listenRelay()
                assertFalse(service.relay.state.value.listening)

                connections.value = 0
                video.value = true
                model.listenRelay()
                assertFalse(service.relay.state.value.listening)

                video.value = false
                model.listenRelay()
                val listening = service.relay.state.value
                assertTrue(listening.listening)
                assertTrue(listening.port in 1..65535)
                assertEquals(12, listening.code.length)
                model.updateFromService()
                assertEquals(listening, model.relayState.value)

                model.stopRelay()
                model.updateFromService()
                assertFalse(model.relayState.value.listening)
                assertEquals(0, model.relayState.value.port)
                assertEquals("", model.relayState.value.code)
            } finally {
                service.relay.stop()
                connections.value = initialConnections
                video.value = initialVideo
                model.unbindService()
                store.clear()
            }
        }
    }

    @Test fun mediaSessionRoutesAudioAndVideoToTheirCurrentOwners() = withoutAutoLaunch {
        val field = AirPlayService::class.java.getDeclaredField("dacpController").apply { isAccessible = true }
        val originalDacp = service.dacpController
        DacpHttpContractTest.Sender().use { sender ->
            val dacp = DacpController { _, listener ->
                listener.onServiceResolved(NsdServiceInfo().apply {
                    host = InetAddress.getByName("127.0.0.1")
                    port = sender.port
                })
            }
            fun commands() = sender.requests.map { it.first().split(' ')[1].substringAfterLast('/') }
            try {
                main {
                    field.set(service, dacp)
                    service.onDacpId("media-session-fixture", "media-session-contract")
                }
                instrumentation.waitForIdleSync()
                assertTrue(dacp.ready)

                val transport = controller.transportControls
                transport.pause()
                await("MediaSession pause did not reach the audio sender") {
                    !service.playing.value && commands() == listOf("pause")
                }
                transport.play()
                await("MediaSession play did not reach the audio sender") {
                    service.playing.value && commands() == listOf("pause", "play")
                }
                transport.fastForward()
                transport.rewind()
                transport.skipToNext()
                transport.skipToPrevious()
                val audioCommands = listOf("pause", "play", "nextitem", "previtem")
                await("MediaSession skip commands did not reach the audio sender") { commands() == audioCommands }

                withLocalVideoFixture("playback/remote-seek.mp4") { location ->
                    main {
                        service.playLocalVideo(location)
                        service.airPlayVideoPlayer.setPlaying(false)
                    }
                    await("Local video did not become ready and paused") {
                        service.videoPlaybackActive.value && service.videoPlaybackInfo.value.let {
                            !it.playing && it.durationMs >= 30_000L && !it.buffering
                        }
                    }
                    transport.play()
                    await("MediaSession play did not resume the local video") { service.videoPlaybackInfo.value.playing }
                    transport.pause()
                    await("MediaSession pause did not pause the local video") { !service.videoPlaybackInfo.value.playing }
                    transport.skipToNext()
                    transport.skipToPrevious()
                    fun atPosition(message: String, position: Long) {
                        await(message) {
                            service.videoPlaybackActive.value && service.videoPlaybackInfo.value.positionMs == position
                        }
                    }
                    transport.seekTo(15_000)
                    atPosition("MediaSession did not seek the local video", 15_000)
                    transport.fastForward()
                    atPosition("MediaSession did not advance the local video by ten seconds", 25_000)
                    transport.rewind()
                    atPosition("MediaSession did not rewind the local video by ten seconds", 15_000)
                    // The seek callback runs after both skip callbacks. Drain the
                    // sender executor to detect any incorrect video-to-audio routing.
                    dacp.playResume().get(5, TimeUnit.SECONDS)
                    assertEquals(audioCommands + "playresume", commands())

                    transport.stop()
                    await("MediaSession stop did not release local video") {
                        !service.videoPlaybackActive.value && service.sessionSnapshot() == null
                    }
                }

                // The controller stays usable when playback exists only in the
                // receiver's audio state and no sender controller is attached.
                main {
                    field.set(service, null)
                    service.onProgress(0, 44_100 * 5L, 44_100 * 60L)
                }
                transport.pause()
                await("MediaSession could not pause without a sender controller") { !service.playing.value }
                transport.seekTo(30_000)
                transport.stop()
                transport.skipToNext()
                transport.skipToPrevious()
                transport.play()
                await("MediaSession could not resume without a sender controller") { service.playing.value }
                transport.pause()
                await("The receiver-only audio state did not pause again") { !service.playing.value }
                assertTrue("Video seek or stop changed the receiver-only audio position",
                    service.currentPositionMs() in 5_000L until 30_000L)
                assertNull(service.sessionSnapshot())
                dacp.playResume().get(5, TimeUnit.SECONDS)
                assertEquals(audioCommands + listOf("playresume", "playresume"), commands())
            } finally {
                main {
                    field.set(service, originalDacp)
                    dacp.release()
                }
            }
        }
    }

    @Test fun senderVolumeStepsFollowFeedbackAndStopAtTargetOrOvershoot() {
        val store = ViewModelStore()
        val prefs = context.getSharedPreferences(Prefs.NAME, 0)
        val key = Prefs.SYNC_CLIENT_VOLUME.key
        val previousSync = prefs.all[key] as? Boolean
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val stream = AudioManager.STREAM_MUSIC
        val receiverVolume = audio.getStreamVolume(stream)
        val receiverIndex = audio.getStreamMaxVolume(stream) / 2
        val originalDacp = service.dacpController
        val field = AirPlayService::class.java.getDeclaredField("dacpController").apply { isAccessible = true }
        val targetField = AirPlayService::class.java.getDeclaredField("_clientVolTarget").apply { isAccessible = true }
        DacpHttpContractTest.Sender().use { sender ->
            val dacp = DacpController { _, listener ->
                listener.onServiceResolved(NsdServiceInfo().apply {
                    host = InetAddress.getByName("127.0.0.1")
                    port = sender.port
                })
            }
            fun commands() = sender.requests.map { it.first().split(' ')[1] }
            fun feedback(db: Float) {
                main { service.onClientVolume(db) }
                instrumentation.waitForIdleSync()
            }
            fun awaitCommand(index: Int, expected: String) {
                await("Missing DACP command $expected at index $index") { sender.requests.size > index }
                assertEquals("/ctrl-int/1/$expected", commands()[index])
                assertTrue(sender.requests[index].any { it.equals("Active-Remote: volume-contract", ignoreCase = true) })
            }
            try {
                main {
                    assertTrue(prefs.edit().putBoolean(key, false).commit())
                    audio.setStreamVolume(stream, receiverIndex, 0)
                    field.set(service, dacp)
                    service.onDacpId("volume-fixture", "volume-contract")
                }
                instrumentation.waitForIdleSync()
                assertTrue(dacp.ready)
                assertEquals("The sender has not reported volume yet", 1f, service.clientVolume(), 0.001f)
                main { service.setClientVolume(0.5f) }
                awaitCommand(0, "volumedown")
                feedback(-15f)
                dacp.playResume().get(5, TimeUnit.SECONDS)
                assertEquals(listOf("/ctrl-int/1/volumedown", "/ctrl-int/1/playresume"), commands())
                sender.requests.clear()

                feedback(-22.5f)
                assertEquals(0.25f, service.clientVolume(), 0.001f)
                assertEquals(-22.5f, service.onClientVolumeQuery(), 0.001f)

                main {
                    val model = MainViewModel(context.applicationContext as android.app.Application)
                    store.put("sender-volume", model)
                    model.setClientVolume(0.9f)
                    model.bindService(service)
                    model.setClientVolume(0.75f)
                }
                awaitCommand(0, "volumeup")
                feedback(-15f)
                awaitCommand(1, "volumeup")
                feedback(-6f) // 80%, beyond the requested 75%.
                // A following request drains the same real HTTP executor.
                dacp.playResume().get(5, TimeUnit.SECONDS)
                assertEquals(listOf("/ctrl-int/1/volumeup", "/ctrl-int/1/volumeup", "/ctrl-int/1/playresume"), commands())

                main { service.setClientVolume(0.2f) }
                awaitCommand(3, "volumedown")
                feedback(-24f) // Exactly 20%.
                dacp.playResume().get(5, TimeUnit.SECONDS)
                assertEquals("/ctrl-int/1/playresume", commands().last())
                assertEquals("Convergence sent an extra volume step", 5, commands().size)
                assertEquals(0.2f, service.clientVolume(), 0.001f)

                main {
                    service.setClientVolume(0.55f)
                    service.setClientVolume(0.9f)
                }
                awaitCommand(5, "volumeup")
                await("Missing feedback did not release the pending sender volume target") {
                    var inactive = false
                    main { inactive = targetField.getFloat(service) < 0f }
                    inactive
                }
                feedback(-18f) // Late feedback must not resume the expired request.
                dacp.playResume().get(5, TimeUnit.SECONDS)
                assertEquals("Late feedback sent a volume command after timeout", 7, commands().size)
                assertEquals("/ctrl-int/1/playresume", commands().last())

                // A sender that reports the same level must never be driven indefinitely.
                val firstRepeatedStep = commands().size
                main { service.setClientVolume(0.95f) }
                repeat(32) { step ->
                    awaitCommand(firstRepeatedStep + step, "volumeup")
                    feedback(-18f)
                }
                dacp.playResume().get(5, TimeUnit.SECONDS)
                assertEquals("Unchanged feedback exceeded the 32-command limit", firstRepeatedStep + 33, commands().size)
                assertEquals("/ctrl-int/1/playresume", commands().last())
                assertEquals("Independent sender control changed receiver volume", receiverIndex, audio.getStreamVolume(stream))
            } finally {
                main {
                    store.clear()
                    field.set(service, originalDacp)
                    dacp.release()
                    val editor = prefs.edit()
                    if (previousSync != null) editor.putBoolean(key, previousSync) else editor.remove(key)
                    assertTrue(editor.commit())
                }
                instrumentation.waitForIdleSync()
                main { audio.setStreamVolume(stream, receiverVolume, 0) }
            }
        }
    }

    @Test fun androidMediaVolumeDrivesTheSenderWithoutEchoingSenderChanges() = withoutAutoLaunch {
        val prefs = context.getSharedPreferences(Prefs.NAME, 0)
        val key = Prefs.SYNC_CLIENT_VOLUME.key
        val previousSync = prefs.all[key] as? Boolean
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val stream = AudioManager.STREAM_MUSIC
        val originalIndex = audio.getStreamVolume(stream)
        val maximum = audio.getStreamMaxVolume(stream)
        assertTrue("Expected an adjustable emulator media stream", maximum > 2 && !audio.isVolumeFixed)
        val lower = if (originalIndex > 1) originalIndex - 1 else originalIndex
        val upper = lower + 1
        val controllerField = AirPlayService::class.java.getDeclaredField("dacpController").apply { isAccessible = true }
        val echoes = AirPlayService::class.java.getDeclaredField("_pendingServerVolEchoes").apply { isAccessible = true }
        val target = AirPlayService::class.java.getDeclaredField("_clientVolTarget").apply { isAccessible = true }
        val receiver = AirPlayService::class.java.getDeclaredField("volumeReceiver").apply { isAccessible = true }
            .get(service) as BroadcastReceiver
        val originalDacp = service.dacpController

        DacpHttpContractTest.Sender().use { sender ->
            val dacp = DacpController { _, listener ->
                listener.onServiceResolved(NsdServiceInfo().apply {
                    host = InetAddress.getByName("127.0.0.1")
                    port = sender.port
                })
            }
            fun commands() = sender.requests.map { it.first().split(' ')[1].substringAfterLast('/') }
            fun senderVolume(index: Int) {
                main { service.onClientVolume(-30f + 30f * index / maximum) }
                instrumentation.waitForIdleSync()
            }
            try {
                main {
                    assertTrue(prefs.edit().putBoolean(key, true).commit())
                    controllerField.set(service, dacp)
                    service.onDacpId("android-volume-fixture", "android-volume-contract")
                    service.onConnectionInit()
                }
                instrumentation.waitForIdleSync()
                assertTrue(dacp.ready)
                senderVolume(originalIndex)

                val other = if (originalIndex == lower) upper else lower
                main {
                    // Omitted extras are invalid, even when the other index is valid.
                    for ((index, prior) in listOf(null to originalIndex, other to null, other to other)) {
                        val event = Intent(VolumeBroadcast.ACTION).putExtra(VolumeBroadcast.EXTRA_STREAM_TYPE, stream)
                        if (index != null) event.putExtra(VolumeBroadcast.EXTRA_VALUE, index)
                        if (prior != null) event.putExtra(VolumeBroadcast.EXTRA_PREV_VALUE, prior)
                        receiver.onReceive(context, event)
                        assertTrue("Invalid or unchanged volume started a sender command", target.getFloat(service) < 0f)
                    }
                }
                val expected = mutableListOf<String>()
                for ((from, to) in listOf(originalIndex to other, other to originalIndex)) {
                    expected += if (to > from) "volumeup" else "volumedown"
                    main { audio.setStreamVolume(stream, to, 0) }
                    await("Android did not forward the media-volume change to the sender") { commands() == expected }
                    senderVolume(to)
                }

                senderVolume(other)
                await("The sender's volume change did not reach Android or its echo was not consumed") {
                    var consumed = false
                    main { consumed = audio.getStreamVolume(stream) == other && echoes.getInt(service) == 0 }
                    consumed
                }
                dacp.playResume().get(5, TimeUnit.SECONDS)
                assertEquals("The service echoed the sender's volume change", expected + "playresume", commands())
            } finally {
                main {
                    controllerField.set(service, originalDacp)
                    dacp.release()
                    if (service.connectionCount.value > 0) service.onConnectionDestroy()
                    val restore = prefs.edit()
                    if (previousSync == null) restore.remove(key) else restore.putBoolean(key, previousSync)
                    assertTrue(restore.commit())
                }
                instrumentation.waitForIdleSync()
                main { audio.setStreamVolume(stream, originalIndex, 0) }
            }
        }
    }

    @Test fun boundServiceAppliesLiveAudioAndVideoPreferencesAndRestoresThem() {
        val prefs = context.getSharedPreferences(Prefs.NAME, Context.MODE_PRIVATE)
        val keys = listOf(Prefs.AUDIO_AUTO_BUFFER, Prefs.AUDIO_CUSHION_MS, Prefs.AUDIO_ADAPTIVE_STEP,
            Prefs.OBOE_BUFFER_FRAMES, Prefs.FORCE_SW_ALAC, Prefs.FORCE_SW_AAC, Prefs.KEY_PRIORITY,
            Prefs.LOW_LATENCY, Prefs.BENCHMARK_LOG, Prefs.TV_MARGIN).map { it.key }.toSet()
        val saved = prefs.all.filterKeys { it in keys }
        val originalAudio = io.github.jqssun.airplay.service.readAudioConfig(prefs)
        val originalMargin = Prefs.TV_MARGIN.read(prefs)
        val renderer = service.videoRenderer
        val pipeline = requireNotNull(renderer.javaClass.getDeclaredField("pipeline")
            .apply { isAccessible = true }.get(renderer))
        val marginField = pipeline.javaClass.getDeclaredField("marginPercent").apply { isAccessible = true }

        fun expect(audio: AudioConfig, margin: Int) {
            // Observe the actual bound renderers, not a second preference
            // flow or direct invocations of their configuration methods.
            await("Live renderer settings did not converge: expected $audio, margin=$margin") {
                service.audioRenderer.config == audio && marginField.getInt(pipeline) == margin
            }
            assertEquals(audio, service.audioRenderer.config)
            assertEquals(margin, marginField.getInt(pipeline))
            main {
                assertSame(renderer, service.videoRenderer)
                assertEquals(AirPlayService.ServerState.STOPPED, service.serverState.value)
                assertEquals(0, service.connectionCount.value)
                assertNull(service.sessionSnapshot())
            }
        }

        try {
            main {
                assertTrue(prefs.edit()
                    .putBoolean(Prefs.AUDIO_AUTO_BUFFER.key, false)
                    .putInt(Prefs.AUDIO_CUSHION_MS.key, 123)
                    .putInt(Prefs.AUDIO_ADAPTIVE_STEP.key, 0)
                    .putInt(Prefs.OBOE_BUFFER_FRAMES.key, 256)
                    .putBoolean(Prefs.FORCE_SW_ALAC.key, false)
                    .putBoolean(Prefs.FORCE_SW_AAC.key, true)
                    .putBoolean(Prefs.KEY_PRIORITY.key, false)
                    .putBoolean(Prefs.LOW_LATENCY.key, true)
                    .putBoolean(Prefs.BENCHMARK_LOG.key, true)
                    .putInt(Prefs.TV_MARGIN.key, 7).commit())
            }
            expect(AudioConfig(cushionMs = 123, percentilePct = 80, oboeBufferFrames = 256,
                forceSwAlac = false, forceSwAac = true, realtimePriority = false,
                lowLatency = true, benchmarkLog = true), 7)

            main {
                assertTrue(prefs.edit()
                    .putBoolean(Prefs.AUDIO_AUTO_BUFFER.key, true)
                    .putInt(Prefs.AUDIO_ADAPTIVE_STEP.key, 4)
                    .putInt(Prefs.OBOE_BUFFER_FRAMES.key, 0)
                    .putBoolean(Prefs.FORCE_SW_ALAC.key, true)
                    .putBoolean(Prefs.FORCE_SW_AAC.key, false)
                    .putBoolean(Prefs.KEY_PRIORITY.key, true)
                    .putBoolean(Prefs.LOW_LATENCY.key, false)
                    .putBoolean(Prefs.BENCHMARK_LOG.key, false)
                    .putInt(Prefs.TV_MARGIN.key, 0).commit())
            }
            // Adaptive mode retains the stored manual value but configures
            // the real audio renderer with a zero (adaptive) cushion.
            assertEquals(123, Prefs.AUDIO_CUSHION_MS.read(prefs))
            expect(AudioConfig(cushionMs = 0, percentilePct = 99, oboeBufferFrames = 0,
                forceSwAlac = true, forceSwAac = false, realtimePriority = true,
                lowLatency = false, benchmarkLog = false), 0)
        } finally {
            main {
                val restore = prefs.edit()
                for (key in keys) {
                    when (val value = saved[key]) {
                        null -> restore.remove(key)
                        is Int -> restore.putInt(key, value)
                        is Boolean -> restore.putBoolean(key, value)
                        else -> error("Unexpected original preference type for $key")
                    }
                }
                assertTrue(restore.commit())
            }
            assertEquals(saved, prefs.all.filterKeys { it in keys })
            expect(originalAudio, originalMargin)
        }
    }

    @Test fun independentSenderMuteAndGainLeaveAndroidMediaVolumeUnchanged() {
        val prefs = context.getSharedPreferences(Prefs.NAME, Context.MODE_PRIVATE)
        val key = Prefs.SYNC_CLIENT_VOLUME.key
        val previous = prefs.all[key] as? Boolean
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val systemVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)

        try {
            main { assertTrue(prefs.edit().putBoolean(key, false).commit()) }
            instrumentation.waitForIdleSync()

            for ((reportedDb, expectedFraction, expectedGain) in listOf(
                Triple(-144f, 0f, 0f),
                Triple(-20f, 1f / 3f, 0.1f),
                Triple(0f, 1f, 1f),
            )) {
                main { service.onClientVolume(reportedDb) }
                instrumentation.waitForIdleSync()
                assertEquals(expectedFraction, service.clientVolume(), 0.001f)
                assertEquals(reportedDb, service.onClientVolumeQuery(), 0.001f)
                assertEquals(expectedGain, service.audioRenderer.clientGain, 0.001f)
                assertEquals(systemVolume, audio.getStreamVolume(AudioManager.STREAM_MUSIC))
            }
        } finally {
            main {
                val restore = prefs.edit()
                if (previous == null) restore.remove(key) else restore.putBoolean(key, previous)
                assertTrue(restore.commit())
            }
            instrumentation.waitForIdleSync()
        }
    }

    @Test fun synchronizedMuteRestoresReceiverVolumeWhenTheSenderDisconnects() {
        val prefs = context.getSharedPreferences(Prefs.NAME, 0)
        val syncKey = Prefs.SYNC_CLIENT_VOLUME.key
        val launchKey = Prefs.LAUNCH_ON_CONNECT.key
        val previousSync = prefs.all[syncKey] as? Boolean
        val previousLaunch = prefs.all[launchKey] as? Boolean
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val stream = AudioManager.STREAM_MUSIC
        val originalVolume = audio.getStreamVolume(stream)
        val maxVolume = audio.getStreamMaxVolume(stream)
        assertTrue("Expected an adjustable emulator media stream", maxVolume > 2 && !audio.isVolumeFixed)
        val receiverIndex = kotlin.math.round(maxVolume / 2f).toInt()
        try {
            main {
                assertTrue(prefs.edit().putBoolean(syncKey, true).putBoolean(launchKey, false).commit())
            }
            instrumentation.waitForIdleSync()
            val requested = receiverIndex.toFloat() / maxVolume
            // The stream index updates before Android delivers its broadcast. Let the
            // setup change reach the stopped receiver before connecting the sender.
            val volumeChanged = CountDownLatch(1)
            val volumeChange = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (intent.getIntExtra(VolumeBroadcast.EXTRA_STREAM_TYPE, -1) == stream &&
                        intent.getIntExtra(VolumeBroadcast.EXTRA_VALUE, -1) == receiverIndex
                    ) volumeChanged.countDown()
                }
            }
            ContextCompat.registerReceiver(context, volumeChange, IntentFilter(VolumeBroadcast.ACTION), ContextCompat.RECEIVER_NOT_EXPORTED)
            try {
                val changed = audio.getStreamVolume(stream) != receiverIndex
                main { service.setClientVolume(requested) }
                if (changed) assertTrue("Initial receiver volume change was not delivered", volumeChanged.await(5, TimeUnit.SECONDS))
                instrumentation.waitForIdleSync()
            } finally {
                context.unregisterReceiver(volumeChange)
            }
            await("Setting synchronized volume did not change the media stream") { audio.getStreamVolume(stream) == receiverIndex }
            assertEquals(-30f + 30f * requested, service.onClientVolumeQuery(), 0.001f)
            main { service.onConnectionInit() }

            main { service.onClientVolume(-144f) }
            await("Sender mute did not mute the media stream") { audio.getStreamVolume(stream) == 0 }
            assertEquals(-144f, service.onClientVolumeQuery(), 0f)
            main { service.onClientVolume(-144f) }
            instrumentation.waitForIdleSync()
            assertEquals(0, audio.getStreamVolume(stream))

            main { service.onConnectionDestroy() }
            await("Disconnect did not restore the volume before mute") { audio.getStreamVolume(stream) == receiverIndex }
            assertEquals(0, service.connectionCount.value)
            assertEquals(requested, service.clientVolume(), 0.001f)
        } finally {
            main {
                if (service.connectionCount.value > 0) service.onConnectionDestroy()
                val editor = prefs.edit()
                if (previousSync == null) editor.remove(syncKey) else editor.putBoolean(syncKey, previousSync)
                if (previousLaunch == null) editor.remove(launchKey) else editor.putBoolean(launchKey, previousLaunch)
                assertTrue(editor.commit())
            }
            instrumentation.waitForIdleSync()
            main { audio.setStreamVolume(stream, originalVolume, 0) }
        }
    }
}
