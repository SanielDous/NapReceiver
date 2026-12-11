package io.github.sanieldous.napreceiver.discovery

import android.content.Context
import android.net.wifi.WifiManager
import io.github.sanieldous.napreceiver.core.discovery.OnvifDevice
import io.github.sanieldous.napreceiver.core.discovery.PortProbe
import io.github.sanieldous.napreceiver.core.discovery.RelocationPolicy
import io.github.sanieldous.napreceiver.core.discovery.WsDiscovery
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.UUID
import kotlinx.coroutines.runBlocking

/**
 * F38: finds a known camera again after its address has changed, by the id it gave in the search.
 * Both questions are short, send no sign-in and wait for answers for a few seconds. They block the
 * calling thread and belong on a worker thread.
 */
class CameraLocator(context: Context, private val homeNetwork: HomeNetwork) {

    private val context = context.applicationContext

    /**
     * Asks all devices of the home network and returns the address the camera with [deviceId]
     * answers from. Null if it does not answer, or if more than one address claims to be it.
     */
    fun locate(deviceId: String): String? {
        val answers = ask(target = null, waitMs = LOCATE_MS)
        return RelocationPolicy.addressOf(deviceId, answers)
    }

    /** Asks the one device at [host] for its id. Null if it does not answer this question. */
    fun idAt(host: String): String? =
        ask(target = host, waitMs = ID_MS).firstOrNull { it.host == host && it.deviceId.isNotEmpty() }?.deviceId

    /** One WS-Discovery question, to all devices or to [target], and the answers from the home network. */
    private fun ask(target: String?, waitMs: Long): List<OnvifDevice> {
        if (!homeNetwork.localNetworkAllowed()) return emptyList()
        val home = runBlocking { homeNetwork.find() } ?: return emptyList()
        val multicast = if (target == null) {
            context.getSystemService(WifiManager::class.java)?.createMulticastLock("camera-locator")
                ?.apply { setReferenceCounted(false) }
        } else {
            null
        }
        runCatching { multicast?.acquire() }
        val answers = mutableListOf<OnvifDevice>()
        try {
            DatagramSocket(null).use { socket ->
                socket.bind(InetSocketAddress(home.address, 0))
                home.network.bindSocket(socket)
                socket.soTimeout = RECEIVE_SLICE_MS
                val to = InetSocketAddress(
                    if (target == null) InetAddress.getByName(WsDiscovery.MULTICAST_ADDRESS) else home.network.getByName(target),
                    WsDiscovery.PORT,
                )
                val probe = WsDiscovery.probe(UUID.randomUUID().toString()).toByteArray(Charsets.UTF_8)
                val start = System.nanoTime()
                var sent = 0
                val buffer = ByteArray(WsDiscovery.MAX_ANSWER_CHARS)
                while (true) {
                    val elapsedMs = (System.nanoTime() - start) / 1_000_000
                    if (elapsedMs >= waitMs || answers.size >= MAX_ANSWERS) break
                    // UDP may lose the question: it goes out twice.
                    if (sent < PROBE_REPEATS && elapsedMs >= sent * PROBE_GAP_MS) {
                        runCatching { socket.send(DatagramPacket(probe, probe.size, to)) }
                        sent++
                    }
                    val packet = DatagramPacket(buffer, buffer.size)
                    try {
                        socket.receive(packet)
                    } catch (_: SocketTimeoutException) {
                        continue
                    }
                    val sender = packet.address?.hostAddress.orEmpty()
                    if (!PortProbe.inOwnNetwork(home.addressText, home.prefixLength, sender, wholeNetwork = true)) continue
                    val text = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                    WsDiscovery.parseAnswer(text, sender)?.let(answers::add)
                }
            }
        } catch (_: java.io.IOException) {
        } catch (_: SecurityException) {
        } finally {
            runCatching { multicast?.release() }
        }
        return answers
    }

    private companion object {
        const val LOCATE_MS = 3_000L
        const val ID_MS = 2_000L
        const val RECEIVE_SLICE_MS = 250
        const val PROBE_REPEATS = 2
        const val PROBE_GAP_MS = 800L
        const val MAX_ANSWERS = 100
    }
}
