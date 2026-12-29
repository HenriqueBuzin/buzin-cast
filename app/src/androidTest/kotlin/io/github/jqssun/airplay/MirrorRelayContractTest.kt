package io.github.jqssun.airplay

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.buzincast.media.MirrorPacket
import io.buzincast.media.MirrorPacketCodec
import io.buzincast.media.SecureMirrorChannel
import io.github.jqssun.airplay.media.MirrorRelay
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.DataInputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

private fun withRelayHandshake(state: MirrorRelay.State, block: (Socket, SecureMirrorChannel) -> Unit) {
    Socket("127.0.0.1", state.port).use { socket ->
        socket.soTimeout = 15_000
        val input = DataInputStream(socket.getInputStream())
        val output = socket.getOutputStream()
        output.write(SecureMirrorChannel.MAGIC)
        output.flush()
        val salt = ByteArray(16).also(input::readFully)
        val channel = SecureMirrorChannel(input, output, SecureMirrorChannel.deriveKey(state.code, salt))
        block(socket, channel)
    }
}

internal fun withAuthenticatedRelayPeer(state: MirrorRelay.State, block: (SecureMirrorChannel) -> Unit) {
    withRelayHandshake(state) { _, channel ->
        channel.send("hello".toByteArray())
        assertArrayEquals("ready".toByteArray(), channel.receive())
        block(channel)
    }
}

/** Real local sockets and authenticated frames, without another TV or sender. */
@RunWith(AndroidJUnit4::class)
class MirrorRelayContractTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val relays = mutableListOf<MirrorRelay>()
    private val packets = LinkedBlockingQueue<MirrorPacket>()
    private val endings = AtomicInteger()
    private val available = AtomicBoolean(true)

    private fun relay(resolveHost: (String) -> InetAddress = InetAddress::getByName) =
        MirrorRelay(context, {}, { packets.add(it) }, { endings.incrementAndGet() }, available::get, resolveHost)
        .also { relays += it }

    private fun await(message: String, timeoutMs: Long = 15_000, predicate: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (!predicate()) {
            assertTrue(message + ": " + relays.joinToString { it.state.value.message },
                SystemClock.elapsedRealtime() < deadline)
            Thread.sleep(10)
        }
    }

    private fun peer(receiver: MirrorRelay, block: (SecureMirrorChannel) -> Unit) {
        withAuthenticatedRelayPeer(receiver.state.value) { channel ->
            await("Receiver did not authenticate") { receiver.state.value.receiving }
            block(channel)
        }
    }

    @After fun cleanup() {
        relays.forEach(MirrorRelay::stop)
        if (runCatching { Class.forName("org.jacoco.agent.rt.RT") }.isSuccess) DebugCoverage.dump(context)
    }

    @Test fun authenticatedReceiverDeliversFramesIgnoresKeepaliveAndEndsOnce() {
        val receiver = relay()
        receiver.listen()
        assertTrue(receiver.state.value.listening)
        assertEquals(12, receiver.state.value.code.length)
        peer(receiver) { channel ->
            channel.send(ByteArray(0))
            val audio = MirrorPacket.Audio(byteArrayOf(1, 2, 3, 4), 12_345, 48000, 2)
            channel.send(MirrorPacketCodec.encode(audio))
            val received = packets.poll(15, TimeUnit.SECONDS) as MirrorPacket.Audio
            assertArrayEquals(audio.data, received.data)
            assertEquals(audio.ptsNs, received.ptsNs)
            assertEquals(audio.sampleRate, received.sampleRate)
            channel.send(MirrorPacketCodec.encode(MirrorPacket.End))
            await("Receiver did not end") { endings.get() == 1 }
        }
        assertEquals(context.getString(R.string.relay_ended), receiver.state.value.message)
        receiver.stop()
        assertEquals(1, endings.get())
        assertTrue(packets.isEmpty())
    }

    @Test fun rejectedHeadersAndPairingMessagesLeaveTheListenerAvailable() {
        val receiver = relay()
        receiver.listen()
        val listening = receiver.state.value
        Socket("127.0.0.1", listening.port).use { socket ->
            socket.soTimeout = 5000
            socket.getOutputStream().write("INVALID!".toByteArray())
            assertEquals(-1, socket.getInputStream().read())
        }
        withRelayHandshake(listening) { socket, channel ->
            channel.send("unexpected".toByteArray())
            val reply = try {
                socket.getInputStream().read()
            } catch (timeout: SocketTimeoutException) {
                val listeners = Thread.getAllStackTraces().filterKeys { it.name == "buzin-relay-listen" }
                val stacks = listeners.entries.joinToString("\n") { (thread, stack) ->
                    "$thread (${thread.state})\n${stack.joinToString("\n") { "    at $it" }}"
                }
                throw AssertionError(
                    "The relay did not close the rejected pairing. State: ${receiver.state.value.message}\n" +
                        (stacks.ifEmpty { "No relay listener thread was running." }),
                    timeout,
                )
            }
            assertEquals("A pairing message other than hello received a response", -1, reply)
        }
        assertEquals(listening, receiver.state.value)
        assertEquals(0, endings.get())
        assertTrue(packets.isEmpty())
        peer(receiver) { it.send(MirrorPacketCodec.encode(MirrorPacket.End)) }
        await("Recovered receiver did not finish") { endings.get() == 1 }
    }

    @Test fun listenerSurvivesAnIdleAcceptTimeoutAndRejectsTheWrongPairingKey() {
        val receiver = relay()
        receiver.listen()
        val listening = receiver.state.value
        assertTrue(listening.listening)
        // The listener's accept timeout is one second; expiry of one idle
        // poll must not consume the pairing attempt or close the listener.
        SystemClock.sleep(1_250)
        assertEquals(listening, receiver.state.value)

        val wrongCode = (if (listening.code[0] == 'A') "B" else "A") + listening.code.substring(1)
        withRelayHandshake(listening.copy(code = wrongCode)) { socket, channel ->
            channel.send("hello".toByteArray())
            assertEquals("A peer with a different key was authorized", -1, socket.getInputStream().read())
        }
        assertEquals(listening, receiver.state.value)
        assertEquals(0, endings.get())
        assertTrue(packets.isEmpty())
        peer(receiver) { channel -> channel.send(MirrorPacketCodec.encode(MirrorPacket.End)) }
        await("A valid pairing was rejected after the wrong key") { endings.get() == 1 }
        assertEquals(context.getString(R.string.relay_ended), receiver.state.value.message)
    }

    @Test fun stoppingAnAuthenticatedReceiverClosesThePeerAndEndsExactlyOnce() {
        val receiver = relay()
        val previousThreads = Thread.getAllStackTraces().keys
        receiver.listen()
        withRelayHandshake(receiver.state.value) { socket, channel ->
            channel.send("hello".toByteArray())
            assertArrayEquals("ready".toByteArray(), channel.receive())
            await("Receiver did not authenticate") { receiver.state.value.receiving }
            val worker = Thread.getAllStackTraces().keys.single {
                it.name == "buzin-relay-listen" && it !in previousThreads
            }
            receiver.stop()
            socket.soTimeout = 5_000
            try {
                assertEquals("Stopping the receiver kept its authenticated peer connected", -1, socket.getInputStream().read())
            } catch (_: SocketException) {
                // TCP reset is another valid way to close the accepted peer.
            }
            worker.join(5_000)
            assertFalse("The stopped listener worker survived", worker.isAlive)
            assertEquals(MirrorRelay.State(), receiver.state.value)
            assertEquals(1, endings.get())
            receiver.stop()
            assertEquals("Stopping again delivered a second end callback", 1, endings.get())
        }
        assertTrue(packets.isEmpty())
    }

    @Test fun listenerStartupFailuresDoNotRetainSocketsAndAllowRetry() {
        val attempts = AtomicInteger()
        // The first fault prevents allocation. The second models failure
        // configuring a successfully bound, real socket.
        val failedSocket = object : ServerSocket(0) {
            override fun setSoTimeout(timeout: Int) {
                throw SocketException("Cannot configure listener timeout")
            }
        }
        failedSocket.use {
            val receiver = MirrorRelay(context, {}, { packets.add(it) }, { endings.incrementAndGet() }, available::get,
                openListener = {
                    when (attempts.incrementAndGet()) {
                        1 -> throw IOException("Cannot allocate listener")
                        2 -> failedSocket
                        else -> ServerSocket(0)
                    }
                }).also { relays += it }
            val ownedListener = MirrorRelay::class.java.getDeclaredField("server").apply { isAccessible = true }
            for (reason in listOf("Cannot allocate listener", "Cannot configure listener timeout")) {
                receiver.listen()
                val failed = receiver.state.value
                assertEquals(context.getString(R.string.relay_listener_failed, reason), failed.message)
                assertFalse(failed.listening)
                assertEquals(0, failed.port)
                assertTrue(failed.code.isEmpty())
                assertNull("A failed listener remained owned", ownedListener.get(receiver))
                assertEquals(0, endings.get())
            }
            assertTrue("The bound listener survived its setup failure", failedSocket.isClosed)
            receiver.listen()
            assertEquals(3, attempts.get())
            assertTrue(receiver.state.value.listening)
            peer(receiver) { it.send(MirrorPacketCodec.encode(MirrorPacket.End)) }
            await("A successful retry did not end") { endings.get() == 1 }
            assertEquals(context.getString(R.string.relay_ended), receiver.state.value.message)
            assertNull("A completed listener remained owned", ownedListener.get(receiver))
        }
    }

    @Test fun replacementAfterAuthenticatedReadyCannotPublishTheOldReceiver() {
        val receiver = relay()
        val previousThreads = Thread.getAllStackTraces().keys
        receiver.listen()
        withRelayHandshake(receiver.state.value) { socket, channel ->
            val worker = Thread.getAllStackTraces().keys.single {
                it.name == "buzin-relay-listen" && it !in previousThreads
            }
            val replacement = synchronized(receiver) {
                // The real peer receives the authenticated ready packet, but
                // the worker cannot publish ownership while we hold the monitor.
                channel.send("hello".toByteArray())
                assertArrayEquals("ready".toByteArray(), channel.receive())
                await("The authenticated worker did not wait to publish ownership", 5_000) {
                    worker.state == Thread.State.BLOCKED
                }
                assertTrue(receiver.state.value.listening)
                receiver.listen()
                receiver.state.value
            }
            assertTrue(replacement.listening)
            socket.soTimeout = 5_000
            try { assertEquals(-1, socket.getInputStream().read()) } catch (_: SocketException) {}
            worker.join(5_000)
            assertFalse("The superseded authenticated worker survived", worker.isAlive)
            assertEquals(replacement, receiver.state.value)
            assertEquals(0, endings.get())
            assertTrue(packets.isEmpty())
        }
        peer(receiver) { it.send(MirrorPacketCodec.encode(MirrorPacket.End)) }
        await("The replacement peer could not complete") { endings.get() == 1 }
    }

    @Test fun queuedOldPacketCannotReachPlaybackAfterReplacement() {
        val receiver = relay()
        val previousThreads = Thread.getAllStackTraces().keys
        receiver.listen()
        peer(receiver) { channel ->
            val worker = Thread.getAllStackTraces().keys.single {
                it.name == "buzin-relay-listen" && it !in previousThreads
            }
            val oldAudio = MirrorPacket.Audio(byteArrayOf(1, 0, 2, 0), 100, 44100, 2)
            val replacement = synchronized(receiver) {
                channel.send(MirrorPacketCodec.encode(oldAudio))
                await("Old packet did not wait for ownership check", 5_000) {
                    worker.state == Thread.State.BLOCKED
                }
                assertTrue("Packet bypassed the session monitor", packets.isEmpty())
                receiver.listen()
                assertEquals(1, endings.get())
                receiver.state.value
            }
            worker.join(5_000)
            assertFalse("Retired listener did not exit", worker.isAlive)
            assertEquals(replacement, receiver.state.value)
            assertTrue("A retired packet reached shared playback", packets.isEmpty())
        }
        peer(receiver) { channel ->
            val fresh = MirrorPacket.Audio(byteArrayOf(3, 0, 4, 0), 200, 44100, 2)
            channel.send(MirrorPacketCodec.encode(fresh))
            val received = packets.poll(10, TimeUnit.SECONDS) as MirrorPacket.Audio
            assertEquals(fresh.ptsNs, received.ptsNs)
            assertArrayEquals(fresh.data, received.data)
            channel.send(MirrorPacketCodec.encode(MirrorPacket.End))
            await("New receiver did not finish") { endings.get() == 2 }
        }
    }

    @Test fun retirementWaitsForAnInFlightPlaybackDelivery() {
        val entered = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        val order = LinkedBlockingQueue<String>()
        val stopFailure = AtomicReference<Throwable?>()
        val receiver = MirrorRelay(context, {}, {
            entered.countDown()
            check(unblock.await(10, TimeUnit.SECONDS)) { "Packet delivery was never unblocked" }
            order.add("packet")
        }, { order.add("end") }, { true }).also { relays += it }
        val stop = Thread {
            runCatching { receiver.stop() }.onFailure { stopFailure.set(it) }
        }
        try {
            receiver.listen()
            peer(receiver) { channel ->
                channel.send(MirrorPacketCodec.encode(MirrorPacket.Audio(byteArrayOf(1, 0, 2, 0), 100, 44100, 2)))
                assertTrue("Playback delivery did not start", entered.await(10, TimeUnit.SECONDS))
                stop.start()
                await("Retirement did not wait for the active delivery", 5_000) {
                    stop.state == Thread.State.BLOCKED
                }
                assertTrue("End ran before delivery finished", order.isEmpty())
                unblock.countDown()
                stop.join(5_000)
                assertFalse(stop.isAlive)
                assertNull(stopFailure.get())
                assertEquals("packet", order.poll(5, TimeUnit.SECONDS))
                assertEquals("end", order.poll(5, TimeUnit.SECONDS))
                receiver.stop()
                assertTrue("Retirement ran more than once", order.isEmpty())
            }
        } finally {
            unblock.countDown()
            stop.join(5_000)
        }
    }

    @Test fun replacementDuringReceiverCompletionDeliversExactlyOneEndCallback() {
        val receiver = relay()
        val previousThreads = Thread.getAllStackTraces().keys
        receiver.listen()
        peer(receiver) { channel ->
            val worker = Thread.getAllStackTraces().keys.single {
                it.name == "buzin-relay-listen" && it !in previousThreads
            }
            val replacement = synchronized(receiver) {
                channel.send(MirrorPacketCodec.encode(MirrorPacket.End))
                await("The receiver did not wait to commit completion", 5_000) {
                    worker.state == Thread.State.BLOCKED
                }
                assertTrue("Termination was published before the owner changed", receiver.state.value.receiving)
                receiver.listen()
                assertEquals("Replacement lost the old session's end callback", 1, endings.get())
                receiver.state.value
            }
            worker.join(5_000)
            assertFalse("The completed worker survived replacement", worker.isAlive)
            assertEquals(replacement, receiver.state.value)
            assertEquals(1, endings.get())
        }
        peer(receiver) { it.send(MirrorPacketCodec.encode(MirrorPacket.End)) }
        await("The replacement peer did not finish") { endings.get() == 2 }
        assertEquals(context.getString(R.string.relay_ended), receiver.state.value.message)
    }

    @Test fun replacingAListenerWhileAwaitingProofClosesTheOldPeerAndPreservesTheNewSession() {
        val receiver = relay()
        val previousThreads = Thread.getAllStackTraces().keys
        receiver.listen()
        withRelayHandshake(receiver.state.value) { socket, _ ->
            // The salt is already read, so the old worker owns the accepted
            // socket and is waiting for the authenticated pairing proof.
            val worker = Thread.getAllStackTraces().keys.single {
                it.name == "buzin-relay-listen" && it !in previousThreads
            }
            receiver.listen()
            val replacement = receiver.state.value
            assertTrue(replacement.listening)
            assertTrue(replacement.port > 0)
            socket.soTimeout = 5_000
            try {
                assertEquals(-1, socket.getInputStream().read())
            } catch (_: SocketException) {
                // TCP reset also proves that the previous peer was closed.
            }
            worker.join(5_000)
            assertFalse("The previous listener still owns its accepted peer", worker.isAlive)
            assertEquals("The previous listener changed the replacement state", replacement, receiver.state.value)
            assertEquals(0, endings.get())
            assertTrue(packets.isEmpty())
        }
        peer(receiver) { it.send(MirrorPacketCodec.encode(MirrorPacket.End)) }
        await("The replacement listener could not authenticate") { endings.get() == 1 }
        assertEquals(context.getString(R.string.relay_ended), receiver.state.value.message)
    }

    @Test fun busyReceiverRejectsBeforeSendingPairingSalt() {
        available.set(false)
        val receiver = relay()
        receiver.listen()
        Socket("127.0.0.1", receiver.state.value.port).use { socket ->
            socket.soTimeout = 5000
            assertEquals(-1, socket.getInputStream().read())
        }
        assertTrue(receiver.state.value.listening)
        assertEquals(0, endings.get())
    }

    @Test fun receiverRechecksDisplayAvailabilityAfterThePairingProof() {
        val receiver = relay()
        receiver.listen()
        val listening = receiver.state.value
        withRelayHandshake(listening) { socket, channel ->
            available.set(false)
            channel.send("hello".toByteArray())
            assertEquals(-1, socket.getInputStream().read())
        }
        assertEquals(listening, receiver.state.value)
        assertEquals(0, endings.get())
        assertTrue(packets.isEmpty())

        available.set(true)
        peer(receiver) { it.send(MirrorPacketCodec.encode(MirrorPacket.End)) }
        await("An available receiver did not accept the next pairing") { endings.get() == 1 }
    }

    @Test fun rejectedPairingsExpireTheListenerAndItCanStartAgain() {
        available.set(false)
        val receiver = relay()
        receiver.listen()
        val originalPort = receiver.state.value.port
        repeat(8) {
            Socket("127.0.0.1", originalPort).use { socket ->
                socket.soTimeout = 5000
                assertEquals(-1, socket.getInputStream().read())
            }
        }
        await("Listener did not expire after eight failed pairings") {
            !receiver.state.value.listening && receiver.state.value.message == context.getString(R.string.relay_new_code)
        }
        assertEquals(0, endings.get())
        assertTrue(packets.isEmpty())

        available.set(true)
        receiver.listen()
        peer(receiver) { it.send(MirrorPacketCodec.encode(MirrorPacket.End)) }
        await("Restarted listener did not finish") { endings.get() == 1 }
    }

    @Test fun newLocalStreamTerminatesAuthenticatedRelayWithoutDeliveringItsPacket() {
        val receiver = relay()
        receiver.listen()
        peer(receiver) { channel ->
            available.set(false)
            channel.send(MirrorPacketCodec.encode(MirrorPacket.Audio(byteArrayOf(0, 0, 0, 0), 1)))
            await("Takeover did not end relay") { endings.get() == 1 }
        }
        assertFalse(receiver.state.value.receiving)
        assertTrue(receiver.state.value.message.contains(context.getString(R.string.relay_mirroring_took_over)))
        assertTrue(packets.isEmpty())
    }

    @Test fun invalidAuthenticatedPacketReportsFailureAndEnds() {
        val receiver = relay()
        receiver.listen()
        peer(receiver) { channel ->
            channel.send(byteArrayOf(99))
            await("Malformed packet did not terminate receiver") { endings.get() == 1 }
        }
        assertFalse(receiver.state.value.receiving)
        assertNotEquals(context.getString(R.string.relay_ended), receiver.state.value.message)
        assertTrue(packets.isEmpty())
    }

    @Test fun senderValidatesPortAndRejectsLoopbackAndPublicDestinations() {
        val sender = relay()
        for ((host, port) in listOf("" to 1, " " to 1, "127.0.0.1" to 0, "127.0.0.1" to 65536)) {
            assertThrows(IllegalArgumentException::class.java) { sender.connect(host, port, "ABCDEFGHIJKL") }
        }
        for (host in listOf("127.0.0.1", "192.0.2.1")) {
            sender.connect(host, 12345, "ABCDEFGHIJKL")
            await("Unsafe destination did not fail") {
                sender.state.value.message.contains(context.getString(R.string.relay_use_local_ip))
            }
            assertFalse(sender.state.value.sending)
        }
        sender.offer(MirrorPacket.End)
        sender.stop()
        assertEquals(MirrorRelay.State(), sender.state.value)
    }

    @Test fun pairedSenderAndReceiverTransferVideoOnTheEmulatorLocalInterface() {
        val address = localAddress()
        val receiver = relay()
        receiver.listen()
        val sender = relay()
        sender.connect(address.hostAddress!!, receiver.state.value.port, receiver.state.value.code)
        // Two real PBKDF2 derivations run concurrently on a software-emulated CPU.
        await("Sender did not authenticate on local interface", 45_000) { sender.state.value.sending }
        val video = MirrorPacket.Video(byteArrayOf(0, 0, 0, 1, 5), 9876, 640, 480, false)
        sender.offer(video)
        val received = packets.poll(15, TimeUnit.SECONDS) as MirrorPacket.Video
        assertArrayEquals(video.data, received.data)
        assertEquals(video.ptsNs, received.ptsNs)
        assertEquals(video.width, received.width)
        assertEquals(video.height, received.height)
        assertEquals(video.hevc, received.hevc)
        sender.offer(MirrorPacket.End)
        await("Paired session did not end") { !sender.state.value.sending && endings.get() == 1 }
    }

    @Test fun switchingToReceiveClosesPendingPairingWithoutReplacingTheNewListenerState() {
        val address = localAddress()
        val relay = relay()
        val previousThreads = Thread.getAllStackTraces().keys
        ServerSocket(0, 1, address).use { peer ->
            peer.soTimeout = 10_000
            relay.connect(requireNotNull(address.hostAddress), peer.localPort, "ABCDEFGHIJKL")
            peer.accept().use { socket ->
                socket.soTimeout = 5_000
                val input = DataInputStream(socket.getInputStream())
                val magic = ByteArray(SecureMirrorChannel.MAGIC.size).also(input::readFully)
                assertArrayEquals(SecureMirrorChannel.MAGIC, magic)
                val sender = Thread.getAllStackTraces().keys.single {
                    it.name == "buzin-relay-send" && it !in previousThreads
                }

                relay.listen()
                val receiving = relay.state.value
                assertTrue(receiving.listening)
                assertTrue(receiving.port > 0)
                assertEquals(-1, input.read())
                sender.join(5_000)
                assertFalse("The previous pairing still has a sender thread", sender.isAlive)
                assertEquals(receiving, relay.state.value)
            }
        }
    }

    @Test fun switchingToReceiveWhileResolvingDoesNotConnectTheOldSender() {
        val address = localAddress()
        val resolving = CountDownLatch(1)
        val resumeResolution = CountDownLatch(1)
        val previousThreads = Thread.getAllStackTraces().keys
        val relay = relay { host ->
            check(host == "pending-relay.test")
            resolving.countDown()
            check(resumeResolution.await(15, TimeUnit.SECONDS))
            address
        }
        ServerSocket(0, 1, address).use { oldPeer ->
            try {
                relay.connect("pending-relay.test", oldPeer.localPort, "ABCDEFGHIJKL")
                assertTrue("The sender did not begin resolving", resolving.await(10, TimeUnit.SECONDS))
                val sender = Thread.getAllStackTraces().keys.single {
                    it.name == "buzin-relay-send" && it !in previousThreads
                }

                relay.listen()
                val replacement = relay.state.value
                assertTrue(replacement.listening)
                resumeResolution.countDown()
                sender.join(5_000)
                assertFalse("The sender continued pairing after it was replaced", sender.isAlive)
                oldPeer.soTimeout = 500
                assertThrows(SocketTimeoutException::class.java) { oldPeer.accept().close() }
                assertEquals(replacement, relay.state.value)
            } finally {
                resumeResolution.countDown()
            }
        }
    }

    @Test fun replacementAfterReadyCannotPublishOldSenderOrReuseItsQueue() {
        val address = localAddress()
        val code = "ABCDEFGHIJKL"
        val sender = relay()
        val previousThreads = Thread.getAllStackTraces().keys
        val queue = MirrorRelay::class.java.getDeclaredField("queue").apply { isAccessible = true }
        ServerSocket(0, 1, address).use { server ->
            server.soTimeout = 10_000
            sender.connect(requireNotNull(address.hostAddress), server.localPort, code)
            val oldQueue = queue.get(sender)
            server.accept().use { socket ->
                socket.soTimeout = 15_000
                val channel = senderChannel(socket, code)
                val worker = Thread.getAllStackTraces().keys.single {
                    it.name == "buzin-relay-send" && it !in previousThreads
                }
                val replacement = synchronized(sender) {
                    channel.send("ready".toByteArray())
                    await("The sender did not wait to publish ownership", 5_000) { worker.state == Thread.State.BLOCKED }
                    assertFalse("Old sender published ownership before the commit", sender.state.value.sending)
                    sender.connect(requireNotNull(address.hostAddress), server.localPort, code)
                    assertNotSame("The replacement inherited the old worker's queue", oldQueue, queue.get(sender))
                    sender.state.value
                }
                worker.join(5_000)
                assertFalse("The superseded sender still owns its peer", worker.isAlive)
                assertEquals(replacement, sender.state.value)
                socket.soTimeout = 5_000
                try { assertEquals(-1, socket.getInputStream().read()) } catch (_: SocketException) {}
            }
            server.accept().use { socket ->
                socket.soTimeout = 15_000
                val channel = senderChannel(socket, code)
                channel.send("ready".toByteArray())
                await("The replacement did not authenticate") { sender.state.value.sending }
                val video = MirrorPacket.Video(byteArrayOf(0, 0, 0, 1, 5), 42, 640, 480, false)
                sender.offer(video)
                fun nextPacket() = generateSequence(channel::receive).take(5).first { it.isNotEmpty() }
                assertArrayEquals(MirrorPacketCodec.encode(video), nextPacket())
                sender.offer(MirrorPacket.End)
                assertEquals(MirrorPacket.End, MirrorPacketCodec.decode(nextPacket()))
                await("The replacement sender did not finish") {
                    sender.state.value == MirrorRelay.State(message = context.getString(R.string.relay_ended))
                }
            }
            assertEquals(0, endings.get())
        }
    }

    @Test fun senderRecoversFromRejectedPairingAndSendsKeepaliveBeforeVideo() {
        val address = localAddress()
        val code = "ABCDEFGHIJKL"
        val sender = relay()
        ServerSocket(0, 1, address).use { server ->
            server.soTimeout = 10_000
            fun connect(respond: (SecureMirrorChannel) -> Unit) {
                sender.connect(requireNotNull(address.hostAddress), server.localPort, code)
                server.accept().use { socket ->
                    socket.soTimeout = 15_000
                    respond(senderChannel(socket, code))
                }
            }

            connect { it.send("rejected".toByteArray()) }
            await("Rejected pairing did not report an error") {
                !sender.state.value.sending && sender.state.value.message.contains(context.getString(R.string.relay_bad_code))
            }
            connect { channel ->
                channel.send("ready".toByteArray())
                await("Retry did not become active") { sender.state.value.sending }
                assertArrayEquals(ByteArray(0), channel.receive())
                val video = MirrorPacket.Video(byteArrayOf(0, 0, 0, 1, 5), 9876, 640, 480, false)
                sender.offer(video)
                fun receivePacket() = generateSequence(channel::receive).take(5).first { it.isNotEmpty() }
                val frame = receivePacket()
                assertArrayEquals(MirrorPacketCodec.encode(video), frame)
                sender.offer(MirrorPacket.End)
                val end = receivePacket()
                assertEquals(MirrorPacket.End, MirrorPacketCodec.decode(end))
                await("Retried sender did not finish cleanly") {
                    !sender.state.value.sending && sender.state.value.message == context.getString(R.string.relay_ended)
                }
            }
        }
    }

    @Test fun senderReportsAnAbortedAuthenticatedTransportAndCanReconnect() {
        val address = localAddress()
        val code = "ABCDEFGHIJKL"
        val sender = relay()
        val previousThreads = Thread.getAllStackTraces().keys
        ServerSocket(0, 1, address).use { server ->
            server.soTimeout = 10_000
            sender.connect(requireNotNull(address.hostAddress), server.localPort, code)
            lateinit var worker: Thread
            server.accept().use { socket ->
                socket.soTimeout = 15_000
                val channel = senderChannel(socket, code)
                channel.send("ready".toByteArray())
                await("Sender did not authenticate") { sender.state.value.sending }
                worker = Thread.getAllStackTraces().keys.single {
                    it.name == "buzin-relay-send" && it !in previousThreads
                }
                // Reset the authenticated TCP transport rather than providing
                // a normal End packet. The real sender must report a failure.
                socket.setSoLinger(true, 0)
            }
            sender.offer(MirrorPacket.Video(byteArrayOf(0, 0, 0, 1, 5), 1, 640, 480, false))
            val failedPrefix = context.getString(R.string.relay_send_failed, "")
            await("The aborted transport did not end with a failure") {
                !sender.state.value.sending && sender.state.value.message.startsWith(failedPrefix)
            }
            worker.join(5_000)
            assertFalse("The failed sender survived its disconnected peer", worker.isAlive)

            sender.connect(requireNotNull(address.hostAddress), server.localPort, code)
            server.accept().use { socket ->
                socket.soTimeout = 15_000
                val channel = senderChannel(socket, code)
                channel.send("ready".toByteArray())
                await("The sender could not reconnect after a transport failure") { sender.state.value.sending }
                sender.offer(MirrorPacket.End)
                val packet = generateSequence(channel::receive).take(5).first { it.isNotEmpty() }
                assertEquals(MirrorPacket.End, MirrorPacketCodec.decode(packet))
                await("The replacement session did not end normally") {
                    !sender.state.value.sending && sender.state.value.message == context.getString(R.string.relay_ended)
                }
            }
            assertTrue(packets.isEmpty())
        }
    }

    @Test fun senderStopsAndReportsBackpressureWhenThePeerStopsReading() {
        val address = localAddress()
        val code = "ABCDEFGHIJKL"
        val sender = relay()
        val previousThreads = Thread.getAllStackTraces().keys
        ServerSocket().use { server ->
            server.bind(InetSocketAddress(address, 0), 1)
            server.soTimeout = 10_000
            sender.connect(requireNotNull(address.hostAddress), server.localPort, code)
            server.accept().use { peer ->
                peer.soTimeout = 10_000
                val channel = senderChannel(peer, code)
                // Limit the video transfer only after the authenticated hello has arrived.
                peer.receiveBufferSize = 1024
                peer.soTimeout = 5_000
                val outbound = MirrorRelay::class.java.getDeclaredField("socket").apply { isAccessible = true }
                    .get(sender) as Socket
                outbound.sendBufferSize = 8192
                channel.send("ready".toByteArray())
                await("The sender did not authenticate") { sender.state.value.sending }
                val worker = Thread.getAllStackTraces().keys.single {
                    it.name == "buzin-relay-send" && it !in previousThreads
                }

                val video = MirrorPacket.Video(ByteArray(1024 * 1024), 0L, 640, 480, false)
                sender.offer(video)
                // Read only the encrypted frame header. The constrained peer
                // cannot accept the complete frame until it starts reading again.
                val input = DataInputStream(peer.getInputStream())
                var length = input.readInt()
                repeat(4) {
                    if (length != 16) return@repeat
                    input.readFully(ByteArray(8 + 12 + length)) // sequence, nonce and empty keepalive tag
                    length = input.readInt()
                }
                assertTrue("The worker did not start sending the video", length > video.data.size)
                repeat(121) { sender.offer(video) }

                val failure = MirrorRelay.State(message = context.getString(R.string.relay_slow_network))
                await("The sender did not stop on a full queue") { sender.state.value == failure }
                assertTrue("Queue overflow did not close the actual outbound socket", outbound.isClosed)
                worker.join(5_000)
                assertFalse("The blocked sender worker still owns its socket; stack=${worker.stackTrace.toList()}", worker.isAlive)
                assertEquals("The old worker overwrote the slow-network message", failure, sender.state.value)
            }
        }
    }

    private fun senderChannel(socket: Socket, code: String): SecureMirrorChannel {
        val input = DataInputStream(socket.getInputStream())
        val output = socket.getOutputStream()
        val magic = ByteArray(SecureMirrorChannel.MAGIC.size).also(input::readFully)
        assertArrayEquals(SecureMirrorChannel.MAGIC, magic)
        val salt = ByteArray(16) { it.toByte() }
        output.write(salt)
        output.flush()
        return SecureMirrorChannel(input, output, SecureMirrorChannel.deriveKey(code, salt)).also { channel ->
            assertArrayEquals("hello".toByteArray(), channel.receive())
        }
    }

    private fun localAddress() = NetworkInterface.getNetworkInterfaces().toList()
        .flatMap { it.inetAddresses.toList() }
        .first { it is Inet4Address && it.isSiteLocalAddress && !it.isLoopbackAddress }
}
