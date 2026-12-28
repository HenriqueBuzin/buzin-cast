package io.github.jqssun.airplay

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkRequest
import android.os.Build
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jqssun.airplay.media.NetworkRecovery
import io.github.jqssun.airplay.media.currentNetworkCompat
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Faults at the platform registration boundary, plus the real main queue. */
@RunWith(AndroidJUnit4::class)
class NetworkRecoveryContractTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    private class Backend : NetworkRecovery.Backend {
        val installed = mutableListOf<ConnectivityManager.NetworkCallback>()
        val attempts = mutableListOf<ConnectivityManager.NetworkCallback>()
        val unregistered = mutableListOf<ConnectivityManager.NetworkCallback>()
        val modes = mutableListOf<String>()
        var failRegistrationAt: Int? = null
        var failUnregister = false
        var failRead = false
        var route: String? = "network-a"
        @Volatile var reads = 0

        override fun fingerprint(): String? {
            reads++
            if (failRead) error("Platform network query failed")
            return route
        }

        private fun add(kind: String, callback: ConnectivityManager.NetworkCallback) {
            modes += kind
            attempts += callback
            installed += callback
            if (attempts.size == failRegistrationAt) error("Registration failed after adding callback")
        }

        override fun registerDefault(callback: ConnectivityManager.NetworkCallback) = add("default", callback)

        override fun register(request: NetworkRequest, callback: ConnectivityManager.NetworkCallback) =
            add("request", callback)

        override fun unregister(callback: ConnectivityManager.NetworkCallback) {
            unregistered += callback
            installed.remove(callback)
            if (failUnregister) error("Platform cleanup reported an error")
        }
    }

    private fun main(block: () -> Unit) = instrumentation.runOnMainSync(block)
    private fun check(recovery: NetworkRecovery) {
        val task = NetworkRecovery::class.java.getDeclaredField("check")
            .apply { isAccessible = true }.get(recovery) as Runnable
        task.run()
    }

    private fun await(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 8_000
        while (!condition() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(20)
        assertTrue(message, condition())
    }

    @After fun coverage() {
        if (runCatching { Class.forName("org.jacoco.agent.rt.RT") }.isSuccess) DebugCoverage.dump(context)
    }

    @Test fun registrationPolicyAndRepeatedStartCloseOwnExactlyTheirCallbacks() {
        for ((api, modes) in listOf(
            22 to listOf("request"),
            24 to listOf("default", "request"),
            27 to listOf("default", "request"),
            28 to listOf("default"),
            37 to listOf("default"),
        )) {
            val backend = Backend()
            val changes = mutableListOf<Boolean>()
            val recovery = NetworkRecovery(backend, api) { changes += it }
            main {
                try {
                    recovery.start()
                    recovery.start()
                    assertEquals("Registration policy for API $api", modes, backend.modes)
                    val registered = backend.installed.toList()
                    assertEquals(modes.size, registered.distinct().size)
                    check(recovery)
                    assertTrue("Initial network must not restart the receiver", changes.isEmpty())
                    recovery.close()
                    recovery.close()
                    check(recovery)
                    assertEquals(1, backend.reads)
                    assertEquals(registered.reversed(), backend.unregistered)
                    assertTrue(backend.installed.isEmpty())
                } finally {
                    recovery.close()
                }
            }
        }
    }

    @Test fun realPlatformRegistrationInitializesAndReopensWithFreshCallbackOwners() {
        val recovery = NetworkRecovery(context) { }
        val registrations = NetworkRecovery::class.java.getDeclaredField("registrations").apply { isAccessible = true }
        val initialized = NetworkRecovery::class.java.getDeclaredField("initialized").apply { isAccessible = true }
        val fingerprint = NetworkRecovery::class.java.getDeclaredField("fingerprint").apply { isAccessible = true }
        val expected = if (Build.VERSION.SDK_INT in 24..27) 2 else 1
        fun callbacks(): List<*> = (registrations.get(recovery) as List<*>).toList()
        fun routeInitialized(): Boolean {
            var ready = false
            main {
                val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                val network = manager.currentNetworkCompat()
                val addresses = network?.let(manager::getLinkProperties)?.linkAddresses
                    ?.mapNotNull { it.address.hostAddress }.orEmpty().sorted()
                ready = initialized.getBoolean(recovery) && network != null && addresses.isNotEmpty() &&
                    fingerprint.get(recovery) == "$network:${addresses.joinToString()}"
            }
            return ready
        }
        try {
            lateinit var first: List<*>
            main {
                // This uses the public constructor and actual Android
                // ConnectivityManager, not the policy-test backend.
                recovery.start()
                first = callbacks()
                assertEquals("Android registration failed on API ${Build.VERSION.SDK_INT}", expected, first.size)
                assertEquals(expected, first.distinct().size)
                recovery.start()
                assertEquals(first, callbacks())
            }
            await("The real network registration never initialized its route", ::routeInitialized)
            main {
                // routeInitialized() already compared the private fingerprint
                // against the actual network and link-address inventory.
                recovery.close()
                assertTrue(callbacks().isEmpty())
                recovery.start()
                val replacement = callbacks()
                assertEquals(expected, replacement.size)
                assertTrue("Platform callbacks were reused after close", replacement.none { it in first })
            }
            await("The reopened Android network observer never initialized", ::routeInitialized)
        } finally {
            main {
                recovery.close()
                assertTrue("Real registration owners survived close", callbacks().isEmpty())
            }
        }
    }

    @Test fun failedRegistrationReleasesEveryAttemptAndRetriesWithFreshCallbacks() {
        for (failAt in 1..2) {
            val backend = Backend().apply { failRegistrationAt = failAt; failUnregister = true }
            val changes = mutableListOf<Boolean>()
            val recovery = NetworkRecovery(backend, 25) { changes += it }
            main {
                try {
                    recovery.start()
                    val retired = backend.attempts.toList()
                    assertEquals(failAt, retired.size)
                    assertEquals("Every attempted callback must be cleaned up, even on error",
                        retired.reversed(), backend.unregistered)
                    assertTrue("Failed startup leaked an observer", backend.installed.isEmpty())
                    check(recovery)
                    assertEquals(0, backend.reads)

                    backend.failRegistrationAt = null
                    backend.failUnregister = false
                    recovery.start()
                    val replacement = backend.installed.toList()
                    assertEquals(2, replacement.size)
                    assertTrue("A retired callback was reused", replacement.none { it in retired })
                    check(recovery)
                    assertEquals(1, backend.reads)
                    assertTrue(changes.isEmpty())
                    recovery.close()
                    assertTrue(backend.installed.isEmpty())
                    assertEquals(retired.reversed() + replacement.reversed(), backend.unregistered)
                } finally {
                    recovery.close()
                }
            }
        }
    }

    @Test fun routeChangesAreDistinctAndAQueryFailureDoesNotInventADisconnect() {
        val backend = Backend().apply { route = null; failRead = true }
        val changes = mutableListOf<Boolean>()
        val recovery = NetworkRecovery(backend, 28) { changes += it }
        main {
            try {
                recovery.start()
                check(recovery)
                backend.failRead = false
                check(recovery)
                assertTrue("The initial offline route should not notify", changes.isEmpty())

                backend.route = "route-a"
                check(recovery)
                check(recovery)
                backend.failRead = true
                check(recovery)
                assertEquals(listOf(true), changes)
                backend.failRead = false
                backend.route = "route-b"
                check(recovery)
                backend.route = null
                check(recovery)
                check(recovery)
                assertEquals(listOf(true, true, false), changes)

                recovery.close()
                backend.route = "ignored-after-close"
                val reads = backend.reads
                check(recovery)
                assertEquals(reads, backend.reads)
                assertEquals(listOf(true, true, false), changes)
            } finally {
                recovery.close()
            }
        }
    }

    @Test fun retiredNetworkCallbacksCannotRescheduleTheReplacementDebounce() {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = requireNotNull(manager.currentNetworkCompat()) { "Connected emulator required" }
        val backend = Backend()
        val changes = mutableListOf<Boolean>()
        val recovery = NetworkRecovery(backend, 25) { changes += it }
        try {
            lateinit var retired: ConnectivityManager.NetworkCallback
            lateinit var replacement: ConnectivityManager.NetworkCallback
            main {
                recovery.start()
                retired = backend.installed.first()
                recovery.close()
                recovery.start()
                replacement = backend.installed.first()
                assertNotSame(retired, replacement)
            }
            await("Replacement did not read its initial route") { backend.reads == 1 }
            main {
                backend.route = "network-b"
                retired.onAvailable(network)
                retired.onLost(network)
            }
            // The retired callback cannot install a new main-handler check.
            SystemClock.sleep(1_800)
            assertEquals(1, backend.reads)
            main {
                assertTrue(changes.isEmpty())
                repeat(5) { replacement.onAvailable(network); replacement.onLost(network) }
            }
            await("The current callback did not debounce and report the route") { backend.reads == 2 }
            main { assertEquals(listOf(true), changes) }
            SystemClock.sleep(200)
            assertEquals(2, backend.reads)
        } finally {
            main { recovery.close() }
        }
    }
}
