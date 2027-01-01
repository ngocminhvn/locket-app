package com.locket.app.app.session

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.locket.app.app.LocketXApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.*

/** Null means not observed yet. Keep only one platform registration for all foreground listeners. */
internal class NetworkStatusMonitor(scope: CoroutineScope) {
    private val manager get() = LocketXApplication.instance.getSystemService(ConnectivityManager::class.java)

    private fun canReachInternet(caps: NetworkCapabilities?) =
        caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)

    fun connected(): Boolean = try {
        val cm = manager
        cm == null || canReachInternet(cm.getNetworkCapabilities(cm.activeNetwork))
    } catch (_: SecurityException) {
        true // Leave the existing transport retry policy in control.
    }

    val online: StateFlow<Boolean?> = callbackFlow<Boolean?> {
        val cm = manager
        if (cm == null) {
            trySend(true)
            return@callbackFlow
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                trySend(canReachInternet(caps))
            }
            override fun onLost(network: Network) {
                trySend(false)
            }
        }
        try {
            cm.registerDefaultNetworkCallback(callback)
        } catch (_: RuntimeException) {
            // A device that rejects registration must not strand sockets waiting forever.
            trySend(true)
            return@callbackFlow
        }
        trySend(connected())
        awaitClose { runCatching { cm.unregisterNetworkCallback(callback) } }
    }.distinctUntilChanged().stateIn(scope, SharingStarted.WhileSubscribed(0, 0), null)
}
