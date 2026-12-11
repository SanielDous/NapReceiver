package io.github.sanieldous.napreceiver.discovery

import android.net.Network
import io.github.sanieldous.napreceiver.core.discovery.PortProbe
import io.github.sanieldous.napreceiver.core.discovery.RtspProbe
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.security.SecureRandom
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * F37, second half: a camera that does not answer ONVIF is asked for the usual stream paths of the
 * manufacturers (O6). Runs only when the user asks (F40), only against an address of the home
 * network, and sends a digest of the password, never the password itself.
 */
class TemplateProbe(private val homeNetwork: HomeNetwork) {

    private val random = SecureRandom()

    private enum class Outcome { FOUND, REFUSED, ABSENT }

    suspend fun streams(host: String, user: String, password: String): StreamsResult = withContext(Dispatchers.IO) {
        if (user.isEmpty()) return@withContext StreamsResult.SignInMissing
        if (!homeNetwork.localNetworkAllowed()) return@withContext StreamsResult.PermissionMissing
        val home = homeNetwork.find() ?: return@withContext StreamsResult.NoWifi
        val address = runCatching { home.network.getByName(host) }.getOrNull() as? Inet4Address
        val addressText = address?.hostAddress
        if (address == null || addressText == null ||
            !PortProbe.inOwnNetwork(home.addressText, home.prefixLength, addressText, wholeNetwork = true)
        ) {
            return@withContext StreamsResult.OutsideHomeNetwork
        }
        val deadline = System.nanoTime() + TOTAL_MS * 1_000_000L
        var refused = false
        for (port in PortProbe.PORTS) {
            // A server that says yes to a path nobody uses says yes to everything and tells nothing.
            val nonsense = ask(home.network, address, host, port, "/napreceiver-${hex(6)}", user, password, deadline) ?: continue
            if (nonsense == Outcome.FOUND) continue
            var refusedInRow = 0
            for (template in RtspProbe.TEMPLATES) {
                currentCoroutineContext().ensureActive()
                val main = ask(home.network, address, host, port, template.mainPath, user, password, deadline) ?: break
                if (main == Outcome.REFUSED) {
                    // Two refusals are enough: more wrong sign-ins could lock the account.
                    refused = true
                    if (++refusedInRow >= MAX_REFUSALS) break
                    continue
                }
                if (main != Outcome.FOUND) continue
                val streams = mutableListOf(FoundStream(template.maker, 0, 0, RtspProbe.url(host, port, template.mainPath)))
                if (ask(home.network, address, host, port, template.backgroundPath, user, password, deadline) == Outcome.FOUND) {
                    streams += FoundStream(template.maker, 0, 0, RtspProbe.url(host, port, template.backgroundPath))
                }
                return@withContext StreamsResult.Found(streams)
            }
        }
        if (refused) StreamsResult.SignInRefused else StreamsResult.NoAnswer
    }

    /** Null if no RTSP server answered on [port]. */
    private fun ask(
        network: Network,
        address: Inet4Address,
        host: String,
        port: Int,
        path: String,
        user: String,
        password: String,
        deadlineNanos: Long,
    ): Outcome? {
        val url = RtspProbe.url(host, port, path)
        val first = request(network, address, port, RtspProbe.describe(url, 1), deadlineNanos) ?: return null
        when (RtspProbe.statusOf(first) ?: return null) {
            OK -> return Outcome.FOUND
            UNAUTHORIZED -> Unit
            else -> return Outcome.ABSENT
        }
        val challenge = RtspProbe.challengeOf(first) ?: return Outcome.ABSENT
        val authorization = RtspProbe.authorization(user, password, challenge, "DESCRIBE", url, hex(8)) ?: return Outcome.ABSENT
        val second = request(network, address, port, RtspProbe.describe(url, 2, authorization), deadlineNanos) ?: return Outcome.ABSENT
        return when (RtspProbe.statusOf(second)) {
            OK -> Outcome.FOUND
            UNAUTHORIZED -> Outcome.REFUSED
            else -> Outcome.ABSENT
        }
    }

    /** One request on a connection of its own; the head of the answer, null if there was none. */
    private fun request(network: Network, address: Inet4Address, port: Int, text: String, deadlineNanos: Long): String? {
        if (System.nanoTime() >= deadlineNanos) return null
        return runCatching {
            network.socketFactory.createSocket().use { socket ->
                socket.connect(InetSocketAddress(address, port), CONNECT_MS)
                socket.soTimeout = READ_MS
                socket.getOutputStream().apply {
                    write(text.toByteArray(Charsets.UTF_8))
                    flush()
                }
                val input = socket.getInputStream()
                val head = StringBuilder()
                while (head.length < MAX_HEAD && System.nanoTime() < deadlineNanos && !head.endsWith("\r\n\r\n")) {
                    val byte = input.read()
                    if (byte < 0) break
                    head.append(byte.toChar())
                }
                head.toString().takeIf { it.isNotEmpty() }
            }
        }.getOrNull()
    }

    private fun hex(bytes: Int): String =
        ByteArray(bytes).also(random::nextBytes).joinToString("") { "%02x".format(it) }

    private companion object {
        const val TOTAL_MS = 10_000L
        const val CONNECT_MS = 800
        const val READ_MS = 2_000
        const val MAX_HEAD = 4_096
        const val MAX_REFUSALS = 2
        const val OK = 200
        const val UNAUTHORIZED = 401
    }
}
