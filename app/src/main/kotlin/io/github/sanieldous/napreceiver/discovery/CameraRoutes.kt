package io.github.sanieldous.napreceiver.discovery

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.system.ErrnoException
import android.system.OsConstants
import io.github.sanieldous.napreceiver.Faults
import io.github.sanieldous.napreceiver.core.discovery.HotspotAccess
import io.github.sanieldous.napreceiver.core.discovery.SearchRange
import io.github.sanieldous.napreceiver.core.stream.BindOutcome
import io.github.sanieldous.napreceiver.core.stream.CameraNetwork
import io.github.sanieldous.napreceiver.core.stream.CameraRoute
import io.github.sanieldous.napreceiver.core.stream.HomeCandidate
import io.github.sanieldous.napreceiver.core.stream.HomeNetworkRule
import io.github.sanieldous.napreceiver.core.stream.HomeNetworks
import io.github.sanieldous.napreceiver.core.stream.HotspotBinding
import io.github.sanieldous.napreceiver.core.stream.HotspotWay
import io.github.sanieldous.napreceiver.core.stream.LocalInterface
import io.github.sanieldous.napreceiver.core.stream.NoHomeNetworkException
import io.github.sanieldous.napreceiver.core.stream.PhoneNetwork
import io.github.sanieldous.napreceiver.core.stream.SourceAddresses
import io.github.sanieldous.napreceiver.core.stream.Transport
import io.github.sanieldous.napreceiver.core.stream.VpnBlocksHomeNetworkException
import io.github.sanieldous.napreceiver.core.stream.VpnWithoutNameServerException
import io.github.sanieldous.napreceiver.core.stream.WayKind
import io.github.sanieldous.napreceiver.core.stream.bindRefusal
import io.github.sanieldous.napreceiver.core.stream.description
import io.github.sanieldous.napreceiver.core.stream.searchLine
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
 *
 * [vpnOverMobileData] gives the setting that allows the way through a VPN app over mobile data
 * (issue #131), asked before every way. Off, every way is the one of before the setting.
 */
class CameraRoutes(context: Context, private val vpnOverMobileData: () -> Boolean = { false }) {

    private val connectivity = context.applicationContext.getSystemService(ConnectivityManager::class.java)

    /** The home networks while [following], oldest first. */
    private val networks = HomeNetworks<Network>()
    private var callback: ConnectivityManager.NetworkCallback? = null

    /** Whether Android tells this about home networks coming and going. */
    @Volatile
    var following: Boolean = false
        private set

    @Volatile
    private var lastRoute = ""

    /** Whether the last way remembered saw a network of the phone's own hotspot; for the log alone. */
    @Volatile
    private var hotspotNetworkSeen = false

    /**
     * Whether the last way given goes over the phone's own hotspot. With one instance per user of
     * the ways (monitoring has its own), that is the way of the current session.
     */
    val overHotspot: Boolean get() = hotspotWay != null

    /**
     * That way over the hotspot with the hotspot's network, null on every other way. One field,
     * as [vpnOfWay]; read it once. Set before the way is handed out, so no connection over
     * it stands before this names it.
     */
    @Volatile
    private var hotspotWay: HotspotWay<Network>? = null

    /**
     * As [overHotspot], for the way through a VPN app over mobile data: the VPN of that way while
     * it is the last way given, null on every other way. One field, so that a reader on another
     * thread never sees "on that way" without its VPN; read it once and use that value.
     */
    @Volatile
    var vpnOfWay: Network? = null
        private set

    /**
     * The home network the last way given is bound to, null on every other way. For the
     * diagnostics of an outage (issue #116): its Wi-Fi and its router, never another network.
     */
    @Volatile
    var homeOfWay: Network? = null
        private set

    /**
     * Follows the home networks until [stop]. [onHomeNetwork] is called on [handler] when one comes
     * or the phone's own hotspot does (F17), [onWayLost] when the last network that could
     * carry the stream goes ([HomeNetworks.ends], F21). The networks there already count at once,
     * so that the first attempt does not wait for Android's first answer. If Android refuses, that
     * is logged and the caller asks again before the next attempt; meanwhile every way is looked
     * up afresh. Main thread.
     */
    fun follow(handler: Handler, onHomeNetwork: () -> Unit, onWayLost: () -> Unit) {
        if (following) return
        networks.reset(scan())
        val newCallback = object : ConnectivityManager.NetworkCallback() {
            // Android always gives the capabilities right after this, and only they tell a home
            // network from the phone's own hotspot, which the request cannot leave out.
            override fun onAvailable(network: Network) = networks.available(network)

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) =
                changed(network, networks.capabilities(network, home = reachesCamera(capabilities), hotspot = ownHotspot(capabilities)))

            override fun onLost(network: Network) = changed(network, networks.lost(network))

            private fun changed(network: Network, change: HomeNetworks.Change) = when (change) {
                HomeNetworks.Change.None -> Unit
                // The hotspot is no home network, but a camera in it may be back (F17). Android
                // tells of it from Android 17 on.
                HomeNetworks.Change.Came, HomeNetworks.Change.HotspotCame -> onHomeNetwork()
                is HomeNetworks.Change.Went, is HomeNetworks.Change.HotspotWent -> {
                    val told = change !is HomeNetworks.Change.HotspotWent || !Faults.hotspotLossNotTold
                    if (told && networks.ends(network, change, hotspotWay, vpnOfWay != null)) onWayLost() else Unit
                }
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
        networks.reset()
        // Every run says anew whether Android has a network for the hotspot: its log may be read alone.
        hotspotNetworkSeen = false
        hotspotWay = null
        vpnOfWay = null
        homeOfWay = null
    }

    /**
     * A new attempt begins: its way is logged also when it is the one of the attempt before, so that
     * every attempt in the log says which way it took (issue #426). Further sockets of the same
     * attempt add no line. Any thread.
     */
    fun newAttempt() {
        lastRoute = ""
    }

    /**
     * The way to the camera at [host] for one attempt. Null if there is none (no Wi-Fi, no cable,
     * no hotspot with the camera in it, and no VPN the settings allow); throws a
     * [VpnBlocksHomeNetworkException] if a VPN blocks the way into the home network.
     *
     * [remember] false decides the way by the same rule without keeping it as the way of the
     * session ([overHotspot], [vpnOfWay], [homeOfWay]) and without a line in the log: for the
     * knocks at the camera during the wait before an attempt (F16), which are no session.
     */
    fun routeFor(host: String?, remember: Boolean = true): CameraNetwork? {
        val decision = decide(host)
        val route = decision.route
        if (remember) {
            tellHotspotNetwork(decision.hotspotNetwork)
            tell(route, decision.vpnAllowed, boundToHotspot = decision.hotspotBinding == HotspotBinding.NETWORK, decision.refusal)
            // Also where a VPN refused the binding: the network is known, and so is its loss.
            hotspotWay = if (route is CameraRoute.Hotspot) HotspotWay(decision.hotspot) else null
            vpnOfWay = (decision.default?.network).takeIf { route == CameraRoute.ThroughVpnOverMobileData }
            homeOfWay = decision.home.takeIf { route == CameraRoute.Home }
        }
        return when (route) {
            CameraRoute.Home -> BoundNetwork(checkNotNull(decision.home))
            // Decided now: the addresses of the home network and of the VPN the connection may leave from.
            CameraRoute.ThroughVpn -> ThroughVpnNetwork(SourceAddresses(addressesOf(checkNotNull(decision.home)) + vpnAddresses()))
            is CameraRoute.Hotspot -> hotspotWayFrom(route.localAddress, decision.hotspot, decision.hotspotBinding)
            CameraRoute.VpnBlocks -> throw VpnBlocksHomeNetworkException()
            CameraRoute.NoNetwork -> null
            // Decided now as well: the addresses of the VPN, read together with its transports.
            CameraRoute.ThroughVpnOverMobileData -> {
                val default = checkNotNull(decision.default)
                ThroughVpnOverMobileDataNetwork(default.network, HomeNetworkRule.vpnSources(default.vpnAddresses), default.vpnHasNameServers)
            }
        }
    }

    /**
     * F36, N4a: whether the camera is reached only through a VPN app over mobile data right now,
     * where the search and the questions to the camera do not go. They say so instead of "no Wi-Fi".
     */
    fun onlyThroughVpnOverMobileData(): Boolean = decide(null).route == CameraRoute.ThroughVpnOverMobileData

    /**
     * What one way is chosen from, and the choice. [hotspot]: the network of the hotspot on the
     * hotspot way, null where there is none, and how its sockets are bound. [hotspotNetwork]: whether Android has a network for
     * the hotspot, null where that was not looked for. [refusal]: why Android refused the binding to
     * the network of this way, null where it did not; for the log alone.
     */
    private class Decision(
        val route: CameraRoute,
        val home: Network?,
        val default: DefaultNetwork?,
        val vpnAllowed: Boolean,
        val hotspot: Network?,
        val hotspotBinding: HotspotBinding?,
        val hotspotNetwork: Boolean?,
        val refusal: String?,
        val interfaces: List<LocalInterface>,
        val networkInterfaces: Set<String>,
        val homeLinks: List<Pair<String, Int>>,
    )

    /**
     * The default network, its transports and, only where asked for, the addresses of the VPN it is
     * and whether that VPN names DNS servers of its own.
     */
    private class DefaultNetwork(
        val network: Network,
        val transports: Set<Transport>,
        val vpnAddresses: List<InetAddress>,
        val vpnHasNameServers: Boolean,
    )

    private fun decide(host: String?): Decision {
        val candidates = candidates()
        val chosen = HomeNetworkRule.choose(candidates, host)
        val bind = chosen?.let { bindTo(it) }
        val home = chosen?.takeIf { bind?.outcome != BindOutcome.GONE }
        val camera = host?.takeIf { HomeNetworkRule.ipv4(it) != null }
        // Without the list of interfaces Android has a network for, mobile data cannot be told
        // from a hotspot: then there is no hotspot way at all.
        val phoneNetworks = if (camera != null) phoneNetworks() else null
        // A setting that cannot be read is off.
        val vpnAllowed = runCatching { vpnOverMobileData() }.getOrDefault(false)
        // Off, the addresses of a VPN are not even read.
        val default = defaultNetwork(withVpnAddresses = vpnAllowed)
        val interfaces = if (phoneNetworks != null) HomeNetworkRule.hotspotInterfaces(phoneNetworks) + localInterfaces() else emptyList()
        val networkInterfaces = HomeNetworkRule.foreignInterfaces(phoneNetworks.orEmpty())
        val homeLinks = candidates.firstOrNull { it.network == home }?.links.orEmpty()
        val route = HomeNetworkRule.route(
            homeNetwork = home != null,
            bindRefused = bind?.outcome == BindOutcome.REFUSED,
            defaultTransports = default?.transports,
            camera = host,
            interfaces = interfaces,
            networkInterfaces = networkInterfaces,
            homeLinks = homeLinks,
            vpnOverMobileData = vpnAllowed,
            vpnHasAddresses = default?.vpnAddresses?.isNotEmpty() == true,
        )
        val hotspot = (route as? CameraRoute.Hotspot)
            ?.let { HomeNetworkRule.hotspotNetwork(it.localAddress, phoneNetworks.orEmpty()) }
        val hotspotBind = hotspot?.let { bindTo(it) }
        val binding = if (route is CameraRoute.Hotspot) HomeNetworkRule.hotspotBinding(hotspotBind?.outcome) else null
        // The hotspot went between the two looks: no way this time, and never another one instead.
        val way = if (binding == HotspotBinding.NONE) CameraRoute.NoNetwork else route
        return Decision(
            way,
            home,
            default,
            vpnAllowed,
            hotspot,
            binding,
            phoneNetworks?.any(HomeNetworkRule::ownHotspot),
            if (route is CameraRoute.Hotspot) hotspotBind?.refusal else bind?.refusal,
            interfaces,
            networkInterfaces,
            homeLinks,
        )
    }

    private fun hotspotWayFrom(localAddress: String, network: Network?, binding: HotspotBinding?) = HotspotNetwork(
        InetAddress.getByAddress(ipv4Bytes(localAddress)),
        network = network.takeIf { binding == HotspotBinding.NETWORK },
        checked = binding == HotspotBinding.ADDRESS_CHECKED,
    )

    /**
     * F36: everywhere the search looks: the home network and the phone's own hotspot where Android
     * has a network for it, each with the way into it. Nothing else, so neither mobile data nor a VPN.
     */
    fun forSearch(): HomeNetwork.ForSearch = whereToSearch(withHotspot = !Faults.hotspotNotSearched).also { tellWhere("camera search in", it) }

    /**
     * F38, issue #436: everywhere a known camera is looked for after its address has changed, the
     * same networks as in [forSearch]. A hotspot among them is always bound to its network, for
     * Android has one for it and a VPN that refuses the binding leaves it out.
     */
    fun forFindingAgain(): HomeNetwork.ForSearch =
        whereToSearch(withHotspot = !Faults.hotspotNotSearched && !Faults.notFoundAgainInHotspot)

    /** Writes into the log which networks [where] has, and why one refused the binding, without addresses (N4). */
    fun tellWhere(what: String, where: HomeNetwork.ForSearch) {
        val home = where.networks.any { !it.range.inHotspot }
        DiagnosticLog.add(LOG_TAG, searchLine(what, home, where.homeRefusal, where.hotspot, where.hotspotBehindVpn, where.hotspotRefusal))
    }

    private fun whereToSearch(withHotspot: Boolean): HomeNetwork.ForSearch {
        var homeRefusal: String? = null
        val home = homeForSearch { homeRefusal = it }
        val hotspots = mutableListOf<HomeNetwork.Found>()
        var behindVpn = false
        var hotspotRefusal: String? = null
        val phoneNetworks = if (withHotspot) phoneNetworks().orEmpty() else emptyList()
        for (range in SearchRange.hotspotsToSearch(phoneNetworks, candidates().flatMap { it.links })) {
            val network = HomeNetworkRule.hotspotNetwork(range.ownAddress, phoneNetworks) ?: continue
            val bind = bindTo(network)
            val binding = HomeNetworkRule.hotspotBinding(bind.outcome)
            when (SearchRange.access(binding, transportsOfDefault())) {
                HotspotAccess.OPEN -> hotspots += HomeNetwork.Found(hotspotWayFrom(range.ownAddress, network, binding), range)
                HotspotAccess.BEHIND_VPN -> {
                    behindVpn = true
                    hotspotRefusal = bind.refusal
                }
                HotspotAccess.GONE -> Unit
            }
        }
        return HomeNetwork.ForSearch(listOfNotNull(home) + hotspots, hotspots.isNotEmpty(), behindVpn, homeRefusal, hotspotRefusal)
    }

    /** As [defaultTransports], but empty where there is no default network; null only where its kind is unknown. */
    private fun transportsOfDefault(): Set<Transport>? = runCatching {
        val active = connectivity.activeNetwork ?: return@runCatching emptySet<Transport>()
        connectivity.getNetworkCapabilities(active)?.let { transportsOf(it) }
    }.getOrNull()

    /**
     * F37: the way for the questions to the one camera at [host], which the user typed or picked:
     * through the phone's own hotspot where the check goes there ([decide]), else the home network.
     * Not where a VPN could take them: they carry the sign-in, and it would not show.
     */
    fun forQuestionsTo(host: String): HomeNetwork.ForQuestions {
        val decision = decide(host)
        val route = (decision.route as? CameraRoute.Hotspot)?.takeUnless { Faults.hotspotNotSearched }
        val binding = decision.hotspotBinding
        val range = SearchRange.ofHotspotWith(host, decision.interfaces, decision.networkInterfaces, decision.homeLinks)
        if (route == null || binding == null || range == null) return HomeNetwork.ForQuestions(homeForSearch())
        return when (SearchRange.access(binding, transportsOfDefault())) {
            HotspotAccess.OPEN -> HomeNetwork.ForQuestions(
                HomeNetwork.Found(hotspotWayFrom(route.localAddress, decision.hotspot, binding), range) {
                    // Bound to the address alone, a VPN that came up since can have taken the connection.
                    SearchRange.access(binding, transportsOfDefault()) == HotspotAccess.OPEN
                },
            )
            HotspotAccess.BEHIND_VPN -> HomeNetwork.ForQuestions(null, hotspotBehindVpn = true)
            HotspotAccess.GONE -> HomeNetwork.ForQuestions(null)
        }
    }

    /**
     * Whether the phone has a hotspot by the rule for a typed address ([HomeNetworkRule.hotspots]),
     * searched or not. Only for the text shown where there is no network to search or ask in.
     */
    fun hasHotspot(): Boolean {
        val networks = phoneNetworks() ?: return false
        val interfaces = HomeNetworkRule.hotspotInterfaces(networks) + localInterfaces()
        return HomeNetworkRule.hotspots(interfaces, HomeNetworkRule.foreignInterfaces(networks)).isNotEmpty()
    }

    /** Whether Android has a network for the phone's own hotspot, one the search may look in. */
    fun hasHotspotNetwork(): Boolean = phoneNetworks()?.any(HomeNetworkRule::ownHotspot) == true

    /** F38, issue #436: whether the camera's address is in none of the networks the phone is in ([SearchRange.outsideAllNetworks]). */
    fun outsideAllNetworks(host: String): Boolean {
        // Without the list nothing can be said about a hotspot.
        val networks = phoneNetworks() ?: return false
        return SearchRange.outsideAllNetworks(
            camera = host,
            interfaces = HomeNetworkRule.hotspotInterfaces(networks) + localInterfaces(),
            networkInterfaces = HomeNetworkRule.foreignInterfaces(networks),
            homeLinks = candidates().flatMap { it.links },
        )
    }

    /**
     * The home network for the search (F36), never the hotspot. Null if there is none or a VPN blocks
     * it. [onRefused] gets the reason where Android refused the binding, for the log alone.
     */
    fun homeForSearch(onRefused: (String?) -> Unit = {}): HomeNetwork.Found? {
        val candidates = candidates()
        val home = HomeNetworkRule.choose(candidates, null) ?: return null
        val bind = bindTo(home)
        if (bind.outcome == BindOutcome.REFUSED) onRefused(bind.refusal)
        val route = when (bind.outcome) {
            BindOutcome.GONE -> return null
            BindOutcome.ALLOWED -> BoundNetwork(home)
            BindOutcome.REFUSED -> when (HomeNetworkRule.route(true, true, defaultTransports(), null)) {
                // F36: the search accepts only connections from the home network itself, never
                // through a VPN to its far side: the port scan of the own network and the sign-in
                // to what answers would reach hosts there.
                CameraRoute.ThroughVpn -> ThroughVpnNetwork(SourceAddresses(addressesOf(home)))
                else -> return null
            }
        }
        val link = connectivity.getLinkProperties(home)?.linkAddresses?.firstOrNull { it.address is Inet4Address } ?: return null
        return HomeNetwork.Found(route, SearchRange.home(link.address.hostAddress.orEmpty(), link.prefixLength))
    }

    /** The home networks with what the rule needs to choose, oldest first. */
    private fun candidates(): List<HomeCandidate<Network>> = runCatching {
        val known = if (following) networks.all() else scan()
        val default = connectivity.activeNetwork
        known.map { network ->
            HomeCandidate(network, ipv4Links(connectivity.getLinkProperties(network)), isDefault = network == default)
        }
    }.getOrDefault(emptyList())

    /**
     * The home networks Android has right now, by the same test as in [follow]: the request it
     * registers and [reachesCamera] on what that reports. So every network counted here is also
     * one whose loss Android reports, and none counts in one place only. Both halves are needed:
     * for an app that targets Android 17 the system lets [request] match the phone's own hotspot
     * too, while [NetworkRequest.canBeSatisfiedBy] in the app refuses it (issue #426: a check found
     * no way where monitoring found one a second later). [reachesCamera] refuses it in both.
     */
    @Suppress("DEPRECATION") // allNetworks: the one way to see them all without waiting for a callback.
    private fun scan(): List<Network> = runCatching {
        val request = request()
        connectivity.allNetworks.filter { network ->
            connectivity.getNetworkCapabilities(network)?.let { reachesCamera(it) && request.canBeSatisfiedBy(it) } == true
        }
    }.getOrDefault(emptyList())

    private fun ipv4Links(properties: LinkProperties?): List<Pair<String, Int>> = properties?.linkAddresses.orEmpty()
        .mapNotNull { link -> (link.address as? Inet4Address)?.hostAddress?.let { it to link.prefixLength } }

    /**
     * Whether Android binds a socket to [network]. A VPN that applies to the app and allows no
     * bypass refuses it with EPERM, whether or not it blocks connections without VPN. A network
     * that went away in the meantime fails with another error (ENONET): no way at all. An error
     * that names no errno counts as refused; the way through the VPN then still checks each
     * connection for where it went ([SourceAddresses]), so a network that was gone instead is
     * caught there before a byte is sent.
     */
    private fun bindTo(network: Network): Bind = try {
        Socket().use { network.bindSocket(it) }
        Bind(BindOutcome.ALLOWED)
    } catch (e: IOException) {
        val errno = generateSequence<Throwable>(e) { it.cause }.filterIsInstance<ErrnoException>().firstOrNull()?.errno
        if (errno == null || errno == OsConstants.EPERM || errno == OsConstants.EACCES) {
            Bind(BindOutcome.REFUSED, bindRefusal(errno?.let(OsConstants::errnoName), e, transportsOfDefault()))
        } else {
            Bind(BindOutcome.GONE)
        }
    } catch (e: SecurityException) {
        Bind(BindOutcome.REFUSED, bindRefusal(null, e, transportsOfDefault()))
    }

    /** What Android answered to a binding, and for the log why it counts as refused ([bindRefusal]). */
    private class Bind(val outcome: BindOutcome, val refusal: String? = null)

    private fun defaultTransports(): Set<Transport>? = runCatching {
        connectivity.activeNetwork?.let { connectivity.getNetworkCapabilities(it) }?.let { transportsOf(it) }
    }.getOrNull()

    /**
     * The default network, read once: transports and addresses belong to the same network. Null if
     * there is none or Android fails to tell; then there is no way that depends on it.
     */
    private fun defaultNetwork(withVpnAddresses: Boolean): DefaultNetwork? = runCatching {
        val active = connectivity.activeNetwork ?: return@runCatching null
        val transports = connectivity.getNetworkCapabilities(active)?.let { transportsOf(it) } ?: return@runCatching null
        val readVpn = withVpnAddresses && Transport.VPN in transports
        val links = if (readVpn) connectivity.getLinkProperties(active) else null
        val vpn = links?.linkAddresses.orEmpty().map { it.address }
        // N4a, issue #131: unreadable counts as none, so a camera name is then not looked up.
        val nameServers = links?.dnsServers?.isNotEmpty() == true
        DefaultNetwork(active, transports, vpn, nameServers)
    }.getOrNull()

    /** All addresses of [network], IPv4 and IPv6. */
    private fun addressesOf(network: Network): List<InetAddress> = runCatching {
        connectivity.getLinkProperties(network)?.linkAddresses.orEmpty().map { it.address }
    }.getOrDefault(emptyList())

    /** The addresses of the VPN that is the default network now. */
    private fun vpnAddresses(): List<InetAddress> = runCatching {
        val active = connectivity.activeNetwork ?: return@runCatching emptyList()
        val vpn = connectivity.getNetworkCapabilities(active)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        if (vpn) addressesOf(active) else emptyList()
    }.getOrDefault(emptyList())

    /** The IPv4 addresses of the phone's interfaces, for the hotspot rule. */
    private fun localInterfaces(): List<LocalInterface> = runCatching {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().flatMap { device ->
            val up = runCatching { device.isUp }.getOrDefault(false)
            val loopback = runCatching { device.isLoopback }.getOrDefault(true)
            val pointToPoint = runCatching { device.isPointToPoint }.getOrDefault(true)
            val multicast = runCatching { device.supportsMulticast() }.getOrDefault(false)
            device.interfaceAddresses.orEmpty().mapNotNull { entry ->
                val address = entry.address as? Inet4Address ?: return@mapNotNull null
                LocalInterface(device.name, address.hostAddress.orEmpty(), entry.networkPrefixLength.toInt(), up, loopback, pointToPoint, multicast)
            }
        }
    }.getOrDefault(emptyList())

    /**
     * Every network Android has: mobile data, VPN, Wi-Fi and the rest, and from Android 16 QPR2 on
     * the phone's own hotspot, which only its capability tells from a Wi-Fi the phone is in. For
     * the hotspot rule ([HomeNetworkRule.foreignInterfaces]). A network that names no capabilities
     * is none of the hotspot. The IPv4 link of 464XLAT on mobile data is a stacked link Android
     * does not name publicly; its /32 keeps it out of the hotspot rule. This list is what keeps
     * mobile data out; the flags in [HomeNetworkRule.hotspotAddress] only add.
     */
    @Suppress("DEPRECATION")
    private fun phoneNetworks(): List<PhoneNetwork<Network>>? = runCatching {
        connectivity.allNetworks.map { network ->
            val capabilities = runCatching { connectivity.getNetworkCapabilities(network) }.getOrNull()
            val properties = connectivity.getLinkProperties(network)
            PhoneNetwork(
                network = network,
                transports = capabilities?.let(::transportsOf).orEmpty(),
                local = capabilities?.let(::servedByPhone) == true,
                interfaceName = properties?.interfaceName,
                links = ipv4Links(properties),
            )
        }
    }.onFailure { DiagnosticLog.add(LOG_TAG, "the networks could not be read, no hotspot way", it) }.getOrNull()

    /** Issue #426: says once when Android has a network for the hotspot, and once when no longer. */
    private fun tellHotspotNetwork(seen: Boolean?) {
        if (seen == null || seen == hotspotNetworkSeen) return
        hotspotNetworkSeen = seen
        DiagnosticLog.add(
            LOG_TAG,
            if (seen) "Android has a network for the phone's own hotspot, not counted as a home network" else "no network for the phone's own hotspot any more",
        )
    }

    private fun tell(route: CameraRoute, vpnAllowed: Boolean, boundToHotspot: Boolean, refusal: String?) {
        val text = route.description(vpnAllowed) + (if (boundToHotspot) ", bound to its network" else "") +
            refusal?.let { "; binding refused ($it)" }.orEmpty()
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
            // There is no public way to ask for no network of the phone's own (issue #426).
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

        /** N4a: whether [capabilities] belong to a home network, never to the phone's own hotspot. */
        fun reachesCamera(capabilities: NetworkCapabilities): Boolean =
            HomeNetworkRule.reachesCamera(transportsOf(capabilities), local = servedByPhone(capabilities))

        /** Whether [capabilities] belong to the phone's own hotspot ([HomeNetworkRule.ownHotspot]). */
        private fun ownHotspot(capabilities: NetworkCapabilities): Boolean =
            HomeNetworkRule.ownHotspot(PhoneNetwork(Unit, transportsOf(capabilities), servedByPhone(capabilities), interfaceName = null))

        /**
         * Whether the phone serves this network itself, as its hotspot. Not asked by API level:
         * the capability is newer than Android 13, and an Android that does not know it answers
         * false; the hotspot's network can come with an update of Android's network module.
         */
        @SuppressLint("InlinedApi")
        private fun servedByPhone(capabilities: NetworkCapabilities): Boolean =
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_LOCAL_NETWORK)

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
 * The system picks the way only at the connect, which may be seconds after the way was chosen
 * (a slow lookup on a Wi-Fi that is going). So each connection is checked before it is handed on:
 * from an address other than [sources] it went elsewhere, mobile data for one, and is closed.
 */
class ThroughVpnNetwork(private val sources: SourceAddresses) : CameraNetwork {
    override fun resolve(host: String): List<InetAddress> = InetAddress.getAllByName(host).toList()

    override fun bind(socket: Socket) = Unit

    override fun bind(socket: DatagramSocket) = Unit

    override val checksAfterConnect: Boolean get() = true

    override val kind: WayKind get() = WayKind.THROUGH_VPN

    override fun checkConnected(socket: Socket) {
        if (!sources.allow(socket.localAddress)) {
            DiagnosticLog.add("Network", "a connection through the VPN went another way and was closed before use")
        }
        sources.check(socket)
    }
}

/**
 * N4a, issue #131: only with the setting that allows it, through the VPN app that is the default
 * network, whatever that VPN runs over. The socket stays unbound, and the system picks the way at
 * the connect: into the tunnel, or past it where the VPN leaves the camera's address out (split
 * tunneling) or has gone, which on mobile data is plain mobile data. So each connection is checked
 * before it is handed on: from an address other than the VPN's own [sources] it did not go into
 * the tunnel and is closed before a byte is sent. Names are looked up in [vpn] alone, so that a
 * VPN that has gone does not send the lookup over mobile data, and only when the VPN names DNS
 * servers of its own ([hasNameServers]); otherwise the lookup could go to the resolver of the
 * mobile network, and the camera is not tried ([HomeNetworkRule.mayLookUpThroughVpn]). Addresses
 * are never looked up. The search's UDP never goes this way.
 */
class ThroughVpnOverMobileDataNetwork(
    private val vpn: Network,
    private val sources: SourceAddresses,
    private val hasNameServers: Boolean,
) : CameraNetwork {
    override fun resolve(host: String): List<InetAddress> {
        if (!HomeNetworkRule.mayLookUpThroughVpn(host, hasNameServers)) {
            // Never the name itself: it may be a household's.
            DiagnosticLog.add("Network", "the VPN names no DNS server, the camera's name is not looked up and the camera not tried")
            throw VpnWithoutNameServerException()
        }
        return vpn.getAllByName(host).toList()
    }

    override fun bind(socket: Socket) = Unit

    override fun bind(socket: DatagramSocket): Unit = throw NoHomeNetworkException()

    override val checksAfterConnect: Boolean get() = true

    override val kind: WayKind get() = WayKind.THROUGH_VPN_OVER_MOBILE_DATA

    override fun checkConnected(socket: Socket) {
        if (!sources.allow(socket.localAddress)) {
            DiagnosticLog.add("Network", "a connection did not go into the VPN and was closed before use")
        }
        sources.check(socket)
    }
}

/**
 * N4a: the camera is in the network of the phone's own hotspot. Where Android has a network for it
 * ([network], from Android 16 QPR2 on), every socket is bound to that network and to the phone's
 * address in it ([local]); otherwise to the address alone. If the hotspot goes, the bind fails and
 * nothing is sent. The address alone fixes where a connection comes from, not where it goes: a VPN
 * that takes local addresses too can lead the connect into its tunnel, where the camera is not.
 * [checked]: a VPN refused the network, so each connection is checked to leave from [local].
 * Only addresses, never names.
 */
class HotspotNetwork(
    private val local: InetAddress,
    private val network: Network? = null,
    private val checked: Boolean = false,
) : CameraNetwork {
    override val kind: WayKind get() = WayKind.HOTSPOT

    override fun resolve(host: String): List<InetAddress> {
        if (HomeNetworkRule.ipv4(host) == null) throw UnknownHostException("no names in the hotspot: $host")
        return listOf(InetAddress.getByName(host))
    }

    override fun bind(socket: Socket) {
        network?.bindSocket(socket)
        socket.bind(InetSocketAddress(local, 0))
    }

    /**
     * For the multicast question of the search. The address also fixes the interface it leaves
     * through: Linux sends multicast out of the interface that holds the socket's own address.
     */
    override fun bind(socket: DatagramSocket) {
        network?.bindSocket(socket)
        if (!socket.isBound) socket.bind(InetSocketAddress(local, 0))
    }

    override val checksAfterConnect: Boolean get() = checked

    override fun checkConnected(socket: Socket) {
        if (checked) SourceAddresses(listOf(local)).check(socket)
    }
}
