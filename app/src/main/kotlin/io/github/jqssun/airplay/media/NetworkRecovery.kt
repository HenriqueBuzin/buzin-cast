package io.github.jqssun.airplay.media

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log

/** Debounces real default-network transitions. No periodic receiver restart. */
class NetworkRecovery internal constructor(
    private val backend: Backend,
    private val apiLevel: Int,
    private val changed: (Boolean) -> Unit,
) {
    constructor(context: Context, changed: (Boolean) -> Unit) :
        this(AndroidBackend(context), Build.VERSION.SDK_INT, changed)

    internal interface Backend {
        fun fingerprint(): String?
        fun registerDefault(callback: ConnectivityManager.NetworkCallback)
        fun register(request: NetworkRequest, callback: ConnectivityManager.NetworkCallback)
        fun unregister(callback: ConnectivityManager.NetworkCallback)
    }

    private class AndroidBackend(context: Context) : Backend {
        private val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

        override fun fingerprint(): String? {
            val network = manager.currentNetworkCompat()
            val props = network?.let(manager::getLinkProperties)
            val addresses = props?.linkAddresses?.mapNotNull { it.address.hostAddress }.orEmpty().sorted()
            return if (network != null && addresses.isNotEmpty()) "$network:${addresses.joinToString()}" else null
        }

        // Only selected for the actual API >= 24 by the public constructor.
        @androidx.annotation.RequiresApi(24)
        override fun registerDefault(callback: ConnectivityManager.NetworkCallback) =
            manager.registerDefaultNetworkCallback(callback)

        override fun register(request: NetworkRequest, callback: ConnectivityManager.NetworkCallback) =
            manager.registerNetworkCallback(request, callback)

        override fun unregister(callback: ConnectivityManager.NetworkCallback) =
            manager.unregisterNetworkCallback(callback)
    }

    private val main = Handler(Looper.getMainLooper())
    private var fingerprint: String? = null
    private var initialized = false
    private var stopped = true
    private val registrations = mutableListOf<RecoveryCallback>()
    private val check = Runnable {
        synchronized(this) {
            if (stopped) return@synchronized
            // A transient platform query error is not evidence of lost
            // connectivity. Preserve the last verified route.
            val current = try {
                backend.fingerprint()
            } catch (failure: Exception) {
                Log.w(TAG, "Unable to read current network", failure)
                return@synchronized
            }
            if (!initialized) { initialized = true; fingerprint = current }
            else if (current != fingerprint) { fingerprint = current; changed(current != null) }
        }
    }

    @Synchronized private fun schedule(owner: RecoveryCallback? = null) {
        if (stopped || (owner != null && owner !in registrations)) return
        main.removeCallbacks(check)
        main.postDelayed(check, 1500)
    }

    private inner class RecoveryCallback : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = schedule(this)
        override fun onLost(network: Network) = schedule(this)
        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = schedule(this)
        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) = schedule(this)
    }

    @Synchronized fun start() {
        if (!stopped) return
        stopped = false
        fingerprint = null
        initialized = false
        try {
            val callback = RecoveryCallback().also { registrations += it }
            if (apiLevel >= 24) {
                backend.registerDefault(callback)
                // Older default-network callbacks can miss per-app VPN changes.
                if (apiLevel in 24..27) {
                    val vpnCallback = RecoveryCallback().also { registrations += it }
                    backend.register(
                        NetworkRequest.Builder()
                            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                            .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                            .build(),
                        vpnCallback,
                    )
                }
            } else {
                backend.register(
                    NetworkRequest.Builder().removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(),
                    callback,
                )
            }
            schedule()
        } catch (failure: Exception) {
            // A partially installed observer must not leak callbacks or
            // prevent the receiver service from starting. A later start
            // can retry with entirely fresh callback identities.
            Log.w(TAG, "Unable to register network recovery", failure)
            close()
        }
    }

    @Synchronized fun close() {
        stopped = true
        main.removeCallbacks(check)
        registrations.asReversed().forEach {
            runCatching { backend.unregister(it) }
                .onFailure { failure -> Log.w(TAG, "Unable to unregister network recovery", failure) }
        }
        registrations.clear()
    }

    companion object {
        private const val TAG = "NetworkRecovery"
    }
}
