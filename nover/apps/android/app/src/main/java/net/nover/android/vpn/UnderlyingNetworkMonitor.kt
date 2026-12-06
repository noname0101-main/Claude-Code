package net.nover.android.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.Looper

/**
 * Watches the non-VPN networks under the tunnel and reports when the one
 * in use changes (Wi-Fi ↔ mobile data, reconnects), debounced. The engine is
 * then told to re-validate its session at once (Tunnel.networkChanged).
 *
 * The VPN's own underlying network is left to the system
 * (setUnderlyingNetworks(null) = follow the default network), which also
 * makes the VPN inherit that network's metered state.
 */
class UnderlyingNetworkMonitor(
    context: Context,
    private val onChanged: () -> Unit,
) {
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var registered = false
    private var networks = linkedSetOf<Network>()
    private var lastBest: Network? = null
    private var initial = true

    private val notify = Runnable { onChanged() }

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = post { networks.add(network); changed() }
        override fun onLost(network: Network) = post { networks.remove(network); changed() }
    }

    /** Thread-safe; the work happens on the main thread. */
    fun start() = post {
        if (registered) return@post
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                // Only the network the system would pick for this request.
                cm.registerBestMatchingNetworkCallback(request, callback, handler)
            } else {
                cm.registerNetworkCallback(request, callback, handler)
            }
            registered = true
            initial = true
        } catch (_: RuntimeException) {
            // Too many callbacks registered app-wide; the engine still
            // recovers on its own through keepalives and handshake retries.
        }
    }

    /** Thread-safe; the work happens on the main thread. */
    fun stop() = post {
        handler.removeCallbacks(notify)
        if (!registered) return@post
        try {
            cm.unregisterNetworkCallback(callback)
        } catch (_: IllegalArgumentException) {
        }
        registered = false
        networks.clear()
        lastBest = null
    }

    private fun changed() {
        val best = networks.lastOrNull()
        if (best == lastBest) return
        lastBest = best
        if (initial) {
            // The first callback only reports the network the tunnel was started on.
            initial = false
            return
        }
        handler.removeCallbacks(notify)
        handler.postDelayed(notify, DEBOUNCE_MS)
    }

    private fun post(block: () -> Unit) {
        if (Looper.myLooper() == handler.looper) block() else handler.post(block)
    }

    private companion object {
        const val DEBOUNCE_MS = 750L
    }
}
