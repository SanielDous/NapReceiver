package io.github.sanieldous.napreceiver.core.discovery

import io.github.sanieldous.napreceiver.core.stream.CameraRoute
import io.github.sanieldous.napreceiver.core.stream.HomeCandidate
import io.github.sanieldous.napreceiver.core.stream.HomeNetworkRule
import io.github.sanieldous.napreceiver.core.stream.HotspotBinding
import io.github.sanieldous.napreceiver.core.stream.LocalInterface
import io.github.sanieldous.napreceiver.core.stream.PhoneNetwork
import io.github.sanieldous.napreceiver.core.stream.Transport
import io.github.sanieldous.napreceiver.core.stream.Transport.CELLULAR
import io.github.sanieldous.napreceiver.core.stream.Transport.ETHERNET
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
        val networks = nets.mapNotNull { it.network }
        private val homes = nets.filter { it.home }
        val interfaces = HomeNetworkRule.hotspotInterfaces(networks) + nets.map { it.localInterface }
        val networkInterfaces = HomeNetworkRule.foreignInterfaces(networks)
        val homeLinks = homes.map { it.address to it.prefix }
        val candidates = homes.map { HomeCandidate(it.name, listOf(it.address to it.prefix), isDefault = false) }
    }

    private fun hotspots(vararg nets: Net): List<SearchRange> =
        Facts(nets.toList()).let { SearchRange.hotspotsToSearch(it.networks, it.homeLinks) }

    private fun asked(camera: String, vararg nets: Net): SearchRange? =
        Facts(nets.toList()).let { SearchRange.ofHotspotWith(camera, it.interfaces, it.networkInterfaces, it.homeLinks) }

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
        for (range in listOf(hotspots(hotspotNetwork, mobile).single(), hotspots(wifi, hotspotNetwork, mobile).single())) {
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

    /**
     * Review of #434, S2: USB and Bluetooth tethering, a Wi-Fi Direct group and a hotspot without a
     * network of its own look alike by their interfaces. None is searched; a typed address is asked.
     */
    @Test
    fun `only a hotspot that Android reports itself over Wi-Fi is searched`() {
        for (name in listOf("wlan1", "ap0", "rndis0", "bt-pan", "p2p-wlan0-0")) {
            val unreported = Net(name, null, "192.168.43.1")
            assertEquals(emptyList(), hotspots(unreported, mobile).map { it.ownAddress }, name)
            assertEquals(emptyList(), hotspots(wifi, unreported).map { it.ownAddress }, name)
            assertEquals("192.168.43.1", asked("192.168.43.10", wifi, unreported)?.ownAddress, name)
        }
        // Reported, but not over Wi-Fi: a cable, or a kind the rule does not name.
        for (kind in listOf(setOf(ETHERNET), emptySet())) {
            assertEquals(emptyList(), hotspots(Net("x0", kind, "192.168.43.1", local = true)).map { it.ownAddress }, "$kind")
        }
        // Beside the reported one, the other is still not searched.
        assertEquals(listOf("192.168.43.1"), hotspots(hotspotNetwork, Net("rndis0", null, "192.168.42.1")).map { it.ownAddress })
    }

    @Test
    fun `without a hotspot there is none to search, whatever else the phone has`() {
        assertEquals(emptyList(), hotspots())
        assertEquals(emptyList(), hotspots(wifi, mobile, vpn).map { it.ownAddress })
        assertEquals(null, asked("192.168.1.10", wifi, mobile, vpn))
        // Mobile data and a VPN with a private address and a range of some size are no hotspot,
        // also where Android calls a network the phone's own that runs over them.
        assertEquals(emptyList(), hotspots(mobile, vpn).map { it.ownAddress })
        assertEquals(emptyList(), hotspots(Net("x0", setOf(WIFI, VPN), "192.168.43.1", local = true)).map { it.ownAddress })
        assertEquals(emptyList(), hotspots(Net("x0", setOf(CELLULAR, WIFI), "192.168.43.1", local = true)).map { it.ownAddress })
        // A public address, and a link to one other end.
        assertEquals(emptyList(), hotspots(Net("ap0", setOf(WIFI), "192.0.2.1", local = true)).map { it.ownAddress })
        assertEquals(emptyList(), hotspots(Net("ap0", setOf(WIFI), "192.168.43.1", prefix = 31, local = true)).map { it.ownAddress })
    }

    @Test
    fun `a VPN beside the hotspot adds nothing to what is searched`() {
        assertEquals(listOf("192.168.43.1"), hotspots(hotspotNetwork, mobile, vpn).map { it.ownAddress })
    }

    @Test
    fun `an address both in the Wi-Fi and in the hotspot belongs to the Wi-Fi`() {
        val same = Net("wlan0", setOf(WIFI), "192.168.43.20")
        // A small Wi-Fi inside the range of the hotspot: only its part is left out.
        val small = Net("wlan0", setOf(WIFI), "192.168.43.130", prefix = 25)
        assertEquals(emptyList(), hotspots(same, hotspotNetwork).map { it.ownAddress })
        val range = hotspots(small, hotspotNetwork).single()
        assertEquals((2..127).map { "192.168.43.$it" }, range.hosts())
        assertFalse(range.holds("192.168.43.200"))
        for (hotspot in bothHotspots) {
            assertEquals(null, asked("192.168.43.10", same, hotspot))
            assertEquals(null, asked("192.168.43.200", small, hotspot))
            assertEquals("192.168.43.1", asked("192.168.43.10", small, hotspot)?.ownAddress)
        }
    }

    @Test
    fun `a hotspot larger than a 24 is cut down for the search and counts as a whole for one camera`() {
        val large = Net("wlan1", setOf(WIFI), "172.20.5.1", prefix = 16, local = true)
        val range = hotspots(wifi, large).single()
        assertEquals(253, range.hosts().size)
        assertTrue(range.hosts().all { it.startsWith("172.20.5.") })
        assertFalse(range.holds("172.20.9.9"))
        for (hotspot in listOf(large, Net("wlan1", null, "172.20.5.1", prefix = 16))) {
            assertEquals("172.20.5.1", asked("172.20.9.9", wifi, hotspot)?.ownAddress)
            assertEquals(null, asked("172.21.5.9", wifi, hotspot))
            // Its own /24 lies in the Wi-Fi, the rest does not: nothing to search, one camera to ask.
            val over = Net("wlan0", setOf(WIFI), "172.20.5.9")
            assertEquals(emptyList(), hotspots(over, hotspot).map { it.ownAddress })
            assertEquals("172.20.5.1", asked("172.20.9.9", over, hotspot)?.ownAddress)
        }
        // Larger than any hotspot: not searched at all, as the check does not go there either.
        assertEquals(emptyList(), hotspots(Net("ap0", setOf(WIFI), "10.1.2.3", prefix = 8, local = true)).map { it.ownAddress })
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
                    val seen = "$address beside ${homes.map { it.address }}, ${hotspot.transports}"
                    // The phone itself is nobody to ask.
                    val byHotspot = homes.none { it.address == address } &&
                        wayOfTheCheck(address, *nets) == CameraRoute.Hotspot("192.168.43.1")
                    assertEquals(byHotspot, asked(address, *nets) != null, seen)
                    assertEquals(byHotspot && hotspot == hotspotNetwork, address in searched, seen)
                }
            }
        }
    }

    /** Issue #436: with its id, a camera found in the hotspot can be found again, here and at home. */
    @Test
    fun `a camera keeps its id in the hotspot as at home`() {
        fun device(host: String) = OnvifDevice(host = host, deviceId = "urn:uuid:1", name = "Camera", model = "M", serviceAddresses = listOf("http://$host/"))
        val inHotspot = hotspots(wifi, hotspotNetwork).single()
        assertEquals(device("192.168.43.10"), inHotspot.believed(device("192.168.43.10")))
        assertEquals(null, inHotspot.believed(device("192.168.1.10")))
        val atHome = SearchRange.home("192.168.1.20", 24)
        assertEquals(device("192.168.1.10"), atHome.believed(device("192.168.1.10")))
        assertEquals(null, atHome.believed(device("192.168.43.10")))
    }

    /** F38: where the old address is asked whether the camera is still there, and where its id is asked for. */
    @Test
    fun `one address is asked in the hotspot that holds it, else at home, never in another hotspot`() {
        val home = SearchRange.home("192.168.1.20", 24)
        val hotspot = hotspots(wifi, hotspotNetwork).single()
        for (both in listOf(listOf(home, hotspot), listOf(hotspot, home))) {
            assertEquals(hotspot, SearchRange.toAskAt("192.168.43.10", both))
            assertEquals(home, SearchRange.toAskAt("192.168.1.10", both))
            assertEquals(home, SearchRange.toAskAt("192.168.7.10", both), "a router may lead there")
        }
        assertEquals(hotspot, SearchRange.toAskAt("192.168.43.10", listOf(hotspot)))
        assertEquals(null, SearchRange.toAskAt("192.168.1.10", listOf(hotspot)))
        assertEquals(null, SearchRange.toAskAt("192.168.1.10", emptyList()))
    }

    /** Issue #436: when the first look comes after one failed attempt. */
    @Test
    fun `an address is outside only where the phone is in a network and none holds it`() {
        fun outside(camera: String, vararg nets: Net) =
            Facts(nets.toList()).let { SearchRange.outsideAllNetworks(camera, it.interfaces, it.networkInterfaces, it.homeLinks) }
        val atHome = "192.168.1.10"
        val away = "192.168.43.10"
        assertFalse(outside(atHome, wifi, mobile))
        assertTrue(outside(away, wifi, mobile))
        for (hotspot in bothHotspots) {
            assertTrue(outside(atHome, hotspot, mobile))
            assertFalse(outside(away, hotspot, mobile))
            assertFalse(outside(atHome, wifi, hotspot, mobile))
            assertFalse(outside(away, wifi, hotspot, mobile))
            assertTrue(outside("192.168.7.10", wifi, hotspot, mobile))
        }
        // On mobile data, a VPN or nothing at all the phone is in no network of a camera.
        assertFalse(outside(atHome, mobile))
        assertFalse(outside(atHome, mobile, vpn))
        assertFalse(outside(atHome))
        // The phone itself, and a name.
        assertFalse(outside("127.0.0.1", wifi))
        assertFalse(outside("camera.example.org", wifi))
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

    /** Review of #434, M1: one gate for the search and for the questions that carry the sign-in. */
    @Test
    fun `a hotspot is asked only where no VPN could take the questions`() {
        val all = listOf(null, emptySet(), setOf(WIFI), setOf(CELLULAR), setOf(VPN), setOf(VPN, CELLULAR), setOf(VPN, WIFI))
        for (default in all) {
            // Bound to the hotspot's network, a VPN beside it does not matter.
            assertEquals(HotspotAccess.OPEN, SearchRange.access(HotspotBinding.NETWORK, default))
            // A VPN refused that network.
            assertEquals(HotspotAccess.BEHIND_VPN, SearchRange.access(HotspotBinding.ADDRESS_CHECKED, default))
            assertEquals(HotspotAccess.GONE, SearchRange.access(HotspotBinding.NONE, default))
            // The address alone: not with a VPN, and not where Android does not tell.
            val open = default != null && VPN !in default
            assertEquals(if (open) HotspotAccess.OPEN else HotspotAccess.BEHIND_VPN, SearchRange.access(HotspotBinding.ADDRESS, default), "$default")
        }
    }
}
