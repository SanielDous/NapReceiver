package io.github.sanieldous.napreceiver.core.stream

import io.github.sanieldous.napreceiver.core.camera.ConnectionFailure
import io.github.sanieldous.napreceiver.core.stream.Transport.CELLULAR
import io.github.sanieldous.napreceiver.core.stream.Transport.ETHERNET
import io.github.sanieldous.napreceiver.core.stream.Transport.OTHER
import io.github.sanieldous.napreceiver.core.stream.Transport.VPN
import io.github.sanieldous.napreceiver.core.stream.Transport.WIFI
import io.github.sanieldous.napreceiver.core.watchdog.OutageCause
import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** N4a: the one rule for the way of every connection to the camera. */
class HomeNetworkRuleTest {

    @Test
    fun `only Wi-Fi or a network cable without a VPN is a home network`() {
        assertTrue(HomeNetworkRule.reachesCamera(setOf(WIFI)))
        assertTrue(HomeNetworkRule.reachesCamera(setOf(ETHERNET)))
        assertFalse(HomeNetworkRule.reachesCamera(setOf(CELLULAR)))
        assertFalse(HomeNetworkRule.reachesCamera(setOf(VPN)))
        // A VPN names the networks it runs over among its own transports.
        assertFalse(HomeNetworkRule.reachesCamera(setOf(VPN, WIFI)))
        assertFalse(HomeNetworkRule.reachesCamera(setOf(WIFI, CELLULAR)))
        assertFalse(HomeNetworkRule.reachesCamera(setOf(OTHER)))
        assertFalse(HomeNetworkRule.reachesCamera(emptySet()))
    }

    @Test
    fun `the way for one attempt`() {
        val camera = "192.0.2.10"
        fun route(home: Boolean, refused: Boolean, default: Set<Transport>?) =
            HomeNetworkRule.route(home, refused, default, camera)
        // The usual case: bound to the Wi-Fi, whatever the default network is.
        assertEquals(CameraRoute.Home, route(home = true, refused = false, default = setOf(WIFI)))
        assertEquals(CameraRoute.Home, route(home = true, refused = false, default = setOf(CELLULAR)))
        assertEquals(CameraRoute.Home, route(home = true, refused = false, default = setOf(VPN, WIFI)))
        assertEquals(CameraRoute.Home, route(home = true, refused = false, default = null))
        // A VPN app in the home Wi-Fi that allows no bypass: through the VPN, never to mobile data.
        assertEquals(CameraRoute.ThroughVpn, route(home = true, refused = true, default = setOf(VPN, WIFI)))
        assertEquals(CameraRoute.ThroughVpn, route(home = true, refused = true, default = setOf(VPN, ETHERNET)))
        // A VPN over mobile data, or one that names no network it runs over: blocked, with its own cause.
        assertEquals(CameraRoute.VpnBlocks, route(home = true, refused = true, default = setOf(VPN, CELLULAR)))
        assertEquals(CameraRoute.VpnBlocks, route(home = true, refused = true, default = setOf(VPN, WIFI, CELLULAR)))
        assertEquals(CameraRoute.VpnBlocks, route(home = true, refused = true, default = setOf(VPN)))
        // Refused without a VPN: the Wi-Fi went away meanwhile.
        assertEquals(CameraRoute.NoNetwork, route(home = true, refused = true, default = setOf(CELLULAR)))
        assertEquals(CameraRoute.NoNetwork, route(home = true, refused = true, default = null))
        // No home network: a VPN or mobile data never carries the camera.
        assertEquals(CameraRoute.NoNetwork, route(home = false, refused = false, default = setOf(VPN, WIFI)))
        assertEquals(CameraRoute.NoNetwork, route(home = false, refused = false, default = setOf(CELLULAR)))
    }

    @Test
    fun `without a home network only the phone's own hotspot with the camera in it is used`() {
        val hotspot = LocalInterface("wlan1", "192.168.43.1", 24)
        val mobile = LocalInterface("rmnet0", "192.168.43.77", 24)
        val route = HomeNetworkRule.route(
            homeNetwork = false,
            bindRefused = false,
            defaultTransports = setOf(CELLULAR),
            camera = "192.168.43.10",
            interfaces = listOf(mobile, hotspot),
            networkInterfaces = setOf("rmnet0"),
        )
        assertEquals(CameraRoute.Hotspot("192.168.43.1"), route)
    }

    @Test
    fun `beside a Wi-Fi the hotspot is used for a camera that is in the hotspot and not in the Wi-Fi`() {
        val hotspot = LocalInterface("wlan1", "192.168.43.1", 24)
        fun route(camera: String, homeLinks: List<Pair<String, Int>>, refused: Boolean = false) = HomeNetworkRule.route(
            homeNetwork = true,
            bindRefused = refused,
            defaultTransports = setOf(WIFI),
            camera = camera,
            interfaces = listOf(hotspot),
            networkInterfaces = setOf("wlan0"),
            homeLinks = homeLinks,
        )
        assertEquals(CameraRoute.Hotspot("192.168.43.1"), route("192.168.43.10", listOf("192.168.1.20" to 24)))
        // A Wi-Fi refusing the binding changes nothing for the hotspot.
        assertEquals(CameraRoute.Hotspot("192.168.43.1"), route("192.168.43.10", listOf("192.168.1.20" to 24), refused = true))
        // A camera in the Wi-Fi goes through the Wi-Fi, also if the hotspot has the same network.
        assertEquals(CameraRoute.Home, route("192.168.43.10", listOf("192.168.43.20" to 24)))
        // A camera in neither, behind a router of the Wi-Fi: through the Wi-Fi.
        assertEquals(CameraRoute.Home, route("192.168.7.7", listOf("192.168.1.20" to 24)))
        assertEquals(CameraRoute.Home, route("camera.example", listOf("192.168.1.20" to 24)))
    }

    @Test
    fun `the hotspot rule leaves out every interface that could be a leak`() {
        val camera = "192.168.43.10"
        fun found(vararg interfaces: LocalInterface, networks: Set<String> = emptySet()) =
            HomeNetworkRule.hotspotAddress(camera, interfaces.toList(), networks)
        assertEquals("192.168.43.1", found(LocalInterface("ap0", "192.168.43.1", 24)))
        assertEquals("10.20.30.1", HomeNetworkRule.hotspotAddress("10.20.30.40", listOf(LocalInterface("ap0", "10.20.30.1", 24)), emptySet()))
        assertEquals("172.20.0.1", HomeNetworkRule.hotspotAddress("172.20.0.9", listOf(LocalInterface("ap0", "172.20.0.1", 16)), emptySet()))
        // An interface Android has a network for: mobile data, VPN, Wi-Fi.
        assertNull(found(LocalInterface("rmnet0", "192.168.43.1", 24), networks = setOf("rmnet0")))
        assertNull(found(LocalInterface("ap0", "192.168.43.1", 24, up = false)))
        assertNull(found(LocalInterface("lo", "192.168.43.1", 24, loopback = true)))
        assertNull(found(LocalInterface("tun0", "192.168.43.1", 24, pointToPoint = true)))
        // Raw-IP mobile data (Qualcomm rmnet_data*) is not point-to-point, but has no multicast.
        assertNull(found(LocalInterface("rmnet_data0", "192.168.43.1", 24, multicast = false)))
        // The camera is not in its network.
        assertNull(found(LocalInterface("ap0", "192.168.44.1", 24)))
        // A link to a single other end, as the IPv4 link of 464XLAT (a /32), is no hotspot.
        assertNull(found(LocalInterface("v4-rmnet0", "192.168.43.10", 32)))
        assertNull(found(LocalInterface("ap0", "192.168.43.11", 31)))
        // A network as large as a /8 or a /15 is no hotspot.
        assertNull(HomeNetworkRule.hotspotAddress("10.200.0.1", listOf(LocalInterface("ap0", "10.1.2.3", 8)), emptySet()))
        assertNull(found(LocalInterface("ap0", "192.168.42.1", 15)))
        // Only private addresses: a carrier or public address is no hotspot of the phone.
        assertNull(HomeNetworkRule.hotspotAddress("192.0.2.10", listOf(LocalInterface("ap0", "192.0.2.1", 24)), emptySet()))
        assertNull(HomeNetworkRule.hotspotAddress("100.64.0.10", listOf(LocalInterface("ap0", "100.64.0.1", 24)), emptySet()))
        // The phone's own address is not the camera.
        assertNull(HomeNetworkRule.hotspotAddress("192.168.43.1", listOf(LocalInterface("ap0", "192.168.43.1", 24)), emptySet()))
        // A name would have to be looked up somewhere: never in this mode.
        assertNull(HomeNetworkRule.hotspotAddress("camera.example", listOf(LocalInterface("ap0", "192.168.43.1", 24)), emptySet()))
        assertNull(HomeNetworkRule.hotspotAddress(null, listOf(LocalInterface("ap0", "192.168.43.1", 24)), emptySet()))
    }

    @Test
    fun `private addresses are those of RFC 1918`() {
        assertTrue(HomeNetworkRule.isPrivate("10.0.0.1"))
        assertTrue(HomeNetworkRule.isPrivate("10.255.255.254"))
        assertTrue(HomeNetworkRule.isPrivate("172.16.0.1"))
        assertTrue(HomeNetworkRule.isPrivate("172.31.255.254"))
        assertTrue(HomeNetworkRule.isPrivate("192.168.0.1"))
        assertTrue(HomeNetworkRule.isPrivate("192.168.255.254"))
        assertFalse(HomeNetworkRule.isPrivate("11.0.0.1"))
        assertFalse(HomeNetworkRule.isPrivate("172.15.255.254"))
        assertFalse(HomeNetworkRule.isPrivate("172.32.0.1"))
        assertFalse(HomeNetworkRule.isPrivate("192.169.0.1"))
        assertFalse(HomeNetworkRule.isPrivate("100.64.0.1"))
        assertFalse(HomeNetworkRule.isPrivate("192.0.2.1"))
        assertFalse(HomeNetworkRule.isPrivate("camera.example"))
    }

    @Test
    fun `a connection through the VPN is kept only from an address of the home network or the VPN`() {
        val home = InetAddress.getByName("192.168.1.20")
        val vpn = InetAddress.getByName("10.66.0.2")
        val vpnV6 = InetAddress.getByName("2001:db8::2")
        val sources = SourceAddresses(listOf(home, vpn, vpnV6))
        assertTrue(sources.allow(InetAddress.getByName("192.168.1.20")))
        assertTrue(sources.allow(InetAddress.getByName("10.66.0.2")))
        assertTrue(sources.allow(InetAddress.getByName("2001:db8:0:0:0:0:0:2")))
        // An address of mobile data: the VPN went there between the check and the connect.
        assertFalse(sources.allow(InetAddress.getByName("100.64.12.34")))
        assertFalse(sources.allow(InetAddress.getByName("2001:db8:1::34")))
        assertFalse(sources.allow(null))
        // The search accepts the home network alone, not the far side of a VPN.
        assertFalse(SourceAddresses(listOf(home)).allow(vpn))
    }

    @Test
    fun `a camera that does not answer through a VPN says so, nothing else does`() {
        assertTrue(VpnHint.applies(OutageCause.CONNECT_TIMEOUT, WayKind.THROUGH_VPN))
        // The camera answered: the way is not the reason.
        for (cause in OutageCause.entries - OutageCause.CONNECT_TIMEOUT) {
            assertFalse(VpnHint.applies(cause, WayKind.THROUGH_VPN), "$cause")
        }
        assertFalse(VpnHint.applies(null, WayKind.THROUGH_VPN))
        // The VPN let the camera through earlier in this run: a later silence is no VPN matter.
        assertFalse(VpnHint.applies(OutageCause.CONNECT_TIMEOUT, WayKind.THROUGH_VPN, connectedThroughVpnBefore = true))
        assertTrue(VpnHint.applies(OutageCause.CONNECT_TIMEOUT, WayKind.THROUGH_VPN, connectedThroughVpnBefore = false))
        // Back on a bound way, or no way at all: the hint does not stay. The way through a VPN over
        // mobile data has its own hint (VpnOverMobileDataRuleTest).
        for (way in WayKind.entries - WayKind.THROUGH_VPN - WayKind.THROUGH_VPN_OVER_MOBILE_DATA) {
            assertFalse(VpnHint.applies(OutageCause.CONNECT_TIMEOUT, way), "$way")
            assertEquals(ConnectionFailure.NO_ANSWER, VpnHint.failure(ConnectionFailure.NO_ANSWER, way))
        }
        assertEquals(ConnectionFailure.NO_ANSWER_THROUGH_VPN, VpnHint.failure(ConnectionFailure.NO_ANSWER, WayKind.THROUGH_VPN))
        assertEquals(ConnectionFailure.VPN_BLOCKS_HOME_NETWORK, VpnHint.failure(ConnectionFailure.NO_WIFI, WayKind.THROUGH_VPN))
        for (failure in ConnectionFailure.entries - ConnectionFailure.NO_ANSWER - ConnectionFailure.NO_WIFI) {
            assertEquals(failure, VpnHint.failure(failure, WayKind.THROUGH_VPN))
        }
    }

    @Test
    fun `when the app's own rule sends nothing, the text says whether a VPN app took the way to mobile data`() {
        // The VPN refused the Wi-Fi and runs over mobile data: on any way.
        for (way in WayKind.entries) assertTrue(VpnHint.overMobileData(OutageCause.VPN_BLOCKS_HOME_NETWORK, way), "$way")
        // A connection through the VPN went elsewhere and was closed before use.
        assertTrue(VpnHint.overMobileData(OutageCause.NETWORK_LOST, WayKind.THROUGH_VPN))
        // No Wi-Fi, no cable: "no Wi-Fi", whatever else the phone has.
        for (way in WayKind.entries - WayKind.THROUGH_VPN) assertFalse(VpnHint.overMobileData(OutageCause.NETWORK_LOST, way), "$way")
        for (cause in OutageCause.entries - OutageCause.NETWORK_LOST - OutageCause.VPN_BLOCKS_HOME_NETWORK) {
            assertFalse(VpnHint.overMobileData(cause, WayKind.THROUGH_VPN), "$cause")
        }
        assertFalse(VpnHint.overMobileData(null, WayKind.THROUGH_VPN))
    }

    @Test
    fun `prefixes are counted bit by bit`() {
        assertTrue(HomeNetworkRule.onLink("192.168.1.20", 24, "192.168.1.254"))
        assertFalse(HomeNetworkRule.onLink("192.168.1.20", 24, "192.168.2.1"))
        assertTrue(HomeNetworkRule.onLink("10.1.2.3", 8, "10.200.0.1"))
        assertTrue(HomeNetworkRule.onLink("172.16.5.1", 20, "172.16.15.255"))
        assertFalse(HomeNetworkRule.onLink("172.16.5.1", 20, "172.16.16.0"))
        assertTrue(HomeNetworkRule.onLink("192.0.2.1", 0, "203.0.113.9"))
        assertFalse(HomeNetworkRule.onLink("192.0.2.1", 32, "192.0.2.2"))
        assertFalse(HomeNetworkRule.onLink("192.0.2.1", 24, "192.0.2.1"))
        assertFalse(HomeNetworkRule.onLink("192.0.2.1", 33, "192.0.2.2"))
        assertFalse(HomeNetworkRule.onLink("192.0.2.1", 24, "192.0.2"))
        assertFalse(HomeNetworkRule.onLink("192.0.2.1", 24, "192.0.2.256"))
        assertFalse(HomeNetworkRule.onLink("192.0.2.1", 24, "2001:db8::1"))
        assertEquals(-1, HomeNetworkRule.ipv4("255.255.255.255"))
        assertNull(HomeNetworkRule.ipv4("1.2.3.4.5"))
        assertNull(HomeNetworkRule.ipv4("1.2.3.+4"))
    }

    @Test
    fun `with several home networks the one that holds the camera wins, then the default, then the newest`() {
        val wifi = HomeCandidate("wifi", listOf("192.0.2.20" to 24), isDefault = false)
        val cable = HomeCandidate("cable", listOf("198.51.100.20" to 24), isDefault = true)
        val newest = HomeCandidate("newest", listOf("203.0.113.20" to 24), isDefault = false)
        val all = listOf(wifi, cable, newest)
        assertEquals("wifi", HomeNetworkRule.choose(all, "192.0.2.10"))
        assertEquals("newest", HomeNetworkRule.choose(all, "203.0.113.10"))
        assertEquals("cable", HomeNetworkRule.choose(all, "192.168.7.7"))
        assertEquals("cable", HomeNetworkRule.choose(all, "camera.example"))
        assertEquals("cable", HomeNetworkRule.choose(all, null))
        assertEquals("newest", HomeNetworkRule.choose(listOf(wifi, newest.copy(isDefault = false)), null))
        assertNull(HomeNetworkRule.choose(emptyList<HomeCandidate<String>>(), "192.0.2.10"))
    }

    @Test
    fun `a network loss counts when the last home network goes, the default network only as a fallback`() {
        assertTrue(NetworkLoss.fromHomeNetworks(homeNetworksLeft = 0))
        assertFalse(NetworkLoss.fromHomeNetworks(homeNetworksLeft = 1))
        // A Wi-Fi without internet beside mobile data: mobile data going is no outage.
        assertFalse(NetworkLoss.fromDefaultNetwork(followingHomeNetworks = true))
        // Android refused to tell about home networks: the default network counts, as before.
        assertTrue(NetworkLoss.fromDefaultNetwork(followingHomeNetworks = false))
        // The stream goes over the phone's own hotspot: a Wi-Fi beside it, or mobile data, going
        // ends nothing; a hotspot that goes is found by the missing data.
        assertFalse(NetworkLoss.fromHomeNetworks(homeNetworksLeft = 0, overHotspot = true))
        assertFalse(NetworkLoss.fromDefaultNetwork(followingHomeNetworks = false, overHotspot = true))
        assertTrue(NetworkLoss.fromHomeNetworks(homeNetworksLeft = 0, overHotspot = false))
    }
}
