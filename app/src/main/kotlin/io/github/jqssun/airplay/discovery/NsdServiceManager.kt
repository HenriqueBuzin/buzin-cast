package io.github.jqssun.airplay.discovery

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.util.Log

data class MdnsService(val name: String, val type: String, val port: Int, val txt: Map<String, String>)

/** Best-effort DNS-SD discovery; a platform registration error must not kill the receiver. */
class NsdServiceManager internal constructor(private val backend: Backend) {
    constructor(ctx: Context) : this(AndroidBackend(ctx))

    internal interface MulticastLease {
        fun acquire()
        fun release()
    }

    internal interface Backend {
        fun newMulticastLease(): MulticastLease
        fun register(info: NsdServiceInfo, listener: NsdManager.RegistrationListener)
        fun unregister(listener: NsdManager.RegistrationListener)
    }

    private class AndroidBackend(private val ctx: Context) : Backend {
        private val nsdManager by lazy {
            ctx.getSystemService(Context.NSD_SERVICE) as NsdManager
        }

        override fun newMulticastLease(): MulticastLease {
            val wifi = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val lock = wifi.createMulticastLock("airplay_mdns").apply { setReferenceCounted(false) }
            return object : MulticastLease {
                override fun acquire() = lock.acquire()
                override fun release() { if (lock.isHeld) lock.release() }
            }
        }

        override fun register(info: NsdServiceInfo, listener: NsdManager.RegistrationListener) =
            nsdManager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)

        override fun unregister(listener: NsdManager.RegistrationListener) =
            nsdManager.unregisterService(listener)
    }

    private var multicastLock: MulticastLease? = null
    private val registrations = mutableListOf<NsdManager.RegistrationListener>()

    @Synchronized fun acquireMulticastLock() {
        if (multicastLock != null) return
        try {
            // Publish ownership before acquire so partial allocation can be
            // retired even if the platform throws after taking the lock.
            val lease = backend.newMulticastLease()
            multicastLock = lease
            lease.acquire()
        } catch (failure: Exception) {
            Log.w(TAG, "Unable to acquire multicast lock", failure)
            releaseMulticastLock()
        }
    }

    @Synchronized fun register(services: List<MdnsService>) {
        services.forEach { service ->
            try {
                _register(service)
            } catch (failure: Exception) {
                Log.w(TAG, "${service.type} registration unavailable", failure)
            }
        }
    }

    private fun _register(s: MdnsService) {
        val info = NsdServiceInfo().apply {
            serviceName = s.name
            serviceType = s.type
            port = s.port
            s.txt.forEach { (k, v) ->
                // API22's NsdServiceInfo accepts empty TXT keys, while newer
                // releases reject them. Keep the DNS-SD boundary consistent.
                require(k.isNotEmpty()) { "DNS-SD TXT key must not be empty" }
                setAttribute(k, v)
            }
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {
                Log.i(TAG, "${s.type} registered: ${info.serviceName}")
            }
            override fun onRegistrationFailed(info: NsdServiceInfo, code: Int) {
                forget(this)
                Log.e(TAG, "${s.type} registration failed: $code")
            }
            override fun onServiceUnregistered(info: NsdServiceInfo) {
                forget(this)
                Log.i(TAG, "${s.type} unregistered")
            }
            override fun onUnregistrationFailed(info: NsdServiceInfo, code: Int) {
                Log.e(TAG, "${s.type} unregister failed: $code")
            }
        }
        // An asynchronous failure can arrive before registerService returns.
        registrations += listener
        try {
            backend.register(info, listener)
        } catch (failure: Exception) {
            if (registrations.remove(listener)) unregister(listener)
            throw failure
        }
    }

    @Synchronized private fun forget(listener: NsdManager.RegistrationListener) {
        registrations.remove(listener)
    }

    private fun unregister(listener: NsdManager.RegistrationListener) {
        runCatching { backend.unregister(listener) }
            .onFailure { Log.w(TAG, "Unable to unregister DNS-SD service", it) }
    }

    private fun releaseMulticastLock() {
        val retired = multicastLock
        multicastLock = null
        runCatching { retired?.release() }
            .onFailure { Log.w(TAG, "Unable to release multicast lock", it) }
    }

    @Synchronized fun release() {
        val retired = registrations.toList()
        registrations.clear()
        retired.forEach(::unregister)
        releaseMulticastLock()
    }

    companion object {
        private const val TAG = "NsdServiceManager"
    }
}
