package io.github.jqssun.airplay

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.leancast.app.ControlServer
import io.leancast.app.SubscriptionRegistry
import io.leancast.domain.cast.CastSession
import io.leancast.domain.cast.PlayerPort
import io.leancast.domain.cast.TransportState
import io.leancast.domain.upnp.RendererDescription
import io.leancast.domain.upnp.SoapRouter
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.net.BindException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketAddress
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Exercise the production HTTP parser, SOAP dispatcher and GENA admission over
 * real loopback sockets. No external host, network configuration or media
 * decoder is needed. The only controlled failures are at dependency boundaries.
 */
@RunWith(AndroidJUnit4::class)
class DlnaControlBoundaryContractTest {
    @After fun coverageCheckpoint() {
        if (runCatching { Class.forName("org.jacoco.agent.rt.RT") }.isSuccess) {
            DebugCoverage.dump(InstrumentationRegistry.getInstrumentation().targetContext)
        }
    }

    private class TestPlayer : PlayerPort {
        val failure = AtomicReference<RuntimeException?>()
        val attempts = AtomicInteger()
        val played = AtomicReference<String?>()

        override fun prepareAndPlay(uri: String) {
            attempts.incrementAndGet()
            failure.get()?.let { throw it }
            played.set(uri)
        }

        override fun play() = Unit
        override fun pause() = Unit
        override fun seekTo(ms: Long) = Unit
        override fun stop() = Unit
        override fun currentPositionMs() = 0L
        override fun currentDurationMs() = 0L
    }

    private fun description() = RendererDescription(
        friendlyName = "Buzin HTTP boundary",
        uuid = "uuid:bdcd8700-e92c-42c2-a41e-2998b6c2112d",
        manufacturer = "Buzin Solutions",
        modelName = "BuzinCast",
        baseUrl = "http://127.0.0.1",
    )

    private fun withServer(
        player: TestPlayer = TestPlayer(),
        describe: () -> RendererDescription = ::description,
        eventBody: (String) -> String = { "" },
        authorize: (String) -> Boolean = { true },
        test: (ControlServer, CastSession) -> Unit,
    ) {
        val events = SubscriptionRegistry()
        val session = CastSession(player)
        val server = ControlServer(0, describe, SoapRouter(session), events, eventBody, "BuzinCast-Test", authorize)
        try {
            server.start()
            assertTrue(server.boundPort > 0)
            test(server, session)
        } finally {
            server.stop()
            events.shutdown()
        }
    }

    private fun exchange(server: ControlServer, raw: String): String = Socket().use { socket ->
        socket.connect(InetSocketAddress("127.0.0.1", server.boundPort), 5_000)
        socket.soTimeout = 5_000
        socket.getOutputStream().write(raw.toByteArray(Charsets.UTF_8))
        socket.shutdownOutput()
        socket.getInputStream().bufferedReader(Charsets.UTF_8).readText()
    }

    private fun request(
        server: ControlServer,
        method: String,
        path: String,
        headers: String = "",
        body: String = "",
    ): String = exchange(server,
        "$method $path HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n" +
            "Content-Length: ${body.toByteArray(Charsets.UTF_8).size}\r\n$headers\r\n$body")

    private fun assertStatus(expected: Int, response: String) {
        assertTrue(response, response.startsWith("HTTP/1.1 $expected "))
        val body = response.substringAfter("\r\n\r\n")
        val contentLength = response.substringBefore("\r\n\r\n").lineSequence()
            .first { it.startsWith("Content-Length: ", ignoreCase = true) }
            .substringAfter(':').trim().toInt()
        assertEquals("Response body has incorrect byte length", contentLength, body.toByteArray(Charsets.UTF_8).size)
    }

    private fun assertDescriptionAvailable(server: ControlServer) {
        // A request without Content-Length is a valid bodyless GET.
        val response = exchange(server, "GET /desc.xml HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
        assertStatus(200, response)
        assertTrue(response, "<friendlyName>Buzin HTTP boundary</friendlyName>" in response)
    }

    @Test fun defaultControlAuthorizationAllowsAValidLoopbackStatusRequest() {
        val events = SubscriptionRegistry()
        val session = CastSession(TestPlayer())
        // Exercise the public constructor's default authorization on actual
        // POST admission through the isolated emulator's loopback interface.
        val server = ControlServer(0, ::description, SoapRouter(session), events, { "" }, "BuzinCast-Test")
        try {
            server.start()
            val response = soap(server, "GetTransportInfo", "<InstanceID>0</InstanceID>")
            assertStatus(200, response)
            assertTrue(response, "GetTransportInfoResponse" in response)
            assertTrue(response, "NO_MEDIA_PRESENT" in response)
            assertNull(session.currentUri)
            assertEquals(TransportState.NO_MEDIA_PRESENT, session.state)
        } finally {
            server.stop()
            events.shutdown()
        }
    }

    @Test fun rejectsUnsupportedBodyFramingWithoutReachingPlayback() {
        val approvals = AtomicInteger()
        withServer(authorize = { approvals.incrementAndGet(); true }) { server, session ->
            for (header in listOf(
                "Content-Length: -1",
                "Content-Length: +0",
                "Content-Length: -0",
                "Content-Length: ",
                "Content-Length: invalid",
                "Content-Length: 0\r\ncOnTeNt-LeNgTh: 1",
                "Content-Length: 1\r\nContent-Length: 0",
                "Content-Length: 2147483648",
                "Content-Length: 262145",
                "Content-Length: 0\r\nTransfer-Encoding: chunked",
            )) {
                val response = exchange(server,
                    "POST /ctl/avt HTTP/1.1\r\nHost: 127.0.0.1\r\n$header\r\n\r\n")
                assertStatus(400, response)
                assertEquals("unsupported request body", response.substringAfter("\r\n\r\n"))
                assertNull("Invalid framing reached the router", session.currentUri)
                assertEquals(TransportState.NO_MEDIA_PRESENT, session.state)
                assertEquals("Malformed requests asked for playback approval", 0, approvals.get())
            }
            assertDescriptionAvailable(server)
            assertEquals(0, approvals.get())
        }
    }

    @Test fun exactHeaderLimitAndCompleteFramingAreRequiredBeforeRouting() {
        val descriptions = AtomicInteger()
        withServer(describe = { descriptions.incrementAndGet(); description() }) { server, _ ->
            val truncated = exchange(server, "GET /desc.xml HTTP/1.1\r\nHost: 127.0.0.1")
            assertStatus(400, truncated)
            assertEquals("incomplete request head", truncated.substringAfter("\r\n\r\n"))
            assertEquals(0, descriptions.get())
            assertStatus(400, exchange(server, "GET\r\n\r\n"))
            assertEquals(0, descriptions.get())

            val prefix = "GET /desc.xml HTTP/1.1\r\nX-Padding: "
            val terminator = "\r\n\r\n"
            fun head(size: Int) = prefix + "x".repeat(size - prefix.length - terminator.length) + terminator
            assertStatus(200, exchange(server, head(16 * 1024)))
            assertEquals(1, descriptions.get())
            // The terminator itself counts toward the 16 KiB limit.
            assertEquals("", exchange(server, head(16 * 1024 + 1)))
            assertEquals(1, descriptions.get())
            val repeated = exchange(server, "GET /desc.xml HTTP/1.1\r\nContent-Length: 0\r\ncontent-length: 0\r\n\r\n")
            assertStatus(200, repeated)
            assertEquals(2, descriptions.get())
            val maxBody = "x".repeat(256 * 1024)
            assertStatus(200, request(server, "GET", "/desc.xml", body = maxBody))
            assertEquals(3, descriptions.get())
            assertDescriptionAvailable(server)
        }
    }

    @Test fun repeatedStartKeepsOneListenerAndStopCannotReopenAClosedPool() = withServer { server, _ ->
        val initial = server.boundPort
        assertDescriptionAvailable(server)
        server.start()
        assertEquals(initial, server.boundPort)
        assertDescriptionAvailable(server)
        Socket().use { probe ->
            probe.bind(InetSocketAddress("127.0.0.1", 0))
            assertNotEquals(initial, probe.localPort)
            val acceptor = ControlServer::class.java.getDeclaredField("acceptThread").apply { isAccessible = true }
                .get(server) as Thread
            server.stop()
            assertEquals(0, server.boundPort)
            assertFalse("The real listener's accept loop survived stop", acceptor.isAlive)
            server.stop()
            server.start()
            assertEquals(0, server.boundPort)
            assertThrows(ConnectException::class.java) {
                probe.connect(InetSocketAddress("127.0.0.1", initial), 5_000)
            }
        }
    }

    @Test fun idleAcceptTimeoutKeepsTheRealListenerAliveAndReleasesItsPortOnStop() {
        val timedOut = CountDownLatch(1)
        val listener = object : ServerSocket() {
            override fun accept(): Socket = try {
                super.accept()
            } catch (failure: SocketTimeoutException) {
                timedOut.countDown()
                throw failure
            }
        }
        val events = SubscriptionRegistry()
        val server = ControlServer(0, ::description, SoapRouter(CastSession(TestPlayer())),
            events, { "" }, "BuzinCast-Test", { true }, { listener })
        try {
            server.start()
            val port = server.boundPort
            assertTrue("The real idle listener never reached its bounded accept timeout",
                timedOut.await(5, TimeUnit.SECONDS))
            assertEquals(port, server.boundPort)
            assertFalse(listener.isClosed)
            assertDescriptionAvailable(server)
            val acceptor = ControlServer::class.java.getDeclaredField("acceptThread").apply { isAccessible = true }
                .get(server) as Thread
            server.stop()
            assertTrue(listener.isClosed)
            assertFalse("The idle accept loop survived shutdown", acceptor.isAlive)
            assertEquals(0, server.boundPort)
            // Rebind a genuinely independent socket rather than relying on
            // the bookkeeping field alone to establish release of the port.
            ServerSocket().use { successor ->
                successor.reuseAddress = true
                successor.bind(InetSocketAddress(port))
                assertEquals(port, successor.localPort)
            }
        } finally {
            server.stop()
            listener.close()
            events.shutdown()
        }
    }

    @Test fun failedBindAttemptsCloseAllocatedSocketsAndAllowAHealthyRetry() {
        val events = SubscriptionRegistry()
        val session = CastSession(TestPlayer())
        val allocated = mutableListOf<ServerSocket>()
        val attempts = AtomicInteger()
        val server = ControlServer(
            port = 0,
            descriptionProvider = ::description,
            router = SoapRouter(session),
            events = events,
            eventBody = { "" },
            serverToken = "BuzinCast-Test",
            authorize = { true },
            serverFactory = {
                val attempt = attempts.incrementAndGet()
                if (attempt == 3) throw BindException("Fixture rejected socket allocation")
                val socket = if (attempt <= 2) object : ServerSocket() {
                    override fun bind(endpoint: SocketAddress?, backlog: Int) {
                        throw BindException("Fixture rejected bind $attempt")
                    }
                } else ServerSocket()
                allocated += socket
                socket
            },
        )
        try {
            assertThrows(IllegalStateException::class.java) { server.start() }
            assertEquals(0, server.boundPort)
            assertEquals(2, attempts.get())
            assertTrue("A failed bind retained its allocated socket", allocated.all { it.isClosed })
            server.start()
            assertEquals(4, attempts.get())
            assertDescriptionAvailable(server)
            assertFalse(allocated.last().isClosed)
            server.stop()
            assertTrue(allocated.all { it.isClosed })
        } finally {
            server.stop()
            events.shutdown()
            allocated.forEach { runCatching { it.close() } }
        }
    }

    @Test fun controlListenerRetiresItsRealPortWhenAcceptorAllocationOrStartFails() {
        for (failAllocation in listOf(true, false)) {
            val listener = ServerSocket()
            val events = SubscriptionRegistry()
            val failure = IllegalStateException(if (failAllocation) "Thread allocation rejected" else "Thread start rejected")
            val factoryCalls = AtomicInteger()
            var boundPort = 0
            val server = ControlServer(
                port = 0, descriptionProvider = ::description,
                router = SoapRouter(CastSession(TestPlayer())), events = events,
                eventBody = { "" }, serverToken = "BuzinCast-Test", authorize = { true },
                serverFactory = { listener },
                acceptThreadFactory = { action ->
                    factoryCalls.incrementAndGet()
                    assertTrue("The real socket must be bound before creating its acceptor", listener.isBound)
                    boundPort = listener.localPort
                    if (failAllocation) throw failure
                    object : Thread(action, "rejected-control-acceptor") {
                        override fun start() { throw failure }
                    }
                },
            )
            try {
                assertSame("Acceptor failure must propagate to the owner", failure,
                    assertThrows(IllegalStateException::class.java) { server.start() })
                assertTrue(boundPort > 0)
                assertTrue("The failed acceptor leaked its real listener", listener.isClosed)
                assertEquals(0, server.boundPort)
                ServerSocket().use { successor ->
                    successor.reuseAddress = true
                    successor.bind(InetSocketAddress(boundPort))
                    assertEquals(boundPort, successor.localPort)
                }
                // The retired worker pool is single-use. A healthy new server,
                // not an attempted resurrection, can serve real HTTP.
                server.start()
                assertEquals(1, factoryCalls.get())
                assertEquals(0, server.boundPort)
                withServer { replacement, _ -> assertDescriptionAvailable(replacement) }
            } finally {
                server.stop()
                listener.close()
                events.shutdown()
            }
        }
    }

    @Test fun stopIsBoundedAndPreservesCallerInterruptWhileARealAcceptedPeerIsStillRetiring() {
        for (interruptCaller in listOf(false, true)) {
            val accepted = CountDownLatch(1)
            val releaseAccept = CountDownLatch(1)
            val stopperReturned = CountDownLatch(1)
            val returnedInterrupted = AtomicReference<Boolean>()
            var stopDurationMs = 0L
            val stopperFailure = AtomicReference<Throwable?>()
            val requests = AtomicInteger()
            val listener = object : ServerSocket() {
                override fun accept(): Socket {
                    val peer = super.accept()
                    try {
                        accepted.countDown()
                        check(releaseAccept.await(10, TimeUnit.SECONDS))
                        return peer
                    } catch (failure: Throwable) {
                        peer.close()
                        throw failure
                    }
                }
            }
            val events = SubscriptionRegistry()
            lateinit var acceptor: Thread
            val server = ControlServer(0, { requests.incrementAndGet(); description() },
                SoapRouter(CastSession(TestPlayer())), events, { "" }, "BuzinCast-Test", { true },
                { listener }, { task -> Thread(task, "held-control-acceptor").also { acceptor = it } })
            val stopper = Thread {
                try {
                    if (interruptCaller) Thread.currentThread().interrupt()
                    val before = SystemClock.elapsedRealtime()
                    server.stop()
                    stopDurationMs = SystemClock.elapsedRealtime() - before
                    returnedInterrupted.set(Thread.currentThread().isInterrupted)
                } catch (failure: Throwable) {
                    stopperFailure.set(failure)
                } finally {
                    stopperReturned.countDown()
                }
            }
            try {
                server.start()
                Socket("127.0.0.1", server.boundPort).use { peer ->
                    peer.soTimeout = 5_000
                    assertTrue(accepted.await(5, TimeUnit.SECONDS))
                    stopper.start()
                    // Hold the real accept() result while stop attempts the
                    // bounded join, ensuring both the timeout and interruption
                    // paths are exercised without fabricating HTTP results.
                    assertTrue("Stop did not return while the acceptor was held",
                        stopperReturned.await(5, TimeUnit.SECONDS))
                    assertNull(stopperFailure.get())
                    assertEquals(interruptCaller, returnedInterrupted.get())
                    if (!interruptCaller) {
                        assertTrue("Stop skipped the acceptor join: ${stopDurationMs}ms", stopDurationMs >= 900)
                    }
                    assertTrue(listener.isClosed)
                    assertEquals(0, server.boundPort)
                    assertTrue("The fixture did not hold the actual acceptor", acceptor.isAlive)
                    releaseAccept.countDown()
                    acceptor.join(5_000)
                    assertFalse("The accepted peer survived release", acceptor.isAlive)
                    try { assertEquals(-1, peer.getInputStream().read()) }
                    catch (_: SocketException) { /* OS reset also confirms the connection retired. */ }
                    assertEquals(0, requests.get())
                }
            } finally {
                releaseAccept.countDown()
                stopper.join(5_000)
                server.stop()
                listener.close()
                events.shutdown()
            }
        }
    }

    @Test fun stopRacingAnAcceptedSocketClosesItBeforeAnyRequestCanRun() {
        val accepted = CountDownLatch(1)
        val releaseAccept = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val descriptions = AtomicInteger()
        val listener = object : ServerSocket() {
            override fun accept(): Socket {
                val peer = super.accept()
                try {
                    accepted.countDown()
                    check(releaseAccept.await(10, TimeUnit.SECONDS))
                    return peer
                } catch (failure: Throwable) {
                    peer.close()
                    throw failure
                } finally {
                    finished.countDown()
                }
            }
        }
        val events = SubscriptionRegistry()
        val server = ControlServer(0, { descriptions.incrementAndGet(); description() },
            SoapRouter(CastSession(TestPlayer())), events, { "" }, "BuzinCast-Test", { true }, { listener })
        try {
            server.start()
            Socket("127.0.0.1", server.boundPort).use { peer ->
                peer.soTimeout = 5_000
                assertTrue("The listener did not accept the real TCP peer", accepted.await(5, TimeUnit.SECONDS))
                val stopper = Thread { server.stop() }
                stopper.start()
                try {
                    val deadline = SystemClock.elapsedRealtime() + 5_000
                    while (!listener.isClosed || server.boundPort != 0) {
                        assertTrue("Stop did not close the real listener", SystemClock.elapsedRealtime() < deadline)
                        SystemClock.sleep(5)
                    }
                    assertEquals(0, server.boundPort)
                } finally {
                    releaseAccept.countDown()
                    stopper.join(5_000)
                }
                assertFalse("Stop did not return after its accepted peer retired", stopper.isAlive)
                assertTrue(finished.await(5, TimeUnit.SECONDS))
                try {
                    assertEquals("The accepted but unpublished peer survived stop", -1, peer.getInputStream().read())
                } catch (_: SocketException) {
                    // An OS reset also proves the retired socket cannot receive HTTP.
                }
                assertEquals(0, descriptions.get())
                server.start()
                assertEquals(0, server.boundPort)
            }
        } finally {
            releaseAccept.countDown()
            server.stop()
            listener.close()
            events.shutdown()
        }
    }

    @Test fun unexpectedAcceptFailureRetiresTheBoundPortAndWorkerPool() {
        val accepting = CountDownLatch(1)
        val failAccept = CountDownLatch(1)
        val listener = object : ServerSocket() {
            override fun accept(): Socket {
                accepting.countDown()
                check(failAccept.await(10, TimeUnit.SECONDS))
                throw SocketException("Listener failed while running")
            }
        }
        val events = SubscriptionRegistry()
        val server = ControlServer(0, ::description, SoapRouter(CastSession(TestPlayer())),
            events, { "" }, "BuzinCast-Test", { true }, { listener })
        try {
            server.start()
            val port = server.boundPort
            assertTrue(port > 0)
            assertTrue(accepting.await(5, TimeUnit.SECONDS))
            failAccept.countDown()
            val deadline = SystemClock.elapsedRealtime() + 5_000
            while (server.boundPort != 0) {
                assertTrue("The failed accept loop left a dead listening port", SystemClock.elapsedRealtime() < deadline)
                SystemClock.sleep(10)
            }
            assertTrue(listener.isClosed)
            val workers = ControlServer::class.java.getDeclaredField("workers").apply { isAccessible = true }
                .get(server) as ThreadPoolExecutor
            assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS))
            ServerSocket().use { replacement ->
                replacement.reuseAddress = true
                replacement.bind(InetSocketAddress(port))
                assertEquals(port, replacement.localPort)
            }
            server.start()
            assertEquals(0, server.boundPort)
        } finally {
            failAccept.countDown()
            server.stop()
            listener.close()
            events.shutdown()
        }
    }

    @Test fun closesOversizedHeadersAndHandlesPrematureEndOfSoapBody() = withServer { server, session ->
        val prefix = "GET /desc.xml HTTP/1.1\r\nX-Padding: "
        // Exactly one byte beyond the limit, without a header terminator. The
        // server consumes every byte before rejecting it, so no unread payload
        // is left when the TCP connection closes.
        val oversized = prefix + "a".repeat(16 * 1024 + 1 - prefix.length)
        assertEquals("", exchange(server, oversized))

        val truncated = exchange(server,
            "POST /ctl/avt HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: 64\r\n\r\n<broken>")
        assertStatus(400, truncated)
        assertTrue(truncated, "<errorCode>402</errorCode>" in truncated)
        assertNull(session.currentUri)
        assertEquals(TransportState.NO_MEDIA_PRESENT, session.state)
        assertDescriptionAvailable(server)
    }

    @Test fun fullyFormedXmlWithIncompleteHttpFramingCannotStartPlayback() {
        val player = TestPlayer()
        withServer(player = player) { server, session ->
            val urn = "urn:schemas-upnp-org:service:AVTransport:1"
            val uri = "http://example.test/movie.mp4"
            val body = """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">""" +
                """<s:Body><u:SetAVTransportURI xmlns:u="$urn"><InstanceID>0</InstanceID>""" +
                """<CurrentURI>$uri</CurrentURI></u:SetAVTransportURI></s:Body></s:Envelope>"""
            val header = "SOAPAction: $urn#SetAVTransportURI"

            // The XML is complete, but the sender promised more HTTP body
            // bytes and then half-closed its connection. It must not load.
            val incomplete = exchange(server,
                "POST /ctl/avt HTTP/1.1\r\nHost: 127.0.0.1\r\n$header\r\n" +
                    "Content-Length: ${body.toByteArray(Charsets.UTF_8).size + 1}\r\n\r\n$body")
            assertStatus(400, incomplete)
            assertTrue(incomplete, "<errorCode>402</errorCode>" in incomplete)
            assertEquals(0, player.attempts.get())
            assertNull(session.currentUri)
            assertEquals(TransportState.NO_MEDIA_PRESENT, session.state)

            val incompleteGet = exchange(server,
                "GET /desc.xml HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: 2\r\n\r\nx")
            assertStatus(400, incompleteGet)
            assertEquals("incomplete request body", incompleteGet.substringAfter("\r\n\r\n"))

            // The exact same complete XML with the correct length is valid.
            assertStatus(200, request(server, "POST", "/ctl/avt", "$header\r\n", body))
            assertEquals(1, player.attempts.get())
            assertEquals(uri, player.played.get())
            assertEquals(TransportState.TRANSITIONING, session.state)
            assertDescriptionAvailable(server)
        }
    }

    @Test fun overloadedControlServerRejectsExcessClientsAndClosesItsQueuedConnectionsOnStop() {
        val entered = CountDownLatch(4)
        val release = CountDownLatch(1)
        val descriptions = AtomicInteger()
        val clients = mutableListOf<Socket>()
        withServer(describe = {
            descriptions.incrementAndGet()
            entered.countDown()
            check(release.await(30, TimeUnit.SECONDS))
            description()
        }) { server, _ ->
            val workers = ControlServer::class.java.getDeclaredField("workers").apply { isAccessible = true }
                .get(server) as ThreadPoolExecutor
            fun connect(sendRequest: Boolean): Socket = Socket().also { socket ->
                clients += socket
                socket.connect(InetSocketAddress("127.0.0.1", server.boundPort), 5_000)
                socket.soTimeout = 5_000
                if (sendRequest) socket.getOutputStream().write(
                    "GET /desc.xml HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n".toByteArray(Charsets.US_ASCII))
            }
            fun assertClosed(socket: Socket) {
                try {
                    assertEquals("The control server retained an accepted connection", -1, socket.getInputStream().read())
                } catch (_: SocketException) {
                    // Queued sockets may be reset by the OS if they have unread requests.
                }
            }
            try {
                repeat(4) { connect(true) }
                assertTrue("The four workers did not begin their requests", entered.await(5, TimeUnit.SECONDS))
                repeat(32) { connect(true) }
                val deadline = SystemClock.elapsedRealtime() + 5_000
                while (workers.queue.size != 32) {
                    assertTrue("The bounded queue did not fill", SystemClock.elapsedRealtime() < deadline)
                    SystemClock.sleep(10)
                }
                val excess = connect(false)
                assertClosed(excess)
                assertEquals(4, descriptions.get())
                assertEquals(32, workers.queue.size)

                server.stop()
                clients.forEach(::assertClosed)
                assertTrue("The stopped request pool still has queued jobs", workers.queue.isEmpty())
                assertTrue("The HTTP workers survived stop", workers.awaitTermination(5, TimeUnit.SECONDS))
                assertEquals("A discarded queued request reached the description provider", 4, descriptions.get())
            } finally {
                release.countDown()
                clients.forEach { runCatching { it.close() } }
            }
        }
    }

    @Test fun rejectsUnsafeGenaCallbacksBeforeBuildingAnyEvent() {
        val events = AtomicInteger()
        withServer(eventBody = { events.incrementAndGet(); "<event/>" }) { server, _ ->
            val valid = "http://127.0.0.1:9/notify"
            for (callbacks in listOf(
                "<https://127.0.0.1:9/notify>",
                "<http://user@127.0.0.1:9/notify>",
                "<http://127.0.0.2:9/notify>",
                "<http://127.0.0.1:9/%zz>",
                "<$valid> <http://user@127.0.0.1:9/notify>",
            )) {
                val response = request(server, "SUBSCRIBE", "/evt/avt", "CALLBACK: $callbacks\r\n")
                assertStatus(412, response)
                assertFalse("Rejected subscription unexpectedly has a SID",
                    response.lineSequence().any { it.startsWith("SID:", ignoreCase = true) })
                assertEquals("Rejected subscription built an event", 0, events.get())
            }
            assertDescriptionAvailable(server)
        }
    }

    private fun soap(server: ControlServer, action: String, args: String = ""): String {
        val urn = "urn:schemas-upnp-org:service:AVTransport:1"
        val body = """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">""" +
            """<s:Body><u:$action xmlns:u="$urn"><InstanceID>0</InstanceID>$args</u:$action></s:Body></s:Envelope>"""
        return request(server, "POST", "/ctl/avt", "SOAPAction: \"$urn#$action\"\r\n", body)
    }

    @Test fun unknownSoapActionKeepsTheUpnpFaultInTheHttpError() = withServer { server, session ->
        val response = soap(server, "UnrecognizedAction")
        assertStatus(500, response)
        assertTrue(response, "<errorCode>401</errorCode>" in response)
        assertTrue(response, "<errorDescription>Invalid Action</errorDescription>" in response)
        assertEquals(TransportState.NO_MEDIA_PRESENT, session.state)
        assertStatus(200, soap(server, "GetTransportInfo"))
    }

    @Test fun playerArgumentAndStateFailuresBecomeDistinctSoapFaultsThenRecover() {
        val player = TestPlayer()
        withServer(player = player) { server, session ->
            val uri = "http://example.test/video.mp4"
            for ((failure, code) in listOf(
                IllegalArgumentException("unsupported input") to 402,
                IllegalStateException("player unavailable") to 701,
            )) {
                player.failure.set(failure)
                val response = soap(server, "SetAVTransportURI", "<CurrentURI>$uri</CurrentURI>")
                assertStatus(500, response)
                assertTrue(response, "<errorCode>$code</errorCode>" in response)
                assertNull(player.played.get())
                assertEquals(TransportState.NO_MEDIA_PRESENT, session.state)
            }
            assertEquals(2, player.attempts.get())
            player.failure.set(null)
            assertStatus(200, soap(server, "SetAVTransportURI", "<CurrentURI>$uri</CurrentURI>"))
            assertEquals(3, player.attempts.get())
            assertEquals(uri, player.played.get())
            assertEquals(TransportState.TRANSITIONING, session.state)
        }
    }

    @Test fun descriptionFailureClosesOnlyTheAffectedClient() {
        val requests = AtomicInteger()
        withServer(describe = {
            if (requests.incrementAndGet() == 1) throw IllegalStateException("description unavailable")
            description()
        }) { server, _ ->
            assertEquals("", request(server, "GET", "/desc.xml"))
            assertEquals(1, requests.get())
            assertDescriptionAvailable(server)
            assertEquals(2, requests.get())
        }
    }
}
