package io.github.jqssun.airplay.media

import android.content.Context
import io.buzincast.media.*
import io.github.jqssun.airplay.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.*
import java.net.*
import java.security.SecureRandom
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean

/** One authenticated peer per session, opt-in. Packet transport is Buzin-specific. */
class MirrorRelay @JvmOverloads constructor(
    private val context: Context,
    private val changed: () -> Unit,
    private val incoming: (MirrorPacket) -> Unit,
    private val ended: () -> Unit,
    private val canReceive: () -> Boolean,
    private val resolveHost: (String) -> InetAddress = InetAddress::getByName,
    private val openListener: () -> ServerSocket = { ServerSocket(0) },
) {
    data class State(val sending: Boolean = false, val receiving: Boolean = false, val listening: Boolean = false,
                     val code: String = "", val port: Int = 0, val message: String = "")
    private val mutable = MutableStateFlow(State())
    val state = mutable.asStateFlow()
    private var queue = ArrayBlockingQueue<MirrorPacket>(120)
    private var server: ServerSocket? = null
    private var socket: Socket? = null
    private val alive = AtomicBoolean(false)
    private val random = SecureRandom()
    @Volatile private var generation = 0
    private fun code() = (1..12).map { "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"[random.nextInt(32)] }.joinToString("")

    @Synchronized private fun registerPeer(session: Int, peer: Socket): Boolean {
        if (session != generation) return false
        socket = peer
        return true
    }

    // Network I/O remains outside the monitor. Only publication and teardown
    // of the currently owned session may mutate the shared state and callbacks.
    @Synchronized private fun publishActive(session: Int, next: State): Boolean {
        if (session != generation || !alive.get()) return false
        mutable.value = next
        changed()
        return true
    }

    // The network read/decode happens outside the monitor. Delivery and
    // retirement must be ordered, otherwise an old frame can reach the
    // shared playback owner after stop() has already retired it.
    @Synchronized private fun deliver(session: Int, packet: MirrorPacket): Boolean {
        if (session != generation || !alive.get()) return false
        check(canReceive()) { context.getString(R.string.relay_mirroring_took_over) }
        incoming(packet)
        return true
    }

    @Synchronized private fun finishCurrent(session: Int, message: String) {
        if (session != generation) return
        val receiving = mutable.value.receiving
        alive.set(false)
        socket = null; server = null; queue.clear()
        mutable.value = State(message = message)
        changed()
        if (receiving) ended()
    }

    @Synchronized fun listen() {
        stop()
        val current = ++generation
        alive.set(true)
        val pairing = code()
        val listener = try {
            openListener().also {
                server = it
                it.soTimeout = 1000
                mutable.value = State(listening = true, code = pairing, port = it.localPort,
                    message = context.getString(R.string.relay_waiting_peer))
            }
        } catch (e: Exception) {
            runCatching { server?.close() }; server = null
            mutable.value = State(message = context.getString(R.string.relay_listener_failed, e.localizedMessage.orEmpty()))
            alive.set(false)
            changed()
            return
        }
        Thread({
            var authenticated = false
            var failure: String? = null
            val deadline = System.currentTimeMillis() + 300_000
            var attempts = 0
            try {
                while (alive.get() && current == generation && System.currentTimeMillis() < deadline && attempts < 8) {
                    val peer = try { listener.accept() } catch (_: SocketTimeoutException) { continue }
                    attempts++
                    try {
                        if (!registerPeer(current, peer)) break
                        peer.soTimeout = 8000
                        check(canReceive()) { context.getString(R.string.relay_other_stream) }
                        val input = DataInputStream(peer.getInputStream()); val output = DataOutputStream(peer.getOutputStream())
                        val magic = ByteArray(8).also(input::readFully); require(magic.contentEquals(SecureMirrorChannel.MAGIC))
                        val salt = ByteArray(16).also(random::nextBytes); output.write(salt); output.flush()
                        val channel = SecureMirrorChannel(input, output, SecureMirrorChannel.deriveKey(pairing, salt))
                        require(channel.receive().contentEquals("hello".toByteArray()))
                        check(canReceive())
                        channel.send("ready".toByteArray()); authenticated = true
                        if (!publishActive(current, State(receiving = true,
                                message = context.getString(R.string.relay_receiving_peer, peer.inetAddress.hostAddress)))) break
                        peer.soTimeout = 15000
                        while (alive.get() && current == generation) {
                            val bytes = channel.receive()
                            if (bytes.isEmpty()) continue // authenticated keepalive while waiting for AirPlay
                            val packet = MirrorPacketCodec.decode(bytes)
                            if (packet == MirrorPacket.End || !deliver(current, packet)) break
                        }
                        break
                    } catch (e: Exception) {
                        if (authenticated) throw e
                    } finally { runCatching { peer.close() } }
                }
            } catch (e: Exception) {
                failure = context.getString(R.string.relay_receive_failed, e.localizedMessage.orEmpty())
            }
            finally {
                runCatching { listener.close() }
                finishCurrent(current, failure ?: context.getString(if (authenticated) R.string.relay_ended else R.string.relay_new_code))
            }
        }, "buzin-relay-listen").apply { start() }
    }

    @Synchronized fun connect(host: String, port: Int, code: String) {
        stop()
        require(port in 1..65535 && host.isNotBlank())
        val current = ++generation
        alive.set(true)
        // An old worker may still be blocked in poll() after stop(). Give each
        // sender its own queue so it cannot consume a new sender's packets.
        val pending = ArrayBlockingQueue<MirrorPacket>(120)
        queue = pending
        mutable.value = State(message = context.getString(R.string.relay_connecting))
        Thread({
            var peerToClose: Socket? = null
            var failure: String? = null
            try {
                val address = resolveHost(host)
                require(address.isSiteLocalAddress && !address.isLoopbackAddress) { context.getString(R.string.relay_use_local_ip) }
                val peer = Socket()
                peerToClose = peer
                if (!registerPeer(current, peer)) return@Thread
                peer.connect(InetSocketAddress(address, port), 5000); peer.soTimeout = 8000
                peer.tcpNoDelay = true
                val output = DataOutputStream(peer.getOutputStream()); val input = DataInputStream(peer.getInputStream())
                output.write(SecureMirrorChannel.MAGIC); output.flush()
                val salt = ByteArray(16).also(input::readFully)
                val channel = SecureMirrorChannel(input, output, SecureMirrorChannel.deriveKey(code, salt))
                channel.send("hello".toByteArray())
                require(channel.receive().contentEquals("ready".toByteArray())) { context.getString(R.string.relay_bad_code) }
                if (!publishActive(current, State(sending = true, message = context.getString(R.string.relay_connected)))) return@Thread
                while (alive.get() && current == generation) {
                    val packet = pending.poll(1000, java.util.concurrent.TimeUnit.MILLISECONDS)
                    if (!alive.get() || current != generation) break
                    if (packet == null) { channel.send(ByteArray(0)); continue }
                    channel.send(MirrorPacketCodec.encode(packet))
                    if (packet == MirrorPacket.End) break
                }
            } catch (e: Exception) {
                failure = context.getString(R.string.relay_send_failed, e.localizedMessage.orEmpty())
            }
            finally {
                runCatching { peerToClose?.close() }
                pending.clear()
                finishCurrent(current, failure ?: context.getString(R.string.relay_ended))
            }
        }, "buzin-relay-send").apply { start() }
    }

    @Synchronized fun offer(packet: MirrorPacket) {
        if (mutable.value.sending && !queue.offer(packet)) {
            stopCurrent(context.getString(R.string.relay_slow_network))
        }
    }

    @Synchronized fun stop() = stopCurrent("")

    // Called only under this relay's monitor, including queue-overflow stop.
    private fun stopCurrent(message: String) {
        generation++; alive.set(false)
        val receiving = mutable.value.receiving
        // A blocked native read/write may still hold the socket descriptor
        // on older Android kernels even after close() retires the Java owner.
        // Shut down both directions explicitly before closing so a peer
        // which stops reading cannot retain the sender worker indefinitely.
        socket?.let { peer ->
            runCatching { peer.shutdownOutput() }
            runCatching { peer.shutdownInput() }
            runCatching { peer.close() }
        }
        runCatching { server?.close() }
        socket = null; server = null; queue.clear(); mutable.value = State(message = message)
        changed(); if (receiving) ended()
    }
}
