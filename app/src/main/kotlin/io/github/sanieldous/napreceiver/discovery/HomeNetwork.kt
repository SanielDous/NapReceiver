package io.github.sanieldous.napreceiver.discovery

import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import androidx.core.content.ContextCompat
import java.net.Inet4Address
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * F36: the network the cameras are in. The search and the questions to a camera go through Wi-Fi
 * or a network cable and never through mobile data, also when Android prefers another network for
 * the internet.
 */
class HomeNetwork(context: Context) {

    private val context = context.applicationContext

    class Found(val network: Network, val address: Inet4Address, val prefixLength: Int) {
        val addressText: String get() = address.hostAddress.orEmpty()
    }

    fun localNetworkAllowed(): Boolean =
        Build.VERSION.SDK_INT < ANDROID_17 ||
            ContextCompat.checkSelfPermission(context, PERMISSION_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

    /** Null if the phone is in no such network or has no IPv4 address there. */
    suspend fun find(): Found? {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            // A phone on a network cable is in the home network too.
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        var registered: ConnectivityManager.NetworkCallback? = null
        val network = try {
            withTimeoutOrNull(NETWORK_WAIT_MS) {
                suspendCancellableCoroutine<Network?> { continuation ->
                    val answered = AtomicBoolean(false)
                    val callback = object : ConnectivityManager.NetworkCallback() {
                        override fun onAvailable(network: Network) {
                            if (answered.compareAndSet(false, true)) continuation.resume(network)
                        }
                    }
                    registered = callback
                    runCatching { connectivity.registerNetworkCallback(request, callback) }
                        .onFailure { if (answered.compareAndSet(false, true)) continuation.resume(null) }
                }
            }
        } finally {
            registered?.let { runCatching { connectivity.unregisterNetworkCallback(it) } }
        } ?: return null
        val properties = connectivity.getLinkProperties(network) ?: return null
        return properties.linkAddresses.firstNotNullOfOrNull { link ->
            (link.address as? Inet4Address)?.let { Found(network, it, link.prefixLength) }
        }
    }

    private companion object {
        const val NETWORK_WAIT_MS = 1_000L
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
