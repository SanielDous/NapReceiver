package io.github.sanieldous.napreceiver.core.discovery

import io.github.sanieldous.napreceiver.core.stream.CameraRoute
import io.github.sanieldous.napreceiver.core.stream.HomeCandidate
import io.github.sanieldous.napreceiver.core.stream.HomeNetworkRule
import io.github.sanieldous.napreceiver.core.stream.HotspotBinding
import io.github.sanieldous.napreceiver.core.stream.LocalInterface
import io.github.sanieldous.napreceiver.core.stream.PhoneNetwork
import io.github.sanieldous.napreceiver.core.stream.Transport
import io.github.sanieldous.napreceiver.core.stream.Transport.CELLULAR
import io.github.sanieldous.napreceiver.core.stream.Transport.VPN
import io.github.sanieldous.napreceiver.core.stream.Transport.WIFI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** F36, issue #430: which addresses the search asks in the phone's own hotspot, and which way. */
class SearchRangeTest {

    /** What the phone has: an interface with an address, and the network Android has for it, if any. */
    private class Net(
        val name: String,
        val transports: Set<Transport>?,
        val address: String,
        val prefix: Int = 24,
        val local: Boolean = false,
    ) {
        val network get() = transports?.let { PhoneNetwork(name, it, local, name, listOf(address to prefix)) }
        val localInterface get() = LocalInterface(name, address, prefix)
        val home get() = transports != null && HomeNetworkRule.reachesCamera(transports, local)
    }

    private val wifi = Net("wlan0", setOf(WIFI), "192.168.1.20")
    private val mobile = Net("rmnet0", setOf(CELLULAR), "10.20.30.40")
    private val vpn = Net("tun0", setOf(VPN, WIFI), "10.8.0.2")

    /** From Android 16 QPR2 on Android has a network for the hotspot; before, only its interface is there. */
    private val hotspotNetwork = Net("wlan1", setOf(WIFI), "192.168.43.1", local = true)
    private val hotspotBefore = Net("wlan1", null, "192.168.43.1")
    private val bothHotspots = listOf(hotspotNetwork, hotspotBefore)

    private class Facts(nets: List<Net>) {
        private val networks = nets.mapNotNull { it.network }
        private val homes = nets.filter { it.home }
        val interfaces = HomeNetworkRule.hotspotInterfaces(networks) + nets.map { it.localInterface }
        val networkInterfaces = HomeNetworkRule.foreignInterfaces(networks)
        val homeLinks = homes.map { it.address to it.prefix }
        val candidates = homes.map { HomeCandidate(it.name, listOf(it.address to it.prefix), isDefault = false) }
    }

    private fun hotspots(vararg nets: Net): List<SearchRange> =
        Facts(nets.toList()).let { SearchRange.hotspots(it.interfaces, it.networkInterfaces, it.homeLinks) }

    /** The way of the check to [camera] with the same networks. */
    private fun wayOfTheCheck(camera: String, vararg nets: Net): CameraRoute {
        val facts = Facts(nets.toList())
        val chosen = facts.candidates.firstOrNull { it.network == HomeNetworkRule.choose(facts.candidates, camera) }
        return HomeNetworkRule.route(
            homeNetwork = chosen != null,
            bindRefused = false,
            defaultTransports = setOf(CELLULAR),
            camera = camera,
            interfaces = facts.interfaces,
            networkInterfaces = facts.networkInterfaces,
            homeLinks = chosen?.links.orEmpty(),
        )
    }

    @Test
    fun `the hotspot is searched alone and beside a Wi-Fi, once, without the phone itself`() {
        for (hotspot in bothHotspots) {
            for (range in listOf(hotspots(hotspot, mobile).single(), hotspots(wifi, hotspot, mobile).single())) {
                assertEquals("192.168.43.1", range.ownAddress)
                assertEquals(253, range.hosts().size)
                assertTrue(range.hosts().all { it.startsWith("192.168.43.") })
                assertFalse("192.168.43.1" in range.hosts())
                assertTrue(range.holds("192.168.43.10"))
                assertFalse(range.holds("192.168.43.1"))
                assertFalse(range.holds("192.168.1.10"))
                assertFalse(range.holds("camera.example"))
            }
        }
    }

    @Test
    fun `without a hotspot there is none to search, whatever else the phone has`() {
        assertEquals(emptyList(), hotspots())
        assertEquals(emptyList(), hotspots(wifi, mobile, vpn).map { it.ownAddress })
        // Mobile data and a VPN with a private address and a range of some size are no hotspot,
        // also where Android calls a network the phone's own that runs over them.
        assertEquals(emptyList(), hotspots(mobile, vpn).map { it.ownAddress })
        assertEquals(emptyList(), hotspots(Net("x0", setOf(WIFI, VPN), "192.168.43.1", local = true)).map { it.ownAddress })
        assertEquals(emptyList(), hotspots(Net("x0", setOf(CELLULAR), "192.168.43.1", local = true)).map { it.ownAddress })
        // A public address, and a link to one other end.
        assertEquals(emptyList(), hotspots(Net("ap0", null, "192.0.2.1")).map { it.ownAddress })
        assertEquals(emptyList(), hotspots(Net("ap0", null, "192.168.43.1", prefix = 31)).map { it.ownAddress })
    }

    @Test
    fun `a VPN beside the hotspot adds nothing to what is searched`() {
        for (hotspot in bothHotspots) {
            assertEquals(listOf("192.168.43.1"), hotspots(hotspot, mobile, vpn).map { it.ownAddress })
        }
    }

    @Test
    fun `an address both in the Wi-Fi and in the hotspot belongs to the Wi-Fi`() {
        for (hotspot in bothHotspots) {
            assertEquals(emptyList(), hotspots(Net("wlan0", setOf(WIFI), "192.168.43.20"), hotspot).map { it.ownAddress })
            // A small Wi-Fi inside the range of the hotspot: only its part is left out.
            val range = hotspots(Net("wlan0", setOf(WIFI), "192.168.43.130", prefix = 25), hotspot).single()
            assertEquals((2..127).map { "192.168.43.$it" }, range.hosts())
            assertFalse(range.holds("192.168.43.200"))
            assertFalse(range.holdsInWhole("192.168.43.200"))
            assertTrue(range.holdsInWhole("192.168.43.10"))
        }
    }

    @Test
    fun `a hotspot larger than a 24 is cut down for the search and counts as a whole for one camera`() {
        for (local in listOf(true, false)) {
            val large = Net("wlan1", if (local) setOf(WIFI) else null, "172.20.5.1", prefix = 16, local = local)
            val range = hotspots(wifi, large).single()
            assertEquals(253, range.hosts().size)
            assertTrue(range.hosts().all { it.startsWith("172.20.5.") })
            assertFalse(range.holds("172.20.9.9"))
            assertTrue(range.holdsInWhole("172.20.9.9"))
            assertFalse(range.holdsInWhole("172.21.5.9"))
        }
        // Larger than any hotspot: not searched at all, as the check does not go there either.
        assertEquals(emptyList(), hotspots(Net("ap0", null, "10.1.2.3", prefix = 8)).map { it.ownAddress })
    }

    /** One rule: whatever the search finds in the hotspot, the check looks for in the hotspot. */
    @Test
    fun `every address is searched the way the check goes to it`() {
        val wifis = listOf(
            emptyList(),
            listOf(wifi),
            listOf(Net("wlan0", setOf(WIFI), "192.168.43.20")),
            listOf(Net("wlan0", setOf(WIFI), "192.168.43.130", prefix = 25)),
            listOf(wifi, Net("eth0", setOf(WIFI), "192.168.43.70", prefix = 26)),
        )
        for (homes in wifis) {
            for (hotspot in bothHotspots) {
                val nets = (homes + hotspot + mobile).toTypedArray()
                val searched = hotspots(*nets).flatMap { it.hosts() }.toSet()
                for (last in 2..254) {
                    val address = "192.168.43.$last"
                    // The phone itself is nobody to ask.
                    if (homes.any { it.address == address }) {
                        assertFalse(address in searched, address)
                        continue
                    }
                    val byHotspot = wayOfTheCheck(address, *nets) == CameraRoute.Hotspot("192.168.43.1")
                    assertEquals(byHotspot, address in searched, "$address beside ${homes.map { it.address }}")
                }
            }
        }
    }

    @Test
    fun `the home network is searched as before`() {
        val range = SearchRange.home("10.20.30.40", 16)
        assertEquals(PortProbe.hosts("10.20.30.40", 16), range.hosts())
        assertTrue(range.holds("10.20.30.7"))
        assertFalse(range.holds("10.20.31.7"))
        assertTrue(range.holdsInWhole("10.20.31.7"))
        assertFalse(range.holdsInWhole("10.20.30.40"))
    }

    @Test
    fun `the search asks a hotspot only where no VPN could take the questions`() {
        val all = listOf(null, emptySet(), setOf(WIFI), setOf(CELLULAR), setOf(VPN), setOf(VPN, CELLULAR), setOf(VPN, WIFI))
        for (default in all) {
            // Bound to the hotspot's network, a VPN beside it does not matter.
            assertTrue(SearchRange.mayAskHotspot(HotspotBinding.NETWORK, default))
            // A VPN refused that network, or it has gone.
            assertFalse(SearchRange.mayAskHotspot(HotspotBinding.ADDRESS_CHECKED, default))
            assertFalse(SearchRange.mayAskHotspot(HotspotBinding.NONE, default))
            // The address alone: not with a VPN, and not where Android does not tell.
            assertEquals(default != null && VPN !in default, SearchRange.mayAskHotspot(HotspotBinding.ADDRESS, default), "$default")
        }
    }
}
