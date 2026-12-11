package io.github.sanieldous.napreceiver.discovery

import android.content.Context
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

/** What a look for a camera that may have moved found out. */
sealed interface Located {
    /** No question went out: the phone is in no home network, or may not use it. */
    data object NotAsked : Located

    /** The camera still answers at its old address. Whatever is wrong, it has not moved. */
    data object StillThere : Located

    /** Nothing answered with the id of the camera, or more than one address did. */
    data object NotFound : Located

    data class At(val host: String) : Located
}

/** F38: the questions the service asks to find a camera again. Tests put their own answers here. */
interface CameraLocating {
    fun locate(deviceId: String, oldHost: String, oldPort: Int): Located

    /** Asks the one device at [host] for its id. Null if it does not answer this question. */
    fun idAt(host: String): String?
}

/**
 * F38: finds a known camera again after its address has changed, by the id it gave in the search.
 * The questions are short, send no sign-in and wait for answers for a few seconds. They block the
 * calling thread and belong on a worker thread.
 */
class CameraLocator(context: Context, private val homeNetwork: HomeNetwork) : CameraLocating {

    private val context = context.applicationContext

    /**
     * First asks the old address whether an RTSP server still answers there; then the camera has
     * not moved, however the stream fails. Otherwise asks all devices of the home network and
     * returns the address the camera with [deviceId] answers from.
     */
    override fun locate(deviceId: String, oldHost: String, oldPort: Int): Located {
        if (!homeNetwork.localNetworkAllowed()) return Located.NotAsked
        val home = runBlocking { homeNetwork.find() } ?: return Located.NotAsked
        if (answersRtsp(home, oldHost, oldPort)) return Located.StillThere
        val host = RelocationPolicy.addressOf(deviceId, ask(home, target = null, waitMs = LOCATE_MS))
        return when (host) {
            null -> Located.NotFound
            oldHost -> Located.StillThere
            else -> Located.At(host)
        }
    }

    override fun idAt(host: String): String? {
        if (!homeNetwork.localNetworkAllowed()) return null
        val home = runBlocking { homeNetwork.find() } ?: return null
        return ask(home, target = host, waitMs = ID_MS).firstOrNull { it.host == host && it.deviceId.isNotEmpty() }?.deviceId
    }

    private fun answersRtsp(home: HomeNetwork.Found, host: String, port: Int): Boolean = runCatching {
        home.network.socketFactory.createSocket().use { socket ->
            socket.connect(InetSocketAddress(home.network.getByName(host), port), CONNECT_MS)
            socket.soTimeout = ANSWER_MS
            socket.getOutputStream().apply {
                write(PortProbe.optionsRequest(host, port).toByteArray(Charsets.US_ASCII))
                flush()
            }
            val input = socket.getInputStream()
            val deadline = System.nanoTime() + ANSWER_MS * 1_000_000L
            val line = StringBuilder()
            while (line.length < MAX_STATUS_LINE && System.nanoTime() < deadline) {
                val byte = input.read()
                if (byte < 0 || byte == '\n'.code) break
                line.append(byte.toChar())
            }
            PortProbe.isRtspAnswer(line.toString())
        }
    }.getOrDefault(false)

    /** One WS-Discovery question, to all devices or to [target], and the answers from the home network. */
    private fun ask(home: HomeNetwork.Found, target: String?, waitMs: Long): List<OnvifDevice> {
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
                var packets = 0
                val buffer = ByteArray(WsDiscovery.MAX_ANSWER_CHARS)
                while (!Thread.currentThread().isInterrupted) {
                    val elapsedMs = (System.nanoTime() - start) / 1_000_000
                    if (elapsedMs >= waitMs || packets >= MAX_PACKETS) break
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
                    packets++
                    val sender = packet.address?.hostAddress.orEmpty()
                    if (!PortProbe.inOwnNetwork(home.addressText, home.prefixLength, sender, wholeNetwork = true)) continue
                    val text = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                    WsDiscovery.parseAnswer(text, sender)?.let(answers::add)
                }
            }
        } catch (_: java.io.IOException) {
        } catch (_: SecurityException) {
        }
        return answers
    }

    private companion object {
        const val LOCATE_MS = 3_000L
        const val ID_MS = 2_000L
        const val RECEIVE_SLICE_MS = 250
        const val PROBE_REPEATS = 2
        const val PROBE_GAP_MS = 800L
        const val MAX_PACKETS = 200
        const val CONNECT_MS = 800
        const val ANSWER_MS = 1_000
        const val MAX_STATUS_LINE = 64
    }
}
