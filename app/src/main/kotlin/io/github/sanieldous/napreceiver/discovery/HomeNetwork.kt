package io.github.sanieldous.napreceiver.discovery

import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import androidx.core.content.ContextCompat
import io.github.sanieldous.napreceiver.core.stream.CameraNetwork
import io.github.sanieldous.napreceiver.core.stream.HomeNetworkRule
import io.github.sanieldous.napreceiver.core.stream.Transport
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * F36, N4a: the network the cameras are in. The search, the questions to a camera and the stream
 * itself go through Wi-Fi or a network cable and never through mobile data or a VPN, also when
 * Android prefers another network for the internet.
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
        val network = findNetwork() ?: return null
        val properties = connectivity.getLinkProperties(network) ?: return null
        return properties.linkAddresses.firstNotNullOfOrNull { link ->
            (link.address as? Inet4Address)?.let { Found(network, it, link.prefixLength) }
        }
    }

    /** N4a: the home network, waiting a moment for Android to name it. Null if there is none. */
    suspend fun findNetwork(): Network? {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val request = request()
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
        }
        return network
    }

    companion object {
        private const val NETWORK_WAIT_MS = 1_000L
        private const val ANDROID_17 = 37
        private const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

        /**
         * N4a: Wi-Fi or a network cable, with or without internet. The builder asks for a network
         * that is no VPN by default; it is said here as well, because a VPN names the Wi-Fi it
         * runs over among its own transports.
         */
        fun request(): NetworkRequest = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            // A phone on a network cable is in the home network too.
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()

        /** N4a: whether [capabilities] belong to a network that may carry a connection to the camera. */
        fun reachesCamera(capabilities: NetworkCapabilities): Boolean = HomeNetworkRule.reachesCamera(
            buildSet {
                if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) add(Transport.WIFI)
                if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) add(Transport.ETHERNET)
                if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) add(Transport.CELLULAR)
                if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                    !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                ) {
                    add(Transport.VPN)
                }
            },
        )
    }
}

/** N4a: the connections of the player go through [network] only, and look names up there. */
class AndroidCameraNetwork(private val network: Network) : CameraNetwork {
    override fun resolve(host: String): List<InetAddress> = network.getAllByName(host).toList()

    override fun bind(socket: Socket) = network.bindSocket(socket)
}

/**
 * N4a: follows the home network while monitoring runs, so that every connection of the player
 * goes through it. [onHomeNetwork] is called on [handler] when a home network comes (F17); mobile
 * data or a VPN coming up is no reason to try again, because the camera is not reached that way.
 */
class HomeNetworkTracker(context: Context, private val handler: Handler, private val onHomeNetwork: () -> Unit) {

    private val connectivity = context.applicationContext.getSystemService(ConnectivityManager::class.java)

    /** The home networks in the order they came; the newest is used. Guarded by itself. */
    private val networks = LinkedHashSet<Network>()
    private var registered = false

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            synchronized(networks) {
                networks.remove(network)
                networks.add(network)
            }
            onHomeNetwork()
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            synchronized(networks) {
                if (HomeNetwork.reachesCamera(capabilities)) networks.add(network) else networks.remove(network)
            }
        }

        override fun onLost(network: Network) {
            synchronized(networks) { networks.remove(network) }
        }
    }

    fun start() {
        if (registered) return
        registered = runCatching { connectivity.registerNetworkCallback(HomeNetwork.request(), callback, handler) }.isSuccess
    }

    fun stop() {
        if (registered) runCatching { connectivity.unregisterNetworkCallback(callback) }
        registered = false
        synchronized(networks) { networks.clear() }
    }

    /**
     * The home network now, from any thread. Until Android has named one after [start], the
     * network the phone uses by default counts if it is one.
     */
    fun current(): Network? = synchronized(networks) { networks.lastOrNull() }
        ?: connectivity.activeNetwork?.takeIf { network ->
            connectivity.getNetworkCapabilities(network)?.let { HomeNetwork.reachesCamera(it) } == true
        }
}
