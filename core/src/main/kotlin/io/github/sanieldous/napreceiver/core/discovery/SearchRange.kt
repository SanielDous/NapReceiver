package io.github.sanieldous.napreceiver.core.discovery

import io.github.sanieldous.napreceiver.core.stream.HomeNetworkRule
import io.github.sanieldous.napreceiver.core.stream.HotspotBinding
import io.github.sanieldous.napreceiver.core.stream.LocalInterface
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

    public companion object {
        /** The home network, in which the phone has [ownAddress]. */
        public fun home(ownAddress: String, prefixLength: Int): SearchRange = SearchRange(ownAddress, prefixLength) { true }

        /**
         * The phone's own hotspots, from the same facts as the way to one camera
         * ([HomeNetworkRule.route]). [homeLinks]: own address and prefix length of each IPv4 link
         * of the home networks; an address in one of them is reached there, not in the hotspot, and
         * the phone's own address there is no camera. A hotspot of which nothing is left to ask is
         * no range.
         */
        public fun hotspots(
            interfaces: List<LocalInterface>,
            networkInterfaces: Set<String>,
            homeLinks: List<Pair<String, Int>>,
        ): List<SearchRange> = HomeNetworkRule.hotspots(interfaces, networkInterfaces)
            // Where Android has a network for the hotspot, its interface names the same address again.
            .distinctBy { it.address }
            .map { hotspot ->
                SearchRange(hotspot.address, hotspot.prefixLength) { address ->
                    homeLinks.none { (own, _) -> own == address } &&
                        HomeNetworkRule.hotspotFor(address, interfaces, networkInterfaces, homeLinks) == hotspot.address
                }
            }
            .filter { it.hosts().isNotEmpty() }

        /**
         * Whether the search may ask a hotspot whose sockets are bound like [binding]. Bound to the
         * hotspot's network, nothing can leave it. Bound to the address alone, a VPN that applies to
         * the app can take the connection into its tunnel, and the address it leaves from does not
         * show it: the search would ask hundreds of addresses on the far side. So then only where
         * the default network is no VPN. [defaultTransports] is empty where there is no default
         * network, and null where Android did not tell its kind.
         */
        public fun mayAskHotspot(binding: HotspotBinding, defaultTransports: Set<Transport>?): Boolean = when (binding) {
            HotspotBinding.NETWORK -> true
            HotspotBinding.ADDRESS -> defaultTransports != null && Transport.VPN !in defaultTransports
            HotspotBinding.ADDRESS_CHECKED, HotspotBinding.NONE -> false
        }
    }
}
