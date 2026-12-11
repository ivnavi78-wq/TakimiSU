package eu.kanade.tachiyomi.util.system

import android.content.Context
import android.net.ConnectivityManager.NetworkCallback
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

data class NetworkState(
    val isConnected: Boolean,
    val isValidated: Boolean,
    val isWifi: Boolean,
) {
    val isOnline = isConnected && isValidated
}

fun Context.activeNetworkState(): NetworkState {
    // KMK -->
    val manager = connectivityManager
    val capabilities = manager.getNetworkCapabilities(manager.activeNetwork)
    return NetworkState(
        isConnected = capabilities != null,
        isValidated = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true,
        isWifi = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true,
    )
    // KMK <--
}

fun Context.networkStateFlow() = callbackFlow {
    val networkCallback = object : NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            trySend(activeNetworkState())
        }
        override fun onLost(network: Network) {
            trySend(activeNetworkState())
        }
    }

    // KMK -->
    val manager = connectivityManager
    manager.registerDefaultNetworkCallback(networkCallback)
    trySend(activeNetworkState())
    awaitClose {
        manager.unregisterNetworkCallback(networkCallback)
    }
}.distinctUntilChanged()
// KMK <--
