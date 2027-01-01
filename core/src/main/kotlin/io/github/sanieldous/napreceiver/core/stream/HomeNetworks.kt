package io.github.sanieldous.napreceiver.core.stream

/**
 * N4a (3): the stream goes over the phone's own hotspot, whose network is [network], also where a
 * VPN refused the binding to it; null where Android has no network for the hotspot.
 */
public class HotspotWay<N : Any>(public val network: N?)

/**
 * N4a, F17, F21: the home networks of the phone while monitoring follows them, from what Android
 * reports about its networks. It keeps them in the order they came, oldest first, and says what
 * each report changed. Any thread may read; the reports come one after the other.
 *
 * Android also reports networks that are no home network (from Android 17 on the phone's own
 * hotspot, [HomeNetworkRule.reachesCamera]), and a request cannot leave those out. So a network
 * does not count from "available", which says nothing about its kind, but from the capabilities,
 * which Android always gives right after. A network that never counted ends nothing when it goes.
 */
public class HomeNetworks<N : Any> {
    private val counted = LinkedHashSet<N>()

    /** Reported as available, its capabilities still to come. */
    private val announced = HashSet<N>()

    /** The networks of the phone's own hotspot, kept apart: they never count. */
    private val hotspots = HashSet<N>()

    /**
     * The networks of the hotspot reported as gone, until one is reported as the hotspot again.
     * Not "no longer among [hotspots]": Android 16 QPR2 reports none of them, and a stream over a
     * hotspot nobody reported is no stream over one that went.
     */
    private val hotspotsGone = HashSet<N>()

    /** What a report changed. */
    public sealed interface Change {
        /** Nothing that matters here. */
        public data object None : Change

        /** A home network came (F17). */
        public data object Came : Change

        /** The phone's own hotspot came: no home network, but a camera in it may be back (F17). */
        public data object HotspotCame : Change

        /** A home network went or is none any more; [left] others are still there (F21). */
        public data class Went(val left: Int) : Change

        /**
         * A network of the phone's own hotspot went or is none any more, told once; [left] home
         * networks are there. No loss of a home network, but of the way where the stream is bound
         * to it ([NetworkLoss.fromHotspot]).
         */
        public data class HotspotWent(val left: Int) : Change
    }

    /** Begins anew with the home networks that are there now. */
    public fun reset(networks: Collection<N> = emptyList()): Unit = synchronized(this) {
        announced.clear()
        hotspots.clear()
        hotspotsGone.clear()
        counted.clear()
        counted.addAll(networks)
    }

    /** The home networks, oldest first. */
    public fun all(): List<N> = synchronized(this) { counted.toList() }

    /** Android has a new network, or reports one of [reset] for the first time. */
    public fun available(network: N): Unit = synchronized(this) { announced.add(network) }

    /**
     * The capabilities of [network]: whether they are those of a [home] network, or of the phone's
     * own [hotspot], which never counts.
     */
    public fun capabilities(network: N, home: Boolean, hotspot: Boolean = false): Change = synchronized(this) {
        val new = announced.remove(network)
        val wasHotspot = network in hotspots
        if (hotspot) {
            hotspots.add(network)
            hotspotsGone.remove(network)
        }
        when {
            wasHotspot && !hotspot -> {
                if (home) counted.add(network)
                hotspotGone(network)
            }
            !home -> gone(network).let { if (it == Change.None && new && hotspot) Change.HotspotCame else it }
            new -> {
                // The newest stands last, also if it was known from before.
                counted.remove(network)
                counted.add(network)
                Change.Came
            }
            else -> {
                counted.add(network)
                Change.None
            }
        }
    }

    /** [network] went. */
    public fun lost(network: N): Change = synchronized(this) {
        announced.remove(network)
        if (network in hotspots) hotspotGone(network) else gone(network)
    }

    /**
     * F21: whether [change], reported for [network], ends the stream: the last network that could
     * carry it went. On the home way that is the last home network. On the way over the phone's own
     * hotspot ([hotspotWay], null on every other way) it is the hotspot's network or
     * the last home network, whichever goes last. A Wi-Fi going beside a hotspot that is there
     * ends nothing, and nothing does where Android has no network for the hotspot.
     */
    public fun ends(network: N, change: Change, hotspotWay: HotspotWay<N>?, throughVpnOverMobileData: Boolean = false): Boolean =
        when (change) {
            Change.None, Change.Came, Change.HotspotCame -> false
            is Change.Went -> {
                val hotspotWent = hotspotWay?.network?.let { synchronized(this) { it in hotspotsGone } } == true
                NetworkLoss.fromHomeNetworks(change.left, hotspotWay != null && !hotspotWent, throughVpnOverMobileData)
            }
            is Change.HotspotWent -> NetworkLoss.fromHotspot(network, hotspotWay?.network, change.left)
        }

    private fun hotspotGone(network: N): Change {
        hotspots.remove(network)
        hotspotsGone.add(network)
        return Change.HotspotWent(counted.size)
    }

    private fun gone(network: N): Change = if (counted.remove(network)) Change.Went(counted.size) else Change.None
}
