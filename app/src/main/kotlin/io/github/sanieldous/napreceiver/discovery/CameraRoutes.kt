package io.github.sanieldous.napreceiver.discovery

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import io.github.sanieldous.napreceiver.core.stream.CameraNetwork
import io.github.sanieldous.napreceiver.core.stream.CameraRoute
import io.github.sanieldous.napreceiver.core.stream.HomeCandidate
import io.github.sanieldous.napreceiver.core.stream.HomeNetworkRule
import io.github.sanieldous.napreceiver.core.stream.LocalInterface
import io.github.sanieldous.napreceiver.core.stream.NetworkLoss
import io.github.sanieldous.napreceiver.core.stream.Transport
import io.github.sanieldous.napreceiver.core.stream.VpnBlocksHomeNetworkException
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import java.io.IOException
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.UnknownHostException

/**
 * N4a: the one place that decides which way a connection to the camera takes. It gathers the
 * facts from Android (home networks, whether Android lets a socket bind to them, the default
 * network, the phone's own interfaces) and leaves the decision to [HomeNetworkRule].
 *
 * While monitoring runs it follows the home networks ([follow]); otherwise every question looks
 * at the networks Android has right now. Any thread may ask for a way.
 */
class CameraRoutes(context: Context) {

    private val connectivity = context.applicationContext.getSystemService(ConnectivityManager::class.java)

    /** The home networks in the order they came, oldest first. Guarded by itself. */
    private val networks = LinkedHashSet<Network>()
    private var callback: ConnectivityManager.NetworkCallback? = null

    /** Whether Android tells this about home networks coming and going. */
    @Volatile
    var following: Boolean = false
        private set

    @Volatile
    private var lastRoute = ""

    /**
     * Follows the home networks until [stop]. [onHomeNetwork] is called on [handler] when one comes
     * (F17), [onLastHomeNetworkLost] when the last one goes (F21). The networks there already count at once,
     * so that the first attempt does not wait for Android's first answer. If Android refuses, that
     * is logged and the caller asks again before the next attempt; meanwhile every way is looked
     * up afresh. Main thread.
     */
    fun follow(handler: Handler, onHomeNetwork: () -> Unit, onLastHomeNetworkLost: () -> Unit) {
        if (following) return
        synchronized(networks) {
            networks.clear()
            networks.addAll(scan())
        }
        val newCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                synchronized(networks) {
                    networks.remove(network)
                    networks.add(network)
                }
                onHomeNetwork()
            }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                synchronized(networks) {
                    if (reachesCamera(capabilities)) networks.add(network) else networks.remove(network)
                }
            }

            override fun onLost(network: Network) {
                val left = synchronized(networks) {
                    if (!networks.remove(network)) return
                    networks.size
                }
                if (NetworkLoss.fromHomeNetworks(left)) onLastHomeNetworkLost()
            }
        }
        following = runCatching { connectivity.registerNetworkCallback(request(), newCallback, handler) }
            .onFailure { DiagnosticLog.add(LOG_TAG, "home networks cannot be followed, asked again before the next attempt", it) }
            .isSuccess
        callback = if (following) newCallback else null
    }

    fun stop() {
        callback?.let { runCatching { connectivity.unregisterNetworkCallback(it) } }
        callback = null
        following = false
        synchronized(networks) { networks.clear() }
    }

    /**
     * The way to the camera at [host] for one attempt. Null if there is none (no Wi-Fi, no cable,
     * no hotspot with the camera in it); throws a [VpnBlocksHomeNetworkException] if a VPN blocks
     * the way into the home network.
     */
    fun routeFor(host: String?): CameraNetwork? {
        val candidates = candidates()
        val home = HomeNetworkRule.choose(candidates, host)
        val refused = home != null && bindRefused(home)
        val camera = host?.takeIf { HomeNetworkRule.ipv4(it) != null }
        val route = HomeNetworkRule.route(
            homeNetwork = home != null,
            bindRefused = refused,
            defaultTransports = defaultTransports(),
            camera = host,
            interfaces = if (home == null && camera != null) localInterfaces() else emptyList(),
            networkInterfaces = if (home == null && camera != null) networkInterfaceNames() else emptySet(),
        )
        tell(route)
        return when (route) {
            CameraRoute.Home -> BoundNetwork(checkNotNull(home))
            CameraRoute.ThroughVpn -> ThroughVpnNetwork
            is CameraRoute.Hotspot -> HotspotNetwork(InetAddress.getByAddress(ipv4Bytes(route.localAddress)))
            CameraRoute.VpnBlocks -> throw VpnBlocksHomeNetworkException()
            CameraRoute.NoNetwork -> null
        }
    }

    /** The home network for the search (F36), never the hotspot. Null if there is none or a VPN blocks it. */
    fun homeForSearch(): HomeNetwork.Found? {
        val candidates = candidates()
        val home = HomeNetworkRule.choose(candidates, null) ?: return null
        val route = when (HomeNetworkRule.route(true, bindRefused(home), defaultTransports(), null)) {
            CameraRoute.Home -> BoundNetwork(home)
            CameraRoute.ThroughVpn -> ThroughVpnNetwork
            else -> return null
        }
        val link = connectivity.getLinkProperties(home)?.linkAddresses?.firstOrNull { it.address is Inet4Address } ?: return null
        return HomeNetwork.Found(route, link.address as Inet4Address, link.prefixLength)
    }

    /** The home networks with what the rule needs to choose, oldest first. */
    private fun candidates(): List<HomeCandidate<Network>> {
        val known = if (following) synchronized(networks) { networks.toList() } else scan()
        val default = connectivity.activeNetwork
        return known.map { network ->
            val links = connectivity.getLinkProperties(network)?.linkAddresses.orEmpty()
                .mapNotNull { link -> (link.address as? Inet4Address)?.hostAddress?.let { it to link.prefixLength } }
            HomeCandidate(network, links, isDefault = network == default)
        }
    }

    /** The home networks Android has right now. */
    @Suppress("DEPRECATION") // allNetworks: the one way to see them all without waiting for a callback.
    private fun scan(): List<Network> = runCatching {
        connectivity.allNetworks.filter { network ->
            connectivity.getNetworkCapabilities(network)?.let { reachesCamera(it) } == true
        }
    }.getOrDefault(emptyList())

    /**
     * Whether Android refuses to bind a socket to [network]. A VPN that applies to the app and
     * allows no bypass does that (EPERM), whether or not it blocks connections without VPN.
     */
    private fun bindRefused(network: Network): Boolean = try {
        Socket().use { network.bindSocket(it) }
        false
    } catch (_: IOException) {
        true
    } catch (_: SecurityException) {
        true
    }

    private fun defaultTransports(): Set<Transport>? =
        connectivity.activeNetwork?.let { connectivity.getNetworkCapabilities(it) }?.let { transportsOf(it) }

    /** The IPv4 addresses of the phone's interfaces, for the hotspot rule. */
    private fun localInterfaces(): List<LocalInterface> = runCatching {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().flatMap { device ->
            val up = runCatching { device.isUp }.getOrDefault(false)
            val loopback = runCatching { device.isLoopback }.getOrDefault(true)
            val pointToPoint = runCatching { device.isPointToPoint }.getOrDefault(true)
            device.interfaceAddresses.orEmpty().mapNotNull { entry ->
                val address = entry.address as? Inet4Address ?: return@mapNotNull null
                LocalInterface(device.name, address.hostAddress.orEmpty(), entry.networkPrefixLength.toInt(), up, loopback, pointToPoint)
            }
        }
    }.getOrDefault(emptyList())

    /**
     * The interfaces Android has a network for: mobile data, VPN, Wi-Fi and the rest. None of
     * them is the hotspot the phone serves itself. The IPv4 link of 464XLAT on mobile data is a
     * stacked link Android does not name publicly; its /32 keeps it out of the hotspot rule.
     */
    @Suppress("DEPRECATION")
    private fun networkInterfaceNames(): Set<String> = runCatching {
        connectivity.allNetworks.mapNotNull { connectivity.getLinkProperties(it)?.interfaceName }.toSet()
    }.getOrDefault(emptySet())

    private fun tell(route: CameraRoute) {
        val text = when (route) {
            CameraRoute.Home -> "bound to the Wi-Fi or cable"
            CameraRoute.ThroughVpn -> "through the VPN, which runs over the Wi-Fi or cable"
            is CameraRoute.Hotspot -> "from the phone's own hotspot"
            CameraRoute.VpnBlocks -> "none, a VPN blocks the Wi-Fi"
            CameraRoute.NoNetwork -> "none, no Wi-Fi or cable"
        }
        if (text != lastRoute) {
            lastRoute = text
            DiagnosticLog.add(LOG_TAG, "way to the camera: $text")
        }
    }

    companion object {
        private const val LOG_TAG = "Network"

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

        fun transportsOf(capabilities: NetworkCapabilities): Set<Transport> = buildSet {
            if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) add(Transport.WIFI)
            if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) add(Transport.ETHERNET)
            if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) add(Transport.CELLULAR)
            if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            ) {
                add(Transport.VPN)
            }
            if (isEmpty()) add(Transport.OTHER)
        }

        /** N4a: whether [capabilities] belong to a home network. */
        fun reachesCamera(capabilities: NetworkCapabilities): Boolean = HomeNetworkRule.reachesCamera(transportsOf(capabilities))

        private fun ipv4Bytes(text: String): ByteArray {
            val value = checkNotNull(HomeNetworkRule.ipv4(text))
            return byteArrayOf((value ushr 24).toByte(), (value ushr 16).toByte(), (value ushr 8).toByte(), value.toByte())
        }
    }
}

/** N4a: bound to the home network; names are looked up there. */
class BoundNetwork(private val network: Network) : CameraNetwork {
    override fun resolve(host: String): List<InetAddress> = network.getAllByName(host).toList()

    override fun bind(socket: Socket) = network.bindSocket(socket)

    override fun bind(socket: DatagramSocket) = network.bindSocket(socket)
}

/**
 * N4a: a VPN that runs over the Wi-Fi or a cable refused the binding. The socket stays unbound:
 * it goes into the VPN, or falls through to the Wi-Fi where the VPN leaves the local network out.
 */
object ThroughVpnNetwork : CameraNetwork {
    override fun resolve(host: String): List<InetAddress> = InetAddress.getAllByName(host).toList()

    override fun bind(socket: Socket) = Unit

    override fun bind(socket: DatagramSocket) = Unit
}

/**
 * N4a: the camera is in the network of the phone's own hotspot. Every socket leaves from the
 * phone's address there; if the hotspot goes, that bind fails and nothing goes anywhere else.
 * Only addresses, never names.
 */
class HotspotNetwork(private val local: InetAddress) : CameraNetwork {
    override fun resolve(host: String): List<InetAddress> {
        if (HomeNetworkRule.ipv4(host) == null) throw UnknownHostException("no names in the hotspot: $host")
        return listOf(InetAddress.getByName(host))
    }

    override fun bind(socket: Socket) = socket.bind(InetSocketAddress(local, 0))

    override fun bind(socket: DatagramSocket) = socket.bind(InetSocketAddress(local, 0))
}
