package io.github.jqssun.airplay

import android.app.Application
import android.content.Context
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.buzincast.core.AsyncLogStore
import io.github.jqssun.airplay.discovery.CastV2Receiver
import io.github.jqssun.airplay.discovery.DlnaReceiver
import io.github.jqssun.airplay.discovery.FCastReceiver
import io.github.jqssun.airplay.media.NetworkDiagnostics
import io.github.jqssun.airplay.media.NetworkRecovery
import io.github.jqssun.airplay.media.connectedLegacyNetwork
import io.github.jqssun.airplay.media.currentNetworkCompat
import io.github.jqssun.airplay.viewmodel.MainViewModel
import io.leancast.app.Net
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class NetworkDiagnosticsContractTest {
    private val target get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val preferences get() = target.getSharedPreferences("network-diagnostics-contract", Context.MODE_PRIVATE)
    private val context = object : ContextWrapper(target) {
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            assertEquals(Prefs.NAME, name)
            return preferences
        }
    }

    @After fun cleanup() {
        assertTrue(preferences.edit().clear().commit())
        if (runCatching { Class.forName("org.jacoco.agent.rt.RT") }.isSuccess) DebugCoverage.dump(target)
    }

    @Test fun stoppedReceiverReportsMissingIpv4VpnAndUsbOnlyMode() {
        configure(usbOnly = true, dlna = false, fcast = true)
        val report = NetworkDiagnostics.format(context, running = false, ip = null, vpnActive = true)
        assertEquals(listOf(
            context.getString(R.string.diag_no_ipv4),
            context.getString(R.string.diag_receiver_stopped),
            context.getString(R.string.diag_vpn_active),
            context.getString(R.string.diag_usb_only),
            context.getString(R.string.diag_airplay, "Media room", 7123),
            context.getString(R.string.diag_media_protocols,
                context.getString(R.string.chip_off), context.getString(R.string.chip_on)),
            "",
            context.getString(R.string.diag_help),
        ).joinToString(separator = "\n", postfix = "\n"), report)
    }

    @Test fun runningReceiverReportsItsLanAddressAndConfiguredProtocols() {
        configure(usbOnly = false, dlna = true, fcast = false)
        val report = NetworkDiagnostics.format(context, running = true, ip = "192.0.2.10", vpnActive = false)
        assertEquals(listOf(
            context.getString(R.string.diag_tv_ip, "192.0.2.10"),
            context.getString(R.string.diag_receiver_running),
            context.getString(R.string.diag_airplay, "Media room", 7123),
            context.getString(R.string.diag_media_protocols,
                context.getString(R.string.chip_on), context.getString(R.string.chip_off)),
            "",
            context.getString(R.string.diag_help),
        ).joinToString(separator = "\n", postfix = "\n"), report)
    }

    @Test fun publicReportMatchesTheDefaultAndroidNetwork() {
        val manager = target.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        fun hasVpn() = manager.currentNetworkCompat()?.let(manager::getNetworkCapabilities)
            ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        fun assertReport(vpn: Boolean) {
            val report = NetworkDiagnostics.report(context, running = false)
            assertEquals(vpn, context.getString(R.string.diag_vpn_active) in report.lineSequence())
            assertTrue(context.getString(R.string.diag_receiver_stopped) in report.lineSequence())
        }
        val expectation = InstrumentationRegistry.getArguments().getString("networkDiagnosticState")
        when (expectation) {
            "vpn" -> verifyVpnRecovery(::hasVpn) { assertReport(true) }
            "offline", "offline-legacy" -> {
                assertNull("The test emulator still has a default network", manager.currentNetworkCompat())
                assertNull("Legacy selection returned a network with no default", manager.connectedLegacyNetwork())
                assertReport(false)
                assertModelReportsNoLanAddress()
                assertLanReceiversRemainStoppedWithoutIpv4()
                if (expectation == "offline") {
                    verifyVpnRecovery(::hasVpn, initiallyOffline = true) { assertReport(true) }
                } else {
                    assertTrue("The legacy diagnostic is reserved for Android 5.1", Build.VERSION.SDK_INT == 22)
                }
            }
            else -> assertReport(hasVpn())
        }
    }

    private fun assertLanReceiversRemainStoppedWithoutIpv4() {
        val messages = mutableListOf<String>()
        val playback = ReceiverIntegrationTest.Playback()
        val fcast = FCastReceiver(target, playback, "Offline receiver", { messages += it }, requestedPort = 0)
        val cast = CastV2Receiver(target, playback, "Offline receiver") { messages += it }
        val dlna = DlnaReceiver(target, playback, "Offline receiver") { messages += it }

        for (receiver in listOf(fcast, cast, dlna)) {
            receiver.use {
                it.start()
                it.start()
            }
        }

        assertEquals(0, fcast.listeningPort)
        assertEquals(0, cast.listeningPort)
        assertEquals(listOf(
            "FCast start failed: No LAN IPv4",
            "Cast V2 start failed: No LAN IPv4",
            "DLNA start failed: No local IPv4 network for DLNA; restart the receiver after connecting",
        ), messages)
    }

    private fun assertModelReportsNoLanAddress() {
        awaitNetwork("A LAN IPv4 address remained after disconnecting the test emulator") { Net.lanIpv4() == null }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val root = File(target.cacheDir, "offline-model-${System.nanoTime()}").apply { check(mkdirs()) }
        val isolated = object : ContextWrapper(context) {
            override fun getFilesDir() = root
        }
        val app = object : Application() { init { attachBaseContext(isolated) } }
        val store = ViewModelStore()
        var logs: AsyncLogStore? = null
        try {
            instrumentation.runOnMainSync {
                val model = MainViewModel(app)
                store.put("offline-address", model)
                logs = MainViewModel::class.java.getDeclaredField("logStore").apply { isAccessible = true }
                    .get(model) as AsyncLogStore
                assertEquals("Sem rede IPv4", model.localAddress())
            }
        } finally {
            instrumentation.runOnMainSync { store.clear() }
            assertTrue(logs?.awaitClosed() != false)
            assertTrue(root.deleteRecursively())
        }
    }

    private fun awaitNetwork(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(25)
        }
        assertTrue(message, condition())
    }

    private fun verifyVpnRecovery(
        hasVpn: () -> Boolean,
        initiallyOffline: Boolean = false,
        assertVpnReport: () -> Unit,
    ) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val changes = CopyOnWriteArrayList<Boolean>()
        val recovery = NetworkRecovery(target) { changes += it }
        val initialized = NetworkRecovery::class.java.getDeclaredField("initialized").apply { isAccessible = true }
        val queuedCheck = NetworkRecovery::class.java.getDeclaredField("check").apply { isAccessible = true }
            .get(recovery) as Runnable
        try {
            instrumentation.runOnMainSync { recovery.start() }
            awaitNetwork("The initial network snapshot was not taken") {
                var ready = false
                instrumentation.runOnMainSync { ready = initialized.getBoolean(recovery) }
                ready
            }
            instrumentation.runOnMainSync(queuedCheck)
            assertTrue("The initial route triggered a restart", changes.isEmpty())
            var vpnEvents = 0
            withDiagnosticVpn {
                awaitNetwork("Android did not report the VPN transport", hasVpn)
                assertVpnReport()
                awaitNetwork("The VPN did not trigger a connected route change") { changes.lastOrNull() == true }
                vpnEvents = changes.size
            }
            awaitNetwork("The original route was not restored and reported") {
                !hasVpn() && changes.size > vpnEvents && changes.lastOrNull() == !initiallyOffline
            }
        } finally {
            instrumentation.runOnMainSync { recovery.close() }
        }
        val changesAtClose = changes.toList()
        withDiagnosticVpn {
            awaitNetwork("Android did not establish the second VPN", hasVpn)
            // Model a check that reached the main queue just before close removed callbacks.
            instrumentation.runOnMainSync(queuedCheck)
            assertEquals("A check delivered after close changed receiver state", changesAtClose, changes.toList())
        }
        awaitNetwork("The second VPN did not release its default route") { !hasVpn() }
    }

    @Suppress("DEPRECATION")
    @Test fun legacySelectionMatchesTheConnectedDefaultNetworkType() {
        val manager = target.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val active = manager.activeNetworkInfo
        val selected = manager.connectedLegacyNetwork()
        if (active?.isConnected == true) {
            val info = requireNotNull(selected?.let(manager::getNetworkInfo)) {
                "Legacy selection did not resolve the connected default network"
            }
            assertTrue("Legacy selection returned a disconnected network", info.isConnected)
            assertEquals(active.type, info.type)
        } else {
            assertNull("Legacy selection returned a network with no connected default", selected)
        }
    }

    private fun withDiagnosticVpn(check: () -> Unit) {
        assertNull("The test VPN needs authorization on the emulator", VpnService.prepare(target))
        val ready = CountDownLatch(1)
        var control: DebugDiagnosticVpnService.Control? = null
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                control = service as DebugDiagnosticVpnService.Control
                ready.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        val intent = Intent(target, DebugDiagnosticVpnService::class.java)
        assertTrue(target.bindService(intent, connection, Context.BIND_AUTO_CREATE))
        try {
            assertTrue("Diagnostic VPN service did not bind", ready.await(10, TimeUnit.SECONDS))
            val tunnel = requireNotNull(requireNotNull(control).establish()) { "Android refused the diagnostic VPN" }
            tunnel.use { check() }
        } finally {
            target.unbindService(connection)
        }
    }

    private fun configure(usbOnly: Boolean, dlna: Boolean, fcast: Boolean) {
        assertTrue(preferences.edit()
            .putString(Prefs.SERVER_NAME.key, "Media room")
            .putInt(Prefs.SERVER_PORT.key, 7123)
            .putBoolean(Prefs.USB_ONLY.key, usbOnly)
            .putBoolean(Prefs.DLNA_ENABLED.key, dlna)
            .putBoolean(Prefs.FCAST_ENABLED.key, fcast)
            .commit())
    }
}
