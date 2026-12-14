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
import kotlin.test.assertTrue

/** N4a, issue #131: the way through a VPN app over mobile data, allowed in the settings. */
class VpnOverMobileDataRuleTest {

    /** Every default network the rule can be told about: none (unreadable), and every set of transports. */
    private val defaults: List<Set<Transport>?> = listOf<Set<Transport>?>(null) +
        (0 until (1 shl Transport.entries.size)).map { bits -> Transport.entries.filterIndexed { i, _ -> bits and (1 shl i) != 0 }.toSet() }

    /** The rule of main before the setting, word for word, as the measure of "unchanged". */
    private fun before(homeNetwork: Boolean, bindRefused: Boolean, default: Set<Transport>?): CameraRoute {
        val overWifiOnly = default != null && VPN in default && CELLULAR !in default && (WIFI in default || ETHERNET in default)
        return when {
            homeNetwork && !bindRefused -> CameraRoute.Home
            homeNetwork && overWifiOnly -> CameraRoute.ThroughVpn
            homeNetwork && default?.contains(VPN) == true -> CameraRoute.VpnBlocks
            else -> CameraRoute.NoNetwork
        }
    }

    private fun route(home: Boolean, refused: Boolean, default: Set<Transport>?, allowed: Boolean, addresses: Boolean, camera: String? = "192.0.2.10") =
        HomeNetworkRule.route(home, refused, default, camera, vpnOverMobileData = allowed, vpnHasAddresses = addresses)

    @Test
    fun `with the setting off every case is the rule of before`() {
        var cases = 0
        for (home in listOf(true, false)) for (refused in listOf(true, false)) for (default in defaults) for (addresses in listOf(true, false)) {
            for (camera in listOf("192.0.2.10", "camera.example", null)) {
                assertEquals(before(home, refused, default), route(home, refused, default, allowed = false, addresses, camera), "$home $refused $default $addresses $camera")
                // The arguments of before the setting give the same.
                assertEquals(before(home, refused, default), HomeNetworkRule.route(home, refused, default, camera))
                cases++
            }
        }
        // Unreadable, and all 32 sets of the five transports.
        assertEquals(2 * 2 * 33 * 2 * 3, cases)
    }

    @Test
    fun `with the setting on the VPN carries the camera only where no way into the home network applies`() {
        for (home in listOf(true, false)) for (refused in listOf(true, false)) for (default in defaults) for (addresses in listOf(true, false)) {
            val old = before(home, refused, default)
            val vpnUsable = default != null && VPN in default && addresses
            val expected = if ((old == CameraRoute.VpnBlocks || old == CameraRoute.NoNetwork) && vpnUsable) CameraRoute.ThroughVpnOverMobileData else old
            assertEquals(expected, route(home, refused, default, allowed = true, addresses), "$home $refused $default $addresses")
        }
    }

    @Test
    fun `the truth table of the fourth way`() {
        val vpnMobile = setOf(VPN, CELLULAR)
        val on = true
        // Away from home: a VPN app over mobile data, whatever names it gives as its networks.
        assertEquals(CameraRoute.ThroughVpnOverMobileData, route(home = false, refused = false, default = vpnMobile, allowed = on, addresses = true))
        assertEquals(CameraRoute.ThroughVpnOverMobileData, route(home = false, refused = false, default = setOf(VPN), allowed = on, addresses = true))
        assertEquals(CameraRoute.ThroughVpnOverMobileData, route(home = false, refused = false, default = setOf(VPN, OTHER), allowed = on, addresses = true))
        // In a Wi-Fi whose binding a VPN over mobile data refuses (today's VpnBlocks).
        assertEquals(CameraRoute.ThroughVpnOverMobileData, route(home = true, refused = true, default = vpnMobile, allowed = on, addresses = true))
        assertEquals(CameraRoute.ThroughVpnOverMobileData, route(home = true, refused = true, default = setOf(VPN, WIFI, CELLULAR), allowed = on, addresses = true))
        // The home network keeps its ways: bound where Android allows it, through a VPN over the Wi-Fi.
        assertEquals(CameraRoute.Home, route(home = true, refused = false, default = vpnMobile, allowed = on, addresses = true))
        assertEquals(CameraRoute.ThroughVpn, route(home = true, refused = true, default = setOf(VPN, WIFI), allowed = on, addresses = true))
        // Fail closed: no VPN, networks unreadable, or a VPN without addresses of its own.
        assertEquals(CameraRoute.NoNetwork, route(home = false, refused = false, default = setOf(CELLULAR), allowed = on, addresses = true))
        assertEquals(CameraRoute.NoNetwork, route(home = false, refused = false, default = null, allowed = on, addresses = true))
        assertEquals(CameraRoute.NoNetwork, route(home = false, refused = false, default = emptySet(), allowed = on, addresses = true))
        assertEquals(CameraRoute.NoNetwork, route(home = false, refused = false, default = vpnMobile, allowed = on, addresses = false))
        assertEquals(CameraRoute.VpnBlocks, route(home = true, refused = true, default = vpnMobile, allowed = on, addresses = false))
        // Refused without a VPN: the Wi-Fi went away, no way.
        assertEquals(CameraRoute.NoNetwork, route(home = true, refused = true, default = setOf(CELLULAR), allowed = on, addresses = true))
        // Setting off: as before.
        assertEquals(CameraRoute.NoNetwork, route(home = false, refused = false, default = vpnMobile, allowed = false, addresses = true))
        assertEquals(CameraRoute.VpnBlocks, route(home = true, refused = true, default = vpnMobile, allowed = false, addresses = true))
    }

    @Test
    fun `the phone's own hotspot keeps its place before the VPN`() {
        val route = HomeNetworkRule.route(
            homeNetwork = false,
            bindRefused = false,
            defaultTransports = setOf(VPN, CELLULAR),
            camera = "192.168.43.10",
            interfaces = listOf(LocalInterface("ap0", "192.168.43.1", 24)),
            networkInterfaces = setOf("tun0", "rmnet0"),
            vpnOverMobileData = true,
            vpnHasAddresses = true,
        )
        assertEquals(CameraRoute.Hotspot("192.168.43.1"), route)
    }

    @Test
    fun `a connection on the fourth way is kept only from an address of the VPN itself`() {
        val vpn = InetAddress.getByName("10.66.0.2")
        val vpnV6 = InetAddress.getByName("2001:db8:66::2")
        val sources = HomeNetworkRule.vpnSources(listOf(vpn, vpnV6))
        assertTrue(sources.allow(InetAddress.getByName("10.66.0.2")))
        assertTrue(sources.allow(InetAddress.getByName("2001:db8:66:0:0:0:0:2")))
        // Mobile data: the VPN went, or it leaves the camera's address out of its tunnel.
        assertFalse(sources.allow(InetAddress.getByName("100.64.12.34")))
        assertFalse(sources.allow(InetAddress.getByName("2001:db8:1::34")))
        // A Wi-Fi beside it is no address of this way either.
        assertFalse(sources.allow(InetAddress.getByName("192.168.1.20")))
        assertFalse(sources.allow(null))
        // Without addresses nothing is allowed at all.
        assertFalse(HomeNetworkRule.vpnSources(emptyList()).allow(vpn))
    }

    @Test
    fun `the log names the fourth way and no address`() {
        assertEquals("through the VPN over mobile data (allowed in the settings)", CameraRoute.ThroughVpnOverMobileData.description(vpnAllowed = true))
        assertEquals("from the phone's own hotspot", CameraRoute.Hotspot("192.168.43.1").description())
        // Setting off: the words of before, which the emulator test of the lost Wi-Fi looks for.
        assertEquals("none, no Wi-Fi or cable", CameraRoute.NoNetwork.description())
        assertEquals("none, a VPN refuses the Wi-Fi and runs over mobile data", CameraRoute.VpnBlocks.description())
        assertEquals("none, no Wi-Fi, cable or usable VPN", CameraRoute.NoNetwork.description(vpnAllowed = true))
    }

    @Test
    fun `on the fourth way an unrelated Wi-Fi going ends nothing, the default network going does`() {
        assertFalse(NetworkLoss.fromHomeNetworks(homeNetworksLeft = 0, throughVpnOverMobileData = true))
        assertTrue(NetworkLoss.fromDefaultNetwork(followingHomeNetworks = true, throughVpnOverMobileData = true))
        assertTrue(NetworkLoss.fromDefaultNetwork(followingHomeNetworks = false, throughVpnOverMobileData = true))
        // Another default network than the VPN of the stream is the way going; the same VPN is not.
        assertTrue(NetworkLoss.fromDefaultChange(throughVpnOverMobileData = true, sameAsWay = false))
        assertFalse(NetworkLoss.fromDefaultChange(throughVpnOverMobileData = true, sameAsWay = true))
        // On every other way nothing changes.
        for (same in listOf(true, false)) assertFalse(NetworkLoss.fromDefaultChange(throughVpnOverMobileData = false, sameAsWay = same))
        for (following in listOf(true, false)) for (hotspot in listOf(true, false)) for (left in 0..2) {
            assertEquals(left == 0 && !hotspot, NetworkLoss.fromHomeNetworks(left, hotspot, throughVpnOverMobileData = false))
            assertEquals(!following && !hotspot, NetworkLoss.fromDefaultNetwork(following, hotspot, throughVpnOverMobileData = false))
        }
    }

    @Test
    fun `with the setting off every text is the one of before`() {
        for (cause in OutageCause.entries + listOf(null)) for (way in WayKind.entries - WayKind.THROUGH_VPN_OVER_MOBILE_DATA) {
            val expected = when {
                cause == OutageCause.VPN_BLOCKS_HOME_NETWORK -> NoWay.VPN_OVER_MOBILE_DATA
                cause == OutageCause.NETWORK_LOST && VpnHint.overMobileData(cause, way) -> NoWay.VPN_OVER_MOBILE_DATA
                cause == OutageCause.NETWORK_LOST -> NoWay.NO_WIFI
                else -> null
            }
            assertEquals(expected, VpnHint.noWay(cause, way, vpnAllowed = false), "$cause $way")
        }
        for (failure in ConnectionFailure.entries) for (way in WayKind.entries - WayKind.THROUGH_VPN_OVER_MOBILE_DATA) {
            val expected = when {
                way != WayKind.THROUGH_VPN -> failure
                failure == ConnectionFailure.NO_ANSWER -> ConnectionFailure.NO_ANSWER_THROUGH_VPN
                failure == ConnectionFailure.NO_WIFI -> ConnectionFailure.VPN_BLOCKS_HOME_NETWORK
                else -> failure
            }
            assertEquals(expected, VpnHint.failure(failure, way), "$failure $way")
            assertEquals(expected, VpnHint.failure(failure, way, vpnAllowed = false), "$failure $way")
        }
    }

    @Test
    fun `with the setting on no text says that the app never goes through a VPN app`() {
        val on = true
        // Nothing sent, and no usable way: no Wi-Fi, no VPN.
        for (way in listOf(WayKind.NONE, WayKind.BOUND, WayKind.HOTSPOT)) {
            assertEquals(NoWay.NO_WIFI_OR_VPN, VpnHint.noWay(OutageCause.NETWORK_LOST, way, on), "$way")
            assertEquals(NoWay.NO_WIFI_OR_VPN, VpnHint.noWay(OutageCause.VPN_BLOCKS_HOME_NETWORK, way, on), "$way")
        }
        // A connection that should have gone into the VPN went elsewhere, or the VPN went.
        assertEquals(NoWay.NOT_IN_VPN, VpnHint.noWay(OutageCause.NETWORK_LOST, WayKind.THROUGH_VPN_OVER_MOBILE_DATA, on))
        // On the way through a VPN over the Wi-Fi it is the Wi-Fi that went.
        assertEquals(NoWay.NO_WIFI_OR_VPN, VpnHint.noWay(OutageCause.NETWORK_LOST, WayKind.THROUGH_VPN, on))
        for (cause in OutageCause.entries - OutageCause.NETWORK_LOST - OutageCause.VPN_BLOCKS_HOME_NETWORK) {
            for (way in WayKind.entries) assertEquals(null, VpnHint.noWay(cause, way, on), "$cause $way")
        }
        // The connection test.
        assertEquals(ConnectionFailure.NO_WIFI_OR_VPN, VpnHint.failure(ConnectionFailure.NO_WIFI, WayKind.NONE, on))
        assertEquals(ConnectionFailure.NO_WIFI_OR_VPN, VpnHint.failure(ConnectionFailure.VPN_BLOCKS_HOME_NETWORK, WayKind.NONE, on))
        assertEquals(ConnectionFailure.NOT_IN_VPN, VpnHint.failure(ConnectionFailure.NO_WIFI, WayKind.THROUGH_VPN_OVER_MOBILE_DATA, on))
        assertEquals(ConnectionFailure.NO_WIFI_OR_VPN, VpnHint.failure(ConnectionFailure.NO_WIFI, WayKind.THROUGH_VPN, on))
        assertEquals(
            ConnectionFailure.NO_ANSWER_THROUGH_VPN_OVER_MOBILE_DATA,
            VpnHint.failure(ConnectionFailure.NO_ANSWER, WayKind.THROUGH_VPN_OVER_MOBILE_DATA, on),
        )
        assertEquals(ConnectionFailure.NO_ANSWER_THROUGH_VPN, VpnHint.failure(ConnectionFailure.NO_ANSWER, WayKind.THROUGH_VPN, on))
        val untouched = ConnectionFailure.entries - ConnectionFailure.NO_WIFI - ConnectionFailure.VPN_BLOCKS_HOME_NETWORK - ConnectionFailure.NO_ANSWER
        for (failure in untouched) for (way in WayKind.entries) assertEquals(failure, VpnHint.failure(failure, way, on), "$failure $way")
    }

    @Test
    fun `with the setting on a lost Wi-Fi under a VPN over the Wi-Fi is not told as not in the VPN`() {
        // Way 2 of main (a VPN that runs over the Wi-Fi), the Wi-Fi goes: no Wi-Fi and no usable VPN.
        assertEquals(NoWay.NO_WIFI_OR_VPN, VpnHint.noWay(OutageCause.NETWORK_LOST, WayKind.THROUGH_VPN, vpnAllowed = true))
        // Only the way through a VPN over mobile data gets the text "not in the VPN".
        for (way in WayKind.entries) {
            val notInVpn = VpnHint.noWay(OutageCause.NETWORK_LOST, way, vpnAllowed = true) == NoWay.NOT_IN_VPN
            assertEquals(way == WayKind.THROUGH_VPN_OVER_MOBILE_DATA, notInVpn, "$way")
            for (failure in ConnectionFailure.entries - ConnectionFailure.NOT_IN_VPN) {
                val told = VpnHint.failure(failure, way, vpnAllowed = true) == ConnectionFailure.NOT_IN_VPN
                assertEquals(way == WayKind.THROUGH_VPN_OVER_MOBILE_DATA && failure == ConnectionFailure.NO_WIFI, told, "$failure $way")
            }
        }
    }

    @Test
    fun `a name is looked up through the VPN only when the VPN names DNS servers`() {
        // Addresses need no lookup: always.
        for (address in listOf("192.0.2.10", "2001:db8::10", "[2001:db8::10]", "fe80::1%tun0", "::1", "::ffff:192.0.2.10")) {
            assertTrue(HomeNetworkRule.mayLookUpThroughVpn(address, vpnHasNameServers = false), address)
            assertTrue(HomeNetworkRule.mayLookUpThroughVpn(address, vpnHasNameServers = true), address)
        }
        // Names only with the VPN's own DNS servers, never through the resolver of mobile data.
        for (name in listOf("camera.example", "camera", "192.0.2.256", "192.0.2", "camera.example.", "1.2.3.4.example", "")) {
            assertFalse(HomeNetworkRule.mayLookUpThroughVpn(name, vpnHasNameServers = false), name)
            assertTrue(HomeNetworkRule.mayLookUpThroughVpn(name, vpnHasNameServers = true), name)
        }
        assertFalse(HomeNetworkRule.ipv6Literal("camera.example"))
        assertFalse(HomeNetworkRule.ipv6Literal("192.0.2.10"))
        assertTrue(HomeNetworkRule.ipv6Literal("2001:DB8::A"))
    }

    @Test
    fun `a name the VPN cannot look up is its own cause, neither a lost network nor a camera without answer`() {
        val error = java.io.IOException("Source error", VpnWithoutNameServerException())
        assertTrue(error.vpnWithoutNameServer())
        assertFalse(error.homeNetworkMissing())
        assertFalse(error.vpnBlocksHomeNetwork())
        assertFalse(error.cameraUnreachable())
        assertFalse(java.io.IOException("Source error", NoHomeNetworkException()).vpnWithoutNameServer())
        // Its text is its own, not one of the texts of no way at all.
        for (way in WayKind.entries) for (on in listOf(true, false)) {
            assertEquals(null, VpnHint.noWay(OutageCause.VPN_WITHOUT_NAME_SERVER, way, on))
            assertFalse(VpnHint.applies(OutageCause.VPN_WITHOUT_NAME_SERVER, way))
            assertFalse(VpnHint.appliesOverMobileData(OutageCause.VPN_WITHOUT_NAME_SERVER, way))
            assertEquals(
                ConnectionFailure.VPN_WITHOUT_NAME_SERVER,
                VpnHint.failure(ConnectionFailure.VPN_WITHOUT_NAME_SERVER, way, on),
            )
        }
    }

    @Test
    fun `a camera that does not answer on the fourth way gets its own hint, once`() {
        assertTrue(VpnHint.appliesOverMobileData(OutageCause.CONNECT_TIMEOUT, WayKind.THROUGH_VPN_OVER_MOBILE_DATA))
        assertFalse(VpnHint.appliesOverMobileData(OutageCause.CONNECT_TIMEOUT, WayKind.THROUGH_VPN_OVER_MOBILE_DATA, connectedThroughVpnBefore = true))
        for (way in WayKind.entries - WayKind.THROUGH_VPN_OVER_MOBILE_DATA) {
            assertFalse(VpnHint.appliesOverMobileData(OutageCause.CONNECT_TIMEOUT, way), "$way")
        }
        for (cause in OutageCause.entries - OutageCause.CONNECT_TIMEOUT) {
            assertFalse(VpnHint.appliesOverMobileData(cause, WayKind.THROUGH_VPN_OVER_MOBILE_DATA), "$cause")
        }
        // The hint of the way through a VPN over the Wi-Fi stays its own.
        assertFalse(VpnHint.applies(OutageCause.CONNECT_TIMEOUT, WayKind.THROUGH_VPN_OVER_MOBILE_DATA))
    }
}
