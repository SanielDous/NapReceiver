package io.github.sanieldous.napreceiver.discovery

import android.net.Network
import io.github.sanieldous.napreceiver.core.discovery.OnvifMedia
import io.github.sanieldous.napreceiver.core.discovery.PickedAddress
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.SecureRandom
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One stream of a camera, ready to be used as an address. */
data class FoundStream(
    val name: String,
    val width: Int,
    val height: Int,
    /** RTSP address without user name and password. */
    val url: String,
)

sealed interface StreamsResult {
    data class Found(val streams: List<FoundStream>) : StreamsResult

    /** The camera answered and refused user name or password. */
    data object SignInRefused : StreamsResult

    /** No ONVIF service answered, or it offered no stream. */
    data object NoAnswer : StreamsResult

    data object NoWifi : StreamsResult
    data object PermissionMissing : StreamsResult
}

/**
 * F37: asks a camera through ONVIF which streams it offers. Runs only when the user asks (F40).
 *
 * Every request goes to the address of the camera the user picked, in the home network. Addresses
 * a camera names in its answers only contribute port and path, so no answer can send the sign-in
 * somewhere else. The password itself is never sent, only a digest of it (see [OnvifMedia.signIn]);
 * ONVIF in a home network is plain HTTP, like RTSP.
 */
class OnvifClient(private val homeNetwork: HomeNetwork) {

    private val random = SecureRandom()

    /**
     * [announced] are the service addresses from the search, empty for a camera that only answered
     * on an RTSP port; then the usual ONVIF ports are tried.
     */
    suspend fun streams(host: String, announced: List<String>, user: String, password: String): StreamsResult =
        withContext(Dispatchers.IO) {
            if (!homeNetwork.localNetworkAllowed()) return@withContext StreamsResult.PermissionMissing
            val home = homeNetwork.find() ?: return@withContext StreamsResult.NoWifi
            val deadline = System.nanoTime() + TOTAL_MS * 1_000_000L
            val candidates = (announced.mapNotNull(::endpointOf) + USUAL_PORTS.map { Endpoint(it, DEVICE_PATH) }).distinct()

            // Where is the media service? This question needs no sign-in on most cameras.
            var device: Endpoint? = null
            var media: Endpoint? = null
            for (candidate in candidates.take(MAX_CANDIDATES)) {
                val answer = post(home.network, host, candidate, OnvifMedia.capabilities(), deadline) ?: continue
                device = candidate
                media = OnvifMedia.mediaAddress(answer.body)?.let(::endpointOf)
                break
            }
            val service = media ?: device ?: return@withContext StreamsResult.NoAnswer

            val listed = post(home.network, host, service, OnvifMedia.profiles(signIn(user, password)), deadline)
                ?: return@withContext StreamsResult.NoAnswer
            if (OnvifMedia.isSignInRefused(listed.status, listed.body)) return@withContext StreamsResult.SignInRefused
            val streams = OnvifMedia.profilesOf(listed.body).take(MAX_STREAMS).mapNotNull { profile ->
                val answer = post(home.network, host, service, OnvifMedia.streamUri(signIn(user, password), profile.token), deadline)
                val uri = answer?.body?.let(OnvifMedia::streamUriOf) ?: return@mapNotNull null
                // The camera says port and path; where it is, the search has seen itself.
                val url = PickedAddress.moved(uri.replace(USER_PART, "//"), host, emptyList())
                FoundStream(profile.name, profile.width, profile.height, url)
            }.distinctBy { it.url }
            if (streams.isEmpty()) StreamsResult.NoAnswer else StreamsResult.Found(streams)
        }

    private fun signIn(user: String, password: String): String {
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        return OnvifMedia.signIn(user, password, nonce, Instant.now().truncatedTo(ChronoUnit.SECONDS).toString())
    }

    private data class Endpoint(val port: Int, val path: String)

    private class Answer(val status: Int, val body: String)

    /** Port and path of an `http://host:port/path` address. Plain HTTP only. */
    private fun endpointOf(address: String): Endpoint? {
        val match = HTTP_ADDRESS.find(address.trim()) ?: return null
        val port = match.groupValues[1].toIntOrNull() ?: DEFAULT_HTTP_PORT
        val path = match.groupValues[2].ifEmpty { "/" }
        if (port !in 1..65535 || path.any { it <= ' ' }) return null
        return Endpoint(port, path)
    }

    /** One HTTP request by hand, through the home network. Null if nothing usable came back. */
    private fun post(network: Network, host: String, endpoint: Endpoint, body: String, deadlineNanos: Long): Answer? = runCatching {
        if (System.nanoTime() >= deadlineNanos) return null
        network.socketFactory.createSocket().use { socket ->
            socket.connect(InetSocketAddress(InetAddress.getByName(host), endpoint.port), CONNECT_MS)
            socket.soTimeout = READ_MS
            val content = body.toByteArray(Charsets.UTF_8)
            // HTTP/1.0: the answer ends when the camera closes, without chunks to put together.
            val head = "POST ${endpoint.path} HTTP/1.0\r\n" +
                "Host: $host:${endpoint.port}\r\n" +
                "Content-Type: application/soap+xml; charset=utf-8\r\n" +
                "Content-Length: ${content.size}\r\n" +
                "Connection: close\r\n\r\n"
            socket.getOutputStream().apply {
                write(head.toByteArray(Charsets.US_ASCII))
                write(content)
                flush()
            }
            val input = socket.getInputStream()
            val received = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(BUFFER_BYTES)
            while (received.size() < OnvifMedia.MAX_ANSWER_CHARS && System.nanoTime() < deadlineNanos) {
                val count = input.read(buffer)
                if (count < 0) break
                received.write(buffer, 0, count)
                if (complete(received.toByteArray())) break
            }
            val text = received.toString(Charsets.UTF_8.name())
            val status = STATUS_LINE.find(text)?.groupValues?.get(1)?.toIntOrNull() ?: return null
            Answer(status, text.substringAfter("\r\n\r\n", ""))
        }
    }.getOrNull()

    /** Some cameras keep the connection open; the closing tag of the envelope ends the answer too. */
    private fun complete(received: ByteArray): Boolean {
        val tail = String(received, maxOf(0, received.size - TAIL_BYTES), minOf(received.size, TAIL_BYTES), Charsets.ISO_8859_1)
        return ENVELOPE_END.containsMatchIn(tail)
    }

    private companion object {
        const val TOTAL_MS = 12_000L
        const val CONNECT_MS = 1_500
        const val READ_MS = 3_000
        const val BUFFER_BYTES = 8_192
        const val TAIL_BYTES = 64
        const val NONCE_BYTES = 16
        const val MAX_STREAMS = 6
        const val MAX_CANDIDATES = 6
        const val DEFAULT_HTTP_PORT = 80
        const val DEVICE_PATH = "/onvif/device_service"

        /** Where cameras usually offer ONVIF: the standard port, then Tapo, Reolink and others. */
        val USUAL_PORTS = listOf(80, 2020, 8000, 8080, 8899)
        val HTTP_ADDRESS = Regex("^http://[^/:?#]+(?::(\\d{1,5}))?(/[^?#]*)?", RegexOption.IGNORE_CASE)
        val STATUS_LINE = Regex("^HTTP/1\\.[01] (\\d{3})")
        val ENVELOPE_END = Regex("</(?:[A-Za-z0-9_.-]+:)?Envelope>\\s*$")
        val USER_PART = Regex("//[^/@]*@")
    }
}
