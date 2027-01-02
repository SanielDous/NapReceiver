package io.github.sanieldous.napreceiver.discovery

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import io.github.sanieldous.napreceiver.core.discovery.SearchRange
import io.github.sanieldous.napreceiver.core.stream.CameraNetwork
import io.github.sanieldous.napreceiver.core.stream.NoHomeNetworkException
import io.github.sanieldous.napreceiver.data.SettingsStore
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/**
 * F36, N4a: the networks the cameras are in, for the search and the questions to a camera. They
 * go the way [CameraRoutes] chooses: bound to the Wi-Fi or the network cable, or through a VPN
 * that runs over them, or from the phone's own hotspot, and never through mobile data, also when Android prefers another network
 * for the internet. Not through a VPN app over mobile data either, also where the settings allow
 * that for the stream: the search and the questions accept only the home network and the hotspot.
 */
class HomeNetwork(context: Context) {

    private val context = context.applicationContext
    private val routes = CameraRoutes(this.context) { SettingsStore(this.context).load().vpnOverMobileData }

    /**
     * The home network or the phone's own hotspot as the search sees it: the way into it, and the
     * addresses that count as its own, seen from the phone's IPv4 address there. [stillOpen] is
     * asked again after every connect, before anything is sent ([check]).
     */
    class Found(val route: CameraNetwork, val range: SearchRange, private val stillOpen: () -> Boolean = { true }) {

        /** A TCP socket that goes this way, not yet connected. */
        fun socket(): Socket = Socket().also { socket ->
            try {
                route.bind(socket)
            } catch (e: Throwable) {
                runCatching { socket.close() }
                throw e
            }
        }

        /**
         * N4a: call right after [socket] connected, before anything is sent: closes it and throws
         * if it did not go this way (through a VPN to its far side or to mobile data).
         */
        fun check(socket: Socket) {
            if (socket.inetAddress?.isLoopbackAddress != true) route.checkConnected(socket)
            if (!stillOpen()) {
                runCatching { socket.close() }
                throw NoHomeNetworkException()
            }
        }

        /** A UDP socket on the phone's address in this network that goes this way. */
        fun datagramSocket(): DatagramSocket = DatagramSocket(null).also { socket ->
            try {
                socket.bind(InetSocketAddress(InetAddress.getByName(range.ownAddress), 0))
                route.bind(socket)
            } catch (e: Throwable) {
                socket.close()
                throw e
            }
        }

        /** The IPv4 address of [host], looked up the same way. Null if it has none. */
        fun ipv4Of(host: String): Inet4Address? =
            runCatching { route.resolve(host) }.getOrNull()?.firstOrNull { it is Inet4Address } as? Inet4Address

        /** The first address of [host], looked up the same way. */
        fun addressOf(host: String): InetAddress = route.resolve(host).first()
    }

    /**
     * F36: where the search looks. [hotspot]: the phone's own hotspot is among [networks];
     * [hotspotBehindVpn]: it is left out because a VPN app refuses it, and the user is told.
     * [homeRefusal] and [hotspotRefusal]: why Android refused the binding to the Wi-Fi or cable and to
     * the hotspot, null where it did not; for the log alone.
     */
    class ForSearch(
        val networks: List<Found>,
        val hotspot: Boolean,
        val hotspotBehindVpn: Boolean,
        val homeRefusal: String?,
        val hotspotRefusal: String?,
    )

    /**
     * F37: the network a camera is asked in, null if there is none. [hotspotBehindVpn]: it is in the
     * phone's own hotspot, where a VPN app could take the questions.
     */
    class ForQuestions(val network: Found?, val hotspotBehindVpn: Boolean = false)

    fun localNetworkAllowed(): Boolean =
        Build.VERSION.SDK_INT < ANDROID_17 ||
            ContextCompat.checkSelfPermission(context, PERMISSION_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

    /**
     * F38: the networks a known camera is looked for in, those of [forSearch]. Empty if the phone is
     * in none, or a VPN blocks the way into them (N4a).
     */
    fun forFindingAgain(): List<Found> = routes.forFindingAgain().networks

    /** As [forFindingAgain], with a line in the log that says where it looks, without addresses. */
    fun forLookingAgain(): List<Found> = routes.forFindingAgain().also { routes.tellWhere("looking for the camera in", it) }.networks

    /** F36: every network the search looks in, the phone's own hotspot too. */
    fun forSearch(): ForSearch = routes.forSearch()

    /** F37: the network the camera at [host] is asked in, as the check chooses it. */
    fun forQuestionsTo(host: String): ForQuestions = routes.forQuestionsTo(host)

    /**
     * Where there is no network to search or ask in: whether the camera is reached through a VPN app over mobile data
     * right now, as the settings allow. The search and the questions to the camera do not go there,
     * and the texts say so instead of "no Wi-Fi".
     */
    fun onlyThroughVpn(): Boolean = runCatching { routes.onlyThroughVpnOverMobileData() }.getOrDefault(false)

    /** Whether the phone has a hotspot of its own, also one the search does not look in (F36). */
    fun hasHotspot(): Boolean = runCatching { routes.hasHotspot() }.getOrDefault(false)

    private companion object {
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
