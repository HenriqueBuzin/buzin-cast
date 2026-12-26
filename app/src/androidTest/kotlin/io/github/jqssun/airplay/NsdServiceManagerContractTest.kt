package io.github.jqssun.airplay

import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jqssun.airplay.discovery.MdnsService
import io.github.jqssun.airplay.discovery.NsdServiceManager
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise real Android DNS-SD descriptions and fault-injected platform operations. */
@RunWith(AndroidJUnit4::class)
class NsdServiceManagerContractTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private class Lease(
        private val failAcquire: Boolean = false,
        private val failRelease: Boolean = false,
    ) : NsdServiceManager.MulticastLease {
        var acquisitions = 0
        var releases = 0
        var held = false
        override fun acquire() {
            acquisitions++
            held = true
            if (failAcquire) error("Platform acquire failed after allocation")
        }
        override fun release() {
            releases++
            held = false
            if (failRelease) error("Platform release reported an error")
        }
    }

    private class Backend : NsdServiceManager.Backend {
        var leaseFactory: () -> Lease = { Lease() }
        val leases = mutableListOf<Lease>()
        val attempts = linkedMapOf<NsdManager.RegistrationListener, NsdServiceInfo>()
        val installed = linkedMapOf<NsdManager.RegistrationListener, NsdServiceInfo>()
        val unregistered = mutableListOf<NsdManager.RegistrationListener>()
        var failRegistration: String? = null
        var failUnregistration = false
        var immediateFailure: String? = null

        override fun newMulticastLease(): Lease = leaseFactory().also { leases += it }

        override fun register(info: NsdServiceInfo, listener: NsdManager.RegistrationListener) {
            attempts[listener] = info
            installed[listener] = info
            if (info.serviceName == immediateFailure) {
                installed.remove(listener)
                listener.onRegistrationFailed(info, NsdManager.FAILURE_INTERNAL_ERROR)
            }
            if (info.serviceName == failRegistration) error("Registration failed after allocation")
        }

        override fun unregister(listener: NsdManager.RegistrationListener) {
            unregistered += listener
            val info = requireNotNull(installed.remove(listener)) { "Unregister called for an inactive listener" }
            if (failUnregistration) {
                listener.onUnregistrationFailed(info, NsdManager.FAILURE_INTERNAL_ERROR)
                error("Platform unregister reported an error")
            }
            listener.onServiceUnregistered(info)
        }
    }

    private fun service(name: String) = MdnsService(name, "_airplay._tcp", 7123,
        mapOf("deviceid" to "02:00:00:00:00:01", "features" to "0x1"))

    @After fun coverage() {
        if (runCatching { Class.forName("org.jacoco.agent.rt.RT") }.isSuccess) DebugCoverage.dump(context)
    }

    @Test fun partialMulticastAcquireIsRetiredAndRepeatedAcquireReleaseIsIdempotent() {
        val backend = Backend()
        val manager = NsdServiceManager(backend)
        try {
            backend.leaseFactory = { error("Wi-Fi service unavailable") }
            manager.acquireMulticastLock()
            assertTrue(backend.leases.isEmpty())

            backend.leaseFactory = { Lease(failAcquire = true, failRelease = true) }
            manager.acquireMulticastLock()
            val retired = backend.leases.single()
            assertEquals(1, retired.acquisitions)
            assertEquals(1, retired.releases)
            assertFalse(retired.held)

            backend.leaseFactory = { Lease() }
            manager.acquireMulticastLock()
            manager.acquireMulticastLock()
            val active = backend.leases.last()
            assertEquals(2, backend.leases.size)
            assertEquals(1, active.acquisitions)
            assertTrue(active.held)
            manager.release()
            manager.release()
            assertFalse(active.held)
            assertEquals(1, active.releases)

            manager.acquireMulticastLock()
            val replacement = backend.leases.last()
            assertNotSame(active, replacement)
            assertTrue(replacement.held)
            manager.release()
            assertEquals(1, replacement.releases)
        } finally {
            manager.release()
        }
    }

    @Test fun failedRegistrationDoesNotPreventAnotherServiceAndKeepsExactTxtRecords() {
        val backend = Backend().apply { failRegistration = "fail" }
        val manager = NsdServiceManager(backend)
        try {
            manager.acquireMulticastLock()
            manager.register(listOf(
                service("invalid").copy(txt = mapOf("" to "invalid-empty-key")),
                service("fail"),
                service("valid"),
            ))
            assertEquals(listOf("fail", "valid"), backend.attempts.values.map { it.serviceName })
            val failed = backend.attempts.entries.first().key
            assertEquals(listOf(failed), backend.unregistered)
            val live = backend.installed.entries.single()
            assertEquals("valid", live.value.serviceName)
            assertEquals("_airplay._tcp", live.value.serviceType)
            assertEquals(7123, live.value.port)
            assertArrayEquals("02:00:00:00:00:01".toByteArray(), live.value.attributes["deviceid"])
            assertArrayEquals("0x1".toByteArray(), live.value.attributes["features"])
            live.key.onServiceRegistered(live.value)
            manager.release()
            assertEquals(listOf(failed, live.key), backend.unregistered)
            assertTrue(backend.installed.isEmpty())
            assertFalse(backend.leases.single().held)
        } finally {
            manager.release()
        }
    }

    @Test fun immediateAndLateRegistrationCallbacksCannotRetireTheReplacement() {
        // Model a callback that retires a registration before the register
        // operation itself reports an error, without double-unregistering it.
        val backend = Backend().apply { immediateFailure = "immediate"; failRegistration = "immediate" }
        val manager = NsdServiceManager(backend)
        try {
            manager.register(listOf(service("immediate"), service("late"), service("external"), service("live")))
            val byName = backend.attempts.entries.associateBy { it.value.serviceName }
            val immediate = requireNotNull(byName["immediate"])
            val late = requireNotNull(byName["late"])
            val external = requireNotNull(byName["external"])
            val live = requireNotNull(byName["live"])
            backend.installed.remove(late.key)
            late.key.onRegistrationFailed(late.value, NsdManager.FAILURE_INTERNAL_ERROR)
            backend.installed.remove(external.key)
            external.key.onServiceUnregistered(external.value)
            assertEquals(listOf(live.key), backend.installed.keys.toList())

            manager.release()
            assertEquals(listOf(live.key), backend.unregistered)
            manager.register(listOf(service("replacement")))
            val replacement = backend.installed.entries.single()
            immediate.key.onRegistrationFailed(immediate.value, NsdManager.FAILURE_INTERNAL_ERROR)
            live.key.onServiceUnregistered(live.value)
            assertEquals("replacement", replacement.value.serviceName)
            manager.release()
            assertEquals(listOf(live.key, replacement.key), backend.unregistered)
            assertTrue(backend.installed.isEmpty())
        } finally {
            manager.release()
        }
    }

    @Test fun unregisterFailureDoesNotPreventRemainingCleanupOrNextRegistration() {
        val backend = Backend().apply { failUnregistration = true }
        val manager = NsdServiceManager(backend)
        try {
            manager.acquireMulticastLock()
            manager.register(listOf(service("one"), service("two")))
            val retired = backend.installed.keys.toList()
            manager.release()
            manager.release()
            assertEquals(retired, backend.unregistered)
            assertTrue(backend.installed.isEmpty())
            assertEquals(1, backend.leases.single().releases)
            assertFalse(backend.leases.single().held)

            backend.failUnregistration = false
            manager.register(listOf(service("new")))
            val replacement = backend.installed.keys.single()
            assertFalse(replacement in retired)
            manager.release()
            assertEquals(retired + replacement, backend.unregistered)
        } finally {
            manager.release()
        }
    }
}
