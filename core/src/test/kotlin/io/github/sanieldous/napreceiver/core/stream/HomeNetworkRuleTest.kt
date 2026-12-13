package io.github.sanieldous.napreceiver.core.stream

import io.github.sanieldous.napreceiver.core.stream.Transport.CELLULAR
import io.github.sanieldous.napreceiver.core.stream.Transport.ETHERNET
import io.github.sanieldous.napreceiver.core.stream.Transport.OTHER
import io.github.sanieldous.napreceiver.core.stream.Transport.VPN
import io.github.sanieldous.napreceiver.core.stream.Transport.WIFI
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
        val hotspot = LocalInterface("wlan1", "192.0.2.1", 24)
        val mobile = LocalInterface("rmnet0", "192.0.2.77", 24)
        val route = HomeNetworkRule.route(
            homeNetwork = false,
            bindRefused = false,
            defaultTransports = setOf(CELLULAR),
            camera = "192.0.2.10",
            interfaces = listOf(mobile, hotspot),
            networkInterfaces = setOf("rmnet0"),
        )
        assertEquals(CameraRoute.Hotspot("192.0.2.1"), route)
    }

    @Test
    fun `the hotspot rule leaves out every interface that could be a leak`() {
        val camera = "192.0.2.10"
        fun found(vararg interfaces: LocalInterface, networks: Set<String> = emptySet()) =
            HomeNetworkRule.hotspotAddress(camera, interfaces.toList(), networks)
        assertEquals("192.0.2.1", found(LocalInterface("ap0", "192.0.2.1", 24)))
        // An interface Android has a network for: mobile data, VPN, Wi-Fi.
        assertNull(found(LocalInterface("rmnet0", "192.0.2.1", 24), networks = setOf("rmnet0")))
        assertNull(found(LocalInterface("ap0", "192.0.2.1", 24, up = false)))
        assertNull(found(LocalInterface("lo", "192.0.2.1", 24, loopback = true)))
        assertNull(found(LocalInterface("tun0", "192.0.2.1", 24, pointToPoint = true)))
        // The camera is not in its network.
        assertNull(found(LocalInterface("ap0", "198.51.100.1", 24)))
        // A link to a single other end, as the IPv4 link of 464XLAT (a /32), is no hotspot.
        assertNull(found(LocalInterface("v4-rmnet0", "192.0.2.10", 32)))
        assertNull(found(LocalInterface("ap0", "192.0.2.11", 31)))
        // The phone's own address is not the camera.
        assertNull(HomeNetworkRule.hotspotAddress("192.0.2.1", listOf(LocalInterface("ap0", "192.0.2.1", 24)), emptySet()))
        // A name would have to be looked up somewhere: never in this mode.
        assertNull(HomeNetworkRule.hotspotAddress("camera.example", listOf(LocalInterface("ap0", "192.0.2.1", 24)), emptySet()))
        assertNull(HomeNetworkRule.hotspotAddress(null, listOf(LocalInterface("ap0", "192.0.2.1", 24)), emptySet()))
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
    }
}
