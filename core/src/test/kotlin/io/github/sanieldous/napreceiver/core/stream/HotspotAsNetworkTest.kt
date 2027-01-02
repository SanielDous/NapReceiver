package io.github.sanieldous.napreceiver.core.stream

import io.github.sanieldous.napreceiver.core.stream.HomeNetworks.Change
import io.github.sanieldous.napreceiver.core.stream.Transport.CELLULAR
import io.github.sanieldous.napreceiver.core.stream.Transport.ETHERNET
import io.github.sanieldous.napreceiver.core.stream.Transport.OTHER
import io.github.sanieldous.napreceiver.core.stream.Transport.VPN
import io.github.sanieldous.napreceiver.core.stream.Transport.WIFI
import java.net.SocketException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Issue #426: from Android 16 QPR2 on Android has a network for the phone's own hotspot, over Wi-Fi
 * and marked as one the phone serves itself. It is the hotspot (N4a), never a home network (F21).
 * The tests where the hotspot is no network, as before, are in [HomeNetworkRuleTest].
 */
class HotspotAsNetworkTest {

    /** A network as Android reports it, with its IPv4 address. */
    private class Net(val name: String, val transports: Set<Transport>, val local: Boolean, val address: String, val multicast: Boolean = true) {
        val own get() = HomeNetworkRule.ownHotspot(phoneNetwork)
        val home get() = HomeNetworkRule.reachesCamera(transports, local)
        val phoneNetwork get() = PhoneNetwork(name, transports, local, name, listOf(address to 24))
        val localInterface get() = LocalInterface(name, address, 24, multicast = multicast)
        val candidate get() = HomeCandidate(name, listOf(address to 24), isDefault = true)
    }

    private val wifi = Net("wlan0", setOf(WIFI), local = false, address = "192.168.1.20")
    private val hotspot = Net("wlan1", setOf(WIFI), local = true, address = "192.168.43.1")
    private val mobile = Net("rmnet0", setOf(CELLULAR), local = false, address = "192.168.43.77")

    private val cameraInHotspot = "192.168.43.10"
    private val cameraInWifi = "192.168.1.10"

    /** The way as the app asks for it: home networks, interfaces and the chosen network's links from [networks]. */
    private fun route(camera: String, vararg networks: Net, default: Set<Transport>? = setOf(CELLULAR), refused: Boolean = false): CameraRoute {
        val candidates = networks.filter { it.home }.map { it.candidate }
        val chosen = HomeNetworkRule.choose(candidates, camera)
        return HomeNetworkRule.route(
            homeNetwork = chosen != null,
            bindRefused = refused,
            defaultTransports = default,
            camera = camera,
            interfaces = HomeNetworkRule.hotspotInterfaces(networks.map { it.phoneNetwork }) + networks.map { it.localInterface },
            networkInterfaces = HomeNetworkRule.foreignInterfaces(networks.map { it.phoneNetwork }),
            homeLinks = candidates.firstOrNull { it.network == chosen }?.links.orEmpty(),
        )
    }

    @Test
    fun `a network the phone serves itself is never a home network`() {
        assertFalse(HomeNetworkRule.reachesCamera(setOf(WIFI), local = true))
        assertFalse(HomeNetworkRule.reachesCamera(setOf(ETHERNET), local = true))
        assertTrue(HomeNetworkRule.reachesCamera(setOf(WIFI), local = false))
    }

    @Test
    fun `the hotspot alone is the way to a camera in it`() {
        assertEquals(CameraRoute.Hotspot("192.168.43.1"), route(cameraInHotspot, mobile, hotspot))
        assertEquals(CameraRoute.Hotspot("192.168.43.1"), route(cameraInHotspot, hotspot, default = null))
        // A camera that is not in it has no way: the hotspot is no home network to bind to.
        assertEquals(CameraRoute.NoNetwork, route(cameraInWifi, mobile, hotspot))
        assertEquals(CameraRoute.NoNetwork, route("camera.example", mobile, hotspot))
    }

    @Test
    fun `beside a real Wi-Fi a camera in the hotspot is reached through the hotspot`() {
        assertEquals(CameraRoute.Hotspot("192.168.43.1"), route(cameraInHotspot, mobile, wifi, hotspot, default = setOf(WIFI)))
        assertEquals(CameraRoute.Hotspot("192.168.43.1"), route(cameraInHotspot, hotspot, wifi, default = setOf(WIFI)))
        // A Wi-Fi refusing the binding changes nothing for the hotspot.
        assertEquals(CameraRoute.Hotspot("192.168.43.1"), route(cameraInHotspot, wifi, hotspot, default = setOf(VPN, WIFI), refused = true))
    }

    /**
     * The owner's second log: in a Wi-Fi, the hotspot on, the camera in the hotspot. The first
     * attempt and every check knew only the Wi-Fi and were bound to it, 5 s without an answer; only
     * the callback then brought the hotspot's network.
     */
    @Test
    fun `with the Wi-Fi first and the hotspot second the first attempt goes to the hotspot`() {
        val atTheStart = HomeNetworks<Net>().apply { reset(listOf(wifi, hotspot).filter { it.home }) }
        assertEquals(listOf(wifi), atTheStart.all())
        assertEquals(CameraRoute.Hotspot("192.168.43.1"), route(cameraInHotspot, wifi, hotspot, mobile, default = setOf(WIFI)))
        // Bound to the hotspot's network, not to the Wi-Fi.
        assertEquals("wlan1", HomeNetworkRule.hotspotNetwork("192.168.43.1", listOf(wifi, hotspot, mobile).map { it.phoneNetwork }))
        // After the callback it is the same way, and the home networks are the same.
        for (network in listOf(wifi, hotspot)) {
            atTheStart.available(network)
            atTheStart.capabilities(network, network.home, network.own)
        }
        assertEquals(listOf(wifi), atTheStart.all())
    }

    @Test
    fun `beside a real Wi-Fi a camera in the Wi-Fi is reached through the Wi-Fi`() {
        assertEquals(CameraRoute.Home, route(cameraInWifi, mobile, wifi, hotspot, default = setOf(WIFI)))
        // In neither, behind a router of the Wi-Fi, and by name: the Wi-Fi as well.
        assertEquals(CameraRoute.Home, route("192.168.7.7", wifi, hotspot, default = setOf(WIFI)))
        assertEquals(CameraRoute.Home, route("camera.example", wifi, hotspot, default = setOf(WIFI)))
        // Both have the same addresses: the Wi-Fi, as where the hotspot is no network.
        val sameAddresses = Net("wlan0", setOf(WIFI), local = false, address = "192.168.43.20")
        assertEquals(CameraRoute.Home, route(cameraInHotspot, sameAddresses, hotspot, default = setOf(WIFI)))
    }

    @Test
    fun `only the hotspot's own network frees its interface for the hotspot rule`() {
        fun foreign(vararg networks: PhoneNetwork<String>) = HomeNetworkRule.foreignInterfaces(networks.toList())
        assertEquals(setOf("wlan0", "rmnet0"), foreign(wifi.phoneNetwork, mobile.phoneNetwork, hotspot.phoneNetwork))
        // Without a network for the hotspot, as before Android 16 QPR2: every network's interface.
        assertEquals(setOf("wlan0", "rmnet0"), foreign(wifi.phoneNetwork, mobile.phoneNetwork))
        // Marked as the phone's own, but not over Wi-Fi or a cable, or over mobile data or a VPN too.
        for (transports in listOf(setOf(OTHER), setOf(CELLULAR), setOf(WIFI, CELLULAR), setOf(WIFI, VPN), emptySet())) {
            assertEquals(setOf("x0"), foreign(PhoneNetwork("x", transports, local = true, "x0")), "$transports")
        }
        // Another network names the same interface: it stays out of the hotspot rule.
        assertEquals(setOf("wlan1"), foreign(hotspot.phoneNetwork, PhoneNetwork("x", setOf(CELLULAR), local = false, "wlan1")))
        assertEquals(emptySet(), foreign(PhoneNetwork("x", setOf(WIFI), local = false, null)))
        // Mobile data with a private address that would hold the camera is still no way.
        assertEquals(CameraRoute.NoNetwork, route(cameraInHotspot, mobile))
    }

    @Test
    fun `the hotspot is found from its network alone and sockets are bound to that network`() {
        // Whatever the interface's own flags say: Android names it the phone's own.
        val odd = Net("ap0", setOf(WIFI), local = true, address = "192.168.43.1", multicast = false)
        assertEquals(CameraRoute.Hotspot("192.168.43.1"), route(cameraInHotspot, mobile, odd))
        val all = listOf(mobile, wifi, hotspot).map { it.phoneNetwork }
        assertEquals("wlan1", HomeNetworkRule.hotspotNetwork("192.168.43.1", all))
        // Never a network that is not the hotspot's, and none where Android has none for it.
        assertEquals(null, HomeNetworkRule.hotspotNetwork("192.168.1.20", all))
        assertEquals(null, HomeNetworkRule.hotspotNetwork("192.168.43.77", all))
        assertEquals(null, HomeNetworkRule.hotspotNetwork("192.168.43.1", all.dropLast(1)))
        // The address must still be one a hotspot has: private, and a network of some size.
        val public = hotspot.phoneNetwork.copy(links = listOf("192.0.2.1" to 24))
        assertEquals(null, HomeNetworkRule.hotspotAddress("192.0.2.10", HomeNetworkRule.hotspotInterfaces(listOf(public)), emptySet()))
        assertEquals(emptyList(), HomeNetworkRule.hotspotInterfaces(listOf(wifi.phoneNetwork, mobile.phoneNetwork)))
    }

    @Test
    fun `a VPN that refuses the hotspot's network leaves the checked address, a network that went leaves no way`() {
        assertEquals(HotspotBinding.NETWORK, HomeNetworkRule.hotspotBinding(BindOutcome.ALLOWED))
        assertEquals(HotspotBinding.ADDRESS_CHECKED, HomeNetworkRule.hotspotBinding(BindOutcome.REFUSED))
        assertEquals(HotspotBinding.NONE, HomeNetworkRule.hotspotBinding(BindOutcome.GONE))
        // Android has no network for the hotspot: as before.
        assertEquals(HotspotBinding.ADDRESS, HomeNetworkRule.hotspotBinding(null))
    }

    @Test
    fun `the log says why a binding counts as refused, without the message of the error`() {
        val error = SocketException("Binding socket to network 192.0.2.10")
        assertEquals("EPERM, SocketException, the app's default network is a VPN", bindRefusal("EPERM", error, setOf(VPN, WIFI)))
        assertEquals("no errno, SocketException, the app's default network is no VPN", bindRefusal(null, error, setOf(CELLULAR)))
        assertEquals("EACCES, SocketException, the app has no default network", bindRefusal("EACCES", error, emptySet()))
        assertEquals("EPERM, SocketException, the kind of the app's default network is unknown", bindRefusal("EPERM", error, null))
    }

    @Test
    fun `the log says where a search looks, and why the Wi-Fi or the hotspot refused the binding`() {
        fun line(home: Boolean = false, homeRefusal: String? = null, hotspot: Boolean = false, behindVpn: Boolean = false, refusal: String? = null) =
            searchLine("camera search in", home, homeRefusal, hotspot, behindVpn, refusal)
        assertEquals("camera search in: no network", line())
        assertEquals("camera search in: the Wi-Fi or cable and the phone's own hotspot", line(home = true, hotspot = true))
        assertEquals(
            "looking for the camera in: no network; not in the phone's own hotspot, a VPN refuses it (EPERM)",
            searchLine("looking for the camera in", home = false, homeRefusal = null, hotspot = false, hotspotBehindVpn = true, hotspotRefusal = "EPERM"),
        )
        // Blocked, and searched all the same where the VPN runs over the Wi-Fi.
        assertEquals("camera search in: no network; binding to the Wi-Fi or cable refused (EPERM)", line(homeRefusal = "EPERM"))
        assertEquals("camera search in: the Wi-Fi or cable; binding to the Wi-Fi or cable refused (EPERM)", line(home = true, homeRefusal = "EPERM"))
        assertEquals("camera search in: no network; not in the phone's own hotspot, a VPN refuses it", line(behindVpn = true))
        assertEquals(
            "camera search in: no network; binding to the Wi-Fi or cable refused (EPERM); not in the phone's own hotspot, a VPN refuses it (EACCES)",
            line(homeRefusal = "EPERM", behindVpn = true, refusal = "EACCES"),
        )
    }

    @Test
    fun `where a VPN refuses the binding the hotspot's network is known, and the last loss is told`() {
        val all = listOf(wifi, hotspot).map { it.phoneNetwork }
        val way = route(cameraInHotspot, wifi, hotspot, default = setOf(VPN, WIFI), refused = true)
        assertEquals(CameraRoute.Hotspot("192.168.43.1"), way)
        assertEquals(hotspot.name, HomeNetworkRule.hotspotNetwork("192.168.43.1", all))
        assertEquals(HotspotBinding.ADDRESS_CHECKED, HomeNetworkRule.hotspotBinding(BindOutcome.REFUSED))
        // So the way carries the network, and the loss is the one of every way over it.
        networks.reset(listOf(wifi))
        came(wifi)
        came(hotspot)
        assertFalse(endsHotspotWay(hotspot, networks.lost(hotspot), networkOfWay = hotspot))
        assertTrue(endsHotspotWay(wifi, networks.lost(wifi), networkOfWay = hotspot))
    }

    private val networks = HomeNetworks<Net>()

    /** Android reports a network that came: available, and its capabilities right after. */
    private fun came(network: Net): Change {
        networks.available(network)
        return networks.capabilities(network, network.home, network.own)
    }

    /** F21: whether [network] going ends the stream that goes [overHotspot], which Android has no network for, or the home way. */
    private fun ends(network: Net, change: Change, overHotspot: Boolean): Boolean =
        networks.ends(network, change, if (overHotspot) HotspotWay(null) else null)

    /** F21: whether [change] of [network] ends the stream over the hotspot with [networkOfWay], null where Android has none for it. */
    private fun endsHotspotWay(network: Net, change: Change, networkOfWay: Net?): Boolean =
        networks.ends(network, change, HotspotWay(networkOfWay))

    @Test
    fun `the Wi-Fi going while the hotspot stays is the loss of the last home network`() {
        networks.reset(listOf(wifi))
        assertEquals(Change.Came, came(wifi))
        assertEquals(Change.HotspotCame, came(hotspot))
        assertEquals(listOf(wifi), networks.all())
        // The hotspot's capabilities change while the Wi-Fi is there, and after it went: nothing.
        assertEquals(Change.None, networks.capabilities(hotspot, hotspot.home, hotspot.own))
        val wifiWent = networks.lost(wifi)
        assertEquals(Change.Went(left = 0), wifiWent)
        assertTrue(ends(wifi, wifiWent, overHotspot = false))
        assertEquals(Change.None, networks.capabilities(hotspot, hotspot.home, hotspot.own))
        assertEquals(emptyList(), networks.all())
        // The next attempt has no way, so its cause is "no Wi-Fi".
        assertEquals(CameraRoute.NoNetwork, route(cameraInWifi, mobile, hotspot))
    }

    @Test
    fun `the hotspot switched on and off beside the Wi-Fi ends nothing`() {
        networks.reset(listOf(wifi))
        came(wifi)
        assertEquals(Change.HotspotCame, came(hotspot))
        val went = networks.lost(hotspot)
        assertFalse(ends(hotspot, went, overHotspot = false))
        assertFalse(endsHotspotWay(hotspot, went, networkOfWay = null))
        assertEquals(listOf(wifi), networks.all())
    }

    @Test
    fun `the hotspot going ends the stream bound to its network, at once and once`() {
        networks.reset()
        came(hotspot)
        val went = networks.lost(hotspot)
        assertTrue(endsHotspotWay(hotspot, went, networkOfWay = hotspot))
        // Android has no network for the hotspot of the way: the missing data show it, as before.
        assertFalse(endsHotspotWay(hotspot, went, networkOfWay = null))
        assertEquals(Change.None, networks.lost(hotspot))
        // The Wi-Fi beside it went before: the hotspot was the last one.
        came(wifi)
        came(hotspot)
        assertFalse(ends(wifi, networks.lost(wifi), overHotspot = true))
        assertTrue(endsHotspotWay(hotspot, networks.lost(hotspot), networkOfWay = hotspot))
    }

    /** A lost network is "no Wi-Fi" in every text of the outage, also in its alarm. */
    @Test
    fun `beside a Wi-Fi the missing data show that the hotspot went, never as no Wi-Fi`() {
        networks.reset(listOf(wifi))
        came(wifi)
        came(hotspot)
        val went = networks.lost(hotspot)
        assertEquals(Change.HotspotWent(left = 1), went)
        assertFalse(endsHotspotWay(hotspot, went, networkOfWay = hotspot))
    }

    @Test
    fun `of the hotspot and the Wi-Fi beside it the one that goes last is the loss, told once`() {
        // Airplane mode: the order is Android's.
        networks.reset(listOf(wifi))
        came(wifi)
        came(hotspot)
        assertFalse(endsHotspotWay(hotspot, networks.lost(hotspot), networkOfWay = hotspot))
        assertTrue(endsHotspotWay(wifi, networks.lost(wifi), networkOfWay = hotspot))
        came(wifi)
        came(hotspot)
        assertFalse(endsHotspotWay(wifi, networks.lost(wifi), networkOfWay = hotspot))
        assertTrue(endsHotspotWay(hotspot, networks.lost(hotspot), networkOfWay = hotspot))
    }

    @Test
    fun `the Wi-Fi going ends no stream over a hotspot that is there`() {
        // The old hotspot went, a new one is the way.
        val new = Net("wlan1", setOf(WIFI), local = true, address = "192.168.43.1")
        networks.reset(listOf(wifi))
        came(wifi)
        came(hotspot)
        networks.lost(hotspot)
        came(new)
        assertFalse(endsHotspotWay(wifi, networks.lost(wifi), networkOfWay = new))
        // Android never reported the hotspot the stream is bound to (Android 16 QPR2).
        networks.reset(listOf(wifi))
        came(wifi)
        assertFalse(endsHotspotWay(wifi, networks.lost(wifi), networkOfWay = hotspot))
        // Android has no network for the hotspot of the way: the missing data show it, whatever went before.
        networks.reset(listOf(wifi))
        came(hotspot)
        networks.lost(hotspot)
        assertFalse(endsHotspotWay(wifi, networks.lost(wifi), networkOfWay = null))
    }

    /**
     * Every order of up to four reports about two Wi-Fis, one there from the start, and two networks
     * of the hotspot, on every way: a loss is told exactly when the last network that could carry the stream goes, once.
     */
    @Test
    fun `in every order of reports the loss is told exactly when nothing is left to carry the stream`() {
        val all = listOf("wifi A", "wifi B", "hotspot A", "hotspot B")
        val there = setOf("wifi A")
        val kinds = listOf("home", "hotspot", "other", "lost")
        val reports = all.flatMap { network -> kinds.map { network to it } }
        // null: the home way. A way over hotspot A, one over a hotspot Android has no network for.
        val ways = listOf(null, HotspotWay("hotspot A"), HotspotWay<String>(null))
        var told = 0

        fun walk(before: List<Pair<String, String>>, depth: Int) {
            for (way in ways) {
                val networks = HomeNetworks<String>().apply { reset(there) }
                val kind = there.associateWith { "home" }.toMutableMap()
                val seen = mutableSetOf<String>()
                var carried = true
                for ((index, report) in before.withIndex()) {
                    val (network, now) = report
                    val change = if (now == "lost") {
                        networks.lost(network)
                    } else {
                        if (network !in kind) networks.available(network)
                        networks.capabilities(network, home = now == "home", hotspot = now == "hotspot")
                    }
                    if (now == "lost") kind.remove(network) else kind[network] = now
                    if (now == "hotspot") seen += network
                    val homes = kind.values.any { it == "home" }
                    val carries = when {
                        way == null -> homes
                        // No network for it, or never reported: nobody can say that it went.
                        way.network == null || way.network !in seen -> true
                        else -> homes || kind[way.network] == "hotspot"
                    }
                    if (index == before.lastIndex) {
                        assertEquals(carried && !carries, networks.ends(network, change, way), "way ${way?.let { "hotspot ${it.network}" }}, $before")
                        if (carried && !carries) told++
                    }
                    carried = carries
                }
            }
            if (depth > 0) reports.forEach { walk(before + it, depth - 1) }
        }
        walk(emptyList(), ORDER_LENGTH)
        assertTrue(told > 0)
    }

    @Test
    fun `the hotspot that lost its mark is gone as well, and its later loss ends nothing more`() {
        networks.reset()
        came(hotspot)
        assertTrue(endsHotspotWay(hotspot, networks.capabilities(hotspot, home = false, hotspot = false), networkOfWay = hotspot))
        assertEquals(Change.None, networks.lost(hotspot))
        // Should Android make a home network of it, it counts as one from then on.
        came(hotspot)
        assertEquals(Change.HotspotWent(left = 1), networks.capabilities(hotspot, home = true, hotspot = false))
        assertEquals(listOf(hotspot), networks.all())
        assertEquals(Change.Went(left = 0), networks.lost(hotspot))
    }

    @Test
    fun `a hotspot that went and came back is another network, and the old loss does not end the new way`() {
        val back = Net("wlan1", setOf(WIFI), local = true, address = "192.168.43.1")
        networks.reset()
        came(hotspot)
        // The new one is told before the old one goes, and the way is already bound to the new one.
        assertEquals(Change.HotspotCame, came(back))
        assertFalse(endsHotspotWay(hotspot, networks.lost(hotspot), networkOfWay = back))
        assertTrue(endsHotspotWay(back, networks.lost(back), networkOfWay = back))
        // And the next one is an arrival again, so that an attempt starts at once (F17).
        assertEquals(Change.HotspotCame, came(hotspot))
        // A new run knows nothing of the old one.
        networks.reset()
        assertEquals(Change.None, networks.lost(hotspot))
    }

    @Test
    fun `the hotspot going while it was the way is no loss of a home network`() {
        networks.reset()
        assertEquals(Change.HotspotCame, came(hotspot))
        // Later changes of its capabilities are no arrival.
        assertEquals(Change.None, networks.capabilities(hotspot, hotspot.home, hotspot.own))
        assertFalse(ends(hotspot, networks.lost(hotspot), overHotspot = true))
        // Back again it is told, so that an attempt starts at once (F17).
        assertEquals(Change.HotspotCame, came(hotspot))
        assertFalse(ends(hotspot, networks.lost(hotspot), overHotspot = true))
        // Without it there is no way, and nothing goes anywhere else.
        assertEquals(CameraRoute.NoNetwork, route(cameraInHotspot, mobile))
        // Beside a Wi-Fi as well, and the Wi-Fi going ends no stream over the hotspot.
        came(wifi)
        came(hotspot)
        assertFalse(ends(wifi, networks.lost(wifi), overHotspot = true))
        assertFalse(ends(hotspot, networks.lost(hotspot), overHotspot = true))
    }

    @Test
    fun `home networks count from their capabilities, the newest last`() {
        val cable = Net("eth0", setOf(ETHERNET), local = false, address = "192.168.2.20")
        networks.reset(listOf(wifi, cable))
        networks.available(wifi)
        assertEquals(listOf(wifi, cable), networks.all())
        assertEquals(Change.Came, networks.capabilities(wifi, home = true))
        assertEquals(listOf(cable, wifi), networks.all())
        // Later changes of its capabilities are no arrival and leave the order.
        assertEquals(Change.None, networks.capabilities(cable, home = true))
        assertEquals(listOf(cable, wifi), networks.all())
        // One that is no home network any more has gone, once.
        assertEquals(Change.Went(left = 1), networks.capabilities(wifi, home = false))
        assertEquals(Change.None, networks.lost(wifi))
        assertEquals(Change.Went(left = 0), networks.lost(cable))
        // Gone before its capabilities came: it never counted.
        networks.available(wifi)
        assertEquals(Change.None, networks.lost(wifi))
        assertEquals(Change.None, networks.capabilities(wifi, home = true))
        networks.reset()
        assertEquals(emptyList(), networks.all())
    }

    private companion object {
        const val ORDER_LENGTH = 4
    }
}
