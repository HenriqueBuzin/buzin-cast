package io.github.jqssun.airplay

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.buzincast.core.*
import io.buzincast.media.FCastFrame
import io.buzincast.media.CastEnvelope
import org.json.JSONObject
import javax.net.ssl.*
import java.security.cert.X509Certificate
import io.github.jqssun.airplay.discovery.*
import io.leancast.app.ControlServer
import io.leancast.app.Net
import io.leancast.app.SsdpAgent
import io.leancast.app.SubscriptionRegistry
import io.leancast.domain.cast.CastSession
import io.leancast.domain.cast.PlayerPort
import io.leancast.domain.ssdp.SsdpIdentity
import io.leancast.domain.upnp.RendererDescription
import io.leancast.domain.upnp.SoapRouter
import org.junit.Assert.*
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.net.ServerSocket
import java.net.SocketException
import java.net.BindException
import java.net.ConnectException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Real Android sockets, NSD, handlers and parsers; only the playback device is a recording port. */
@RunWith(AndroidJUnit4::class)
class ReceiverIntegrationTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    @After fun coverageCheckpoint() {
        if (runCatching { Class.forName("org.jacoco.agent.rt.RT") }.isSuccess) DebugCoverage.dump(context)
    }
    private val ip get() = requireNotNull(Net.lanIpv4())
    internal class Playback(private val onAuthorize: () -> Unit = {}) : ReceiverPlaybackPort {
        @Volatile override var activeConnections = 0
        @Volatile override var relayReceiving = false
        @Volatile override var mediaOwner: Protocol? = null
        @Volatile override var mediaActive = false
        @Volatile override var playbackInfo = PlaybackInfo()
        @Volatile var allowed = true
        @Volatile var loadFailure: IllegalStateException? = null
        val requests = CopyOnWriteArrayList<MediaRequest>()
        val events = CopyOnWriteArrayList<String>()
        override fun authorize(protocol: String, peer: String): Boolean {
            events += "authorize:$protocol"
            onAuthorize()
            return allowed
        }
        override fun load(request: MediaRequest) {
            loadFailure?.let { throw it }
            requests += request
            mediaOwner = request.protocol
            mediaActive = true
        }
        override fun stop(protocol: Protocol) { events += "stop:$protocol"; mediaActive = false }
        override fun playing(protocol: Protocol, playing: Boolean) { events += "playing:$playing" }
        override fun seek(protocol: Protocol, seconds: Float) { events += "seek:$seconds" }
        override fun gain(protocol: Protocol, gain: Float) { events += "gain:$gain" }
        override fun speed(protocol: Protocol, speed: Float) { events += "speed:$speed" }
        override fun photo(location: String) { events += "photo:$location" }
    }
    private fun eventually(check: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 5000
        while (!check()) { assertTrue("Timed out waiting for Android callback", SystemClock.elapsedRealtime() < end); Thread.sleep(20) }
    }
    private fun frame(socket: Socket, opcode: Int): FCastFrame {
        repeat(20) { val frame = requireNotNull(FCastFrame.readFrom(socket.getInputStream())); if (frame.opcode == opcode) return frame }
        error("Expected opcode $opcode")
    }
    private fun withFcast(
        diagnostics: CopyOnWriteArrayList<String> = CopyOnWriteArrayList(),
        test: (Playback, Socket) -> Unit,
    ) {
        val playback = Playback()
        FCastReceiver(context, playback, "Buzin integration", { diagnostics += it }, requestedPort = 0).use { receiver ->
            try {
                receiver.start(); receiver.start() // idempotent startup
                check(receiver.listeningPort > 0) { "FCast listener did not start" }
                Socket(ip, receiver.listeningPort).use { socket -> socket.soTimeout = 5000; assertTrue(frame(socket, 11).body.contains("2")); test(playback, socket) }
            } catch (failure: Exception) {
                throw AssertionError("FCast socket integration failed: ${diagnostics.joinToString("; ")}", failure)
            }
        }
    }
    @Test fun fcastHandshakePingAndUnknownOpcode() = withFcast { playback, socket ->
        val output = socket.getOutputStream()
        FCastFrame(11, """{"version":2}""").writeTo(output)
        FCastFrame(13).writeTo(output)
        FCastFrame(12).writeTo(output)
        assertEquals(13, frame(socket, 13).opcode)
        assertEquals(listOf("authorize:FCast"), playback.events.toList())
        assertTrue(playback.requests.isEmpty())
        assertNull(playback.mediaOwner)

        FCastFrame(99).writeTo(output)
        assertTrue(frame(socket, 9).body.contains("Unsupported"))
        FCastFrame(11, """{"version":1}""").writeTo(output)
        // Periodic status updates already in flight can precede EOF.
        repeat(6) { if (FCastFrame.readFrom(socket.getInputStream()) == null) return@withFcast }
        fail("FCast kept the connection open after an unsupported version")
    }

    @Test fun fcastKeepsAnIdleClientConnectedButClosesAnIncompleteFrame() = withFcast { _, socket ->
        socket.soTimeout = 8_000
        // A fully idle client can stay connected beyond the deadline for an incomplete frame.
        SystemClock.sleep(5_200)
        val output = socket.getOutputStream()
        FCastFrame(12).writeTo(output)
        assertEquals(13, frame(socket, 13).opcode)

        output.write(1) // First length byte of an otherwise incomplete ping.
        output.flush()
        val deadline = SystemClock.elapsedRealtime() + 8_000
        val input = socket.getInputStream()
        while (SystemClock.elapsedRealtime() < deadline) {
            val remaining = (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1L)
            socket.soTimeout = remaining.toInt()
            val next = FCastFrame.readFrom(input) ?: return@withFcast
            assertTrue("Unexpected frame while the receiver was waiting for the rest of the ping", next.opcode in 6..7)
        }
        fail("FCast did not close the incomplete frame")
    }
    /** A protocol failure must actually close the offending connection, not just log it. */
    private fun awaitProtocolDisconnect(socket: Socket, log: List<String>, reason: String) {
        val deadline = SystemClock.elapsedRealtime() + 8_000
        while (reason !in log) {
            assertTrue("Missing receiver diagnostic '$reason': $log", SystemClock.elapsedRealtime() < deadline)
            SystemClock.sleep(20)
        }
        awaitTransportDisconnect(socket)
    }

    private fun awaitTransportDisconnect(socket: Socket) {
        // Periodic status frames may already be buffered. TCP reset and TLS
        // close-notify / closed transport are valid ways to end a bad session.
        val deadline = SystemClock.elapsedRealtime() + 5_000
        val buffer = ByteArray(4096)
        var remaining = 64 * 1024
        try {
            val input = socket.getInputStream()
            while (remaining > 0 && SystemClock.elapsedRealtime() < deadline) {
                socket.soTimeout = (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1L).toInt()
                val read = input.read(buffer)
                if (read == -1) return
                remaining -= read
            }
        } catch (_: SocketException) {
            return
        } catch (_: SSLException) {
            return
        }
        fail("The receiver continued sending data instead of closing the connection")
    }

    private fun withPausedFcastTicker(receiver: FCastReceiver, block: () -> Unit) {
        val ticker = FCastReceiver::class.java.getDeclaredField("ticker")
            .apply { isAccessible = true }.get(receiver) as ScheduledExecutorService
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val gate = ticker.submit {
            entered.countDown()
            check(release.await(20, TimeUnit.SECONDS)) { "Test did not release the FCast writer" }
        }
        try {
            assertTrue("The real FCast writer did not reach the gate", entered.await(5, TimeUnit.SECONDS))
            block()
        } finally {
            release.countDown()
            gate.get(5, TimeUnit.SECONDS)
        }
    }

    @Test fun fcastWriteWatchdogClosesTheOverdueTransportAndAcceptsANewClient() {
        val playback = Playback()
        val diagnostics = CopyOnWriteArrayList<String>()
        FCastReceiver(context, playback, "Buzin FCast write watchdog", { diagnostics += it }, requestedPort = 0).use { receiver ->
            receiver.start()
            val port = receiver.listeningPort
            assertTrue(diagnostics.toString(), port > 0)
            val writingSince = FCastReceiver::class.java.getDeclaredField("writeStartedAt").apply { isAccessible = true }
            val client = FCastReceiver::class.java.getDeclaredField("client").apply { isAccessible = true }
            val worker = FCastReceiver::class.java.getDeclaredField("clientThread").apply { isAccessible = true }
            Socket(ip, port).use { socket ->
                socket.soTimeout = 5_000
                frame(socket, 11)
                FCastFrame(12).writeTo(socket.getOutputStream())
                frame(socket, 13)
                val ownedSocket = requireNotNull(client.get(receiver) as? Socket)
                val ownedThread = requireNotNull(worker.get(receiver) as? Thread)
                withPausedFcastTicker(receiver) {
                    // Keep periodic writes from resetting the modeled overdue
                    // timestamp. The actual main-handler watchdog must close
                    // the real peer, without relying on OS send-buffer sizes.
                    eventually { writingSince.getLong(receiver) == 0L }
                    try {
                        InstrumentationRegistry.getInstrumentation().runOnMainSync {
                            writingSince.setLong(receiver, SystemClock.elapsedRealtime() - 6_000)
                        }
                        awaitTransportDisconnect(socket)
                        ownedThread.join(5_000)
                        assertFalse("The overdue client worker survived", ownedThread.isAlive)
                        assertTrue("The overdue server socket remained open", ownedSocket.isClosed)
                        assertNull(client.get(receiver))
                        assertEquals(port, receiver.listeningPort)
                    } finally {
                        InstrumentationRegistry.getInstrumentation().runOnMainSync {
                            writingSince.setLong(receiver, 0L)
                        }
                    }
                }
            }
            Socket(ip, port).use { next ->
                next.soTimeout = 5_000
                frame(next, 11)
                FCastFrame(12).writeTo(next.getOutputStream())
                frame(next, 13)
            }
            assertEquals(listOf("authorize:FCast", "authorize:FCast"), playback.events.toList())
            assertTrue(playback.requests.isEmpty())
        }
    }

    @Test fun fcastErrorBackpressureClosesOnlyTheOverloadedClientAndDrainsItsQueue() {
        val playback = Playback()
        FCastReceiver(context, playback, "Buzin FCast error backpressure", {}, requestedPort = 0).use { receiver ->
            receiver.start()
            val port = receiver.listeningPort
            assertTrue(port > 0)
            val pending = FCastReceiver::class.java.getDeclaredField("pendingErrors")
                .apply { isAccessible = true }.get(receiver) as AtomicInteger
            val client = FCastReceiver::class.java.getDeclaredField("client").apply { isAccessible = true }
            Socket(ip, port).use { socket ->
                socket.soTimeout = 5_000
                frame(socket, 11)
                // The version frame precedes publication of readyClient.
                // PONG is sent only from the real admitted command loop, so
                // this barrier must precede gating the real error executor.
                FCastFrame(12).writeTo(socket.getOutputStream())
                assertEquals(13, frame(socket, 13).opcode)
                val ownedSocket = requireNotNull(client.get(receiver) as? Socket)
                withPausedFcastTicker(receiver) {
                    // The producer runs on Android main, as a playback
                    // callback would. Only the real error writer is gated.
                    InstrumentationRegistry.getInstrumentation().runOnMainSync {
                        repeat(16) { receiver.playbackError("Queued failure $it") }
                        assertEquals(16, pending.get())
                        assertFalse("The inclusive queue limit closed the socket", ownedSocket.isClosed)
                        receiver.playbackError("Overflow")
                        assertTrue("Overflow did not close the server socket", ownedSocket.isClosed)
                        assertEquals("Overflow must not retain another task", 16, pending.get())
                    }
                    awaitTransportDisconnect(socket)
                    eventually { client.get(receiver) == null }
                    assertEquals(port, receiver.listeningPort)
                }
                eventually { pending.get() == 0 }
            }
            Socket(ip, port).use { next ->
                next.soTimeout = 5_000
                frame(next, 11)
                FCastFrame(12).writeTo(next.getOutputStream())
                assertEquals(13, frame(next, 13).opcode)
                receiver.playbackError("New client failure")
                assertEquals("New client failure", JSONObject(frame(next, 9).body).getString("message"))
                FCastFrame(12).writeTo(next.getOutputStream())
                frame(next, 13)
            }
            eventually { pending.get() == 0 }
            assertEquals(listOf("authorize:FCast", "authorize:FCast"), playback.events.toList())
            assertTrue(playback.requests.isEmpty())
        }
    }

    @Test fun fcastRateWindowRecoversForNormalTrafficButRejectsABurst() {
        val diagnostics = CopyOnWriteArrayList<String>()
        withFcast(diagnostics) { playback, socket ->
            fun batch(count: Int, ping: Boolean = false): ByteArray =
                ByteArrayOutputStream().also { bytes ->
                    repeat(count) { FCastFrame(13).writeTo(bytes) }
                    if (ping) FCastFrame(12).writeTo(bytes)
                }.toByteArray()

            val output = socket.getOutputStream()
            // A PONG reply proves that all preceding frames were consumed.
            output.write(batch(29, ping = true)); output.flush()
            assertEquals(13, frame(socket, 13).opcode)
            SystemClock.sleep(1_150)
            output.write(batch(29, ping = true)); output.flush()
            assertEquals(13, frame(socket, 13).opcode)

            // One write avoids client-side scheduling gaps in the burst.
            output.write(batch(128)); output.flush()
            awaitProtocolDisconnect(socket, diagnostics, "FCast connection closed: IllegalStateException")
            assertEquals(listOf("authorize:FCast"), playback.events.toList())
            assertTrue(playback.requests.isEmpty())
            assertNull(playback.mediaOwner)
        }
    }

    @Test fun fcastMalformedCommandJsonTerminatesOnlyTheProtocolSession() {
        val diagnostics = CopyOnWriteArrayList<String>()
        withFcast(diagnostics) { playback, socket ->
            FCastFrame(1, "{").writeTo(socket.getOutputStream())
            awaitProtocolDisconnect(socket, diagnostics, "FCast connection closed: JSONException")
            assertEquals(listOf("authorize:FCast"), playback.events.toList())
            assertTrue(playback.requests.isEmpty())
            assertNull(playback.mediaOwner)
        }
    }

    @Test fun fcastPlaybackControlsReachAndroidMainThread() = withFcast { playback, socket ->
        FCastFrame(1, """{"url":"http://example.test/movie.mp4","container":"video/mp4","time":3,"speed":1.5,"headers":{"X-Test":"yes"}}""").writeTo(socket.getOutputStream())
        eventually { playback.requests.size == 1 }
        val request = playback.requests.single()
        assertEquals(Protocol.FCAST, request.protocol); assertEquals(3f, request.time)
        assertEquals("video/mp4", request.mime); assertEquals("yes", request.headers["X-Test"])
        for ((opcode, body) in listOf(2 to "", 3 to "", 5 to """{"time":12}""", 8 to """{"volume":0.5}""", 10 to """{"speed":2}""", 4 to "")) {
            FCastFrame(opcode, body).writeTo(socket.getOutputStream())
        }
        eventually { playback.events.contains("stop:FCAST") }
        assertTrue(playback.events.containsAll(listOf("playing:false", "playing:true", "seek:12.0", "gain:0.5", "speed:2.0")))
    }

    @Test fun fcastReportsPlayingPausedAndReleasedPlayback() = withFcast { playback, socket ->
        fun update(opcode: Int, matches: (JSONObject) -> Boolean): JSONObject {
            repeat(5) {
                val fields = JSONObject(frame(socket, opcode).body)
                if (matches(fields)) return fields
            }
            error("FCast did not report the expected update for opcode $opcode")
        }
        fun status(expectedState: Int) = update(6) { it.getInt("state") == expectedState }
        val output = socket.getOutputStream()
        FCastFrame(11, """{"version":2}""").writeTo(output)
        FCastFrame(13).writeTo(output)
        FCastFrame(12).writeTo(output)
        frame(socket, 13)

        playback.playbackInfo = PlaybackInfo(positionMs = 1250, durationMs = 12000, speed = 1.25f)
        FCastFrame(1, """{"url":"https://example.test/track.aac","container":"audio/aac","content":null,"headers":null,"time":null,"speed":null}""").writeTo(output)
        eventually { playback.events.contains("speed:1.0") }
        val request = playback.requests.single()
        assertEquals("audio/aac", request.mime)
        assertEquals(0f, request.time, 0f)
        assertTrue(request.headers.isEmpty())

        val playing = status(1)
        assertEquals(1.25, playing.getDouble("time"), 0.0)
        assertEquals(12.0, playing.getDouble("duration"), 0.0)
        assertEquals(1.25, playing.getDouble("speed"), 0.0)

        playback.playbackInfo = playback.playbackInfo.copy(playing = false, durationMs = -1)
        val paused = status(2)
        assertEquals(1.25, paused.getDouble("time"), 0.0)
        assertEquals(0.0, paused.getDouble("duration"), 0.0)

        FCastFrame(8, """{"volume":0.25}""").writeTo(output)
        eventually { playback.events.contains("gain:0.25") }
        update(7) { it.getDouble("volume") == 0.25 }

        playback.mediaActive = false
        val released = status(0)
        assertEquals(0.0, released.getDouble("time"), 0.0)
        assertEquals(0.0, released.getDouble("duration"), 0.0)
        assertEquals(1.0, released.getDouble("speed"), 0.0)
        FCastFrame(4).writeTo(output)
        assertTrue(frame(socket, 9).body.contains("No FCast media"))
        assertFalse(playback.events.contains("stop:FCAST"))
    }

    @Test fun fcastDeniesConnectionBeforeSendingTheHandshake() {
        val playback = Playback().apply { allowed = false }
        FCastReceiver(context, playback, "Buzin integration", {}, requestedPort = 0).use { receiver ->
            receiver.start()
            Socket(ip, receiver.listeningPort).use { socket ->
                socket.soTimeout = 5000
                assertEquals(-1, socket.getInputStream().read())
            }
            assertEquals(listOf("authorize:FCast"), playback.events.toList())
            assertTrue(playback.requests.isEmpty())
        }
    }

    @Test fun fcastPendingApprovalNeverReceivesStatusOrPlaybackErrorsBeforeHandshake() {
        for (allowed in listOf(false, true)) {
            val approving = CountDownLatch(1)
            val release = CountDownLatch(1)
            val playback = Playback {
                approving.countDown()
                check(release.await(15, TimeUnit.SECONDS)) { "Test did not resolve FCast approval" }
            }.apply { this.allowed = allowed }
            val diagnostics = CopyOnWriteArrayList<String>()
            FCastReceiver(context, playback, "Buzin delayed approval", { diagnostics += it }, requestedPort = 0).use { receiver ->
                receiver.start()
                assertTrue(diagnostics.toString(), receiver.listeningPort > 0)
                Socket(ip, receiver.listeningPort).use { socket ->
                    try {
                        assertTrue("The client did not request approval", approving.await(5, TimeUnit.SECONDS))
                        InstrumentationRegistry.getInstrumentation().runOnMainSync {
                            receiver.playbackError("Private playback state before approval")
                        }
                        // A marker on the real ticker, after two status deadlines,
                        // proves the scheduled writer actually ran while authorization waited.
                        val ticker = FCastReceiver::class.java.getDeclaredField("ticker")
                            .apply { isAccessible = true }.get(receiver) as ScheduledExecutorService
                        ticker.schedule(Runnable {}, 2_100, TimeUnit.MILLISECONDS).get(8, TimeUnit.SECONDS)
                        socket.soTimeout = 300
                        try {
                            val first = socket.getInputStream().read()
                            fail("Pending FCast peer received a byte or disconnect before decision: $first")
                        } catch (_: SocketTimeoutException) {
                            // No handshake, state, volume, or error reached the wire.
                        }
                        assertEquals(listOf("authorize:FCast"), playback.events.toList())
                        assertTrue(playback.requests.isEmpty())

                        release.countDown()
                        socket.soTimeout = 5_000
                        if (allowed) {
                            val first = requireNotNull(FCastFrame.readFrom(socket.getInputStream()))
                            assertEquals("Handshake must be the first frame", 11, first.opcode)
                            assertEquals(2, JSONObject(first.body).getInt("version"))
                            assertEquals(0, JSONObject(frame(socket, 6).body).getInt("state"))
                            receiver.playbackError("Authorized playback failure")
                            assertEquals("Authorized playback failure", JSONObject(frame(socket, 9).body).getString("message"))
                            FCastFrame(12).writeTo(socket.getOutputStream())
                            assertEquals(13, frame(socket, 13).opcode)
                        } else {
                            assertEquals("Denied peer must receive no protocol data", -1, socket.getInputStream().read())
                        }
                        assertTrue(playback.requests.isEmpty())
                    } finally {
                        release.countDown()
                    }
                }
            }
        }
    }

    @Test fun fcastIdleListenerAcceptsAfterTimeoutAndReleasesItsPortOnShutdown() {
        val diagnostics = CopyOnWriteArrayList<String>()
        FCastReceiver(context, Playback(), "Buzin idle FCast listener", { diagnostics += it }, requestedPort = 0).use { receiver ->
            receiver.start()
            val port = receiver.listeningPort
            assertTrue(diagnostics.toString(), port > 0)
            val worker = FCastReceiver::class.java.getDeclaredField("listenerThread")
                .apply { isAccessible = true }.get(receiver) as Thread
            val server = FCastReceiver::class.java.getDeclaredField("listener")
                .apply { isAccessible = true }.get(receiver) as ServerSocket
            assertEquals(500, server.soTimeout)
            SystemClock.sleep(1_100) // At least two idle accept deadlines.
            assertTrue("Idle listener retired instead of retrying accept", worker.isAlive)
            Socket(ip, port).use { socket ->
                socket.soTimeout = 5_000
                assertEquals(11, frame(socket, 11).opcode)
                FCastFrame(12).writeTo(socket.getOutputStream())
                assertEquals(13, frame(socket, 13).opcode)
            }
            val client = FCastReceiver::class.java.getDeclaredField("client").apply { isAccessible = true }
            eventually { client.get(receiver) == null }
            receiver.close()
            assertFalse("Idle accept worker survived shutdown: $diagnostics", worker.isAlive)
            assertTrue(server.isClosed)
            assertEquals(0, receiver.listeningPort)
            ServerSocket().use { replacement ->
                replacement.reuseAddress = true
                replacement.bind(InetSocketAddress(ip, port))
                assertEquals(port, replacement.localPort)
            }
        }
    }

    @Test fun fcastKeepsTheActiveClientWhenAnotherClientConnects() {
        val playback = Playback()
        FCastReceiver(context, playback, "Buzin integration", {}, requestedPort = 0).use { receiver ->
            receiver.start()
            Socket(ip, receiver.listeningPort).use { active ->
                active.soTimeout = 5000
                frame(active, 11)
                Socket(ip, receiver.listeningPort).use { second ->
                    second.soTimeout = 5000
                    assertEquals(-1, second.getInputStream().read())
                }
                FCastFrame(12).writeTo(active.getOutputStream())
                frame(active, 13)
            }
            assertEquals(listOf("authorize:FCast"), playback.events.toList())
        }
    }

    @Test fun fcastReportsAnOccupiedPortAndRemainsClosedAfterStartupFails() {
        val diagnostics = CopyOnWriteArrayList<String>()
        val blocker = ServerSocket(0, 1, InetAddress.getByName(ip))
        FCastReceiver(context, Playback(), "Buzin integration", { diagnostics += it }, blocker.localPort).use { receiver ->
            blocker.use { receiver.start() }
            assertEquals(0, receiver.listeningPort)
            assertTrue(diagnostics.single().startsWith("FCast start failed:"))
            receiver.start()
            assertEquals(0, receiver.listeningPort)
            assertEquals(1, diagnostics.size)
        }
    }

    @Test fun fcastRejectsInvalidUrlsAndHeadersWithoutClaimingPlayback() = withFcast { playback, socket ->
        for (body in listOf(
            """{"url":"file:///etc/passwd","container":"video/mp4"}""",
            """{"url":"http://example.test/a","container":"text/html"}""",
            """{"url":"http://example.test/a","container":"video/mp4","headers":{"Host":"evil"}}""",
            """{"url":"http://user:password@example.test/a","container":"video/mp4"}""",
            """{"url":"http://example.test/a","container":"video/mp4","speed":0}"""
        )) { FCastFrame(1, body).writeTo(socket.getOutputStream()); frame(socket, 9) }
        assertTrue(playback.requests.isEmpty())
    }

    @Test fun fcastRejectsInvalidLoadFieldsAndAcceptsExplicitNullOptions() = withFcast { playback, socket ->
        val url = "https://example.test/audio.mp3"
        val mime = "audio/mpeg"
        fun request(field: String, value: Any) = JSONObject().put("url", url).put("container", mime).put(field, value)

        val invalidLoads = listOf(
            request("content", "inline content") to "Inline manifests are not supported; send an HTTP(S) URL",
            request("url", "https://example.test/" + "a".repeat(8192)) to "Expected HTTP(S) media URL",
            request("url", "https:/audio.mp3") to "Expected HTTP(S) media URL",
            request("container", "audio/" + "a".repeat(120)) to "Unsupported media type",
            request("time", -1) to "Invalid time",
            request("headers", JSONObject().apply { repeat(25) { put("X-Field-$it", "value") } }) to null,
            request("headers", JSONObject().put("Invalid key", "value")) to null,
            request("headers", JSONObject().put("X-Long", "a".repeat(4097))) to null,
            request("headers", JSONObject().put("X-Control", "value\ncontinued")) to null,
        )
        val output = socket.getOutputStream()
        for ((request, message) in invalidLoads) {
            FCastFrame(1, request.toString()).writeTo(output)
            val error = JSONObject(frame(socket, 9).body).getString("message")
            if (message != null) assertEquals(message, error) else assertTrue(error.isNotBlank())
            assertTrue(playback.requests.isEmpty())
        }

        val valid = request("content", JSONObject.NULL).put("headers", JSONObject.NULL)
            .put("time", JSONObject.NULL).put("speed", JSONObject.NULL)
        FCastFrame(1, valid.toString()).writeTo(output)
        eventually { playback.events.contains("speed:1.0") }
        val loaded = playback.requests.single()
        assertEquals(url, loaded.location)
        assertEquals(mime, loaded.mime)
        assertEquals(0f, loaded.time)
        assertTrue(loaded.headers.isEmpty())
        assertEquals(Protocol.FCAST, playback.mediaOwner)
        assertTrue(playback.mediaActive)
    }

    @Test fun fcastAcceptsMetadataAtTheInclusiveLoadLimits() = withFcast { playback, socket ->
        val url = "https://example.test/".padEnd(8192, 'a')
        val mime = "audio/".padEnd(120, 'a')
        val headerName = "X-Field-".padEnd(80, 'a')
        val headers = (1..23).associate { "X-Field-$it" to "value-$it" } +
            (headerName to "a".repeat(4096))
        val request = JSONObject().put("url", url).put("container", mime)
            .put("headers", JSONObject(headers)).put("time", 31_536_000).put("speed", 0.25)

        FCastFrame(1, request.toString()).writeTo(socket.getOutputStream())
        eventually { playback.events.contains("speed:0.25") }

        val loaded = playback.requests.single()
        assertEquals(url, loaded.location)
        assertEquals(mime, loaded.mime)
        assertEquals(31_536_000f, loaded.time)
        assertEquals(headers, loaded.headers)
    }

    @Test fun fcastCannotTakeOverActiveMirroring() = withFcast { playback, socket ->
        playback.activeConnections = 1
        FCastFrame(1, """{"url":"http://example.test/a","container":"video/mp4"}""").writeTo(socket.getOutputStream())
        assertTrue(frame(socket, 9).body.contains("Another screen")); assertTrue(playback.requests.isEmpty())
    }

    @Test fun fcastPlaybackControlsEnforceTheirInclusiveNumericLimits() = withFcast { playback, socket ->
        val output = socket.getOutputStream()
        FCastFrame(1, """{"url":"https://example.test/movie.mp4","container":"video/mp4"}""").writeTo(output)
        eventually { playback.events.contains("speed:1.0") }
        assertEquals(Protocol.FCAST, playback.mediaOwner)
        playback.events.clear()

        data class Control(val opcode: Int, val key: String, val event: String, val min: Double, val max: Double)
        val controls = listOf(
            Control(5, "time", "seek", 0.0, 31536000.0),
            Control(8, "volume", "gain", 0.0, 1.0),
            Control(10, "speed", "speed", 0.25, 4.0),
        )
        for ((opcode, key, _, min, max) in controls) {
            // Android JSONObject.getDouble also coerces string values.
            for (outside in listOf<Any>(min - 0.01, max + 0.01, "NaN", "Infinity", "-Infinity")) {
                FCastFrame(opcode, JSONObject().put(key, outside).toString()).writeTo(output)
                assertEquals("Invalid $key", JSONObject(frame(socket, 9).body).getString("message"))
            }
        }
        assertTrue("Rejected controls must leave playback unchanged", playback.events.isEmpty())
        assertTrue(playback.mediaActive)

        for ((opcode, key, _, min, max) in controls) {
            for (boundary in listOf(min, max)) {
                FCastFrame(opcode, JSONObject().put(key, boundary).toString()).writeTo(output)
            }
        }
        val expected = controls.flatMap { (_, _, event, min, max) ->
            listOf("$event:${min.toFloat()}", "$event:${max.toFloat()}")
        }
        eventually { playback.events.size >= expected.size }
        assertEquals(expected, playback.events.toList())
    }
    @Test fun fcastDefersPlaybackUntilRelayReceptionEnds() = withFcast { playback, socket ->
        val output = socket.getOutputStream()
        val load = FCastFrame(1, JSONObject()
            .put("url", "https://example.test/live.m3u8")
            .put("container", "application/vnd.apple.mpegurl")
            .toString())
        playback.relayReceiving = true
        load.writeTo(output)
        assertTrue(JSONObject(frame(socket, 9).body).getString("message").contains("Another screen"))
        assertTrue(playback.requests.isEmpty())
        assertNull(playback.mediaOwner)

        playback.relayReceiving = false
        load.writeTo(output)
        eventually { playback.events.contains("speed:1.0") }
        val request = playback.requests.single()
        assertEquals("application/vnd.apple.mpegurl", request.mime)
        assertEquals(0f, request.time, 0f)
        assertTrue(request.headers.isEmpty())
        assertEquals(Protocol.FCAST, playback.mediaOwner)
    }

    @Test fun fcastReportsPlaybackFailureAndKeepsTheClientConnected() = withFcast { playback, socket ->
        val output = socket.getOutputStream()
        playback.loadFailure = IllegalStateException("Fixture player refused the request")
        FCastFrame(1, JSONObject()
            .put("url", "https://example.test/movie.mp4")
            .put("container", "video/mp4")
            .toString()).writeTo(output)
        assertEquals("Fixture player refused the request", JSONObject(frame(socket, 9).body).getString("message"))
        assertTrue(playback.requests.isEmpty())
        assertNull(playback.mediaOwner)
        assertFalse(playback.mediaActive)

        FCastFrame(12).writeTo(output)
        frame(socket, 13)
    }

    @Test fun fcastReportsAnErrorWhenThePlayerProvidesNoMessage() = withFcast { playback, socket ->
        playback.loadFailure = IllegalStateException()
        FCastFrame(1, """{"url":"https://example.test/movie.mp4","container":"video/mp4"}""")
            .writeTo(socket.getOutputStream())

        assertEquals("Playback command failed", JSONObject(frame(socket, 9).body).getString("message"))
        assertTrue(playback.requests.isEmpty())
        assertNull(playback.mediaOwner)
        assertFalse(playback.mediaActive)
        FCastFrame(12).writeTo(socket.getOutputStream())
        frame(socket, 13)
    }

    @Test fun fcastKeepsCurrentPlaybackDuringTheLoadCooldownAndAcceptsTheRetry() = withFcast { playback, socket ->
        val output = socket.getOutputStream()
        val dash = FCastFrame(1, JSONObject()
            .put("url", "https://example.test/live.mpd")
            .put("container", "application/dash+xml")
            .toString())
        val hls = FCastFrame(1, JSONObject()
            .put("url", "https://example.test/replacement.m3u8")
            .put("container", "application/x-mpegURL")
            .toString())
        val mainWaiting = CountDownLatch(1)
        val releaseMain = CountDownLatch(1)
        val holdingMain = AtomicBoolean(false)
        Handler(Looper.getMainLooper()).post {
            holdingMain.set(true)
            mainWaiting.countDown()
            try {
                releaseMain.await(5, TimeUnit.SECONDS)
            } finally {
                holdingMain.set(false)
            }
        }
        try {
            assertTrue(mainWaiting.await(5, TimeUnit.SECONDS))
            dash.writeTo(output)
            hls.writeTo(output)
            FCastFrame(12).writeTo(output)
            // The socket worker posts both loads before it answers this ping.
            // The main thread can then process them together.
            frame(socket, 13)
            assertTrue("The load commands must be queued before main is released", holdingMain.get())
        } finally {
            releaseMain.countDown()
        }
        assertEquals("Wait before starting another item", JSONObject(frame(socket, 9).body).getString("message"))
        assertEquals("application/dash+xml", playback.requests.single().mime)
        assertTrue(playback.mediaActive)

        SystemClock.sleep(550)
        hls.writeTo(output)
        eventually { playback.requests.size == 2 }
        assertEquals("application/x-mpegURL", playback.requests.last().mime)
        assertEquals(Protocol.FCAST, playback.mediaOwner)
        assertTrue(playback.mediaActive)
    }

    @Test fun fcastRejectsControlsForAnotherProtocol() = withFcast { playback, socket ->
        playback.mediaOwner = Protocol.DLNA; playback.mediaActive = true
        FCastFrame(4).writeTo(socket.getOutputStream()); frame(socket, 9)
        assertFalse(playback.events.contains("stop:FCAST"))
    }

    @Test fun fcastClosingTheReceiverDropsAnAlreadyQueuedLoad() {
        val playback = Playback()
        FCastReceiver(context, playback, "Buzin close test", {}, requestedPort = 0).use { receiver ->
            receiver.start()
            Socket(ip, receiver.listeningPort).use { socket ->
                socket.soTimeout = 4000
                frame(socket, 11)
                whileMainIsGated {
                    val output = socket.getOutputStream()
                    FCastFrame(1, """{"url":"https://example.test/movie.mp4","container":"video/mp4"}""").writeTo(output)
                    FCastFrame(12).writeTo(output)
                    frame(socket, 13)
                    receiver.close()
                }
                assertTrue(playback.requests.isEmpty())
                assertNull(playback.mediaOwner)
            }
        }
    }

    @Test fun fcastPendingApprovalSurvivesInterruptedJoinWithoutAdmittingThePeer() {
        val approving = CountDownLatch(1)
        val release = CountDownLatch(1)
        val playback = Playback {
            approving.countDown()
            check(release.await(15, TimeUnit.SECONDS))
        }
        val diagnostics = CopyOnWriteArrayList<String>()
        FCastReceiver(context, playback, "Buzin interrupted approval", { diagnostics += it }, 0).use { receiver ->
            receiver.start()
            val port = receiver.listeningPort
            assertTrue(diagnostics.toString(), port > 0)
            Socket(ip, port).use { peer ->
                val worker = try {
                    assertTrue("No pending FCast authorization", approving.await(5, TimeUnit.SECONDS))
                    val clientWorker = FCastReceiver::class.java.getDeclaredField("clientThread")
                        .apply { isAccessible = true }.get(receiver) as Thread
                    // A dedicated closer prevents an interrupt from escaping into JUnit.
                    val close = FutureTask<Boolean> {
                        Thread.currentThread().interrupt()
                        receiver.close()
                        Thread.currentThread().isInterrupted
                    }
                    Thread(close, "interrupt-fcast-closer").start()
                    assertTrue("FCast swallowed the interrupt", close.get(5, TimeUnit.SECONDS))
                    assertTrue("Approval returned too early", clientWorker.isAlive)
                    assertEquals(0, receiver.listeningPort)
                    assertFalse(diagnostics.toString(), diagnostics.any { "shutdown timed out" in it })
                    peer.soTimeout = 5_000
                    val input = peer.getInputStream()
                    try { assertEquals("Unapproved peer received data", -1, input.read()) }
                    catch (_: SocketException) { /* TCP reset also ends the stream without a handshake. */ }
                    clientWorker
                } finally { release.countDown() }
                worker.join(5_000)
                assertFalse("Authorization kept a retired worker alive", worker.isAlive)
                assertEquals(listOf("authorize:FCast"), playback.events.toList())
                assertTrue(playback.requests.isEmpty())
            }
        }
    }

    @Test fun fcastShutdownClosesTheSocketDuringPendingApproval() {
        val approving = CountDownLatch(1)
        val release = CountDownLatch(1)
        val playback = Playback {
            approving.countDown()
            release.await(15, TimeUnit.SECONDS)
        }
        val diagnostics = CopyOnWriteArrayList<String>()
        FCastReceiver(context, playback, "Buzin approval shutdown test", { diagnostics += it }, requestedPort = 0).use { receiver ->
            receiver.start()
            try {
                Socket(ip, receiver.listeningPort).use { socket ->
                    socket.soTimeout = 5000
                    assertTrue("The client did not reach approval", approving.await(5, TimeUnit.SECONDS))
                    receiver.close()
                    assertEquals(0, receiver.listeningPort)
                    assertEquals(-1, socket.getInputStream().read())
                    assertTrue(diagnostics.toString(), diagnostics.any { it == "FCast worker shutdown timed out: buzin-fcast-client" })
                    assertTrue(playback.requests.isEmpty())
                }
            } finally {
                release.countDown()
            }
        }
    }

    @Test fun fcastReconnectsAfterMalformedFrame() {
        val playback = Playback()
        FCastReceiver(context, playback, "Buzin integration", {}, requestedPort = 0).use { receiver ->
            receiver.start()
            Socket(ip, receiver.listeningPort).use { socket ->
                socket.soTimeout = 5000; frame(socket, 11)
                socket.getOutputStream().write(byteArrayOf(-1,-1,-1,127))
                eventually { socket.getInputStream().read() == -1 }
            }
            Thread.sleep(100)
            Socket(ip, receiver.listeningPort).use { socket -> socket.soTimeout = 5000; frame(socket, 11); FCastFrame(12).writeTo(socket.getOutputStream()); frame(socket, 13) }
        }
    }
    @Test fun fcastReleasesItsPortBeforeAnotherReceiverStarts() {
        repeat(5) {
            val diagnostics = CopyOnWriteArrayList<String>()
            val first = FCastReceiver(context, Playback(), "Buzin close test", { diagnostics += it }, requestedPort = 0)
            first.start()
            val port = first.listeningPort
            assertTrue(diagnostics.toString(), port > 0)
            try {
                Socket(ip, port).use { socket ->
                    socket.soTimeout = 5000; frame(socket, 11)
                    first.close()
                    FCastReceiver(context, Playback(), "Buzin restart test", { diagnostics += it }, requestedPort = port).use { next ->
                        next.start()
                        assertEquals(diagnostics.toString(), port, next.listeningPort)
                        Socket(ip, port).use { fresh -> fresh.soTimeout = 5000; frame(fresh, 11) }
                    }
                }
            } finally { first.close() }
        }
    }
    private inner class DlnaControl(val port: Int, val receiver: DlnaReceiver) {
        fun openConnection(): Socket = Socket(ip, port).apply { soTimeout = 5_000 }

        fun request(method: String, path: String, headers: String = "", body: String = ""): String =
            openConnection().use { socket ->
                val request = "$method $path HTTP/1.1\r\nHost: $ip\r\nConnection: close\r\n" +
                    "Content-Length: ${body.toByteArray().size}\r\n$headers\r\n$body"
                socket.getOutputStream().write(request.toByteArray())
                socket.getInputStream().bufferedReader().readText()
            }

        private fun soap(path: String, name: String, action: String, args: Array<out Pair<String, String>>): String {
            val service = "urn:schemas-upnp-org:service:$name:1"
            val arguments = args.joinToString("") { (name, value) -> "<$name>${TextUtils.htmlEncode(value)}</$name>" }
            val body = """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">""" +
                """<s:Body><u:$action xmlns:u="$service"><InstanceID>0</InstanceID>$arguments</u:$action></s:Body></s:Envelope>"""
            return request("POST", path, "SOAPAction: \"$service#$action\"\r\n", body)
        }

        fun transport(action: String, vararg args: Pair<String, String>) = soap("/ctl/avt", "AVTransport", action, args)

        fun rendering(action: String, vararg args: Pair<String, String>) =
            soap("/ctl/rcs", "RenderingControl", action, arrayOf("Channel" to "Master", *args))

        fun accepted(action: String, vararg args: Pair<String, String>): String = transport(action, *args).also {
            assertTrue(it, it.startsWith("HTTP/1.1 200"))
        }

        fun media(location: String, metadata: String = "") =
            transport("SetAVTransportURI", "CurrentURI" to location, "CurrentURIMetaData" to metadata)

        fun state() = accepted("GetTransportInfo").substringAfter("<CurrentTransportState>")
            .substringBefore("</CurrentTransportState>")
    }

    private fun withDlna(test: (Playback, DlnaControl) -> Unit) {
        val log = CopyOnWriteArrayList<String>()
        val playback = Playback()
        DlnaReceiver(context, playback, "Buzin integration", { log += it }).use { receiver ->
            receiver.start()
            receiver.start()
            val line = log.filter { it.contains("receiver started on") }.singleOrNull() ?: error(log.toString())
            test(playback, DlnaControl(line.substringAfterLast(':').toInt(), receiver))
        }
    }

    @Test fun dlnaSsdpRepliesOnlyToSupportedSearchesFromTheLan() {
        val lan = InetAddress.getByName(ip)
        val loopback = InetAddress.getByName("127.0.0.1")
        val identity = SsdpIdentity("uuid:${UUID.randomUUID()}", "http://$ip:49152/desc.xml", "BuzinTest/1")
        val agent = SsdpAgent(identity)
        val supported = "urn:schemas-upnp-org:device:MediaRenderer:1"
        val unsupported = "urn:schemas-upnp-org:device:MediaServer:1"
        fun search(target: String) = "M-SEARCH * HTTP/1.1\r\nHOST: ${SsdpAgent.GROUP}:${SsdpAgent.PORT}\r\n" +
            "MAN: \"ssdp:discover\"\r\nST: $target\r\nMX: 0\r\n\r\n"
        fun DatagramSocket.sendRequest(request: String) {
            val bytes = request.toByteArray()
            send(DatagramPacket(bytes, bytes.size))
        }
        fun DatagramSocket.receiveReply(): String {
            val bytes = ByteArray(2048)
            val response = DatagramPacket(bytes, bytes.size)
            receive(response)
            return String(bytes, 0, response.length, Charsets.UTF_8)
        }
        try {
            agent.start()
            agent.start()
            DatagramSocket(0, lan).use { client ->
                client.connect(lan, SsdpAgent.PORT)
                client.soTimeout = 5000
                client.sendRequest("NOTIFY * HTTP/1.1\r\n\r\n")
                client.sendRequest(search(unsupported))
                client.sendRequest(search(supported))
                val reply = client.receiveReply()
                assertTrue(reply, reply.startsWith("HTTP/1.1 200 OK\r\n"))
                assertTrue(reply, "USN: ${identity.uuid}::$supported\r\n" in reply)
                assertTrue(reply, "LOCATION: ${identity.location}\r\n" in reply)
                client.soTimeout = 350
                assertThrows(SocketTimeoutException::class.java) { client.receiveReply() }
            }
            DatagramSocket(0, loopback).use { client ->
                client.connect(loopback, SsdpAgent.PORT)
                client.soTimeout = 350
                client.sendRequest(search(supported))
                assertThrows(SocketTimeoutException::class.java) { client.receiveReply() }
            }
        } finally {
            agent.stop()
            agent.stop()
        }
    }

    @Test fun dlnaSsdpAnnouncesStartupRefreshAndShutdown() {
        val lan = InetAddress.getByName(ip)
        val network = requireNotNull(NetworkInterface.getByInetAddress(lan))
        val group = InetSocketAddress(SsdpAgent.GROUP, SsdpAgent.PORT)
        val identity = SsdpIdentity("uuid:${UUID.randomUUID()}", "http://$ip:49152/desc.xml",
            "BuzinTest/1", maxAgeSeconds = 2)
        val agent = SsdpAgent(identity, network = network)
        agent.stop()
        DatagramSocket(null).use { occupied ->
            occupied.reuseAddress = false
            occupied.bind(InetSocketAddress(SsdpAgent.PORT))
            assertThrows(BindException::class.java) { agent.start() }
        }
        MulticastSocket(null).use { observer ->
            observer.reuseAddress = true
            observer.bind(InetSocketAddress(SsdpAgent.PORT))
            observer.joinGroup(group, network)
            fun awaitAnnouncements(subtype: String, expected: Int): List<String> {
                val matches = mutableListOf<String>()
                val deadline = SystemClock.elapsedRealtime() + 3000
                while (matches.size < expected) {
                    val remaining = deadline - SystemClock.elapsedRealtime()
                    assertTrue("Expected $expected $subtype announcements, received ${matches.size}", remaining > 0)
                    observer.soTimeout = remaining.toInt()
                    val packet = DatagramPacket(ByteArray(2048), 2048)
                    observer.receive(packet)
                    val message = String(packet.data, 0, packet.length, Charsets.UTF_8)
                    if ("USN: ${identity.uuid}::upnp:rootdevice\r\n" in message && "NTS: $subtype\r\n" in message) {
                        assertEquals("Discovery used a different interface from the advertised LOCATION", lan, packet.address)
                        matches += message
                    }
                }
                return matches
            }
            try {
                agent.start()
                agent.start()
                // Three startup announcements are followed by a periodic refresh at max-age/2.
                val alive = awaitAnnouncements("ssdp:alive", 4)
                assertTrue(alive.all { "LOCATION: ${identity.location}\r\n" in it && "CACHE-CONTROL: max-age=2\r\n" in it })
                agent.stop()
                assertTrue(awaitAnnouncements("ssdp:byebye", 1).single().startsWith("NOTIFY * HTTP/1.1\r\n"))
            } finally {
                agent.stop()
            }
        }
    }

    @Test fun dlnaSsdpCanRestartTheSameAgentWithoutReusingItsClosedSession() {
        val lan = InetAddress.getByName(ip)
        val network = requireNotNull(NetworkInterface.getByInetAddress(lan))
        val identity = SsdpIdentity("uuid:${UUID.randomUUID()}", "http://$ip:49152/desc.xml",
            "BuzinRestart/1", maxAgeSeconds = 1)
        val invalid = SsdpAgent(identity.copy(maxAgeSeconds = 0), network = network)
        assertThrows(IllegalArgumentException::class.java) { invalid.start() }
        invalid.stop()

        val agent = SsdpAgent(identity, network = network)
        val sessionField = SsdpAgent::class.java.getDeclaredField("session").apply { isAccessible = true }
        fun session() = requireNotNull(sessionField.get(agent))
        fun resource(owner: Any, name: String) =
            owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner)
        fun search() {
            DatagramSocket(0, lan).use { client ->
                client.connect(lan, SsdpAgent.PORT)
                client.soTimeout = 5000
                val request = ("M-SEARCH * HTTP/1.1\r\nHOST: ${SsdpAgent.GROUP}:${SsdpAgent.PORT}\r\n" +
                    "MAN: \"ssdp:discover\"\r\nST: ${identity.uuid}\r\nMX: 0\r\n\r\n").toByteArray()
                client.send(DatagramPacket(request, request.size))
                val packet = DatagramPacket(ByteArray(2048), 2048)
                client.receive(packet)
                val response = String(packet.data, 0, packet.length, Charsets.UTF_8)
                assertTrue(response, response.startsWith("HTTP/1.1 200 OK\r\n"))
                assertTrue(response, "USN: ${identity.uuid}\r\n" in response)
                assertTrue(response, "CACHE-CONTROL: max-age=1\r\n" in response)
            }
        }
        try {
            agent.start()
            repeat(3) {
                val old = session()
                val oldSocket = resource(old, "socket") as MulticastSocket
                val oldScheduler = resource(old, "scheduler") as ScheduledExecutorService
                val oldThread = resource(old, "listener") as Thread
                agent.start()
                assertSame("Repeated start replaced an active SSDP session", old, session())
                search()

                agent.stop()
                assertNull(sessionField.get(agent))
                assertTrue(oldSocket.isClosed)
                agent.stop()
                // Restart before waiting for the old listener to exit.
                agent.start()
                val replacement = session()
                assertNotSame(old, replacement)
                assertNotSame(oldScheduler, resource(replacement, "scheduler"))
                oldThread.join(5000)
                assertFalse("A retired listener survived the new start", oldThread.isAlive)
                assertTrue("A retired scheduler survived the new start", oldScheduler.awaitTermination(5, TimeUnit.SECONDS))
                search()
            }
        } finally {
            agent.stop()
        }
    }

    @Test fun dlnaSsdpReleasesItsSocketIfSchedulerAllocationOrInitialSchedulingFails() {
        val lan = InetAddress.getByName(ip)
        val network = requireNotNull(NetworkInterface.getByInetAddress(lan))
        val identity = SsdpIdentity("uuid:${UUID.randomUUID()}", "http://$ip:49152/desc.xml", "BuzinFault/1")
        val allocations = AtomicInteger()
        val rejected = Executors.newSingleThreadScheduledExecutor().apply { shutdownNow() }
        val agent = SsdpAgent(identity, network = network, newScheduler = {
            when (allocations.incrementAndGet()) {
                1 -> throw IllegalStateException("Scheduler allocation failed")
                2 -> rejected
                else -> Executors.newSingleThreadScheduledExecutor()
            }
        })
        val sessionField = SsdpAgent::class.java.getDeclaredField("session").apply { isAccessible = true }
        fun assertPortIsFree() {
            assertNull("A failed start kept an owned SSDP session", sessionField.get(agent))
            DatagramSocket(null).use { socket ->
                socket.reuseAddress = false
                socket.bind(InetSocketAddress(SsdpAgent.PORT))
                assertTrue(socket.isBound)
            }
        }
        try {
            val allocationFailure = assertThrows(IllegalStateException::class.java) { agent.start() }
            assertEquals("Scheduler allocation failed", allocationFailure.message)
            assertEquals(1, allocations.get())
            assertPortIsFree()
            assertThrows(RejectedExecutionException::class.java) { agent.start() }
            assertEquals(2, allocations.get())
            assertPortIsFree()
            agent.start()
            val active = requireNotNull(sessionField.get(agent)) {
                "The agent could not recover from scheduler failures"
            }
            assertEquals(3, allocations.get())
            fun resource(name: String) =
                active.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(active)
            val socket = resource("socket") as MulticastSocket
            val listener = resource("listener") as Thread
            val scheduler = resource("scheduler") as ScheduledExecutorService
            assertTrue(listener.isAlive)
            assertEquals(SsdpAgent.PORT, socket.localPort)

            // Prove that the recovered session actually receives and replies
            // on the protocol port, not just that its fields were assigned.
            DatagramSocket(0, lan).use { peer ->
                peer.connect(lan, SsdpAgent.PORT)
                peer.soTimeout = 5_000
                val request = ("M-SEARCH * HTTP/1.1\r\nHOST: ${SsdpAgent.GROUP}:${SsdpAgent.PORT}\r\n" +
                    "MAN: \"ssdp:discover\"\r\nST: ${identity.uuid}\r\nMX: 0\r\n\r\n").toByteArray()
                peer.send(DatagramPacket(request, request.size))
                val reply = DatagramPacket(ByteArray(2048), 2048)
                peer.receive(reply)
                val response = String(reply.data, 0, reply.length, Charsets.UTF_8)
                assertTrue(response, response.startsWith("HTTP/1.1 200 OK\r\n"))
                assertTrue(response, "USN: ${identity.uuid}\r\n" in response)
            }

            agent.stop()
            assertNull("Stopping the recovered receiver retained its session", sessionField.get(agent))
            assertTrue("Stopping the recovered receiver retained its socket", socket.isClosed)
            // Android may still hold the native datagram file description
            // until the blocked receive returns, despite Java close() having
            // completed. Join the actual retired listener before the strict
            // exclusive bind; neither a leaked thread nor a leaked fd passes.
            listener.join(5_000)
            assertFalse("The recovered SSDP listener did not retire", listener.isAlive)
            assertTrue("The recovered SSDP scheduler did not retire",
                scheduler.awaitTermination(5, TimeUnit.SECONDS))
            assertPortIsFree()
        } finally {
            agent.stop()
            rejected.shutdownNow()
        }
    }

    @Test fun dlnaControlFallsBackWhenItsPreferredPortIsOccupied() {
        val player = object : PlayerPort {
            override fun prepareAndPlay(uri: String) = Unit
            override fun play() = Unit
            override fun pause() = Unit
            override fun seekTo(ms: Long) = Unit
            override fun stop() = Unit
            override fun currentPositionMs() = 0L
            override fun currentDurationMs() = 0L
        }
        val events = SubscriptionRegistry()
        ServerSocket(0).use { occupied ->
            val server = ControlServer.startWithFallback(
                preferredPort = occupied.localPort,
                descriptionProvider = {
                    RendererDescription(
                        friendlyName = "Buzin fallback fixture",
                        uuid = "uuid:bdcd8700-e92c-42c2-a41e-2998b6c2112d",
                        manufacturer = "Buzin Solutions",
                        modelName = "BuzinCast",
                        baseUrl = "http://127.0.0.1",
                    )
                },
                router = SoapRouter(CastSession(player)),
                events = events,
                eventBody = { "" },
                serverToken = "BuzinCast-Test",
            )
            try {
                assertTrue(server.boundPort > 0)
                assertNotEquals(occupied.localPort, server.boundPort)
                val response = Socket("127.0.0.1", server.boundPort).use { client ->
                    client.soTimeout = 5_000
                    client.getOutputStream().write(
                        "GET /desc.xml HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n".toByteArray()
                    )
                    client.getInputStream().bufferedReader().readText()
                }
                assertTrue(response, response.startsWith("HTTP/1.1 200"))
                assertTrue(response, response.contains("<friendlyName>Buzin fallback fixture</friendlyName>"))
            } finally {
                server.stop()
                events.shutdown()
            }
        }
    }

    @Test fun dlnaHttpDescriptionAndScpdsUseRealListener() = withDlna { _, control ->
        val description = control.request("GET", "/desc.xml")
        assertTrue(description.startsWith("HTTP/1.1 200")); assertTrue(description.contains("Buzin integration"))
        val root = control.request("GET", "/?client=integration")
        assertTrue(root, root.startsWith("HTTP/1.1 200"))
        assertEquals(description.substringAfter("\r\n\r\n"), root.substringAfter("\r\n\r\n"))
        for (path in listOf("/scpd/avt.xml", "/scpd/rcs.xml", "/scpd/cmn.xml")) assertTrue(control.request("GET", path).startsWith("HTTP/1.1 200"))
        assertTrue(control.request("GET", "/missing").startsWith("HTTP/1.1 404"))
        val head = control.request("HEAD", "/desc.xml/?client=integration")
        assertEquals(description.substringBefore("\r\n\r\n"), head.substringBefore("\r\n\r\n"))
        assertTrue(head, head.endsWith("\r\n\r\n"))
        val unsupported = control.request("OPTIONS", "/ctl/avt")
        assertTrue(unsupported, unsupported.startsWith("HTTP/1.1 405"))
        val invalid = control.request("POST", "/ctl/avt", "SOAPAction: urn:schemas-upnp-org:service:AVTransport:1#GetTransportInfo\r\n", "<broken>")
        assertTrue(invalid, invalid.startsWith("HTTP/1.1 400"))
    }

    @Test fun dlnaClosesAbandonedRequestsAndServesTheNextClient() = withDlna { playback, control ->
        control.openConnection().use { socket ->
            socket.shutdownOutput()
            assertEquals("An empty connection should close without a response", -1, socket.getInputStream().read())
        }
        val incomplete = control.openConnection().use { socket ->
            socket.getOutputStream().write("GET".toByteArray(Charsets.US_ASCII))
            socket.shutdownOutput()
            socket.getInputStream().bufferedReader().readText()
        }
        assertTrue(incomplete, incomplete.startsWith("HTTP/1.1 400 Bad Request"))

        val description = control.request("GET", "/desc.xml")
        assertTrue(description, description.startsWith("HTTP/1.1 200") && description.contains("Buzin integration"))
        assertTrue("Abandoned requests should not ask for playback approval", playback.events.isEmpty())
        assertTrue(playback.requests.isEmpty())
    }

    @Test fun dlnaPublishesDescriptionsWhileRequiringApprovalForControlAndSubscriptions() = withDlna { playback, control ->
        playback.allowed = false
        val description = control.request("GET", "/desc.xml")
        val metadata = control.request("HEAD", "/scpd/avt.xml")
        assertTrue(description, description.startsWith("HTTP/1.1 200"))
        assertTrue(metadata, metadata.startsWith("HTTP/1.1 200"))
        assertTrue("Reading public descriptions requested approval", playback.events.isEmpty())

        val movie = "https://example.test/movie.mp4"
        val deniedLoad = control.media(movie)
        val deniedSubscription = control.request("SUBSCRIBE", "/evt/avt")
        assertTrue(deniedLoad, deniedLoad.startsWith("HTTP/1.1 403"))
        assertTrue(deniedSubscription, deniedSubscription.startsWith("HTTP/1.1 403"))
        assertEquals(listOf("authorize:DLNA", "authorize:DLNA"), playback.events.toList())
        assertTrue("Denied commands reached playback", playback.requests.isEmpty())
        assertNull(playback.mediaOwner)

        playback.allowed = true
        val missingCallback = control.request("SUBSCRIBE", "/evt/avt")
        assertTrue(missingCallback, missingCallback.startsWith("HTTP/1.1 412"))
        val acceptedLoad = control.media(movie)
        assertTrue(acceptedLoad, acceptedLoad.startsWith("HTTP/1.1 200"))
        eventually { playback.requests.size == 1 && playback.mediaOwner == Protocol.DLNA }
        assertEquals(movie, playback.requests.single().location)
    }

    @Test fun dlnaRoutesBodyOnlySoapAndRejectsControlMethodsOnDescriptionUrls() = withDlna { playback, control ->
        val service = "urn:schemas-upnp-org:service:AVTransport:1"
        val body = """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">""" +
            """<s:Body><u:GetTransportInfo xmlns:u="$service"><InstanceID>0</InstanceID>""" +
            """</u:GetTransportInfo></s:Body></s:Envelope>"""
        val accepted = control.request("POST", "/ctl/avt", body = body)
        assertTrue(accepted, accepted.startsWith("HTTP/1.1 200") && "GetTransportInfoResponse" in accepted)

        val mismatched = control.request("POST", "/ctl/avt", "SOAPAction: $service#Stop\r\n", body)
        assertTrue(mismatched, mismatched.startsWith("HTTP/1.1 400") && "<errorCode>402</errorCode>" in mismatched)
        for (method in listOf("POST", "SUBSCRIBE", "UNSUBSCRIBE")) {
            val response = control.request(method, "/desc.xml", body = if (method == "POST") body else "")
            assertTrue(response, response.startsWith("HTTP/1.1 405"))
        }
        assertTrue(playback.requests.isEmpty())
        assertFalse("A rejected request stopped playback", "stop:DLNA" in playback.events)
    }

    @Test fun dlnaTransportUsesPlayerStateAndDistinguishesLiveStreams() = withDlna { playback, control ->
        val movie = "http://example.test/movie.mp4"
        playback.playbackInfo = PlaybackInfo(positionMs = 12_000, durationMs = 90_000, buffering = true)
        assertTrue(control.media(movie).startsWith("HTTP/1.1 200"))
        eventually { playback.requests == listOf(MediaRequest(movie, Protocol.DLNA)) }
        assertEquals("TRANSITIONING", control.state())

        playback.playbackInfo = playback.playbackInfo.copy(buffering = false)
        eventually { control.state() == "PLAYING" }
        val position = control.accepted("GetPositionInfo")
        assertTrue(position, "<RelTime>0:00:12</RelTime>" in position)
        assertTrue(position, "<TrackDuration>0:01:30</TrackDuration>" in position)
        control.accepted("Seek", "Unit" to "REL_TIME", "Target" to "00:00:34")
        eventually { "seek:34.0" in playback.events }

        playback.playbackInfo = playback.playbackInfo.copy(playing = false)
        eventually { control.state() == "PAUSED_PLAYBACK" && "playing:false" in playback.events }
        val pauseCount = playback.events.count { it == "playing:false" }
        control.accepted("Pause")
        eventually { playback.events.count { it == "playing:false" } > pauseCount }
        playback.playbackInfo = playback.playbackInfo.copy(playing = true)
        eventually { control.state() == "PLAYING" && "playing:true" in playback.events }

        playback.playbackInfo = playback.playbackInfo.copy(durationMs = 0)
        val livePosition = control.accepted("GetPositionInfo")
        assertTrue(livePosition, "<TrackDuration>0:00:00</TrackDuration>" in livePosition)
        control.accepted("Seek", "Unit" to "REL_TIME", "Target" to "00:00:56")
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        assertEquals(listOf("seek:34.0"), playback.events.filter { it.startsWith("seek:") })

        control.accepted("Stop")
        eventually { control.state() == "STOPPED" && "stop:DLNA" in playback.events }
        control.accepted("Play", "Speed" to "1")
        eventually { control.state() == "PLAYING" && playback.requests.size == 2 }
        playback.mediaActive = false
        eventually { control.state() == "STOPPED" }
    }

    @Test fun dlnaRejectsUnplayableItemsAndReleasesOwnershipOnHandoff() = withDlna { playback, control ->
        val movie = "https://example.test/movie.mp4"
        for (location in listOf("ftp://example.test/movie.mp4", "http:/movie.mp4", "http://user@example.test/movie.mp4")) {
            val rejected = control.media(location)
            assertTrue(rejected, rejected.startsWith("HTTP/1.1 500") && "<errorCode>402</errorCode>" in rejected)
        }
        playback.activeConnections = 1
        val busy = control.media(movie)
        assertTrue(busy, busy.startsWith("HTTP/1.1 500") && "<errorCode>701</errorCode>" in busy)
        assertTrue(playback.requests.isEmpty())

        playback.activeConnections = 0
        playback.loadFailure = IllegalStateException("Fixture player refused the request")
        assertTrue(control.media(movie).startsWith("HTTP/1.1 200"))
        eventually { control.state() == "STOPPED" }
        assertTrue(playback.requests.isEmpty())

        playback.loadFailure = null
        assertTrue(control.media(movie).startsWith("HTTP/1.1 200"))
        eventually { control.state() == "PLAYING" }
        playback.mediaOwner = Protocol.FCAST
        eventually { control.state() == "STOPPED" }
        control.accepted("Stop")
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        assertEquals(Protocol.FCAST, playback.mediaOwner)
        assertTrue(playback.mediaActive)
        assertFalse("stop:DLNA" in playback.events)

        assertTrue(control.media(movie).startsWith("HTTP/1.1 200"))
        eventually { control.state() == "PLAYING" }
        playback.activeConnections = 1
        eventually { control.state() == "STOPPED" }
        assertFalse("stop:DLNA" in playback.events)
    }

    @Test fun dlnaRoutesPhotosBySuffixOrMetadataAndExpiresUnopenedViewer() = withDlna { playback, control ->
        val cases = listOf("photo.jpg" to "", "photo.JPEG" to "", "photo.png" to "", "jpeg" to "image/jpeg", "png" to "image/png")
        for ((path, metadata) in cases) {
            val location = "http://example.test/$path"
            assertTrue(control.media(location, metadata).startsWith("HTTP/1.1 200"))
            eventually { control.state() == "PLAYING" && "photo:$location" in playback.events }
            if (path != "png") control.accepted("Stop")
            eventually { control.state() == "STOPPED" }
        }
        assertTrue(playback.requests.isEmpty())
    }
    @Test fun dlnaRenderingControlSetsMediaVolumeAndNotifiesSubscribers() {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val stream = AudioManager.STREAM_MUSIC
        val original = audio.getStreamVolume(stream)
        val max = audio.getStreamMaxVolume(stream)
        assertTrue("Expected adjustable emulator media volume", max > 2 && !audio.isVolumeFixed)
        try {
            withDlna { playback, control ->
                ServerSocket(0).use { callback ->
                    callback.soTimeout = 5000
                    val response = control.request("SUBSCRIBE", "/evt/rcs",
                        "CALLBACK: <http://$ip:${callback.localPort}/volume>\r\nNT: upnp:event\r\n")
                    assertTrue(response, response.startsWith("HTTP/1.1 200"))
                    val sid = response.lineSequence().first { it.startsWith("SID:", ignoreCase = true) }.substringAfter(':').trim()
                    fun expectNotification(seq: Int, percent: Int) {
                        val body = receiveDlnaEvent(callback, "/volume", sid, seq)
                        assertTrue(body, "<LastChange>" in body)
                        assertTrue(body, TextUtils.htmlEncode("""<Volume channel="Master" val="$percent"/>""") in body)
                    }
                    expectNotification(0, original * 100 / max)
                    val renewalHeaders = "SID: $sid\r\nTIMEOUT: Second-120\r\n"
                    val renewed = control.request("POST", "/evt/rcs", renewalHeaders)
                    assertTrue(renewed, renewed.startsWith("HTTP/1.1 200"))
                    assertTrue(renewed, renewed.lineSequence().any { it.equals("SID: $sid", ignoreCase = true) })
                    assertTrue(renewed, renewed.lineSequence().any { it.equals("TIMEOUT: Second-120", ignoreCase = true) })

                    playback.allowed = false
                    val denied = control.rendering("SetVolume", "DesiredVolume" to "0")
                    assertTrue(denied, denied.startsWith("HTTP/1.1 403"))
                    assertEquals(original, audio.getStreamVolume(stream))
                    playback.allowed = true

                    val intermediate = if (original < max / 2) 63 else 37
                    for ((index, requested) in listOf(intermediate, 130).withIndex()) {
                        val percent = requested.coerceAtMost(100)
                        val set = control.rendering("SetVolume", "DesiredVolume" to requested.toString())
                        assertTrue(set, set.startsWith("HTTP/1.1 200"))
                        expectNotification(index + 1, percent)
                        val get = control.rendering("GetVolume")
                        assertTrue(get, get.startsWith("HTTP/1.1 200") && "<CurrentVolume>$percent</CurrentVolume>" in get)
                        eventually { audio.getStreamVolume(stream) == (percent * max / 100f).toInt() }
                    }
                    val removed = control.request("UNSUBSCRIBE", "/evt/rcs", "SID: $sid\r\n")
                    assertTrue(removed, removed.startsWith("HTTP/1.1 200"))
                    val expired = control.request("SUBSCRIBE", "/evt/rcs", renewalHeaders)
                    assertTrue(expired, expired.startsWith("HTTP/1.1 412"))
                }
            }
        } finally {
            audio.setStreamVolume(stream, original, 0)
            eventually { audio.getStreamVolume(stream) == original }
        }
    }

    private fun whileMainIsGated(block: () -> Unit) {
        val blocked = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val resumedInTime = AtomicBoolean(false)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        check(Handler(Looper.getMainLooper()).post {
            blocked.countDown()
            resumedInTime.set(resume.await(4, TimeUnit.SECONDS))
        })
        try {
            assertTrue("Main looper did not reach the fixture gate", blocked.await(4, TimeUnit.SECONDS))
            block()
        } finally {
            resume.countDown()
            instrumentation.waitForIdleSync()
        }
        assertTrue("The action did not complete while the main looper was gated", resumedInTime.get())
    }

    @Test fun dlnaPendingLoadChecksAirPlayOwnershipAgainOnMainThread() = withDlna { playback, control ->
        whileMainIsGated {
            val response = control.media("http://example.test/queued.mp4")
            assertTrue(response, response.startsWith("HTTP/1.1 200"))
            playback.activeConnections = 1
            playback.mediaOwner = Protocol.AIRPLAY
            playback.mediaActive = true
        }
        eventually { control.state() == "STOPPED" }
        assertTrue(playback.requests.isEmpty())
        assertEquals(Protocol.AIRPLAY, playback.mediaOwner)
        assertTrue(playback.mediaActive)
    }

    @Test fun dlnaQueuedTransportCommandsCannotControlAReplacementPlayer() = withDlna { playback, control ->
        playback.playbackInfo = PlaybackInfo(durationMs = 60_000)
        val movie = "http://example.test/owned.mp4"
        assertTrue(control.media(movie).startsWith("HTTP/1.1 200"))
        eventually { control.state() == "PLAYING" }
        whileMainIsGated {
            control.accepted("Seek", "Unit" to "REL_TIME", "Target" to "0:00:20")
            control.accepted("Pause")
            assertEquals("PAUSED_PLAYBACK", control.state())
            control.accepted("Play", "Speed" to "1")
            assertEquals("PLAYING", control.state())
            control.accepted("Stop")
            assertEquals("STOPPED", control.state())
            playback.mediaOwner = Protocol.FCAST
        }
        assertEquals(listOf(MediaRequest(movie, Protocol.DLNA)), playback.requests)
        assertTrue(playback.events.toString(), playback.events.all { it == "authorize:DLNA" })
        assertEquals(Protocol.FCAST, playback.mediaOwner)
        assertTrue(playback.mediaActive)
    }

    @Test fun dlnaCloseDiscardsAcceptedButUndeliveredLoadAndVolume() {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val stream = AudioManager.STREAM_MUSIC
        val original = audio.getStreamVolume(stream)
        assertTrue("Expected adjustable emulator media volume", audio.getStreamMaxVolume(stream) > 0 && !audio.isVolumeFixed)
        val target = if (original == 0) 100 else 0
        try {
            withDlna { playback, control ->
                Socket().use { probe ->
                    // Reserve a distinct source port while the listener owns its
                    // port. Otherwise a loopback probe may connect to itself.
                    val address = ip
                    probe.bind(InetSocketAddress(address, 0))
                    assertNotEquals(control.port, probe.localPort)
                    whileMainIsGated {
                        assertTrue(control.media("http://example.test/after-close.mp4").startsWith("HTTP/1.1 200"))
                        assertTrue(control.rendering("SetVolume", "DesiredVolume" to target.toString()).startsWith("HTTP/1.1 200"))
                        control.receiver.close()
                        control.receiver.start()
                    }
                    assertTrue(playback.requests.isEmpty())
                    assertEquals(original, audio.getStreamVolume(stream))
                    assertThrows(ConnectException::class.java) {
                        probe.connect(InetSocketAddress(address, control.port), 5_000)
                    }
                }
            }
        } finally {
            audio.setStreamVolume(stream, original, 0)
            eventually { audio.getStreamVolume(stream) == original }
        }
    }

    private fun receiveDlnaEvent(
        server: ServerSocket, path: String, sid: String, seq: Int, status: String? = "200 OK",
        resetConnection: Boolean = false,
        beforeReply: () -> Unit = {},
    ): String =
        server.accept().use { socket ->
            socket.soTimeout = 5000
            val input = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            assertEquals("NOTIFY $path HTTP/1.1", input.readLine())
            val headers = generateSequence { input.readLine()?.takeIf(String::isNotEmpty) }.toList()
            assertTrue("SID: $sid" in headers)
            assertTrue("SEQ: $seq" in headers)
            val size = headers.first { it.startsWith("CONTENT-LENGTH:") }.substringAfter(':').trim().toInt()
            val body = buildString { repeat(size) { append(input.read().also { assertTrue(it >= 0) }.toChar()) } }
            beforeReply()
            if (resetConnection) {
                socket.setSoLinger(true, 0)
            } else if (status != null) {
                socket.getOutputStream().write(("HTTP/1.1 $status\r\nContent-Length: 0\r\n\r\n").toByteArray())
            }
            body
        }

    @Test fun dlnaSubscriptionNotifiesFallbackCallbackAndSupportsRenewalAndRemoval() {
        val log = CopyOnWriteArrayList<String>()
        DlnaReceiver(context, Playback(), "Buzin integration", { log += it }).use { receiver ->
            receiver.start()
            val port = log.first { it.contains("receiver started on") }.substringAfterLast(':').toInt()
            fun eventRequest(method: String, vararg headers: String): String = Socket(ip, port).use { socket ->
                socket.soTimeout = 5000
                val head = listOf("$method /evt/avt HTTP/1.1", "Host: $ip", "Connection: close") + headers
                socket.getOutputStream().write((head.joinToString("\r\n") + "\r\n\r\n").toByteArray())
                socket.getInputStream().bufferedReader().readText()
            }
            assertTrue(eventRequest("SUBSCRIBE").startsWith("HTTP/1.1 412"))
            assertTrue(eventRequest("SUBSCRIBE", "CALLBACK: <http://127.0.0.1/foreign>").startsWith("HTTP/1.1 412"))
            ServerSocket(0).use { callback ->
                callback.soTimeout = 5000
                val base = "http://$ip:${callback.localPort}"
                val response = eventRequest("SUBSCRIBE",
                    "CALLBACK: <$base/reset> <$base/eof> <$base/fail> <$base/notify?source=test>",
                    "NT: upnp:event", "TIMEOUT: SECOND-120")
                assertTrue(response, response.startsWith("HTTP/1.1 200"))
                assertTrue(response, response.contains("TIMEOUT: Second-120", ignoreCase = true))
                val sid = response.lineSequence().first { it.startsWith("SID:", ignoreCase = true) }.substringAfter(':').trim()

                assertTrue("LastChange" in receiveDlnaEvent(callback, "/reset", sid, 0, resetConnection = true))
                assertTrue("LastChange" in receiveDlnaEvent(callback, "/eof", sid, 0, status = null))
                assertTrue("LastChange" in receiveDlnaEvent(callback, "/fail", sid, 0, "500 Diagnostic 200"))
                assertTrue("LastChange" in receiveDlnaEvent(callback, "/notify?source=test", sid, 0))
                val missingSid = eventRequest("UNSUBSCRIBE")
                assertTrue(missingSid, missingSid.startsWith("HTTP/1.1 412"))
                val renewed = eventRequest("SUBSCRIBE", "SID: $sid", "TIMEOUT: Second-10")
                assertTrue(renewed.startsWith("HTTP/1.1 200"))
                assertTrue(renewed.contains("TIMEOUT: Second-60", ignoreCase = true))
                val legacyRenewal = eventRequest("POST", "SID: $sid", "TIMEOUT: Second-120")
                assertTrue(legacyRenewal, legacyRenewal.startsWith("HTTP/1.1 200"))
                assertTrue(legacyRenewal, legacyRenewal.contains("SID: $sid", ignoreCase = true))
                assertTrue(legacyRenewal, legacyRenewal.contains("TIMEOUT: Second-120", ignoreCase = true))
                val timeoutCases = listOf(
                    null to 1_800,
                    "Minutes-5" to 1_800,
                    "Second-Infinite" to 1_800,
                    "Second-2147483648" to 1_800,
                    "Second-86400" to 86_400,
                    "Second-86401" to 86_400,
                )
                for ((header, expected) in timeoutCases) {
                    val headers = listOfNotNull("SID: $sid", header?.let { "TIMEOUT: $it" })
                    val renewal = eventRequest("SUBSCRIBE", *headers.toTypedArray())
                    assertTrue("Timeout $header: $renewal", renewal.startsWith("HTTP/1.1 200"))
                    assertTrue("Timeout $header: $renewal", renewal.contains("TIMEOUT: Second-$expected", ignoreCase = true))
                }
                assertTrue(eventRequest("UNSUBSCRIBE", "SID: $sid").startsWith("HTTP/1.1 200"))
                assertTrue(eventRequest("SUBSCRIBE", "SID: $sid").startsWith("HTTP/1.1 412"))
                assertTrue(eventRequest("UNSUBSCRIBE", "SID: $sid").startsWith("HTTP/1.1 412"))
            }
        }
    }

    @Test fun dlnaCallbackSuccessResetsFailuresBeforeTheSubscriberIsRemoved() {
        val registry = SubscriptionRegistry()
        try {
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { callback ->
                callback.soTimeout = 5000
                val sid = registry.subscribe("avt", listOf("http://127.0.0.1:${callback.localPort}"), 120)
                fun deliver(index: Int, sequence: Int, status: String) {
                    val body = "<event>$index</event>"
                    registry.publish("avt", body)
                    assertEquals(body, receiveDlnaEvent(callback, "/", sid, sequence, status))
                }

                val failed = "503 Service Unavailable"
                deliver(1, 0, failed)
                deliver(2, 0, failed)
                deliver(3, 0, "200 OK")

                deliver(4, 1, failed)
                deliver(5, 1, failed)
                assertTrue("A successful delivery should reset the consecutive failures", registry.renew(sid, 120))
                deliver(6, 1, failed)
                eventually { !registry.renew(sid, 120) }
            }
        } finally {
            registry.shutdown()
        }
    }

    @Test fun dlnaFallsBackAfterUnusableCallbackAddresses() {
        val loopback = InetAddress.getByName("127.0.0.1")
        val registry = SubscriptionRegistry()
        try {
            ServerSocket(0, 1, loopback).use { callback ->
                callback.soTimeout = 5000
                val callbacks = listOf(
                    "http:/missing-host",
                    "http://127.89.0.1/default-port",
                    "http://127.0.0.1:${callback.localPort}/fallback",
                )
                val sid = registry.subscribe("avt", callbacks, 120)
                val event = "<event>ready</event>"
                registry.publishInitial(sid, event)
                assertEquals(event, receiveDlnaEvent(callback, "/fallback", sid, 0))
            }
        } finally {
            registry.shutdown()
        }
    }

    @Test fun dlnaSkipsExpiredAndRemovedSubscriptions() {
        val registry = SubscriptionRegistry()
        try {
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { callback ->
                callback.soTimeout = 5000
                val base = "http://127.0.0.1:${callback.localPort}"
                val active = registry.subscribe("avt", listOf("$base/active"), 120)
                val removed = registry.subscribe("avt", listOf("$base/removed"), 120)
                val expired = registry.subscribe("avt", listOf("$base/expired"), 0)
                assertFalse("An expired subscription cannot be renewed", registry.renew(expired, 120))

                registry.publishInitial(active, "<event>first</event>")
                val first = receiveDlnaEvent(callback, "/active", active, 0) {
                    // The worker queues both callbacks while it waits for this response.
                    registry.publishInitial(removed, "<event>discard</event>")
                    assertTrue(registry.unsubscribe(removed))
                    registry.publishInitial(active, "<event>next</event>")
                }
                assertEquals("<event>first</event>", first)
                assertEquals("<event>next</event>", receiveDlnaEvent(callback, "/active", active, 1))
            }
        } finally {
            registry.shutdown()
        }
    }

    @Test fun dlnaIgnoresNotificationsRacingRegistryShutdown() {
        val registry = SubscriptionRegistry()
        try {
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { callback ->
                callback.soTimeout = 250
                val url = listOf("http://127.0.0.1:${callback.localPort}/notify")
                val existing = registry.subscribe("avt", url, 120)

                registry.shutdown()
                assertFalse(registry.renew(existing, 120))
                registry.publishInitial(existing, "<event>removed</event>")

                val late = registry.subscribe("avt", url, 120)
                registry.publishInitial(late, "<event>initial</event>")
                registry.publish("rcs", "<event>unsubscribed-service</event>")
                registry.publish("avt", "<event>update</event>")
                assertThrows(SocketTimeoutException::class.java) { callback.accept().close() }
            }
        } finally {
            registry.shutdown()
        }
    }

    private fun castTestSocket(address: String, port: Int): SSLSocket {
        // Test-only trust manager for this receiver's self-signed test identity.
        val trust = object : X509TrustManager {
            override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        }
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
        return tls.socketFactory.createSocket(address, port) as SSLSocket
    }

    private fun withCastV2(
        log: CopyOnWriteArrayList<String> = CopyOnWriteArrayList(),
        test: (Playback, SSLSocket) -> Unit,
    ) {
        val playback = Playback()
        CastV2Receiver(context, playback, "Buzin integration", { log += it }).use { receiver ->
            receiver.start()
            val port = receiver.listeningPort
            assertTrue(log.toString(), port > 0)
            receiver.start()
            assertEquals("Starting an active Cast receiver must not replace its listener", port, receiver.listeningPort)
            castTestSocket(ip, port).use { socket ->
                socket.soTimeout = 5000
                socket.startHandshake()
                test(playback, socket)
            }
        }
    }

    private fun castExchange(socket: SSLSocket, namespace: String, body: String, destination: String = "receiver-0"): JSONObject {
        val wireNamespace = "urn:x-cast:com.google.cast.$namespace"
        val request = JSONObject(body).optInt("requestId", -1)
        CastEnvelope("sender-test", destination, wireNamespace, body).writeTo(socket.outputStream)
        repeat(8) {
            val frame = requireNotNull(CastEnvelope.readFrom(socket.inputStream))
            val reply = JSONObject(requireNotNull(frame.text))
            if (frame.namespace == wireNamespace && reply.optInt("requestId", -1) == request) return reply
        }
        error("Cast V2 reply not received for $namespace request $request")
    }

    @Test fun castV2KeyManagerExposesOnlyItsActualRsaServerIdentity() {
        CastV2Receiver(context, Playback(), "Buzin Cast key manager", {}).use { receiver ->
            val keys = receiver.tlsKeyManager()
            val alias = requireNotNull(keys.chooseServerAlias("RSA", null, null))
            assertArrayEquals(arrayOf(alias), keys.getServerAliases("RSA", null))
            assertNull(keys.getServerAliases("EC", null))
            assertNull(keys.getServerAliases(null, null))
            assertNull(keys.chooseServerAlias("EC", null, null))
            assertNull(keys.chooseServerAlias(null, null, null))
            assertNull(keys.getClientAliases("RSA", null))
            assertNull(keys.chooseClientAlias(arrayOf("RSA"), null, null))
            val chain = requireNotNull(keys.getCertificateChain(alias))
            val certificate = chain.single()
            assertEquals("RSA", certificate.publicKey.algorithm)
            assertEquals("RSA", requireNotNull(keys.getPrivateKey(alias)).algorithm)
            certificate.checkValidity()
            assertNotSame(chain, keys.getCertificateChain(alias))
            for (unknown in listOf(null, "", "unrelated-$alias")) {
                assertNull(keys.getPrivateKey(unknown))
                assertNull(keys.getCertificateChain(unknown))
            }
            val reused = receiver.tlsKeyManager()
            assertEquals(alias, reused.chooseServerAlias("RSA", null, null))
            assertArrayEquals(certificate.encoded, requireNotNull(reused.getCertificateChain(alias)).single().encoded)
        }
    }

    @Test fun castV2MalformedRequestIdsDoNotDisconnectOrStopTheActiveSession() = withCastV2 { playback, socket ->
        val launch = castExchange(socket, "receiver", """{"type":"LAUNCH","requestId":1,"appId":"CC1AD845"}""")
        val app = launch.getJSONObject("status").getJSONArray("applications").getJSONObject(0)
        val transport = app.getString("transportId")
        val session = app.getString("sessionId")
        val loaded = castExchange(socket, "media",
            """{"type":"LOAD","requestId":2,"media":{"contentId":"https://example.test/clip.mp4","contentType":"video/mp4"}}""", transport)
        val mediaSession = loaded.getJSONArray("status").getJSONObject(0).getInt("mediaSessionId")
        val events = playback.events.toList()

        val namespace = "urn:x-cast:com.google.cast.receiver"
        for (invalid in listOf(JSONObject.NULL, -1, 2_147_483_648L, 0.5, "NaN", "1", true)) {
            val stop = JSONObject().put("type", "STOP").put("sessionId", session).put("requestId", invalid)
            CastEnvelope("sender-test", "receiver-0", namespace, stop.toString()).writeTo(socket.outputStream)
            var error: JSONObject? = null
            repeat(8) {
                if (error == null) {
                    val frame = requireNotNull(CastEnvelope.readFrom(socket.inputStream))
                    if (frame.namespace == namespace) {
                        assertEquals("sender-test", frame.destination)
                        assertEquals("receiver-0", frame.source)
                        error = JSONObject(requireNotNull(frame.text))
                    }
                }
            }
            val rejection = requireNotNull(error) { "No rejection for requestId=$invalid" }
            assertEquals("INVALID_REQUEST", rejection.getString("type"))
            assertFalse("Invalid ID must not be echoed: $invalid", rejection.has("requestId"))
            assertEquals(events, playback.events.toList())
            assertTrue(playback.mediaActive)
        }

        val current = castExchange(socket, "media",
            """{"type":"GET_STATUS","requestId":2147483647}""", transport)
        assertEquals(Int.MAX_VALUE, current.getInt("requestId"))
        assertEquals(mediaSession, current.getJSONArray("status").getJSONObject(0).getInt("mediaSessionId"))
        assertEquals("PONG", castExchange(socket, "tp.heartbeat", """{"type":"PING"}""").getString("type"))
        assertEquals(1, playback.requests.size)
    }

    @Test fun castV2FailedReplacementKeepsLastAcceptedSessionAndRecovers() = withCastV2 { playback, socket ->
        val launch = castExchange(socket, "receiver", """{"type":"LAUNCH","requestId":1,"appId":"CC1AD845"}""")
        val transport = launch.getJSONObject("status").getJSONArray("applications").getJSONObject(0).getString("transportId")
        fun load(id: Int, url: String) = castExchange(socket, "media", JSONObject()
            .put("type", "LOAD").put("requestId", id)
            .put("media", JSONObject().put("contentId", url).put("contentType", "video/mp4")).toString(), transport)
        val originalUrl = "https://example.test/first.mp4"
        val nextUrl = "https://example.test/next.mp4"
        val original = load(2, originalUrl).getJSONArray("status").getJSONObject(0)
        val originalId = original.getInt("mediaSessionId")
        val events = playback.events.toList()
        SystemClock.sleep(600)
        playback.loadFailure = IllegalStateException("Fixture rejected the player replacement")
        val rejected = load(3, nextUrl)
        assertEquals("INVALID_REQUEST", rejected.getString("type"))
        assertEquals(3, rejected.getInt("requestId"))
        assertEquals(events, playback.events.toList())
        assertEquals(listOf(originalUrl), playback.requests.map { it.location })
        val status = castExchange(socket, "media", """{"type":"GET_STATUS","requestId":4}""", transport)
            .getJSONArray("status").getJSONObject(0)
        assertEquals(originalId, status.getInt("mediaSessionId"))
        assertEquals(originalUrl, status.getJSONObject("media").getString("contentId"))
        assertTrue(playback.mediaActive)

        playback.loadFailure = null
        SystemClock.sleep(600)
        val accepted = load(5, nextUrl).getJSONArray("status").getJSONObject(0)
        assertEquals(originalId + 1, accepted.getInt("mediaSessionId"))
        assertEquals(nextUrl, accepted.getJSONObject("media").getString("contentId"))
        assertEquals(listOf(originalUrl, nextUrl), playback.requests.map { it.location })
        assertEquals(events + "gain:1.0", playback.events.toList())
    }

    @Test fun castV2TlsRejectsBusyAndInvalidLoadsThenRecoversOnTheSameTransport() = withCastV2 { playback, socket ->
        val launch = castExchange(socket, "receiver", """{"type":"LAUNCH","requestId":1,"appId":"CC1AD845"}""")
        val transport = launch.getJSONObject("status").getJSONArray("applications").getJSONObject(0).getString("transportId")
        val url = "http://example.test/audio.mp3"
        var requestId = 1
        fun exchange(type: String, destination: String = transport, configure: JSONObject.() -> Unit = {}): JSONObject {
            val id = ++requestId
            val body = JSONObject().put("type", type).put("requestId", id).apply(configure)
            return castExchange(socket, "media", body.toString(), destination).also {
                assertEquals(id, it.getInt("requestId"))
            }
        }
        fun media() = JSONObject().put("contentId", "opaque-sender-id").put("contentUrl", url)
            .put("contentType", "audio/mpeg").put("streamType", "LIVE")
        fun load(item: JSONObject = media(), destination: String = transport) =
            exchange("LOAD", destination) {
                put("media", item)
                put("currentTime", 12.5)
                put("autoplay", false)
            }
        val initialEvents = playback.events.toList()
        fun reject(reply: JSONObject) {
            assertEquals("INVALID_REQUEST", reply.getString("type"))
            assertEquals("Unsupported command or invalid media", reply.getString("reason"))
            assertEquals(initialEvents, playback.events.toList())
            assertTrue("A rejected Cast LOAD reached the playback port", playback.requests.isEmpty())
        }

        playback.activeConnections = 1
        playback.mediaOwner = Protocol.AIRPLAY
        playback.mediaActive = true
        reject(load())
        assertEquals(Protocol.AIRPLAY, playback.mediaOwner)
        assertTrue(playback.mediaActive)
        assertEquals(0, exchange("GET_STATUS").getJSONArray("status").length())

        playback.activeConnections = 0
        playback.relayReceiving = true
        playback.mediaOwner = Protocol.RELAY
        reject(load())
        assertEquals(Protocol.RELAY, playback.mediaOwner)
        assertTrue(playback.mediaActive)

        playback.relayReceiving = false
        playback.mediaOwner = null
        playback.mediaActive = false
        reject(load(destination = "receiver-0"))
        // An invalid preferred contentUrl must not fall back to a valid
        // contentId; malformed URLs/DRM are rejected before touching playback.
        for (invalid in listOf("file:///audio.mp3", "https:///audio.mp3",
            "https://user:secret@example.test/audio.mp3", "https://example.test/" + "x".repeat(8192))) {
            reject(load(media().put("contentId", url).put("contentUrl", invalid)))
        }
        reject(load(media().put("drm", JSONObject())))
        reject(load(media().put("contentType", "text/html")))
        assertEquals(0, exchange("GET_STATUS").getJSONArray("status").length())

        // The identical valid command must now succeed without reconnecting,
        // and its public status must describe the chosen URL, not opaque ID.
        playback.playbackInfo = PlaybackInfo(positionMs = 12_500, durationMs = 60_000, playing = false)
        val accepted = load().getJSONArray("status").getJSONObject(0)
        val session = accepted.getInt("mediaSessionId")
        assertEquals(1, session)
        assertEquals("PAUSED", accepted.getString("playerState"))
        assertEquals(12.5, accepted.getDouble("currentTime"), 0.001)
        val description = accepted.getJSONObject("media")
        assertEquals(url, description.getString("contentId"))
        assertEquals("audio/mpeg", description.getString("contentType"))
        assertEquals("LIVE", description.getString("streamType"))
        assertEquals(60.0, description.getDouble("duration"), 0.001)
        assertEquals(listOf(MediaRequest(url, Protocol.CAST_V2, 12.5f, "audio/mpeg")), playback.requests.toList())
        assertEquals(initialEvents + listOf("gain:1.0", "playing:false"), playback.events.toList())

        val acceptedEvents = playback.events.toList()
        val wrongSession = exchange("STOP") { put("mediaSessionId", session + 1) }
        assertEquals("INVALID_REQUEST", wrongSession.getString("type"))
        assertEquals(acceptedEvents, playback.events.toList())
        assertTrue(playback.mediaActive)
        assertEquals(session, exchange("GET_STATUS").getJSONArray("status").getJSONObject(0).getInt("mediaSessionId"))
        exchange("SEEK") {
            put("mediaSessionId", session)
            put("currentTime", 24.0)
            put("resumeState", "PLAYBACK_START")
        }
        assertEquals(acceptedEvents + listOf("seek:24.0", "playing:true"), playback.events.toList())
        val stopped = exchange("STOP") { put("mediaSessionId", session) }.getJSONArray("status").getJSONObject(0)
        assertEquals(session, stopped.getInt("mediaSessionId"))
        assertEquals("IDLE", stopped.getString("playerState"))
        assertEquals(0, stopped.getInt("supportedMediaCommands"))
        assertFalse(playback.mediaActive)
        assertEquals(1, playback.requests.size)
        assertEquals("stop:CAST_V2", playback.events.last())
        assertEquals("PONG", castExchange(socket, "tp.heartbeat", """{"type":"PING"}""").getString("type"))
    }

    @Test fun castV2DeclinesAnUnapprovedSocketBeforeItsHandshake() {
        val playback = Playback().apply { allowed = false }
        CastV2Receiver(context, playback, "Buzin denied Cast approval test", {}).use { receiver ->
            receiver.start()
            assertTrue(receiver.listeningPort > 0)
            Socket(ip, receiver.listeningPort).use { socket ->
                socket.soTimeout = 5_000
                assertEquals(-1, socket.getInputStream().read())
            }
            assertEquals(listOf("authorize:Cast V2"), playback.events.toList())
            assertTrue(playback.requests.isEmpty())
        }
    }

    @Test fun castV2RejectsACompetingClientAndAcceptsANewClientAfterDisconnect() {
        val playback = Playback()
        val diagnostics = CopyOnWriteArrayList<String>()
        val previousThreads = Thread.getAllStackTraces().keys
        CastV2Receiver(context, playback, "Buzin competing Cast clients", { diagnostics += it }).use { receiver ->
            val address = ip
            receiver.start()
            val port = receiver.listeningPort
            assertTrue(diagnostics.toString(), port > 0)

            lateinit var worker: Thread
            castTestSocket(address, port).use { active ->
                active.soTimeout = 5_000
                active.startHandshake()
                assertEquals("PONG", castExchange(active, "tp.heartbeat", """{"type":"PING"}""").getString("type"))
                worker = Thread.getAllStackTraces().keys.single {
                    it.name == "buzin-castv2-client" && it !in previousThreads
                }
                // Exceed the separate admission rate limit. The other socket
                // must be rejected because the first client still owns the receiver.
                SystemClock.sleep(600)
                Socket(address, port).use { competing ->
                    competing.soTimeout = 5_000
                    assertEquals("A competing client reached TLS", -1, competing.getInputStream().read())
                }
                assertEquals("PONG", castExchange(active, "tp.heartbeat", """{"type":"PING"}""").getString("type"))
                assertEquals(listOf("authorize:Cast V2"), playback.events.toList())
            }
            worker.join(5_000)
            assertFalse("The disconnected client's worker did not release its slot", worker.isAlive)

            castTestSocket(address, port).use { next ->
                next.soTimeout = 5_000
                next.startHandshake()
                assertEquals("PONG", castExchange(next, "tp.heartbeat", """{"type":"PING"}""").getString("type"))
            }
            assertEquals(listOf("authorize:Cast V2", "authorize:Cast V2"), playback.events.toList())
            assertTrue(playback.requests.isEmpty())
            assertFalse(playback.mediaActive)
        }
    }

    @Test fun castV2ReleasesTheBoundListenerWhenIdentityStorageFails() {
        val playback = Playback()
        val diagnostics = CopyOnWriteArrayList<String>()
        val address = ip
        Socket().use { probe ->
            lateinit var receiver: CastV2Receiver
            var boundPort = 0
            val failingContext = object : ContextWrapper(context) {
                override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                    if (name == "buzin_castv2") {
                        // Startup has already bound a real TLS listener but has
                        // not advertised it. Simulate inaccessible ID storage.
                        boundPort = receiver.listeningPort
                        assertTrue("The fixture did not reach the bound listener", boundPort > 0)
                        probe.bind(InetSocketAddress(address, 0))
                        assertNotEquals(boundPort, probe.localPort)
                        throw SecurityException("Cast identity storage denied")
                    }
                    return super.getSharedPreferences(name, mode)
                }
            }
            receiver = CastV2Receiver(failingContext, playback, "Buzin Cast startup failure", { diagnostics += it })
            receiver.use {
                it.start()
                assertTrue(boundPort > 0)
                assertEquals(listOf("Cast V2 start failed: Cast identity storage denied"), diagnostics.toList())
                assertEquals(0, it.listeningPort)
                assertThrows(ConnectException::class.java) {
                    probe.connect(InetSocketAddress(address, boundPort), 5_000)
                }
                it.start()
                assertEquals("A closed receiver must not restart", 0, it.listeningPort)
                assertEquals(1, diagnostics.size)
                assertTrue(playback.events.isEmpty())
                assertTrue(playback.requests.isEmpty())
            }
        }
    }

    @Test fun castV2WriteWatchdogClosesAnOverdueClientButKeepsTheListener() {
        val playback = Playback()
        val diagnostics = CopyOnWriteArrayList<String>()
        val previousThreads = Thread.getAllStackTraces().keys
        CastV2Receiver(context, playback, "Buzin Cast write watchdog", { diagnostics += it }).use { receiver ->
            val address = ip
            receiver.start()
            val port = receiver.listeningPort
            assertTrue(diagnostics.toString(), port > 0)
            castTestSocket(address, port).use { socket ->
                socket.soTimeout = 5_000
                socket.startHandshake()
                assertEquals("PONG", castExchange(socket, "tp.heartbeat", """{"type":"PING"}""").getString("type"))
                val worker = Thread.getAllStackTraces().keys.single {
                    it.name == "buzin-castv2-client" && it !in previousThreads
                }
                // Model a write whose progress timestamp is overdue. The
                // real scheduled watchdog must close this actual TLS socket;
                // the test does not depend on OS-specific send-buffer sizes.
                val writingSince = CastV2Receiver::class.java.getDeclaredField("writingSince").apply { isAccessible = true }
                eventually { writingSince.getLong(receiver) == 0L }
                InstrumentationRegistry.getInstrumentation().runOnMainSync {
                    writingSince.setLong(receiver, SystemClock.elapsedRealtime() - 6_000)
                }
                try {
                    assertEquals(-1, socket.inputStream.read())
                } catch (_: SocketException) {
                    // An OS TCP reset also proves that the connection ended.
                } catch (_: SSLException) {
                    // TLS may report an abruptly closed transport rather than EOF.
                }
                worker.join(5_000)
                assertFalse("The timed-out Cast client survived the watchdog", worker.isAlive)
                assertEquals(port, receiver.listeningPort)

                // A normal send clears writingSince. The modeled write does
                // not have its own finally block, so restore the idle state.
                InstrumentationRegistry.getInstrumentation().runOnMainSync { writingSince.setLong(receiver, 0L) }
            }
            // Keep this recovery assertion independent of the admission cooldown.
            SystemClock.sleep(600)
            castTestSocket(address, port).use { next ->
                next.soTimeout = 5_000
                next.startHandshake()
                assertEquals("PONG", castExchange(next, "tp.heartbeat", """{"type":"PING"}""").getString("type"))
            }
            assertEquals(listOf("authorize:Cast V2", "authorize:Cast V2"), playback.events.toList())
            assertTrue(playback.requests.isEmpty())
            assertFalse(playback.mediaActive)
        }
    }

    @Test fun castV2CloseDuringClientRegistrationHonorsBothInterruptionAndTimeout() {
        for (interrupt in listOf(false, true)) {
            val playback = Playback()
            val diagnostics = CopyOnWriteArrayList<String>()
            CastV2Receiver(context, playback, "Buzin registration race", { diagnostics += it }).use { receiver ->
                receiver.start()
                val port = receiver.listeningPort
                assertTrue(diagnostics.toString(), port > 0)
                val listener = CastV2Receiver::class.java.getDeclaredField("listenerThread")
                    .apply { isAccessible = true }.get(receiver) as Thread
                val registration = CastV2Receiver::class.java.getDeclaredField("clientLock")
                    .apply { isAccessible = true }.get(receiver)
                Socket().use { peer ->
                    val close = FutureTask<Boolean> {
                        // Hold the real registration lock after accept, before
                        // admission. close() re-enters that lock on this thread.
                        synchronized(requireNotNull(registration)) {
                            peer.connect(InetSocketAddress(ip, port), 5_000)
                            eventually { listener.state == Thread.State.BLOCKED }
                            if (interrupt) Thread.currentThread().interrupt()
                            receiver.close()
                            assertTrue("Listener escaped the registration gate", listener.isAlive)
                            Thread.currentThread().isInterrupted
                        }
                    }
                    Thread(close, "cast-registration-closer").start()
                    assertEquals("Unexpected interrupt state", interrupt, close.get(13, TimeUnit.SECONDS))
                    listener.join(5_000)
                    assertFalse("Listener did not retire after releasing registration", listener.isAlive)
                    assertEquals(0, receiver.listeningPort)
                    assertEquals(diagnostics.toString(), if (interrupt) 0 else 1,
                        diagnostics.count { it == "Cast V2 listener shutdown timed out" })
                    awaitTransportDisconnect(peer)
                    assertTrue("Retired receiver admitted a peer", playback.events.isEmpty())
                    assertTrue(playback.requests.isEmpty())
                }
            }
        }
    }

    @Test fun castV2ShutdownReleasesThePortAndClientWhileApprovalIsPending() {
        val approving = CountDownLatch(1)
        val release = CountDownLatch(1)
        val playback = Playback {
            approving.countDown()
            check(release.await(15, TimeUnit.SECONDS))
        }
        val previousThreads = Thread.getAllStackTraces().keys
        CastV2Receiver(context, playback, "Buzin Cast approval shutdown test", {}).use { receiver ->
            val address = ip
            receiver.start()
            val listeningPort = receiver.listeningPort
            assertTrue(listeningPort > 0)
            try {
                Socket(address, listeningPort).use { socket ->
                    socket.soTimeout = 5_000
                    assertTrue("The Cast client did not reach approval", approving.await(5, TimeUnit.SECONDS))
                    val worker = Thread.getAllStackTraces().keys.single {
                        it.name == "buzin-castv2-client" && it !in previousThreads
                    }
                    val acceptWorker = Thread.getAllStackTraces().keys.single {
                        it.name == "buzin-castv2-listener" && it !in previousThreads
                    }
                    Socket().use { probe ->
                        // Reserve a different local port while the listener still owns its port.
                        // An unbound probe can otherwise connect to itself on looped-back traffic.
                        probe.bind(InetSocketAddress(address, 0))
                        assertNotEquals(listeningPort, probe.localPort)
                        receiver.close()
                        assertEquals(0, receiver.listeningPort)
                        assertFalse("The Cast accept loop retained the listener descriptor", acceptWorker.isAlive)
                        assertEquals(-1, socket.getInputStream().read())
                        assertThrows(ConnectException::class.java) {
                            probe.connect(InetSocketAddress(address, listeningPort), 5_000)
                        }
                    }
                    release.countDown()
                    worker.join(5_000)
                    assertFalse("The Cast worker survived shutdown after approval returned", worker.isAlive)
                    assertTrue(playback.requests.isEmpty())
                }
            } finally {
                release.countDown()
            }
        }
    }

    @Test fun castV2IdleListenerSurvivesAcceptTimeoutAndReleasesItsPortOnClose() {
        val previousThreads = Thread.getAllStackTraces().keys
        CastV2Receiver(context, Playback(), "Buzin Cast idle shutdown test", {}).use { receiver ->
            val address = ip
            receiver.start()
            val port = receiver.listeningPort
            assertTrue(port > 0)
            val acceptWorker = Thread.getAllStackTraces().keys.single {
                it.name == "buzin-castv2-listener" && it !in previousThreads
            }
            // More than two 500ms idle accept deadlines must not stop it.
            SystemClock.sleep(1_150)
            assertTrue("An idle accept deadline shut down discovery", acceptWorker.isAlive)
            Socket().use { probe ->
                probe.bind(InetSocketAddress(address, 0))
                assertNotEquals(port, probe.localPort)
                receiver.close()
                assertEquals(0, receiver.listeningPort)
                assertFalse("Idle Cast listener survived close", acceptWorker.isAlive)
                assertThrows(ConnectException::class.java) {
                    probe.connect(InetSocketAddress(address, port), 5_000)
                }
            }
            receiver.close()
            assertEquals(0, receiver.listeningPort)
        }
    }

    @Test fun castV2TlsHeartbeatStatusAndUnsupportedApp() = withCastV2 { playback, socket ->
        assertEquals("PONG", castExchange(socket, "tp.heartbeat", """{"type":"PING"}""").getString("type"))
        assertEquals("RECEIVER_STATUS", castExchange(socket, "receiver", """{"type":"GET_STATUS","requestId":1}""").getString("type"))
        val unsupported = castExchange(socket, "receiver", """{"type":"LAUNCH","requestId":2,"appId":"UNKNOWN"}""")
        assertEquals("LAUNCH_ERROR", unsupported.getString("type"))
        assertEquals("NOT_FOUND", unsupported.getString("reason"))
        assertTrue(playback.requests.isEmpty())
    }

    @Test fun castV2DeviceAuthReturnsAnExplicitErrorAndRejectsBinaryControlPayloads() {
        val diagnostics = CopyOnWriteArrayList<String>()
        withCastV2(diagnostics) { playback, socket ->
            val auth = "urn:x-cast:com.google.cast.tp.deviceauth"
            CastEnvelope("sender-test", "receiver-0", auth, binary = byteArrayOf(10, 0)).writeTo(socket.outputStream)
            val response = requireNotNull(CastEnvelope.readFrom(socket.inputStream))
            assertEquals(auth, response.namespace)
            assertEquals("receiver-0", response.source)
            assertEquals("sender-test", response.destination)
            // DeviceAuthMessage.error (field 3), error type 0. The experimental
            // receiver must never pretend to have a Google-certified identity.
            assertArrayEquals(byteArrayOf(26, 2, 8, 0), response.binary)
            assertNull(response.text)
            assertEquals("PONG", castExchange(socket, "tp.heartbeat", """{"type":"PING"}""").getString("type"))

            CastEnvelope("sender-test", "receiver-0", "urn:x-cast:com.google.cast.receiver",
                binary = byteArrayOf(10, 0)).writeTo(socket.outputStream)
            awaitProtocolDisconnect(socket, diagnostics, "Cast V2 connection ended: IllegalArgumentException")
            assertEquals(listOf("authorize:Cast V2"), playback.events.toList())
            assertTrue(playback.requests.isEmpty())
        }
    }

    @Test fun castV2RateWindowRecoversForNormalTrafficButRejectsABurst() {
        val diagnostics = CopyOnWriteArrayList<String>()
        withCastV2(diagnostics) { playback, socket ->
            val heartbeat = "urn:x-cast:com.google.cast.tp.heartbeat"
            val pong = CastEnvelope("sender-test", "receiver-0", heartbeat, """{"type":"PONG"}""")
            fun sendBatch(count: Int) {
                val bytes = ByteArrayOutputStream().also { output ->
                    repeat(count) { pong.writeTo(output) }
                }.toByteArray()
                socket.outputStream.write(bytes)
                socket.outputStream.flush()
            }

            sendBatch(29)
            assertEquals("PONG", castExchange(socket, "tp.heartbeat", """{"type":"PING"}""").getString("type"))
            SystemClock.sleep(1_150)
            sendBatch(29)
            assertEquals("PONG", castExchange(socket, "tp.heartbeat", """{"type":"PING"}""").getString("type"))
            sendBatch(128)
            awaitProtocolDisconnect(socket, diagnostics, "Cast V2 connection ended: IllegalStateException")
            assertEquals(listOf("authorize:Cast V2"), playback.events.toList())
            assertTrue(playback.requests.isEmpty())
        }
    }

    @Test fun castV2IncompleteEnvelopeTimesOutRatherThanBecomingAnIdleSession() {
        val diagnostics = CopyOnWriteArrayList<String>()
        withCastV2(diagnostics) { playback, socket ->
            assertEquals("PONG", castExchange(socket, "tp.heartbeat", """{"type":"PING"}""").getString("type"))
            // The first length byte changes the receiver from the one-second
            // idle poll to the five-second incomplete-message deadline.
            socket.outputStream.write(0)
            socket.outputStream.flush()
            awaitProtocolDisconnect(socket, diagnostics, "Cast V2 connection ended: SocketTimeoutException")
            assertEquals(listOf("authorize:Cast V2"), playback.events.toList())
            assertTrue(playback.requests.isEmpty())
            assertFalse(playback.mediaActive)
        }
    }

    @Test fun castV2RejectsAnUnsupportedCommandWithoutInventingARequestId() = withCastV2 { playback, socket ->
        val invalid = castExchange(socket, "receiver", """{"type":"UNKNOWN"}""")
        assertEquals("INVALID_REQUEST", invalid.getString("type"))
        assertFalse(invalid.has("requestId"))

        val status = castExchange(socket, "receiver", """{"type":"GET_STATUS","requestId":7}""")
        assertEquals("RECEIVER_STATUS", status.getString("type"))
        assertEquals(7, status.getInt("requestId"))
        assertEquals(0, status.getJSONObject("status").getJSONArray("applications").length())
        assertTrue(playback.requests.isEmpty())
    }

    @Test fun castV2IdleAndUnlaunchedClientsOnlyReceiveRequestedReplies() = withCastV2 { playback, socket ->
        // This outlasts the receiver's one-second idle check in both phases.
        socket.soTimeout = 1_600
        assertThrows(SocketTimeoutException::class.java) { CastEnvelope.readFrom(socket.inputStream) }

        val status = castExchange(socket, "receiver", """{"type":"GET_STATUS","requestId":1}""")
        assertEquals("RECEIVER_STATUS", status.getString("type"))
        assertEquals(0, status.getJSONObject("status").getJSONArray("applications").length())
        CastEnvelope("sender-test", "receiver-0", "urn:x-cast:com.google.cast.tp.heartbeat",
            """{"type":"PONG"}""").writeTo(socket.outputStream)
        assertThrows(SocketTimeoutException::class.java) { CastEnvelope.readFrom(socket.inputStream) }

        assertEquals("PONG", castExchange(socket, "tp.heartbeat", """{"type":"PING"}""").getString("type"))
        assertEquals(listOf("authorize:Cast V2"), playback.events.toList())
        assertTrue(playback.requests.isEmpty())
        assertFalse(playback.mediaActive)
    }

    @Test fun castV2ContinuesAfterTheUiMissesAPeriodicStatusRefresh() = withCastV2 { playback, socket ->
        val launch = castExchange(socket, "receiver", """{"type":"LAUNCH","requestId":1,"appId":"CC1AD845"}""")
        val transport = launch.getJSONObject("status").getJSONArray("applications").getJSONObject(0).getString("transportId")
        val load = castExchange(socket, "media",
            """{"type":"LOAD","requestId":2,"media":{"contentId":"https://example.test/clip.mp4","contentType":"video/mp4"}}""", transport)
        val session = load.getJSONArray("status").getJSONObject(0).getInt("mediaSessionId")

        val uiBlocked = CountDownLatch(1)
        val resumeUi = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            uiBlocked.countDown()
            resumeUi.await(12, TimeUnit.SECONDS)
        }
        try {
            assertTrue("The main thread did not reach the blocked state", uiBlocked.await(5, TimeUnit.SECONDS))
            // The idle read expires after one second, then the UI query has five seconds to finish.
            SystemClock.sleep(6_500)
        } finally {
            resumeUi.countDown()
        }

        assertEquals("PONG", castExchange(socket, "tp.heartbeat", """{"type":"PING"}""").getString("type"))
        val current = castExchange(socket, "media", """{"type":"GET_STATUS","requestId":3}""", transport)
        assertEquals(session, current.getJSONArray("status").getJSONObject(0).getInt("mediaSessionId"))
        assertEquals(Protocol.CAST_V2, playback.mediaOwner)
    }

    @Test fun castV2ReportsPlaybackWhileIdleAndKeepsTheSessionAfterAnInvalidCommand() = withCastV2 { playback, socket ->
        val launch = castExchange(socket, "receiver", """{"type":"LAUNCH","requestId":1,"appId":"CC1AD845"}""")
        val transport = launch.getJSONObject("status").getJSONArray("applications").getJSONObject(0).getString("transportId")
        val url = "https://example.test/clip.mp4"
        playback.playbackInfo = PlaybackInfo(positionMs = 4200, durationMs = 12000, speed = 0.75f, playing = true)
        val load = castExchange(socket, "media",
            """{"type":"LOAD","requestId":2,"media":{"contentId":"$url","contentType":"video/mp4"}}""", transport)
        assertEquals(url, playback.requests.single().location)
        assertEquals(Protocol.CAST_V2, playback.mediaOwner)
        val session = load.getJSONArray("status").getJSONObject(0).getInt("mediaSessionId")

        val unsolicited = requireNotNull(CastEnvelope.readFrom(socket.inputStream))
        assertEquals(transport, unsolicited.source)
        assertEquals("sender-test", unsolicited.destination)
        val update = JSONObject(requireNotNull(unsolicited.text))
        assertEquals("MEDIA_STATUS", update.getString("type"))
        assertFalse(update.has("requestId"))
        val item = update.getJSONArray("status").getJSONObject(0)
        assertEquals(session, item.getInt("mediaSessionId"))
        assertEquals("PLAYING", item.getString("playerState"))
        assertEquals(4.2, item.getDouble("currentTime"), 0.001)
        assertEquals(0.75, item.getDouble("playbackRate"), 0.001)

        val invalid = castExchange(socket, "media", """{"type":"SEEK","requestId":3,"mediaSessionId":$session,"currentTime":-1}""", transport)
        assertEquals("INVALID_REQUEST", invalid.getString("type"))
        assertTrue(playback.events.none { it.startsWith("seek:") })
        val current = castExchange(socket, "media", """{"type":"GET_STATUS","requestId":4}""", transport)
        assertEquals(session, current.getJSONArray("status").getJSONObject(0).getInt("mediaSessionId"))
        assertTrue(playback.mediaActive)
    }
}
