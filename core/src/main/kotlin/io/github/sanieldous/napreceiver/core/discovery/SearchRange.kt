package io.github.sanieldous.napreceiver.core.discovery

import io.github.sanieldous.napreceiver.core.stream.HomeNetworkRule
import io.github.sanieldous.napreceiver.core.stream.HotspotBinding
import io.github.sanieldous.napreceiver.core.stream.LocalInterface
import io.github.sanieldous.napreceiver.core.stream.PhoneNetwork
import io.github.sanieldous.napreceiver.core.stream.Transport

/**
 * F36: one range of addresses the camera search asks, the home network or the phone's own hotspot,
 * seen from the phone's address in it ([ownAddress]). Which address belongs to which range follows
 * the rule every connection to a camera follows ([HomeNetworkRule]), so the search never finds a
 * camera in one network that the check would then look for in the other.
 */
public class SearchRange private constructor(
    public val ownAddress: String,
    public val prefixLength: Int,
    /** In the phone's own hotspot, not in the home network. */
    public val inHotspot: Boolean,
    private val reachedHere: (String) -> Boolean,
) {
    /** The addresses to ask on the RTSP ports (F35), at most the /24 around the phone. */
    public fun hosts(): List<String> = PortProbe.hosts(ownAddress, prefixLength).filter(reachedHere)

    /** Whether the search believes an answer that came from [address] (F34). */
    public fun holds(address: String): Boolean =
        PortProbe.inOwnNetwork(ownAddress, prefixLength, address) && reachedHere(address)

    /** As [holds] for one known camera (F37, F38): a network larger than /24 counts as a whole. */
    public fun holdsInWhole(address: String): Boolean =
        PortProbe.inOwnNetwork(ownAddress, prefixLength, address, wholeNetwork = true) && reachedHere(address)

    /** What the search believes of an answer: null if [device] is not in this range. */
    public fun believed(device: OnvifDevice): OnvifDevice? = device.takeIf { holds(it.host) }

    public companion object {
        /** The home network, in which the phone has [ownAddress]. */
        public fun home(ownAddress: String, prefixLength: Int): SearchRange = SearchRange(ownAddress, prefixLength, inHotspot = false) { true }

        /**
         * The phone's own hotspots the search looks in: only those Android reports itself, as a
         * network over Wi-Fi that the phone serves ([networks], from Android 16 QPR2 on). By its
         * public source Android has such a network for the Wi-Fi hotspot, and for no Wi-Fi Direct
         * group; USB and Bluetooth tethering are of another kind. Without that report a hotspot
         * cannot be told from those, so it is not searched, and only an address the user names is
         * asked there ([ofHotspotWith]).
         *
         * [homeLinks]: own address and prefix length of each IPv4 link of the home networks; an
         * address in one of them is reached there, not in the hotspot. A hotspot of which nothing
         * is left to ask is no range.
         */
        public fun hotspotsToSearch(networks: Collection<PhoneNetwork<*>>, homeLinks: List<Pair<String, Int>>): List<SearchRange> =
            hotspots(
                interfaces = HomeNetworkRule.hotspotInterfaces(networks.filter { Transport.WIFI in it.transports }),
                networkInterfaces = HomeNetworkRule.foreignInterfaces(networks),
                homeLinks = homeLinks,
            ).filter { it.hosts().isNotEmpty() }

        /**
         * F37: the hotspot [camera] is in, from the same facts as the way of the check to it
         * ([HomeNetworkRule.route]); null if it is in none.
         */
        public fun ofHotspotWith(
            camera: String,
            interfaces: List<LocalInterface>,
            networkInterfaces: Set<String>,
            homeLinks: List<Pair<String, Int>>,
        ): SearchRange? = hotspots(interfaces, networkInterfaces, homeLinks).firstOrNull { it.holdsInWhole(camera) }

        private fun hotspots(
            interfaces: List<LocalInterface>,
            networkInterfaces: Set<String>,
            homeLinks: List<Pair<String, Int>>,
        ): List<SearchRange> = HomeNetworkRule.hotspots(interfaces, networkInterfaces)
            // Where Android has a network for the hotspot, its interface names the same address again.
            .distinctBy { it.address }
            .map { hotspot ->
                SearchRange(hotspot.address, hotspot.prefixLength, inHotspot = true) { address ->
                    // The phone's own address in a home network is no camera.
                    homeLinks.none { (own, _) -> own == address } &&
                        HomeNetworkRule.hotspotFor(address, interfaces, networkInterfaces, homeLinks) == hotspot.address
                }
            }

        /**
         * F38: in which of [ranges] the one address [camera] is asked, before the look and for its
         * id: in the hotspot that holds it, else in the home network, also for an address beyond
         * its range (a router may lead there). Never in a hotspot that does not hold it. Null if
         * that leaves none.
         */
        public fun toAskAt(camera: String, ranges: List<SearchRange>): SearchRange? =
            ranges.firstOrNull { it.inHotspot && it.holdsInWhole(camera) } ?: ranges.firstOrNull { !it.inHotspot }

        /**
         * F38, issue #436: whether the phone is in a home network or has a hotspot, and [camera] is
         * in the range of none of them. The facts are those of the way to it ([HomeNetworkRule.route]).
         * Not for an address of the phone itself, and not where the phone is in no such network:
         * that says nothing about the camera.
         */
        public fun outsideAllNetworks(
            camera: String,
            interfaces: List<LocalInterface>,
            networkInterfaces: Set<String>,
            homeLinks: List<Pair<String, Int>>,
        ): Boolean {
            if (HomeNetworkRule.ipv4(camera) == null || camera.startsWith("127.")) return false
            if (homeLinks.isEmpty() && HomeNetworkRule.hotspots(interfaces, networkInterfaces).isEmpty()) return false
            return homeLinks.none { (own, prefix) -> HomeNetworkRule.onLink(own, prefix, camera) } &&
                HomeNetworkRule.hotspotAddress(camera, interfaces, networkInterfaces) == null
        }

        /**
         * Whether the search and the questions may go into a hotspot whose sockets are bound like
         * [binding]. Bound to the hotspot's network, nothing can leave it. Bound to the address
         * alone, a VPN that applies to the app can take the connection into its tunnel, and the
         * address it leaves from does not show it; the questions carry the sign-in. So then only
         * where the default network is no VPN. [defaultTransports] is empty where there is no
         * default network, and null where Android did not tell its kind, which counts as a VPN.
         */
        public fun access(binding: HotspotBinding, defaultTransports: Set<Transport>?): HotspotAccess = when (binding) {
            HotspotBinding.NETWORK -> HotspotAccess.OPEN
            HotspotBinding.ADDRESS ->
                if (defaultTransports != null && Transport.VPN !in defaultTransports) HotspotAccess.OPEN else HotspotAccess.BEHIND_VPN
            HotspotBinding.ADDRESS_CHECKED -> HotspotAccess.BEHIND_VPN
            HotspotBinding.NONE -> HotspotAccess.GONE
        }
    }
}

/** F36, F37: whether the search and the questions to a camera may go into the phone's own hotspot. */
public enum class HotspotAccess {
    OPEN,

    /** A VPN app could take them into its tunnel. */
    BEHIND_VPN,

    /** The hotspot has just gone. */
    GONE,
}
