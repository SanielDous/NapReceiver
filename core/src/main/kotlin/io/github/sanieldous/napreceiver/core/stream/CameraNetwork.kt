package io.github.sanieldous.napreceiver.core.stream

import io.github.sanieldous.napreceiver.core.camera.ConnectionFailure
import io.github.sanieldous.napreceiver.core.watchdog.OutageCause
import java.net.ConnectException
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketException

/**
 * N4a: the way every connection to the camera goes, chosen by [HomeNetworkRule]: bound to the
 * Wi-Fi or the network cable of the home, through a VPN that runs over them, or from the address
 * of the phone's own hotspot. Never the default network as such: without Wi-Fi that is mobile
 * data, and a host there could answer at the address of the camera and receive its credentials.
 */
public interface CameraNetwork {
    /** The addresses of [host], looked up the same way. */
    public fun resolve(host: String): List<InetAddress>

    /** Prepares [socket], not yet connected, to go this way only. */
    public fun bind(socket: Socket)

    /** As [bind], for the UDP questions of the camera search. */
    public fun bind(socket: DatagramSocket)

    /**
     * Checks [socket] right after it connected, before it is handed on and before anything is sent
     * over it. Bound ways have nothing to check. The way through a VPN leaves the socket unbound,
     * so the system chooses where it goes at the connect; if that was not the home network or the
     * VPN (a VPN that went to mobile data meanwhile, a Wi-Fi that went away during a slow lookup),
     * the socket is closed and a [NoHomeNetworkException] thrown (see [SourceAddresses]).
     */
    public fun checkConnected(socket: Socket) {}

    /**
     * Whether [checkConnected] has something to check. A socket handed on before it is connected
     * could not be checked, so such a way gives none (see [TimedSocketFactory.createSocket]).
     */
    public val checksAfterConnect: Boolean get() = false

    /** What kind of way this is, for what the texts say about an attempt that went it. */
    public val kind: WayKind get() = WayKind.BOUND
}

/** N4a: the kind of way one attempt took. */
public enum class WayKind {
    /** Bound to the Wi-Fi or the network cable. */
    BOUND,

    /** Unbound, because a VPN app refused the binding; it may go into the VPN's tunnel. */
    THROUGH_VPN,

    /** From the address of the phone's own hotspot. */
    HOTSPOT,

    /** No way: the camera was not tried. */
    NONE,
}

/**
 * N4a: when the texts add that a VPN app redirects the connection. Only when the camera did not
 * answer (the connect timed out, was refused or found no route: all of these are
 * [OutageCause.CONNECT_TIMEOUT] in monitoring and [ConnectionFailure.NO_ANSWER] in the test) and
 * the attempt went through a VPN: a VPN app without an exception for the home network sends the
 * connection into its tunnel, where the camera is not. A camera that answered and then sent no
 * data or no sound was reached, so the way is not the reason. Text only: timing, alarm and the
 * watchdog stay as they are.
 *
 * The way only says that Android refused the binding; a VPN app that leaves the home network out
 * lets the connection straight into the Wi-Fi, so the texts say "may be redirecting". Once a
 * connection of the run stood on that way ([connectedThroughVpnBefore]), the VPN let the camera
 * through, and a camera that stops answering later gets the ordinary text.
 */
public object VpnHint {
    public fun applies(cause: OutageCause?, way: WayKind, connectedThroughVpnBefore: Boolean = false): Boolean =
        way == WayKind.THROUGH_VPN && cause == OutageCause.CONNECT_TIMEOUT && !connectedThroughVpnBefore

    /**
     * Whether the text says that a VPN app sends the connections over mobile data, where the app
     * does not go (N4a): the VPN refused the binding while running over mobile data, or a
     * connection through the VPN went elsewhere and was closed before use (no home network on a
     * way through a VPN). Otherwise "no home network" is told as "no Wi-Fi".
     */
    public fun overMobileData(cause: OutageCause?, way: WayKind): Boolean =
        cause == OutageCause.VPN_BLOCKS_HOME_NETWORK || (cause == OutageCause.NETWORK_LOST && way == WayKind.THROUGH_VPN)

    public fun failure(failure: ConnectionFailure, way: WayKind): ConnectionFailure = when {
        way != WayKind.THROUGH_VPN -> failure
        failure == ConnectionFailure.NO_ANSWER -> ConnectionFailure.NO_ANSWER_THROUGH_VPN
        // A connection through the VPN that went elsewhere was closed before use.
        failure == ConnectionFailure.NO_WIFI -> ConnectionFailure.VPN_BLOCKS_HOME_NETWORK
        else -> failure
    }
}

/**
 * N4a: the local addresses a connection through a VPN may leave from: those of the home network and
 * of the VPN at the time the way was chosen. A connection from any other address went elsewhere,
 * mobile data for one, and must not carry a byte.
 */
public class SourceAddresses(addresses: Collection<InetAddress>) {
    private val allowed = addresses.map { it.address.toList() }.toSet()

    /** Whether [local] is one of the addresses. */
    public fun allow(local: InetAddress?): Boolean = local != null && local.address.toList() in allowed

    /** Closes [socket] and throws a [NoHomeNetworkException] unless it left from one of the addresses. */
    public fun check(socket: Socket) {
        if (allow(socket.localAddress)) return
        runCatching { socket.close() }
        throw NoHomeNetworkException()
    }
}

/** How a network reaches the phone, as far as [HomeNetworkRule] needs to know. */
public enum class Transport { WIFI, ETHERNET, CELLULAR, VPN, OTHER }

/** One IPv4 address of a network interface of the phone, for the hotspot rule. */
public data class LocalInterface(
    val name: String,
    val address: String,
    val prefixLength: Int,
    val up: Boolean = true,
    val loopback: Boolean = false,
    val pointToPoint: Boolean = false,
    val multicast: Boolean = true,
)

/** A home network the rule may choose: its IPv4 link addresses, and whether it is the default network. */
public data class HomeCandidate<N>(
    val network: N,
    /** Own address and prefix length of each IPv4 link address. */
    val links: List<Pair<String, Int>>,
    val isDefault: Boolean,
)

/** N4a: which way a connection to the camera takes, or why it is not tried. */
public sealed interface CameraRoute {
    /** Bound to the chosen home network (Wi-Fi or Ethernet). */
    public data object Home : CameraRoute

    /**
     * A VPN on the phone refuses the binding to the home network, and it runs over Wi-Fi or a
     * cable only: the socket stays unbound and goes into the VPN or falls through to the Wi-Fi.
     */
    public data object ThroughVpn : CameraRoute

    /** No home network, but the camera is in the network of the phone's own hotspot. */
    public data class Hotspot(val localAddress: String) : CameraRoute

    /** A VPN refuses the binding, and going through it could lead elsewhere than the home. */
    public data object VpnBlocks : CameraRoute

    /** No Wi-Fi, no cable, and no hotspot with the camera in it. */
    public data object NoNetwork : CameraRoute
}

/**
 * N4a: which networks may carry a connection to the camera, from plain facts about the phone. The
 * app gathers the facts; the decisions are all here, in one place.
 */
public object HomeNetworkRule {

    /**
     * A home network: Wi-Fi or a network cable, and no VPN, even one that runs over the Wi-Fi. An
     * allow-list, so that a kind of network that is new or rare (Bluetooth, USB, satellite) is
     * never used by accident.
     */
    public fun reachesCamera(transports: Set<Transport>): Boolean =
        Transport.VPN !in transports &&
            Transport.CELLULAR !in transports &&
            (Transport.WIFI in transports || Transport.ETHERNET in transports)

    /**
     * Whether a socket may stay unbound when a VPN refuses the binding to the home network: the
     * default network is that VPN, and it names only Wi-Fi or a cable as the networks it runs
     * over, never mobile data. Such a socket goes into the VPN or falls through to the Wi-Fi, never
     * to plain mobile data. A VPN that moves to mobile data between this check and the connect is
     * a small gap that remains: it is checked again before every attempt.
     */
    public fun mayGoThroughVpn(defaultTransports: Set<Transport>?): Boolean =
        defaultTransports != null &&
            Transport.VPN in defaultTransports &&
            Transport.CELLULAR !in defaultTransports &&
            (Transport.WIFI in defaultTransports || Transport.ETHERNET in defaultTransports)

    /**
     * The way for one attempt.
     *
     * @param homeNetwork a home network exists.
     * @param bindRefused Android refused to bind a socket to it (a VPN that applies to the app and
     *   allows no bypass does that).
     * @param defaultTransports the transports of the default network, null if there is none.
     * @param camera the address of the camera as given, an IPv4 literal or a name; null if unknown.
     * @param interfaces the IPv4 addresses of the phone's interfaces, for the hotspot.
     * @param networkInterfaces the names of the interfaces Android has a network for (mobile data,
     *   VPN, Wi-Fi, ...). Never used for the hotspot: those are the ways a leak would take.
     * @param homeLinks own address and prefix length of each IPv4 link of the chosen home network.
     *   A camera in one of them is reached through the home network, never the hotspot; one that is
     *   in none of them but in the phone's own hotspot is reached there, also beside a Wi-Fi.
     */
    public fun route(
        homeNetwork: Boolean,
        bindRefused: Boolean,
        defaultTransports: Set<Transport>?,
        camera: String?,
        interfaces: List<LocalInterface> = emptyList(),
        networkInterfaces: Set<String> = emptySet(),
        homeLinks: List<Pair<String, Int>> = emptyList(),
    ): CameraRoute {
        val inHome = camera != null && homeLinks.any { (own, prefix) -> onLink(own, prefix, camera) }
        val hotspot = if (inHome) null else hotspotAddress(camera, interfaces, networkInterfaces)
        return when {
            hotspot != null -> CameraRoute.Hotspot(hotspot)
            else -> homeRoute(homeNetwork, bindRefused, defaultTransports)
        }
    }

    private fun homeRoute(homeNetwork: Boolean, bindRefused: Boolean, defaultTransports: Set<Transport>?): CameraRoute = when {
        homeNetwork && !bindRefused -> CameraRoute.Home
        homeNetwork && mayGoThroughVpn(defaultTransports) -> CameraRoute.ThroughVpn
        homeNetwork && defaultTransports?.contains(Transport.VPN) == true -> CameraRoute.VpnBlocks
        // Refused without a VPN: the network went away in the meantime.
        else -> CameraRoute.NoNetwork
    }

    /**
     * The address of the phone's own hotspot the camera is in, or null. Only an IPv4 literal is
     * looked for, never a name: a name would have to be looked up somewhere.
     *
     * What keeps mobile data out is that Android has a network for it: every interface named by a
     * network ([networkInterfaces]: mobile data, VPN, Wi-Fi) is left out. The flags only add to
     * that. Down and loopback interfaces are left out, and so are interfaces without multicast and
     * point-to-point ones: a tunnel is point-to-point, but the mobile data interfaces of Qualcomm
     * (`rmnet_data*`) carry raw IP without that flag; they have no multicast. The hotspot must also
     * have a private address (RFC 1918) and serve a network of some size (/16 to /30), as a
     * hotspot does; a /31 or /32, such as the IPv4 link of 464XLAT on mobile data, is a link to a
     * single other end. No names of interfaces are guessed.
     */
    public fun hotspotAddress(camera: String?, interfaces: List<LocalInterface>, networkInterfaces: Set<String>): String? {
        if (camera == null || ipv4(camera) == null) return null
        return interfaces.firstOrNull { local ->
            local.up && !local.loopback && !local.pointToPoint && local.multicast &&
                local.name !in networkInterfaces &&
                isPrivate(local.address) &&
                local.prefixLength in MIN_HOTSPOT_PREFIX..MAX_HOTSPOT_PREFIX &&
                onLink(local.address, local.prefixLength, camera)
        }?.address
    }

    /** Whether [address] is a private IPv4 address (RFC 1918: 10/8, 172.16/12, 192.168/16). */
    public fun isPrivate(address: String): Boolean {
        val value = ipv4(address) ?: return false
        return PRIVATE_RANGES.any { (network, prefixLength) -> (value xor network) ushr (IPV4_BITS - prefixLength) == 0 }
    }

    /**
     * With several home networks: the one whose link holds the camera's address, else the default
     * network if it is one, else the newest. [candidates] are ordered from oldest to newest.
     */
    public fun <N> choose(candidates: List<HomeCandidate<N>>, camera: String?): N? {
        if (candidates.isEmpty()) return null
        if (camera != null && ipv4(camera) != null) {
            candidates.lastOrNull { candidate -> candidate.links.any { (own, prefix) -> onLink(own, prefix, camera) } }
                ?.let { return it.network }
        }
        return (candidates.lastOrNull { it.isDefault } ?: candidates.last()).network
    }

    /** Whether [address] lies in the network of [own]/[prefixLength] and is not [own] itself. */
    public fun onLink(own: String, prefixLength: Int, address: String): Boolean {
        val mine = ipv4(own) ?: return false
        val other = ipv4(address) ?: return false
        if (prefixLength !in 0..IPV4_BITS) return false
        val mask = if (prefixLength == 0) 0 else (-1 shl (IPV4_BITS - prefixLength))
        return other != mine && (mine and mask) == (other and mask)
    }

    /** The IPv4 literal [text] as a number, or null if it is none. No lookup ever. */
    public fun ipv4(text: String): Int? {
        val parts = text.split('.')
        if (parts.size != 4) return null
        var value = 0
        for (part in parts) {
            if (part.length !in 1..3 || !part.all { it in '0'..'9' }) return null
            val number = part.toInt()
            if (number > MAX_OCTET) return null
            value = (value shl 8) or number
        }
        return value
    }

    private const val IPV4_BITS = 32
    private const val MAX_OCTET = 255

    /** RFC 1918: 10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16. */
    private val PRIVATE_RANGES = listOf(0x0A000000 to 8, 0xAC100000.toInt() to 12, 0xC0A80000.toInt() to 16)

    /** A hotspot serves a network of some size; a /31 or /32 is a link to one other end. */
    private const val MIN_HOTSPOT_PREFIX = 16
    private const val MAX_HOTSPOT_PREFIX = 30
}

/**
 * N4a: whether a network loss ends the stream (F21). Only the last home network going counts, not
 * the default network: with a Wi-Fi without internet beside mobile data, losing mobile data leaves
 * the camera where it was. The default network still counts while the home networks cannot be
 * followed (Android refused the request), so that a loss is never seen later than before.
 */
public object NetworkLoss {
    /**
     * [overHotspot]: the stream goes over the phone's own hotspot. A Wi-Fi the phone is in at the
     * same time is then not the way to the camera, and losing it ends nothing; a hotspot that goes
     * is found by the missing data.
     */
    public fun fromHomeNetworks(homeNetworksLeft: Int, overHotspot: Boolean = false): Boolean =
        homeNetworksLeft == 0 && !overHotspot

    public fun fromDefaultNetwork(followingHomeNetworks: Boolean, overHotspot: Boolean = false): Boolean =
        !followingHomeNetworks && !overHotspot
}

/**
 * N4a: there is no Wi-Fi, no network cable and no hotspot with the camera, so the connection to
 * the camera was not even tried. Monitoring tells this as "no network connection" (F21).
 */
public class NoHomeNetworkException : SocketException("no Wi-Fi or Ethernet network to reach the camera through")

/** N4a: a VPN on the phone refuses the way into the home network, so the camera was not tried. */
public class VpnBlocksHomeNetworkException : SocketException("a VPN app refuses the way into the Wi-Fi and runs over mobile data")

/** N4a: whether the connection failed because there was no home network to try it in. */
public fun Throwable.homeNetworkMissing(): Boolean = anyInChain { it is NoHomeNetworkException }

/** N4a: whether the connection failed because a VPN refused the way into the home network. */
public fun Throwable.vpnBlocksHomeNetwork(): Boolean = anyInChain { it is VpnBlocksHomeNetworkException }

/**
 * F16: whether the camera could not be reached at all: the connect timed out, was refused (no
 * RTSP server at that port) or found no route to the address (no device there, as a camera that
 * is switched off). In this error, one of its causes, or one of the errors attached as
 * suppressed; a camera name with several addresses tries them all.
 */
public fun Throwable.cameraUnreachable(): Boolean =
    !homeNetworkMissing() && !vpnBlocksHomeNetwork() &&
        anyInChain { it is ConnectTimeoutException || it is ConnectException || it is NoRouteToHostException }

internal fun Throwable.anyInChain(test: (Throwable) -> Boolean): Boolean {
    val seen = mutableSetOf<Throwable>()
    val open = ArrayDeque<Throwable>().apply { add(this@anyInChain) }
    while (open.isNotEmpty()) {
        val error = open.removeFirst()
        if (!seen.add(error)) continue
        if (test(error)) return true
        error.cause?.let(open::add)
        open.addAll(error.suppressed)
    }
    return false
}
