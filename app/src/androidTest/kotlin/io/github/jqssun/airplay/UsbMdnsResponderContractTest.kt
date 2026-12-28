package io.github.jqssun.airplay

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jqssun.airplay.discovery.MdnsService
import io.github.jqssun.airplay.discovery.UsbMdnsAdvertiser
import io.leancast.app.Net
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.*

/** Actual responder methods; unicast uses emulator loopback, multicast is captured. */
@RunWith(AndroidJUnit4::class)
class UsbMdnsResponderContractTest {
    private val fixtures = mutableListOf<Fixture>()
    private val address = InetAddress.getByName("127.0.0.1") as Inet4Address
    private val service = MdnsService("TV", "_airplay._tcp", 7000,
        linkedMapOf("model" to "Buzin", "unicode" to "é".repeat(200)))
    private val second = MdnsService("Audio", "_raop._tcp", 5000, emptyMap())
    private val instance get() = listOf("TV", "_airplay", "_tcp", "local")

    private class CapturedSocket : MulticastSocket(null as SocketAddress?) {
        val sent = mutableListOf<ByteArray>()
        override fun send(packet: DatagramPacket) {
            if (isClosed) throw SocketException("closed fixture socket")
            sent += packet.data.copyOfRange(packet.offset, packet.offset + packet.length)
        }
    }
    private inner class Fixture(
        val socket: MulticastSocket,
        onLink: (String?, Inet4Address?) -> Unit,
        bindPort: Int = 5353,
        findLink: (() -> Pair<NetworkInterface, InterfaceAddress>?)? = null,
    ) {
        val advertiser = if (findLink == null) UsbMdnsAdvertiser(listOf(service, second), onLink)
            else UsbMdnsAdvertiser(listOf(service, second), onLink, findLink, bindPort)
        val link: Any
        init {
            val type = advertiser.javaClass.declaredClasses.single { it.simpleName == "Link" }
            link = type.declaredConstructors.single().apply { isAccessible = true }
                .newInstance("usb-test", address, -0x1000000, socket)
        }
        fun call(name: String, vararg args: Any): Any? = advertiser.javaClass.declaredMethods
            .single { it.name == name }.apply { isAccessible = true }.invoke(advertiser, *args)
        fun state(name: String) {
            val field = advertiser.javaClass.getDeclaredField("state").apply { isAccessible = true }
            field.set(advertiser, requireNotNull(field.type.enumConstants).single { (it as Enum<*>).name == name })
        }
        fun state(): String = (advertiser.javaClass.getDeclaredField("state").apply { isAccessible = true }
            .get(advertiser) as Enum<*>).name
        fun timestamp(name: String): Long = advertiser.javaClass.getDeclaredField(name).apply { isAccessible = true }
            .getLong(advertiser)
        @Suppress("UNCHECKED_CAST")
        fun host() = advertiser.javaClass.getDeclaredField("host").apply { isAccessible = true }
            .get(advertiser) as List<String>
        fun packet(bytes: ByteArray, source: InetAddress = address, port: Int = 5353) =
            call("_onPacket", link, DatagramPacket(bytes, bytes.size, source, port))
    }
    private fun fixture(
        socket: MulticastSocket = CapturedSocket(),
        onLink: (String?, Inet4Address?) -> Unit = { _, _ -> },
    ) = Fixture(socket, onLink).also { fixtures += it }
    private fun bytes(body: DataOutputStream.() -> Unit): ByteArray = ByteArrayOutputStream().also {
        DataOutputStream(it).apply(body).flush()
    }.toByteArray()
    private fun DataOutputStream.name(labels: List<String>) {
        for (label in labels) { val encoded = label.toByteArray(); writeByte(encoded.size); write(encoded) }
        writeByte(0)
    }
    private fun query(vararg questions: Pair<List<String>, Int>, authority: Int = 0) = bytes {
        writeShort(0x6a70); writeShort(0); writeShort(questions.size)
        writeShort(0); writeShort(authority); writeShort(0)
        for ((labels, type) in questions) { name(labels); writeShort(type); writeShort(1) }
    }
    private fun foreign(target: List<String>, ttl: Int = 120, owner: List<String> = instance) = bytes {
        writeShort(0); writeShort(0x8400); writeShort(0); writeShort(1); writeShort(0); writeShort(0)
        name(owner); writeShort(33); writeShort(0x8001); writeInt(ttl)
        val payload = bytes { writeShort(0); writeShort(0); writeShort(7000); name(target) }
        writeShort(payload.size); write(payload)
    }
    private data class Record(val name: List<String>, val type: Int, val clazz: Int, val ttl: Int, val data: ByteArray)
    private data class Reply(val id: Int, val questions: Int, val answers: Int, val extras: Int, val records: List<Record>)
    private fun readName(input: DataInputStream): List<String> {
        val labels = mutableListOf<String>()
        while (true) {
            val length = input.readUnsignedByte()
            if (length == 0) return labels
            assertTrue("Response emitted an invalid label", length <= 63)
            val bytes = ByteArray(length); input.readFully(bytes); labels += bytes.toString(Charsets.UTF_8)
        }
    }
    private fun reply(data: ByteArray): Reply {
        val input = DataInputStream(ByteArrayInputStream(data))
        val id = input.readUnsignedShort(); assertEquals(0x8400, input.readUnsignedShort())
        val questions = input.readUnsignedShort(); val answers = input.readUnsignedShort()
        assertEquals(0, input.readUnsignedShort()); val extras = input.readUnsignedShort()
        repeat(questions) { readName(input); input.readUnsignedShort(); input.readUnsignedShort() }
        val records = (0 until answers + extras).map {
            val name = readName(input); val type = input.readUnsignedShort(); val clazz = input.readUnsignedShort()
            val ttl = input.readInt(); val payload = ByteArray(input.readUnsignedShort()); input.readFully(payload)
            Record(name, type, clazz, ttl, payload)
        }
        assertEquals("Trailing unparsed DNS data", 0, input.available())
        return Reply(id, questions, answers, extras, records)
    }
    @After fun cleanup() {
        fixtures.forEach { it.advertiser.stop(); it.socket.close() }
        if (runCatching { Class.forName("org.jacoco.agent.rt.RT") }.isSuccess)
            DebugCoverage.dump(InstrumentationRegistry.getInstrumentation().targetContext)
    }

    @Test fun legacyQueriesProduceRealUdpResponsesWithBothDiscoveryAndHostRecords() {
        MulticastSocket(InetSocketAddress(address, 0)).use { sender ->
            DatagramSocket(InetSocketAddress(address, 0)).use { receiver ->
                receiver.soTimeout = 1000
                val fixture = fixture(sender)
                val cases = listOf(
                    Triple(listOf("_services", "_dns-sd", "_udp", "local") to 12, 2, 0),
                    Triple(listOf("_airplay", "_tcp", "local") to 12, 1, 3),
                    Triple(instance to 255, 2, 1), Triple(instance to 33, 1, 1),
                    Triple(instance.map { it.uppercase() } to 33, 1, 1),
                    Triple(instance to 16, 1, 0), Triple(fixture.host() to 1, 1, 0))
                for ((question, answers, extras) in cases) {
                    fixture.call("_answer", fixture.link, InetSocketAddress(address, receiver.localPort), query(question))
                    val packet = DatagramPacket(ByteArray(9000), 9000); receiver.receive(packet)
                    val response = reply(packet.data.copyOf(packet.length))
                    assertEquals(0x6a70, response.id); assertEquals(1, response.questions)
                    assertEquals(answers, response.answers); assertEquals(extras, response.extras)
                    assertTrue(response.records.all { it.ttl == 10 && it.clazz == 1 })
                }
            }
        }
    }

    @Test fun multicastAnswersDeduplicateExtrasPreserveTxtAndWithdrawOnlyHostRecords() {
        val socket = CapturedSocket(); val fixture = fixture(socket)
        fixture.call("_answer", fixture.link, InetSocketAddress(address, 5353),
            query(listOf("_airplay", "_tcp", "local") to 12, instance to 33))
        val response = reply(socket.sent.single())
        assertEquals(0, response.id); assertEquals(0, response.questions)
        assertEquals(2, response.answers); assertEquals(2, response.extras)
        assertEquals(setOf(12, 33, 16, 1), response.records.map { it.type }.toSet())
        for (record in response.records) {
            assertEquals(if (record.type == 12) 1 else 0x8001, record.clazz)
            assertEquals(if (record.type in setOf(1, 33)) 120 else 4500, record.ttl)
            when (record.type) {
                1 -> assertArrayEquals(address.address, record.data)
                12 -> assertEquals(instance, readName(DataInputStream(ByteArrayInputStream(record.data))))
                33 -> {
                    val data = DataInputStream(ByteArrayInputStream(record.data))
                    assertEquals(0, data.readUnsignedShort()); assertEquals(0, data.readUnsignedShort())
                    assertEquals(7000, data.readUnsignedShort()); assertEquals(fixture.host(), readName(data))
                }
            }
        }
        val txt = DataInputStream(ByteArrayInputStream(response.records.single { it.type == 16 }.data))
        val strings = mutableListOf<String>()
        while (txt.available() > 0) {
            val payload = ByteArray(txt.readUnsignedByte()); txt.readFully(payload)
            strings += Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(payload)).toString()
        }
        assertEquals(listOf("model=Buzin", "unicode=" + "é".repeat(123)), strings)
        socket.sent.clear()
        fixture.call("_answer", fixture.link, InetSocketAddress(address, 5353), query(listOf("Audio", "_raop", "_tcp", "local") to 16))
        assertArrayEquals(byteArrayOf(0), reply(socket.sent.single()).records.single().data)
        socket.sent.clear(); fixture.state("ACTIVE"); fixture.call("_foreignSeen", fixture.link)
        val goodbye = reply(socket.sent.single())
        assertEquals(3, goodbye.answers)
        assertTrue(goodbye.records.all { it.type in setOf(33, 1) && it.ttl == 0 && it.clazz == 1 })
        assertEquals("YIELDED", fixture.state())
        fixture.call("_foreignSeen", fixture.link); assertEquals(1, socket.sent.size)
    }

    @Test fun knownNamesAnswerOnlyForAdvertisedRecordTypes() {
        val socket = CapturedSocket()
        val fixture = fixture(socket)
        fixture.state("ACTIVE")
        val enumeration = listOf("_services", "_dns-sd", "_udp", "local")
        val airPlay = listOf("_airplay", "_tcp", "local")
        val host = fixture.host()

        fixture.packet(query(enumeration to 1, airPlay to 16, host to 28))
        assertTrue("Known names answered for record types they do not advertise", socket.sent.isEmpty())
        assertEquals("ACTIVE", fixture.state())

        fixture.packet(query(enumeration to 12, airPlay to 12, host to 1))
        val response = reply(socket.sent.single())
        assertEquals(4, response.answers)
        assertEquals(2, response.extras)
        assertEquals(
            listOf(enumeration to 12, enumeration to 12, airPlay to 12, host to 1),
            response.records.take(response.answers).map { it.name to it.type },
        )
        val addressRecord = response.records.single { it.name == host && it.type == 1 }
        assertArrayEquals(address.address, addressRecord.data)
    }

    @Test fun invalidQueriesAndForeignPacketsCannotStealAResponderOutsideItsSubnet() {
        val socket = CapturedSocket(); val fixture = fixture(socket)
        for (query in listOf(query(listOf("unknown", "local") to 1), query(instance to 28),
            query(instance to 33).dropLast(3).toByteArray(), query(instance to 33).copyOf(13))) {
            fixture.call("_answer", fixture.link, InetSocketAddress(address, 5353), query)
        }
        assertTrue(socket.sent.isEmpty())
        val foreignReply = foreign(listOf("other-host", "local"))
        fixture.packet(byteArrayOf(0)); fixture.packet(foreignReply, InetAddress.getByName("192.0.2.1"))
        fixture.packet(foreignReply, InetAddress.getByName("::1")); fixture.packet(foreignReply, port = 9999)
        fixture.packet(foreign(fixture.host()))
        fixture.packet(foreign(listOf("other-host", "local"), owner = listOf("Other", "_airplay", "_tcp", "local")))
        fixture.packet(foreignReply.copyOf(13))
        fixture.packet(query(listOf("unknown", "local") to 33))
        assertEquals("CHECKING", fixture.state())
        fixture.packet(foreignReply); assertEquals("YIELDED", fixture.state())
        fixture.packet(foreign(listOf("other-host", "local"), 0)); assertEquals("CHECKING", fixture.state())
        val authority = foreign(fixture.host()).drop(12).toByteArray()
        fixture.packet(query(instance to 33, authority = 1) + authority); assertEquals("YIELDED", fixture.state())
        socket.close()
        fixture.call("_answer", fixture.link, InetSocketAddress(address, 5353), query(instance to 33))
    }

    @Test fun probeAnnouncementAndYieldTimersRespectTheirIntervalsAndRetryAfterSilence() {
        val socket = CapturedSocket(); val fixture = fixture(socket)
        fun tick(time: Long) { fixture.call("_tick", fixture.link, time) }
        fun assertProbe(data: ByteArray) {
            val input = DataInputStream(ByteArrayInputStream(data))
            assertEquals(0, input.readUnsignedShort()); assertEquals(0, input.readUnsignedShort())
            assertEquals(2, input.readUnsignedShort())
            repeat(3) { assertEquals(0, input.readUnsignedShort()) }
            for (name in listOf(instance, listOf("Audio", "_raop", "_tcp", "local"))) {
                assertEquals(name, readName(input)); assertEquals(33, input.readUnsignedShort())
                assertEquals(1, input.readUnsignedShort())
            }
            assertEquals(0, input.available())
        }
        fixture.call("_check", 10000L)
        tick(10000); assertProbe(socket.sent.single())
        tick(10500); assertEquals(1, socket.sent.size)
        tick(11000); assertProbe(socket.sent.last()); assertEquals(2, socket.sent.size)
        tick(12500); assertEquals("ACTIVE", fixture.state()); assertEquals(2, socket.sent.size)
        tick(12501); assertEquals(9, reply(socket.sent.last()).answers)
        tick(12502); assertEquals(3, socket.sent.size)
        tick(13501); tick(15501); assertEquals(5, socket.sent.size)
        tick(19501); assertEquals("Announcements must stop after three sends", 5, socket.sent.size)
        fixture.call("_foreignSeen", fixture.link)
        assertEquals("YIELDED", fixture.state())
        val foreignAt = fixture.timestamp("foreignAt")
        val sent = socket.sent.size
        tick(foreignAt + 14999); assertEquals(sent, socket.sent.size)
        tick(foreignAt + 15000); assertProbe(socket.sent.last()); assertEquals(sent + 1, socket.sent.size)
        tick(foreignAt + 17501); assertEquals("CHECKING", fixture.state())
        tick(foreignAt + 17502); assertProbe(socket.sent.last())
        tick(foreignAt + 20001); assertEquals("ACTIVE", fixture.state())
        fixture.call("_close", fixture.link)
        val goodbye = reply(socket.sent.last())
        assertEquals(9, goodbye.answers)
        assertTrue(goodbye.records.all { it.ttl == 0 && it.clazz == 1 })
        assertTrue(socket.isClosed)
    }

    @Test fun idleDiscoveryWorkerStopsPromptlyWithoutALingeringThread() {
        // This suite runs only on isolated emulators, without a USB tether.
        val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        assertFalse("Disconnect the emulator's USB tether before this lifecycle test",
            interfaces.any { Regex("(usb|rndis|ncm)\\d+").matches(it.name) && it.isUp })
        val fixture = fixture()
        fixture.advertiser.start()
        val worker = fixture.advertiser.javaClass.getDeclaredField("thread").apply { isAccessible = true }
            .get(fixture.advertiser) as Thread
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10)
        while (worker.state != Thread.State.TIMED_WAITING) {
            assertTrue("Discovery worker exited before reaching its idle wait", worker.isAlive)
            assertTrue("Discovery worker did not reach its idle wait", System.nanoTime() < deadline)
            Thread.sleep(10)
        }
        fixture.advertiser.stop()
        assertFalse("Stopping discovery left a running worker", worker.isAlive)
        fixture.advertiser.stop()
    }

    @Test fun discoveryWorkerAnswersOnItsBoundSocketAndClosesItWhenStopped() {
        val network = requireNotNull(NetworkInterface.getByInetAddress(address))
        val candidate = network.interfaceAddresses.single { it.address == address }
        val ready = java.util.concurrent.CountDownLatch(1)
        val reports = java.util.concurrent.CopyOnWriteArrayList<Pair<String?, Inet4Address?>>()
        val fixture = Fixture(CapturedSocket(), { name, ip ->
            reports += name to ip
            ready.countDown()
        }, bindPort = 0) { network to candidate }.also { fixtures += it }
        val advertiser = fixture.advertiser
        advertiser.start()
        try {
            assertTrue("The worker did not open its discovery socket", ready.await(10, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(listOf(network.name to address), reports.toList())
            val linkField = advertiser.javaClass.getDeclaredField("link").apply { isAccessible = true }
            val link = requireNotNull(linkField.get(advertiser))
            val socket = link.javaClass.getDeclaredField("socket").apply { isAccessible = true }
                .get(link) as MulticastSocket
            val worker = advertiser.javaClass.getDeclaredField("thread").apply { isAccessible = true }
                .get(advertiser) as Thread
            DatagramSocket(InetSocketAddress(address, 0)).use { client ->
                client.soTimeout = 300
                val request = query(instance to 33)
                val packet = DatagramPacket(ByteArray(4096), 4096)
                val deadline = android.os.SystemClock.elapsedRealtime() + 10_000
                while (true) {
                    client.send(DatagramPacket(request, request.size, address, socket.localPort))
                    try {
                        client.receive(packet)
                        break
                    } catch (_: SocketTimeoutException) {
                        assertTrue("The discovery worker did not answer its service query",
                            android.os.SystemClock.elapsedRealtime() < deadline && worker.isAlive)
                    }
                }
                val response = reply(packet.data.copyOf(packet.length))
                assertEquals(0x6a70, response.id)
                assertTrue(response.records.any { it.name == instance && it.type == 33 && it.ttl > 0 })
            }
            advertiser.stop()
            assertTrue("Stopping the worker left its discovery socket open", socket.isClosed)
            assertFalse("The discovery worker survived stop", worker.isAlive)
        } finally {
            advertiser.stop()
        }
    }

    @Test fun failedDiscoveryWorkerWithdrawsItsRealSocketAndCanRetryTheSameInterface() {
        val network = requireNotNull(NetworkInterface.getByInetAddress(address))
        val candidate = network.interfaceAddresses.single { it.address == address }
        val failScan = java.util.concurrent.atomic.AtomicBoolean(false)
        val ready = java.util.concurrent.CountDownLatch(1)
        val detached = java.util.concurrent.CountDownLatch(1)
        val replacementReady = java.util.concurrent.CountDownLatch(1)
        val reports = java.util.concurrent.CopyOnWriteArrayList<Pair<String?, Inet4Address?>>()
        val fixture = Fixture(CapturedSocket(), { name, ip ->
            reports += name to ip
            when {
                name == null -> detached.countDown()
                reports.size == 1 -> ready.countDown()
                else -> replacementReady.countDown()
            }
        }, bindPort = 0) {
            check(!failScan.get()) { "Unexpected platform enumeration failure" }
            network to candidate
        }.also { fixtures += it }
        val advertiser = fixture.advertiser
        val threadField = advertiser.javaClass.getDeclaredField("thread").apply { isAccessible = true }
        val linkField = advertiser.javaClass.getDeclaredField("link").apply { isAccessible = true }
        fun activeSocket(): MulticastSocket {
            val link = requireNotNull(linkField.get(advertiser))
            return link.javaClass.getDeclaredField("socket").apply { isAccessible = true }
                .get(link) as MulticastSocket
        }
        try {
            advertiser.start()
            assertTrue(ready.await(10, java.util.concurrent.TimeUnit.SECONDS))
            val original = threadField.get(advertiser) as Thread
            val oldSocket = activeSocket()
            assertTrue(oldSocket.isBound && !oldSocket.isClosed)
            advertiser.start()
            assertSame("Repeated start created a second discovery worker", original, threadField.get(advertiser))
            failScan.set(true)
            assertTrue("Failed scan did not withdraw the link", detached.await(10, java.util.concurrent.TimeUnit.SECONDS))
            original.join(5_000)
            assertFalse("Failed multicast worker survived its error", original.isAlive)
            assertTrue("Failed worker leaked its real multicast socket", oldSocket.isClosed)
            assertNull("Failed worker retained a closed link", linkField.get(advertiser))

            failScan.set(false)
            advertiser.start()
            assertTrue("The unchanged interface could not register after failure",
                replacementReady.await(10, java.util.concurrent.TimeUnit.SECONDS))
            val replacement = threadField.get(advertiser) as Thread
            val newSocket = activeSocket()
            assertNotSame(original, replacement)
            assertNotSame(oldSocket, newSocket)
            assertTrue(newSocket.isBound && !newSocket.isClosed)
            assertEquals(listOf(network.name to address, null to null, network.name to address), reports.toList())
            advertiser.stop()
            assertTrue(newSocket.isClosed)
            assertFalse(replacement.isAlive)
            advertiser.start()
            assertNull("A stopped advertiser was reopened", threadField.get(advertiser))
        } finally {
            advertiser.stop()
        }
    }

    @Test fun losingAnAdvertisedLinkWithdrawsItAndNotifiesTheServiceOnce() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        assertFalse("The emulator for this case must have no active USB tether",
            interfaces.any { Regex("(usb|rndis|ncm)\\d+").matches(it.name) && it.isUp })
        val reports = mutableListOf<Pair<String?, Inet4Address?>>()
        val socket = CapturedSocket()
        val fixture = fixture(socket) { name, ip -> reports += name to ip }
        val link = fixture.advertiser.javaClass.getDeclaredField("link").apply { isAccessible = true }
        link.set(fixture.advertiser, fixture.link)
        fixture.state("ACTIVE")
        fixture.call("_report", fixture.link)
        instrumentation.waitForIdleSync()
        assertEquals(listOf("usb-test" to address), reports)

        fixture.call("_scan", 1_000L)
        instrumentation.waitForIdleSync()
        assertTrue("Link loss kept the multicast socket open", socket.isClosed)
        assertNull(link.get(fixture.advertiser))
        val goodbye = reply(socket.sent.single())
        assertTrue(goodbye.records.isNotEmpty())
        assertTrue(goodbye.records.all { it.ttl == 0 })
        val expected = listOf("usb-test" to address, null to null)
        assertEquals(expected, reports)

        fixture.call("_scan", 2_000L)
        instrumentation.runOnMainSync {
            fixture.call("_report", fixture.link)
            fixture.advertiser.stop()
        }
        instrumentation.waitForIdleSync()
        assertEquals("An unchanged or stopped advertiser reported a link", expected, reports)
    }

    @Test fun selectingAndReplacingLinksReusesSocketsOnlyWhileTheInterfaceMatches() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        fun candidate(ip: InetAddress): Pair<NetworkInterface, InterfaceAddress> {
            val network = requireNotNull(NetworkInterface.getByInetAddress(ip))
            return network to network.interfaceAddresses.single { it.address == ip }
        }
        val first = candidate(address)
        val next = candidate(InetAddress.getByName(requireNotNull(Net.lanIpv4())))
        assertNotEquals(first.first.name, next.first.name)
        val reports = mutableListOf<Pair<String?, Inet4Address?>>()
        var selected: Pair<NetworkInterface, InterfaceAddress>? = first
        var enumerationFailed = false
        val fixture = Fixture(CapturedSocket(), { name, ip -> reports += name to ip }) {
            if (enumerationFailed) throw SocketException("Interface enumeration temporarily failed")
            selected
        }.also { fixtures += it }
        val link = fixture.advertiser.javaClass.getDeclaredField("link").apply { isAccessible = true }
        fun currentSocket(): MulticastSocket {
            val current = requireNotNull(link.get(fixture.advertiser))
            return current.javaClass.getDeclaredField("socket").apply { isAccessible = true }.get(current) as MulticastSocket
        }

        try {
            fixture.call("_scan", 1_000L)
            val original = currentSocket()
            assertEquals(first.first.name, original.networkInterface.name)
            assertEquals("CHECKING", fixture.state())
            fixture.call("_scan", 2_000L)
            assertSame(original, currentSocket())
            enumerationFailed = true
            fixture.call("_scan", 3_000L)
            assertSame(original, currentSocket())
            assertFalse(original.isClosed)

            enumerationFailed = false
            selected = next
            fixture.call("_scan", 4_000L)
            val replacement = currentSocket()
            assertTrue(original.isClosed)
            assertEquals(next.first.name, replacement.networkInterface.name)
            assertEquals("CHECKING", fixture.state())

            selected = null
            fixture.call("_scan", 5_000L)
            assertTrue(replacement.isClosed)
            assertNull(link.get(fixture.advertiser))
            instrumentation.waitForIdleSync()
            assertEquals(listOf(first.first.name to address, next.first.name to next.second.address, null to null), reports)
        } finally {
            selected = null
            enumerationFailed = false
            fixture.call("_scan", 6_000L)
        }
    }

    @Test fun occupiedDiscoveryPortWithdrawsTheOldLinkAndRetriesAfterRelease() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val network = requireNotNull(NetworkInterface.getByInetAddress(address))
        val next = network to network.interfaceAddresses.single { it.address == address }
        val reports = mutableListOf<Pair<String?, Inet4Address?>>()
        val previous = CapturedSocket()
        var selected: Pair<NetworkInterface, InterfaceAddress>? = next
        DatagramSocket(null).use { occupied ->
            occupied.reuseAddress = false
            occupied.bind(InetSocketAddress(0))
            val fixture = Fixture(previous, { name, ip -> reports += name to ip }, occupied.localPort) { selected }
                .also { fixtures += it }
            val link = fixture.advertiser.javaClass.getDeclaredField("link").apply { isAccessible = true }
            link.set(fixture.advertiser, fixture.link)
            fixture.state("ACTIVE")

            try {
                fixture.call("_scan", 1_000L)
                assertTrue(previous.isClosed)
                assertNull(link.get(fixture.advertiser))
                assertTrue(reply(previous.sent.single()).records.all { it.ttl == 0 })

                fixture.call("_scan", 2_000L)
                assertNull(link.get(fixture.advertiser))
                instrumentation.waitForIdleSync()
                assertEquals(listOf(null to null), reports)

                occupied.close()
                fixture.call("_scan", 3_000L)
                assertNotNull("The available discovery port did not reopen", link.get(fixture.advertiser))
                assertEquals("CHECKING", fixture.state())
                instrumentation.waitForIdleSync()
                assertEquals(listOf(null to null, network.name to address), reports)
            } finally {
                selected = null
                fixture.call("_scan", 4_000L)
            }
        }
    }

    @Test fun openingAMulticastLinkConfiguresTheSocketAndUsesTheInterfaceSubnet() {
        val network = requireNotNull(NetworkInterface.getByInetAddress(address))
        val ipv4 = network.interfaceAddresses.single { it.address == address }
        val fixture = fixture()
        val link = requireNotNull(fixture.call("_open", network, ipv4))
        val socket = link.javaClass.getDeclaredField("socket").apply { isAccessible = true }.get(link) as MulticastSocket
        val covers = link.javaClass.getDeclaredMethod("covers", Inet4Address::class.java).apply { isAccessible = true }
        try {
            assertTrue(socket.isBound)
            assertEquals(5353, socket.localPort)
            assertEquals(network.name, socket.networkInterface.name)
            assertEquals(255, socket.timeToLive)
            assertTrue("The responder rejected its own interface address", covers.invoke(link, address) == true)
            assertFalse("The responder accepted a different subnet", covers.invoke(link, InetAddress.getByName("192.0.2.1")) == true)
            fixture.call("_close", link)
            assertTrue(socket.isClosed)
        } finally {
            socket.close()
        }
    }

    @Test fun truncatedProbeDoesNotWithdrawAnActiveResponder() {
        val socket = CapturedSocket(); val fixture = fixture(socket)
        fixture.state("ACTIVE")
        val question = query(instance to 33, authority = 1)
        val shortRecord = bytes { name(instance); write(ByteArray(9)) }
        val missingPayload = bytes {
            name(instance); writeShort(33); writeShort(1); writeInt(120); writeShort(100); writeByte(0)
        }
        val incompleteQuestionName = question.copyOf(12) + byteArrayOf(192.toByte())
        for (packet in listOf(question, incompleteQuestionName, question.dropLast(3).toByteArray(), question + shortRecord,
            question + missingPayload, question + byteArrayOf(192.toByte()))) {
            fixture.packet(packet)
            assertEquals("Malformed DNS probe withdrew the active service", "ACTIVE", fixture.state())
            assertTrue("Malformed probe emitted goodbye records", socket.sent.isEmpty())
        }
    }

    @Test fun unrelatedProbeStillAnswersDiscoveryAndGoodbyeDoesNotResetAnActiveResponder() {
        val socket = CapturedSocket()
        val fixture = fixture(socket)
        fixture.state("ACTIVE")

        val otherHost = listOf("other-host", "local")
        fixture.packet(foreign(otherHost, ttl = 0))
        assertEquals("ACTIVE", fixture.state())
        assertTrue(socket.sent.isEmpty())

        val authority = foreign(otherHost, owner = listOf("Other", "_airplay", "_tcp", "local"))
            .drop(12).toByteArray()
        val discovery = listOf("_services", "_dns-sd", "_udp", "local")
        fixture.packet(query(discovery to 12, authority = 1) + authority)
        assertEquals("ACTIVE", fixture.state())
        val answer = reply(socket.sent.single())
        assertEquals(2, answer.answers)
        assertTrue(answer.records.all { it.name == discovery && it.type == 12 && it.ttl > 0 })
    }

    @Test fun malformedResponsesPreserveTheAdvertisementUntilACompleteForeignRecordArrives() {
        val socket = CapturedSocket()
        val fixture = fixture(socket)
        fixture.state("ACTIVE")

        val validResponse = foreign(listOf("other-host", "local"))
        val serviceRecord = validResponse.copyOfRange(12, validResponse.size)
        val responseHeader = validResponse.copyOf(12)
        val question = query(instance to 33).let { it.copyOfRange(12, it.size) }
        val headerWithQuestion = responseHeader.copyOf().apply { this[5] = 1 }
        val recordHeader = bytes { name(instance); writeShort(33); writeShort(0x8001); writeInt(120) }
        val invalidTargetRecord = recordHeader + bytes {
            writeShort(7); writeShort(0); writeShort(0); writeShort(7000); writeByte(0xc0)
        }
        val shortServiceRecord = recordHeader + bytes {
            writeShort(6); writeShort(0); writeShort(0); writeShort(7000)
        }
        val unrelatedRecord = bytes {
            name(instance); writeShort(16); writeShort(1); writeInt(120); writeShort(1); writeByte(0)
        }

        val ignored = listOf(
            headerWithQuestion + byteArrayOf(0xc0.toByte()),
            responseHeader + recordHeader,
            validResponse.copyOf(validResponse.size - 1),
            responseHeader + invalidTargetRecord,
            responseHeader + shortServiceRecord,
            responseHeader + unrelatedRecord,
        )
        for (packet in ignored) {
            fixture.packet(packet)
            assertEquals("An incomplete or unrelated response displaced the receiver", "ACTIVE", fixture.state())
            assertTrue("The receiver sent goodbye records before detecting a peer", socket.sent.isEmpty())
        }

        fixture.packet(headerWithQuestion + question + serviceRecord)
        assertEquals("YIELDED", fixture.state())
        val goodbye = reply(socket.sent.single())
        assertEquals(listOf(33, 33, 1), goodbye.records.map { it.type })
        assertTrue(goodbye.records.all { it.ttl == 0 })
    }

    @Test fun foreignSrvTargetsMustFitTheirRdataAndAllDeclaredRecordsMustBeComplete() {
        val socket = CapturedSocket()
        val fixture = fixture(socket)
        fixture.state("ACTIVE")
        val target = listOf("other-host", "local")
        val live = foreign(target).drop(12).toByteArray()
        val goodbye = foreign(target, ttl = 0).drop(12).toByteArray()
        fun response(vararg records: ByteArray) = bytes {
            writeShort(0); writeShort(0x8400); writeShort(0); writeShort(records.size)
            writeShort(0); writeShort(0)
            records.forEach { write(it) }
        }
        val encodedTarget = bytes { name(target) }
        val shortRdata = bytes {
            name(instance); writeShort(33); writeShort(1); writeInt(120)
            // All target bytes exist in the datagram, but the terminator
            // lies beyond the declared length of this SRV record.
            writeShort(6 + encodedTarget.size - 1)
            writeShort(0); writeShort(0); writeShort(7000); write(encodedTarget)
        }
        val extraRdata = bytes {
            name(instance); writeShort(33); writeShort(1); writeInt(120)
            writeShort(6 + encodedTarget.size + 1)
            writeShort(0); writeShort(0); writeShort(7000); write(encodedTarget); writeByte(0)
        }
        val malformedRecord = byteArrayOf(0xc0.toByte())
        val incompleteQuestion = bytes {
            writeShort(0); writeShort(0x8400); writeShort(1); writeShort(0)
            writeShort(0); writeShort(0); name(target); writeShort(33)
        }
        for (packet in listOf(response(shortRdata), response(extraRdata),
            response(live, malformedRecord), incompleteQuestion)) {
            fixture.packet(packet)
            assertEquals("Malformed DNS response withdrew the service", "ACTIVE", fixture.state())
            assertTrue("Malformed DNS response emitted a goodbye", socket.sent.isEmpty())
        }

        fixture.packet(response(live, goodbye))
        assertEquals("A live peer takes priority over a goodbye in the same response", "YIELDED", fixture.state())
        assertEquals(1, socket.sent.size)

        for (packet in listOf(response(goodbye, malformedRecord), response(goodbye, shortRdata),
            response(goodbye, live))) {
            fixture.packet(packet)
            assertEquals("An incomplete or still-live response restarted discovery", "YIELDED", fixture.state())
            assertEquals(1, socket.sent.size)
        }
        fixture.packet(response(goodbye))
        assertEquals("CHECKING", fixture.state())
    }

    @Test fun aCompressedForeignSrvTargetCanReferenceAnEarlierQuestionButNotCrossRdata() {
        val socket = CapturedSocket()
        val fixture = fixture(socket)
        fixture.state("ACTIVE")
        fun response(ttl: Int, declaredLength: Int) = bytes {
            writeShort(0); writeShort(0x8400); writeShort(1); writeShort(1)
            writeShort(0); writeShort(0)
            // The name at offset 12 is reusable by a DNS compression pointer.
            name(listOf("other-host", "local")); writeShort(1); writeShort(1)
            name(instance); writeShort(33); writeShort(1); writeInt(ttl)
            writeShort(declaredLength); writeShort(0); writeShort(0); writeShort(7000)
            writeShort(0xc00c)
        }
        fixture.packet(response(120, 7))
        assertEquals("ACTIVE", fixture.state())
        assertTrue(socket.sent.isEmpty())

        fixture.packet(response(120, 8))
        assertEquals("YIELDED", fixture.state())
        assertEquals(1, socket.sent.size)
        fixture.packet(response(0, 7))
        assertEquals("YIELDED", fixture.state())
        fixture.packet(response(0, 8))
        assertEquals("CHECKING", fixture.state())
    }
}
