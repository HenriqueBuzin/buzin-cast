package io.leancast.app

import io.leancast.domain.ssdp.SsdpIdentity
import io.leancast.domain.ssdp.SsdpInbound
import io.leancast.domain.ssdp.SsdpMessageParser
import io.leancast.domain.ssdp.SsdpResponder
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * SSDP network agent: joins the multicast group, answers M-SEARCHes with
 * MX-paced unicast replies, and multicasts alive/byebye notifications.
 */
class SsdpAgent internal constructor(
    private val identity: SsdpIdentity,
    private val responder: SsdpResponder = SsdpResponder(identity),
    private val network: NetworkInterface? = null,
    private val newScheduler: () -> ScheduledExecutorService,
) {
    constructor(
        identity: SsdpIdentity,
        responder: SsdpResponder = SsdpResponder(identity),
        network: NetworkInterface? = null,
    ) : this(identity, responder, network, { Executors.newSingleThreadScheduledExecutor() })

    private class Session(val socket: MulticastSocket, val scheduler: ScheduledExecutorService) {
        var listener: Thread? = null
    }
    @Volatile private var session: Session? = null

    @Synchronized
    fun start() {
        if (session != null) return
        require(identity.maxAgeSeconds > 0)
        val group = InetAddress.getByName(GROUP)
        val sock = MulticastSocket(null)
        var created: Session? = null
        try {
            sock.reuseAddress = true
            sock.bind(InetSocketAddress(PORT))
            if (network == null) {
                sock.joinGroup(group)
            } else {
                sock.networkInterface = network
                sock.joinGroup(InetSocketAddress(group, PORT), network)
            }
            val active = Session(sock, newScheduler())
            created = active
            session = active

            // UPnP recommends several announcements at startup.
            repeat(3) { burst ->
                active.scheduler.schedule({
                    ifCurrent(active) { multicast(responder.aliveMessages(), sock, group) }
                }, burst * 350L, TimeUnit.MILLISECONDS)
            }
            // Periodic refresh at max-age/2, including a one-second max age.
            val refreshMs = identity.maxAgeSeconds * 500L
            active.scheduler.scheduleAtFixedRate(
                { ifCurrent(active) { multicast(responder.aliveMessages(), sock, group) } },
                refreshMs, refreshMs, TimeUnit.MILLISECONDS,
            )

            active.listener = Thread({
                val buf = ByteArray(2048)
                while (session === active && !sock.isClosed) {
                    try {
                        val packet = DatagramPacket(buf, buf.size)
                        sock.receive(packet)
                        if (session !== active) break
                        if (packet.address.isLoopbackAddress) continue
                        val copy = packet.data.copyOf(packet.length)
                        when (val msg = SsdpMessageParser.parse(copy, packet.address, packet.port)) {
                            is SsdpInbound.MSearch -> scheduleResponses(msg, active)
                            is SsdpInbound.Ignored -> Unit
                        }
                    } catch (_: Exception) {
                        if (session !== active || sock.isClosed) break
                    }
                }
            }, "ssdp-listener").apply { isDaemon = true; start() }
        } catch (e: Exception) {
            session = null
            created?.scheduler?.shutdownNow()
            sock.close()
            throw e
        }
    }

    @Synchronized
    fun stop() {
        val active = session ?: return
        session = null
        // Retire the session and cancel its work before the final goodbye.
        // ifCurrent uses this monitor, so no old scheduled send can follow it.
        active.scheduler.shutdownNow()
        try {
            runCatching {
                val group = InetAddress.getByName(GROUP)
                multicast(responder.byebyeMessages(), active.socket, group)
            }
        } finally {
            active.listener?.interrupt()
            active.socket.close()
        }
    }

    @Synchronized
    private fun ifCurrent(active: Session, action: () -> Unit) {
        if (session === active) action()
    }

    private fun scheduleResponses(msg: SsdpInbound.MSearch, active: Session) {
        val responses = responder.responsesFor(msg)
        if (responses.isEmpty()) return
        val delayMs = responder.responseDelayMs(msg.mxSeconds)
        active.scheduler.schedule({
            ifCurrent(active) {
                responses.forEach { bytes ->
                    runCatching {
                        val target = InetSocketAddress(msg.from, msg.fromPort)
                        active.socket.send(DatagramPacket(bytes, bytes.size, target))
                    }
                }
            }
        }, delayMs, TimeUnit.MILLISECONDS)
    }

    private fun multicast(messages: List<ByteArray>, sock: MulticastSocket, group: InetAddress) {
        messages.forEach { bytes ->
            runCatching {
                sock.send(DatagramPacket(bytes, bytes.size, group, PORT))
            }
        }
    }

    companion object {
        const val GROUP = "239.255.255.250"
        const val PORT = 1900
    }
}
