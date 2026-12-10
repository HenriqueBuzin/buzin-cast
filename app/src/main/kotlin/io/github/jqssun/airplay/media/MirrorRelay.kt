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
) {
    data class State(val sending: Boolean = false, val receiving: Boolean = false, val listening: Boolean = false,
                     val code: String = "", val port: Int = 0, val message: String = "")
    private val mutable = MutableStateFlow(State())
    val state = mutable.asStateFlow()
    private val queue = ArrayBlockingQueue<MirrorPacket>(120)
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

    @Synchronized fun listen() {
        stop()
        val current = ++generation
        alive.set(true)
        val pairing = code()
        try {
            server = ServerSocket(0).apply { soTimeout = 1000 }
            mutable.value = State(listening = true, code = pairing, port = server!!.localPort,
                message = context.getString(R.string.relay_waiting_peer))
        } catch (e: Exception) {
            mutable.value = State(message = context.getString(R.string.relay_listener_failed, e.localizedMessage.orEmpty()))
            alive.set(false)
            return
        }
        val listener = server!!
        Thread({
            var authenticated = false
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
                        mutable.value = State(receiving = true, message = context.getString(R.string.relay_receiving_peer, peer.inetAddress.hostAddress))
                        changed()
                        peer.soTimeout = 15000
                        while (alive.get() && current == generation) {
                            val bytes = channel.receive()
                            if (bytes.isEmpty()) continue // authenticated keepalive while waiting for AirPlay
                            val packet = MirrorPacketCodec.decode(bytes)
                            if (packet == MirrorPacket.End) break
                            check(canReceive()) { context.getString(R.string.relay_mirroring_took_over) }
                            incoming(packet)
                        }
                        break
                    } catch (e: Exception) {
                        if (authenticated) throw e
                    } finally { runCatching { peer.close() } }
                }
                if (current == generation) {
                    mutable.value = State(message = context.getString(if (authenticated) R.string.relay_ended else R.string.relay_new_code))
                }
            } catch (e: Exception) {
                if (current == generation) mutable.value = State(message = context.getString(R.string.relay_receive_failed, e.localizedMessage.orEmpty()))
            }
            finally {
                runCatching { listener.close() }
                if (current == generation) { alive.set(false); changed(); if (authenticated) ended() }
            }
        }, "buzin-relay-listen").apply { start() }
    }

    @Synchronized fun connect(host: String, port: Int, code: String) {
        stop()
        require(port in 1..65535 && host.isNotBlank())
        val current = ++generation
        alive.set(true); queue.clear()
        mutable.value = State(message = context.getString(R.string.relay_connecting))
        Thread({
            var peerToClose: Socket? = null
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
                if (!alive.get() || current != generation) return@Thread
                mutable.value = State(sending = true, message = context.getString(R.string.relay_connected))
                changed()
                while (alive.get() && current == generation) {
                    val packet = queue.poll(1000, java.util.concurrent.TimeUnit.MILLISECONDS)
                    if (packet == null) { channel.send(ByteArray(0)); continue }
                    channel.send(MirrorPacketCodec.encode(packet))
                    if (packet == MirrorPacket.End) break
                }
            } catch (e: Exception) {
                if (current == generation) mutable.value = State(message = context.getString(R.string.relay_send_failed, e.localizedMessage.orEmpty()))
            }
            finally {
                runCatching { peerToClose?.close() }
                if (current == generation) {
                    alive.set(false); runCatching { socket?.close() }
                    mutable.value = State(message = mutable.value.message.takeIf { !mutable.value.sending } ?: context.getString(R.string.relay_ended))
                    queue.clear(); changed()
                }
            }
        }, "buzin-relay-send").apply { start() }
    }

    fun offer(packet: MirrorPacket) {
        if (mutable.value.sending && !queue.offer(packet)) {
            stop(); mutable.value = State(message = context.getString(R.string.relay_slow_network))
        }
    }
    @Synchronized fun stop() {
        generation++; alive.set(false)
        val receiving = mutable.value.receiving
        runCatching { socket?.close() }; runCatching { server?.close() }
        socket = null; server = null; queue.clear(); mutable.value = State()
        changed(); if (receiving) ended()
    }
}
