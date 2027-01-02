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
 * of the phone's own hotspot; and only where the user allowed it in the settings, through a VPN
 * app whatever it runs over, mobile data too. Never the default network as such: without Wi-Fi
 * that is mobile data, and a host there could answer at the address of the camera and receive its
 * credentials.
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

    /**
     * Unbound into a VPN app that is the default network, whatever it runs over, mobile data too.
     * Only with the setting that allows it; each connection must leave from an address of the VPN.
     */
    THROUGH_VPN_OVER_MOBILE_DATA,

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
     * As [applies], for the way through a VPN app over mobile data that the settings allow. The
     * advice differs: switching the VPN off cannot help there, it is the only way to the camera;
     * the text asks whether the VPN leads into the network the camera is in.
     */
    public fun appliesOverMobileData(cause: OutageCause?, way: WayKind, connectedThroughVpnBefore: Boolean = false): Boolean =
        way == WayKind.THROUGH_VPN_OVER_MOBILE_DATA && cause == OutageCause.CONNECT_TIMEOUT && !connectedThroughVpnBefore

    /**
     * Whether the text says that a VPN app sends the connections over mobile data, where the app
     * does not go (N4a): the VPN refused the binding while running over mobile data, or a
     * connection through the VPN went elsewhere and was closed before use (no home network on a
     * way through a VPN). Otherwise "no home network" is told as "no Wi-Fi".
     */
    public fun overMobileData(cause: OutageCause?, way: WayKind): Boolean =
        cause == OutageCause.VPN_BLOCKS_HOME_NETWORK || (cause == OutageCause.NETWORK_LOST && way == WayKind.THROUGH_VPN)

    /**
     * Which text tells that the app's own rule sent nothing ([NoWay]), or null for any other cause.
     * [vpnAllowed] is the setting that allows a VPN app over mobile data; without it the texts are
     * those of before the setting. With it, no text may say that the app never goes through a VPN
     * app over mobile data.
     */
    public fun noWay(cause: OutageCause?, way: WayKind, vpnAllowed: Boolean = false): NoWay? = when (cause) {
        OutageCause.VPN_BLOCKS_HOME_NETWORK -> if (vpnAllowed) NoWay.NO_WIFI_OR_VPN else NoWay.VPN_OVER_MOBILE_DATA
        OutageCause.NETWORK_LOST -> when {
            // A connection through the VPN over mobile data went elsewhere and was closed before
            // use, or that VPN went. Only this way gets "not in the VPN": on the way through a VPN
            // over the Wi-Fi it is the Wi-Fi that went, as on every other way.
            way == WayKind.THROUGH_VPN_OVER_MOBILE_DATA -> NoWay.NOT_IN_VPN
            vpnAllowed -> NoWay.NO_WIFI_OR_VPN
            way == WayKind.THROUGH_VPN -> NoWay.VPN_OVER_MOBILE_DATA
            else -> NoWay.NO_WIFI
        }
        else -> null
    }

    /**
     * What the connection test tells for [failure] on [way]. [vpnAllowed] as in [noWay]; without
     * it every failure is told as before the setting.
     */
    public fun failure(failure: ConnectionFailure, way: WayKind, vpnAllowed: Boolean = false): ConnectionFailure = when {
        failure == ConnectionFailure.NO_ANSWER && way == WayKind.THROUGH_VPN -> ConnectionFailure.NO_ANSWER_THROUGH_VPN
        failure == ConnectionFailure.NO_ANSWER && way == WayKind.THROUGH_VPN_OVER_MOBILE_DATA ->
            ConnectionFailure.NO_ANSWER_THROUGH_VPN_OVER_MOBILE_DATA
        // A connection through the VPN that went elsewhere was closed before use.
        failure == ConnectionFailure.NO_WIFI && way == WayKind.THROUGH_VPN_OVER_MOBILE_DATA -> ConnectionFailure.NOT_IN_VPN
        failure == ConnectionFailure.NO_WIFI && way == WayKind.THROUGH_VPN && !vpnAllowed -> ConnectionFailure.VPN_BLOCKS_HOME_NETWORK
        // No way at all: with the setting the text names a VPN app as a way as well.
        vpnAllowed && (failure == ConnectionFailure.NO_WIFI || failure == ConnectionFailure.VPN_BLOCKS_HOME_NETWORK) ->
            ConnectionFailure.NO_WIFI_OR_VPN
        else -> failure
    }
}

/** N4a: the texts that tell that the app's own rule sent nothing to the camera ([VpnHint.noWay]). */
public enum class NoWay {
    /** No Wi-Fi, no cable, no hotspot with the camera: "the app connects over Wi-Fi only". */
    NO_WIFI,

    /** A VPN app refuses the Wi-Fi and takes the way to mobile data, which the app does not go. */
    VPN_OVER_MOBILE_DATA,

    /** With the setting: no Wi-Fi, cable or hotspot, and no VPN app the app can go through. */
    NO_WIFI_OR_VPN,

    /**
     * With the setting: a connection that should go into the VPN did not leave from an address of
     * the VPN (the VPN went, or it leaves the camera's address out of its tunnel) and was closed
     * before anything was sent.
     */
    NOT_IN_VPN,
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

/** One network Android has for the phone, for telling the phone's own hotspot from the others. */
public data class PhoneNetwork<N>(
    val network: N,
    /** Empty if Android did not tell them. */
    val transports: Set<Transport>,
    /**
     * Android says the phone serves this network itself instead of being a device in it
     * (`NET_CAPABILITY_LOCAL_NETWORK`).
     */
    val local: Boolean,
    val interfaceName: String?,
    /** Own address and prefix length of each IPv4 link address. */
    val links: List<Pair<String, Int>> = emptyList(),
)

/** A home network the rule may choose: its IPv4 link addresses, and whether it is the default network. */
public data class HomeCandidate<N>(
    val network: N,
    /** Own address and prefix length of each IPv4 link address. */
    val links: List<Pair<String, Int>>,
    val isDefault: Boolean,
)

/** What Android answers when a socket is bound to a network. */
public enum class BindOutcome {
    ALLOWED,

    /** A VPN that applies to the app and allows no bypass. */
    REFUSED,

    /** The network went away in the meantime. */
    GONE,
}

/**
 * For the log: why a binding counted as [BindOutcome.REFUSED] (issue #183, step H8). The name of the
 * errno, the class of the error, and whether the app's default network is a VPN, which it is not for
 * an app the VPN leaves out. Never the message of the error: it is not ours, and could name more.
 * [defaultTransports] is empty where there is no default network, null where its kind is unknown.
 */
public fun bindRefusal(errnoName: String?, error: Throwable, defaultTransports: Set<Transport>?): String {
    val default = when {
        defaultTransports == null -> "the kind of the app's default network is unknown"
        defaultTransports.isEmpty() -> "the app has no default network"
        Transport.VPN in defaultTransports -> "the app's default network is a VPN"
        else -> "the app's default network is no VPN"
    }
    return "${errnoName ?: "no errno"}, ${error.javaClass.simpleName}, $default"
}

/**
 * F36: the line of the log that says where a search looks, and why a binding was refused
 * ([bindRefusal], null where it was not). A home network that refused it can still be searched,
 * through a VPN that runs over it ([home]). Never an address (N4).
 */
public fun searchLine(what: String, home: Boolean, homeRefusal: String?, hotspot: Boolean, hotspotBehindVpn: Boolean, hotspotRefusal: String?): String {
    val places = listOfNotNull("the Wi-Fi or cable".takeIf { home }, "the phone's own hotspot".takeIf { hotspot })
    return "$what: ${places.joinToString(" and ").ifEmpty { "no network" }}" +
        homeRefusal?.let { "; binding to the Wi-Fi or cable refused ($it)" }.orEmpty() +
        if (hotspotBehindVpn) "; not in the phone's own hotspot, a VPN refuses it${hotspotRefusal?.let { " ($it)" }.orEmpty()}" else ""
}

/** N4a (3): how the sockets on the hotspot way are bound ([HomeNetworkRule.hotspotBinding]). */
public enum class HotspotBinding {
    /** To the hotspot's network and to the phone's address in it. */
    NETWORK,

    /** To the phone's address alone: Android has no network for the hotspot. */
    ADDRESS,

    /**
     * To the phone's address alone, because a VPN refused the network. Each connection is checked
     * to leave from that address; whether the VPN took it into its tunnel cannot be told.
     */
    ADDRESS_CHECKED,

    /** Not at all: the hotspot's network has gone, and nothing may go another way instead. */
    NONE,
}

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

    /**
     * Only with the setting that allows it: no way into the home network applies (no Wi-Fi or
     * cable, or a VPN refuses the binding and runs over mobile data), and the default network is a
     * VPN with addresses of its own. The socket stays unbound and must leave from one of those
     * addresses ([HomeNetworkRule.vpnSources]); otherwise it went past the VPN and is closed.
     */
    public data object ThroughVpnOverMobileData : CameraRoute
}

/**
 * N4a: the way as the log names it, without addresses. [vpnAllowed] is the setting for the VPN over
 * mobile data; with it, "none" also says that no VPN could be used.
 */
public fun CameraRoute.description(vpnAllowed: Boolean = false): String = when (this) {
    CameraRoute.Home -> "bound to the Wi-Fi or cable"
    CameraRoute.ThroughVpn -> "through the VPN, which runs over the Wi-Fi or cable"
    is CameraRoute.Hotspot -> "from the phone's own hotspot"
    CameraRoute.VpnBlocks ->
        if (vpnAllowed) "none, a VPN refuses the Wi-Fi and names no addresses of its own" else "none, a VPN refuses the Wi-Fi and runs over mobile data"
    CameraRoute.NoNetwork -> if (vpnAllowed) "none, no Wi-Fi, cable or usable VPN" else "none, no Wi-Fi or cable"
    CameraRoute.ThroughVpnOverMobileData -> "through the VPN over mobile data (allowed in the settings)"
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
     *
     * Never a [local] network, one the phone serves itself: from Android 16 QPR2 on Android has a
     * network for the phone's own hotspot, over Wi-Fi as well (issue #426). Counted as a home
     * network it would hide the loss of the real Wi-Fi (F21); its way is the hotspot's
     * ([ownHotspot], [hotspotAddress]).
     */
    public fun reachesCamera(transports: Set<Transport>, local: Boolean = false): Boolean = !local && overWifiOrCable(transports)

    /**
     * Whether [network] is the phone's own hotspot, where Android has a network for it: one the
     * phone serves itself, over Wi-Fi or a cable. The same allow-list as for a home network, so
     * that other networks of the phone's own (Thread, USB, Bluetooth) give no way.
     */
    public fun ownHotspot(network: PhoneNetwork<*>): Boolean = network.local && overWifiOrCable(network.transports)

    /**
     * The interfaces that can never be the phone's own hotspot, for [hotspotAddress]: those of
     * every network but [ownHotspot]. Before Android 16 QPR2 the hotspot is usually no network at
     * all, and these are the interfaces of all networks. An interface that another network names as
     * well stays in.
     */
    public fun foreignInterfaces(networks: Collection<PhoneNetwork<*>>): Set<String> =
        networks.filterNot(::ownHotspot).mapNotNull { it.interfaceName }.toSet()

    /**
     * The phone's own hotspot as [hotspotAddress] looks for it, from the networks Android has for
     * it. Android says itself what it is, so the flags of the interface are not asked; the address
     * must still be one a hotspot has.
     */
    public fun hotspotInterfaces(networks: Collection<PhoneNetwork<*>>): List<LocalInterface> =
        networks.filter(::ownHotspot).flatMap { network ->
            network.links.map { (own, prefix) -> LocalInterface(network.interfaceName.orEmpty(), own, prefix) }
        }

    /**
     * The network to bind a socket to on the hotspot way from [localAddress], or null where Android
     * has none for the hotspot ([hotspotBinding]).
     */
    public fun <N> hotspotNetwork(localAddress: String, networks: Collection<PhoneNetwork<N>>): N? =
        networks.firstOrNull { network -> ownHotspot(network) && network.links.any { (own, _) -> own == localAddress } }?.network

    /**
     * How the sockets of the hotspot way are bound, from what Android answered to a binding to the
     * hotspot's network; [bind] is null where there is no such network.
     */
    public fun hotspotBinding(bind: BindOutcome?): HotspotBinding = when (bind) {
        null -> HotspotBinding.ADDRESS
        BindOutcome.ALLOWED -> HotspotBinding.NETWORK
        BindOutcome.REFUSED -> HotspotBinding.ADDRESS_CHECKED
        BindOutcome.GONE -> HotspotBinding.NONE
    }

    private fun overWifiOrCable(transports: Set<Transport>): Boolean =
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
     *   VPN, Wi-Fi, ...), without the phone's own hotspot ([foreignInterfaces]). Never used for the
     *   hotspot: those are the ways a leak would take.
     * @param homeLinks own address and prefix length of each IPv4 link of the chosen home network.
     *   A camera in one of them is reached through the home network, never the hotspot; one that is
     *   in none of them but in the phone's own hotspot is reached there, also beside a Wi-Fi.
     * @param vpnOverMobileData the setting "reach the camera through a VPN app over mobile data".
     *   Off, the result is exactly that of the rule without it.
     * @param vpnHasAddresses the default network, read at the same moment as [defaultTransports],
     *   is a VPN and Android names addresses of its own for it. Without them a connection could
     *   not be checked, so there is no way through it.
     */
    public fun route(
        homeNetwork: Boolean,
        bindRefused: Boolean,
        defaultTransports: Set<Transport>?,
        camera: String?,
        interfaces: List<LocalInterface> = emptyList(),
        networkInterfaces: Set<String> = emptySet(),
        homeLinks: List<Pair<String, Int>> = emptyList(),
        vpnOverMobileData: Boolean = false,
        vpnHasAddresses: Boolean = false,
    ): CameraRoute {
        val hotspot = hotspotFor(camera, interfaces, networkInterfaces, homeLinks)
        if (hotspot != null) return CameraRoute.Hotspot(hotspot)
        val home = homeRoute(homeNetwork, bindRefused, defaultTransports)
        // The ways into the home network come first; the VPN over mobile data only where none applies.
        val noHomeWay = home == CameraRoute.VpnBlocks || home == CameraRoute.NoNetwork
        return if (vpnOverMobileData && noHomeWay && mayGoThroughVpnOverMobileData(defaultTransports, vpnHasAddresses)) {
            CameraRoute.ThroughVpnOverMobileData
        } else {
            home
        }
    }

    /**
     * With the setting: whether a socket may go unbound into the VPN that is the default network,
     * whatever that VPN runs over. Only a VPN with addresses of its own: each connection is
     * checked against them ([vpnSources]). Unreadable networks (null) give no way.
     */
    public fun mayGoThroughVpnOverMobileData(defaultTransports: Set<Transport>?, vpnHasAddresses: Boolean): Boolean =
        defaultTransports != null && Transport.VPN in defaultTransports && vpnHasAddresses

    /**
     * N4a: the addresses a connection on the way through a VPN over mobile data may leave from:
     * those of the VPN alone, never of mobile data or a Wi-Fi. A VPN that leaves the camera's
     * address out of its tunnel, or that went, sends the connection from another address, and it
     * is closed before a byte is sent.
     */
    public fun vpnSources(vpnAddresses: Collection<InetAddress>): SourceAddresses = SourceAddresses(vpnAddresses)

    private fun homeRoute(homeNetwork: Boolean, bindRefused: Boolean, defaultTransports: Set<Transport>?): CameraRoute = when {
        homeNetwork && !bindRefused -> CameraRoute.Home
        homeNetwork && mayGoThroughVpn(defaultTransports) -> CameraRoute.ThroughVpn
        homeNetwork && defaultTransports?.contains(Transport.VPN) == true -> CameraRoute.VpnBlocks
        // Refused without a VPN: the network went away in the meantime.
        else -> CameraRoute.NoNetwork
    }

    /**
     * The address of the phone's own hotspot through which [camera] is reached, or null: it is in
     * the hotspot ([hotspotAddress]) and in none of [homeLinks]. An address that is in both is
     * reached through the home network. The search asks the same for every address ([SearchRange]).
     */
    public fun hotspotFor(
        camera: String?,
        interfaces: List<LocalInterface>,
        networkInterfaces: Set<String>,
        homeLinks: List<Pair<String, Int>>,
    ): String? {
        val inHome = camera != null && homeLinks.any { (own, prefix) -> onLink(own, prefix, camera) }
        return if (inHome) null else hotspotAddress(camera, interfaces, networkInterfaces)
    }

    /**
     * The address of the phone's own hotspot the camera is in, or null. Only an IPv4 literal is
     * looked for, never a name: a name would have to be looked up somewhere.
     *
     * What keeps mobile data out is that Android has a network for it: every interface named by a
     * network ([networkInterfaces]: mobile data, VPN, Wi-Fi) is left out, unless Android calls that
     * network one the phone serves itself ([foreignInterfaces]). The flags only add to that. Down and loopback interfaces are left out, and so are interfaces without multicast and
     * point-to-point ones: a tunnel is point-to-point, but the mobile data interfaces of Qualcomm
     * (`rmnet_data*`) carry raw IP without that flag; they have no multicast. The hotspot must also
     * have a private address (RFC 1918) and serve a network of some size (/16 to /30), as a
     * hotspot does; a /31 or /32, such as the IPv4 link of 464XLAT on mobile data, is a link to a
     * single other end. No names of interfaces are guessed.
     */
    public fun hotspotAddress(camera: String?, interfaces: List<LocalInterface>, networkInterfaces: Set<String>): String? {
        if (camera == null || ipv4(camera) == null) return null
        return hotspots(interfaces, networkInterfaces).firstOrNull { onLink(it.address, it.prefixLength, camera) }?.address
    }

    /** Those of [interfaces] that are the phone's own hotspot, by the rules of [hotspotAddress]. */
    public fun hotspots(interfaces: List<LocalInterface>, networkInterfaces: Set<String>): List<LocalInterface> =
        interfaces.filter { local ->
            local.up && !local.loopback && !local.pointToPoint && local.multicast &&
                local.name !in networkInterfaces &&
                isPrivate(local.address) &&
                local.prefixLength in MIN_HOTSPOT_PREFIX..MAX_HOTSPOT_PREFIX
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

    /**
     * N4a, issue #131: whether [host] may be looked up on the way through a VPN app over mobile
     * data. An address (IPv4 or IPv6 literal) needs no lookup and always may. A name only when the
     * VPN names DNS servers of its own ([vpnHasNameServers]): a VPN without them may leave the
     * lookup to the resolver of the mobile network, which would learn the camera's name. Fail
     * closed: no lookup, no connection.
     */
    public fun mayLookUpThroughVpn(host: String, vpnHasNameServers: Boolean): Boolean =
        ipv4(host) != null || ipv6Literal(host) || vpnHasNameServers

    /**
     * Whether [text] is written as an IPv6 address (optionally in brackets, with a zone), which is
     * never looked up. Only the form is checked: anything with a colon is taken as an address by
     * the system, never as a name.
     */
    public fun ipv6Literal(text: String): Boolean {
        val bare = text.removePrefix("[").removeSuffix("]").substringBefore('%')
        return ':' in bare && bare.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }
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
     * same time is then not the way to the camera, and losing it ends nothing; the hotspot that
     * goes is [fromHotspot]. Once its network is known to have gone, this is no longer so
     * ([HomeNetworks.ends]).
     */
    public fun fromHomeNetworks(homeNetworksLeft: Int, overHotspot: Boolean = false, throughVpnOverMobileData: Boolean = false): Boolean =
        homeNetworksLeft == 0 && !overHotspot && !throughVpnOverMobileData

    /**
     * The network [gone] of the phone's own hotspot went. That ends the stream only if it is the
     * very network the current way goes over ([networkOfWay], null on every other way). Where
     * Android has no network for the hotspot, or does not tell the app of it, the missing data show
     * the loss.
     *
     * So they do while a home network is left ([homeNetworksLeft]): a lost network is told as "no
     * Wi-Fi" for the whole outage, which would be wrong in the alarm of a phone that is in one.
     * If that goes too, its loss is the loss of the way ([HomeNetworks.ends]).
     */
    public fun <N : Any> fromHotspot(gone: N, networkOfWay: N?, homeNetworksLeft: Int): Boolean =
        gone == networkOfWay && homeNetworksLeft == 0

    /**
     * [throughVpnOverMobileData]: the stream goes into the VPN that is the default network, so the
     * default network going is the way going, whether or not the home networks can be followed. A
     * Wi-Fi beside it ([fromHomeNetworks]) is not the way and ends nothing.
     */
    public fun fromDefaultNetwork(followingHomeNetworks: Boolean, overHotspot: Boolean = false, throughVpnOverMobileData: Boolean = false): Boolean =
        throughVpnOverMobileData || (!followingHomeNetworks && !overHotspot)

    /**
     * Another network became the default one. On the way through a VPN over mobile data that is
     * the way going, unless the new default network is the very VPN the stream goes through
     * ([sameAsWay]). Android reports such a change without a loss of the old network. On every
     * other way a change of the default network ends nothing (F17, F21).
     */
    public fun fromDefaultChange(throughVpnOverMobileData: Boolean, sameAsWay: Boolean): Boolean =
        throughVpnOverMobileData && !sameAsWay
}

/**
 * N4a: there is no Wi-Fi, no network cable and no hotspot with the camera, so the connection to
 * the camera was not even tried. Monitoring tells this as "no network connection" (F21).
 */
public class NoHomeNetworkException : SocketException("no Wi-Fi or Ethernet network to reach the camera through")

/** N4a: a VPN on the phone refuses the way into the home network, so the camera was not tried. */
public class VpnBlocksHomeNetworkException : SocketException("a VPN app refuses the way into the Wi-Fi and runs over mobile data")

/**
 * N4a, issue #131: on the way through a VPN app over mobile data the camera is stored by name, and
 * the VPN names no DNS server of its own, so the name is not looked up and the camera not tried.
 */
public class VpnWithoutNameServerException : SocketException("the VPN names no DNS server, a camera name is not looked up")

/** N4a, issue #131: whether the connection failed because the VPN names no DNS server for a camera name. */
public fun Throwable.vpnWithoutNameServer(): Boolean = anyInChain { it is VpnWithoutNameServerException }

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
    !homeNetworkMissing() && !vpnBlocksHomeNetwork() && !vpnWithoutNameServer() &&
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
