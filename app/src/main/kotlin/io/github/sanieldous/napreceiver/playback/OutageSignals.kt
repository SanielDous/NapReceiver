package io.github.sanieldous.napreceiver.playback

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import androidx.annotation.OptIn
import androidx.media3.common.util.Log
import androidx.media3.common.util.UnstableApi
import io.github.sanieldous.napreceiver.core.reconnect.GatewayAnswer
import io.github.sanieldous.napreceiver.core.reconnect.SdpOrigin
import io.github.sanieldous.napreceiver.core.reconnect.WifiLink
import io.github.sanieldous.napreceiver.core.stream.HomeNetworkRule
import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Issue #116: what the diagnostic log tells about an outage besides the watchdog: the Wi-Fi and
 * whether the router of the home network answers. Nothing that needs a new permission, and never
 * an address, a name, an SSID or a BSSID (N4): Android hides the last two without the location
 * permission, so whether the access point changed cannot be told and is not said.
 */
internal class OutageSignals(context: Context) {

    private val connectivity = context.applicationContext.getSystemService(ConnectivityManager::class.java)

    /**
     * Signal, band and link speed of [home], or of the default network if it is a Wi-Fi. Android
     * gives these without the location permission; their values follow the Wi-Fi as Android last
     * reported it.
     */
    fun wifi(home: Network?): WifiLink = runCatching {
        val network = home ?: connectivity.activeNetwork
        val info = network?.let { connectivity.getNetworkCapabilities(it) }
            ?.takeIf { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) }
            ?.transportInfo as? WifiInfo
        info?.let { WifiLink.of(it.rssi, it.linkSpeed, it.frequency) }
    }.getOrNull() ?: WifiLink(null, null, null)

    /**
     * Whether the router of [home] answers a TCP connect to its DNS port, bound to [home]. Taken or
     * refused are both an answer. Only a router on the link of [home] itself is asked: never
     * anything past it, so nothing goes to the internet (N4). Blocks for up to [GATEWAY_TIMEOUT_MS];
     * not on the main thread.
     */
    fun gateway(home: Network): GatewayAnswer {
        val gateway = runCatching { routerOf(home) }.getOrNull() ?: return GatewayAnswer.UNKNOWN
        val error = try {
            Socket().use { socket ->
                home.bindSocket(socket)
                socket.connect(InetSocketAddress(gateway, GATEWAY_PORT), GATEWAY_TIMEOUT_MS)
            }
            null
        } catch (e: IOException) {
            e
        } catch (e: SecurityException) {
            e
        }
        return GatewayAnswer.of(error)
    }

    /** The IPv4 router of [home]'s default route, if it lies on one of [home]'s own links. */
    private fun routerOf(home: Network): Inet4Address? {
        val links = connectivity.getLinkProperties(home) ?: return null
        val own = links.linkAddresses.mapNotNull { link -> (link.address as? Inet4Address)?.hostAddress?.let { it to link.prefixLength } }
        return links.routes.asSequence()
            .filter { it.isDefaultRoute }
            .mapNotNull { it.gateway as? Inet4Address }
            .firstOrNull { router ->
                val address = router.hostAddress ?: return@firstOrNull false
                own.any { (mine, prefix) -> HomeNetworkRule.onLink(mine, prefix, address) }
            }
    }

    private companion object {
        const val GATEWAY_PORT = 53
        const val GATEWAY_TIMEOUT_MS = 1_000
    }
}

/**
 * Issue #116: the origin of the camera's description of its stream (SDP `o=`), to guess after an
 * outage whether the camera started again. Media3 1.11.1 keeps the description to itself: neither
 * it nor the SSRC or first sequence number of RTP is public. What it does give is its log of the
 * RTSP exchange (`setDebugLoggingEnabled` of the RTSP media source, on for monitoring), so this
 * wraps the routing of Media3's log into the [DiagnosticLog] ([DiagnosticLog.captureMedia3]):
 * every line goes on exactly as there, and an answer that carries an origin is noted beside it.
 * Only the session id and version are kept, never the address in that line.
 */
internal object RtspOrigins {

    /** Called with each origin found, on the thread that logged it. */
    @Volatile
    var listener: ((SdpOrigin) -> Unit)? = null

    /**
     * Routes Media3's log into the [DiagnosticLog] as [DiagnosticLog.captureMedia3] does, and looks
     * for origins. Installed before every attempt: the connection test installs the plain routing
     * when it runs, and the next attempt takes it back.
     */
    @OptIn(UnstableApi::class)
    fun install() {
        Log.setLogger(
            object : Log.Logger {
                override fun d(tag: String, message: String, throwable: Throwable?) = forward(tag, message, throwable)
                override fun i(tag: String, message: String, throwable: Throwable?) = forward(tag, message, throwable)
                override fun w(tag: String, message: String, throwable: Throwable?) = forward(tag, message, throwable)
                override fun e(tag: String, message: String, throwable: Throwable?) = forward(tag, message, throwable)

                private fun forward(tag: String, message: String, throwable: Throwable?) {
                    DiagnosticLog.addMedia3(tag, message, throwable)
                    if (tag == TAG_RTSP && "o=" in message) SdpOrigin.find(message)?.let { origin -> listener?.invoke(origin) }
                }
            },
        )
    }

    private const val TAG_RTSP = "RtspClient"
}
