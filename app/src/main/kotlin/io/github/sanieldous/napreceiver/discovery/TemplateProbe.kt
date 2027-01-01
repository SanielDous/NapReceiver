package io.github.sanieldous.napreceiver.discovery

import io.github.sanieldous.napreceiver.core.discovery.RtspProbe
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.SecureRandom
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext

/**
 * F37, second half: a camera that does not answer ONVIF is asked for the usual stream paths of the
 * manufacturers (O6), on the RTSP port of the address the user typed. Runs only when the user asks
 * (F40), only against an address of the home network or the phone's own hotspot, and sends a digest
 * of the password, never the password itself.
 *
 * A wrong sign-in can lock the account of a camera, also for the monitoring itself. So the first
 * sign-in that is refused, or stays without an answer, ends the whole question.
 */
class TemplateProbe(private val homeNetwork: HomeNetwork) {

    private val random = SecureRandom()

    private enum class Outcome { FOUND, REFUSED, ABSENT, NO_SERVER }

    suspend fun streams(host: String, port: Int, user: String, password: String): StreamsResult = withContext(Dispatchers.IO) {
        // An empty password would be a wrong sign-in at nearly every camera.
        if (user.isEmpty() || password.isEmpty()) return@withContext StreamsResult.SignInMissing
        if (!homeNetwork.localNetworkAllowed()) return@withContext StreamsResult.PermissionMissing
        val asked = homeNetwork.forQuestionsTo(host)
        if (asked.hotspotBehindVpn) return@withContext StreamsResult.HotspotBehindVpn
        val home = asked.network
            ?: return@withContext if (homeNetwork.onlyThroughVpn()) StreamsResult.ThroughVpn else StreamsResult.NoWifi
        val address = home.ipv4Of(host)
        val addressText = address?.hostAddress
        if (address == null || addressText == null ||
            !home.range.holdsInWhole(addressText)
        ) {
            return@withContext StreamsResult.OutsideHomeNetwork
        }
        val job = currentCoroutineContext()[Job]
        val session = Session(home, address, host, port, user, password, System.nanoTime() + TOTAL_MS * 1_000_000L) {
            job?.isActive != false
        }
        session.use {
            for (template in RtspProbe.TEMPLATES) {
                when (session.ask(template.mainPath)) {
                    Outcome.REFUSED -> return@withContext StreamsResult.SignInRefused
                    Outcome.NO_SERVER -> return@withContext StreamsResult.NoAnswer
                    Outcome.ABSENT -> continue
                    Outcome.FOUND -> Unit
                }
                // A server that says yes to a path nobody uses says yes to everything and tells nothing.
                if (session.ask("/napreceiver-${hex(6)}") == Outcome.FOUND) return@withContext StreamsResult.NoAnswer
                val streams = mutableListOf(FoundStream(template.maker, 0, 0, RtspProbe.url(host, port, template.mainPath), StreamKind.LARGE))
                if (session.ask(template.backgroundPath) == Outcome.FOUND) {
                    streams += FoundStream(template.maker, 0, 0, RtspProbe.url(host, port, template.backgroundPath), StreamKind.SMALL)
                }
                return@withContext StreamsResult.Found(streams)
            }
        }
        StreamsResult.NoAnswer
    }

    private sealed interface Answer {
        data class Head(val text: String) : Answer
        data object Closed : Answer
        data object TimedOut : Answer
    }

    /** The questions go over one connection, as players do it: many servers tie the sign-in to it. */
    private inner class Session(
        private val home: HomeNetwork.Found,
        private val address: Inet4Address,
        private val host: String,
        private val port: Int,
        private val user: String,
        private val password: String,
        private val deadlineNanos: Long,
        private val wanted: () -> Boolean,
    ) : AutoCloseable {
        private var socket: Socket? = null
        private var cseq = 0

        fun ask(path: String): Outcome {
            // A server may close the connection after every answer; then the question is asked once more.
            repeat(2) {
                return askOnce(path) ?: return@repeat
            }
            return Outcome.ABSENT
        }

        /** Null if the server closed the connection in the middle. */
        private fun askOnce(path: String): Outcome? {
            val url = RtspProbe.url(host, port, path)
            var first = exchange(url, null, READ_MS)
            if (first == Answer.Closed) first = exchange(url, null, READ_MS)
            val head = (first as? Answer.Head)?.text ?: return Outcome.NO_SERVER
            when (RtspProbe.statusOf(head) ?: return Outcome.NO_SERVER) {
                OK -> return Outcome.FOUND
                UNAUTHORIZED -> Unit
                else -> return Outcome.ABSENT
            }
            var challenge = RtspProbe.challengeOf(head) ?: return Outcome.ABSENT
            repeat(2) {
                val authorization = RtspProbe.authorization(user, password, challenge, "DESCRIBE", url, hex(8)) ?: return Outcome.ABSENT
                val answer = when (val second = exchange(url, authorization, SIGN_IN_READ_MS)) {
                    is Answer.Head -> second.text
                    Answer.Closed -> return null
                    // Servers delay the answer to a wrong sign-in. No answer is no reason to try more.
                    Answer.TimedOut -> return Outcome.REFUSED
                }
                when (RtspProbe.statusOf(answer)) {
                    OK -> return Outcome.FOUND
                    UNAUTHORIZED -> Unit
                    else -> return Outcome.ABSENT
                }
                // "Stale" means: the password was right, only the nonce is too old. Once more with the new one.
                if (!RtspProbe.isStale(answer)) return Outcome.REFUSED
                challenge = RtspProbe.challengeOf(answer) ?: return Outcome.REFUSED
            }
            return Outcome.REFUSED
        }

        private fun exchange(url: String, authorization: String?, readMs: Int): Answer {
            if (!wanted() || System.nanoTime() >= deadlineNanos) return Answer.TimedOut
            return try {
                val open = socket ?: home.socket().also {
                    it.connect(InetSocketAddress(address, port), CONNECT_MS)
                    home.check(it)
                    socket = it
                }
                open.soTimeout = readMs
                open.getOutputStream().apply {
                    write(RtspProbe.describe(url, ++cseq, authorization).toByteArray(Charsets.UTF_8))
                    flush()
                }
                val input = open.getInputStream()
                val bytes = ByteArrayOutputStream()
                var newlines = 0
                while (bytes.size() < MAX_HEAD && newlines < 2) {
                    val byte = input.read()
                    if (byte < 0) break
                    bytes.write(byte)
                    if (byte == '\n'.code) newlines++ else if (byte != '\r'.code) newlines = 0
                }
                if (newlines < 2) {
                    close()
                    return Answer.Closed
                }
                val head = bytes.toString(Charsets.UTF_8)
                // The description of the stream follows the head; it is not needed.
                var left = RtspProbe.contentLengthOf(head).coerceAtMost(MAX_BODY)
                while (left > 0) {
                    val skipped = input.skip(left.toLong())
                    if (skipped <= 0) {
                        if (input.read() < 0) break
                        left--
                    } else {
                        left -= skipped.toInt()
                    }
                }
                Answer.Head(head)
            } catch (_: SocketTimeoutException) {
                close()
                Answer.TimedOut
            } catch (_: Exception) {
                close()
                Answer.Closed
            }
        }

        override fun close() {
            runCatching { socket?.close() }
            socket = null
        }
    }

    private fun hex(bytes: Int): String =
        ByteArray(bytes).also(random::nextBytes).joinToString("") { "%02x".format(it) }

    private companion object {
        const val TOTAL_MS = 10_000L
        const val CONNECT_MS = 800
        const val READ_MS = 2_000
        const val SIGN_IN_READ_MS = 4_000
        const val MAX_HEAD = 4_096
        const val MAX_BODY = 65_536
        const val OK = 200
        const val UNAUTHORIZED = 401
    }
}
