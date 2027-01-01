package io.github.sanieldous.napreceiver.discovery

import io.github.sanieldous.napreceiver.core.camera.StreamOffer
import io.github.sanieldous.napreceiver.core.discovery.HttpAnswer
import io.github.sanieldous.napreceiver.core.discovery.OnvifHttp
import io.github.sanieldous.napreceiver.core.discovery.OnvifMedia
import io.github.sanieldous.napreceiver.core.discovery.PickedAddress
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** One stream of a camera, ready to be used as an address. */
data class FoundStream(
    val name: String,
    val width: Int,
    val height: Int,
    /** RTSP address without user name and password. */
    val url: String,
    /** For a stream that does not tell its size: which of the two streams of a camera it is. */
    val kind: StreamKind? = null,
    /** Issue #132: the video encoding the camera announces for it, empty if unknown. */
    val videoEncoding: String = "",
    /** Issue #132: whether the camera announces sound for it; null if it was not asked. */
    val announcesAudio: Boolean? = null,
) {
    /** What the check orders and chooses by (issue #132): an announcement, not a proof. */
    fun offer(): StreamOffer = StreamOffer(
        url = url,
        name = name,
        width = width,
        height = height,
        large = kind?.let { it == StreamKind.LARGE },
        videoEncoding = videoEncoding,
        announcesAudio = announcesAudio,
    )
}

enum class StreamKind { LARGE, SMALL }

sealed interface StreamsResult {
    data class Found(val streams: List<FoundStream>) : StreamsResult

    /** The camera answered and refused user name or password. */
    data object SignInRefused : StreamsResult

    /** No ONVIF service answered or offered a stream, and none of the usual paths led to one. */
    data object NoAnswer : StreamsResult

    /** The address is neither in the home network nor in the phone's own hotspot; the sign-in is not sent anywhere else. */
    data object OutsideHomeNetwork : StreamsResult

    /** No user name is typed yet. */
    data object SignInMissing : StreamsResult

    data object NoWifi : StreamsResult

    /** No home network, and the camera is reached only through a VPN app, where the questions do not go (N4a). */
    data object ThroughVpn : StreamsResult

    /** The camera is in the phone's own hotspot, and a VPN app could take the sign-in into its tunnel. */
    data object HotspotBehindVpn : StreamsResult
    data object PermissionMissing : StreamsResult
}

/**
 * F37: asks a camera through ONVIF which streams it offers. Runs only when the user asks (F40).
 *
 * The sign-in is only sent to an address of the home network or the phone's own hotspot, and only
 * to a service that has answered as an ONVIF service before. Addresses a camera names in its answers only contribute
 * port and path, so no answer can send the sign-in somewhere else. The password itself is never
 * sent, only a digest of it (see [OnvifMedia.signIn]). That digest and the user name travel
 * without encryption, as they do when the stream is played.
 */
class OnvifClient(private val homeNetwork: HomeNetwork) {

    private val random = SecureRandom()

    /**
     * [announced] are the service addresses from the search, empty for a camera that only answered
     * on an RTSP port; then the usual ONVIF ports are tried.
     */
    suspend fun streams(host: String, announced: List<String>, user: String, password: String): StreamsResult =
        withContext(Dispatchers.IO) {
            if (user.isEmpty()) return@withContext StreamsResult.SignInMissing
            if (!homeNetwork.localNetworkAllowed()) return@withContext StreamsResult.PermissionMissing
            val asked = homeNetwork.forQuestionsTo(host)
            if (asked.hotspotBehindVpn) return@withContext StreamsResult.HotspotBehindVpn
            val home = asked.network
                ?: return@withContext noNetworkFor(homeNetwork)
            // F36: names are looked up in the home network too. The address found here is the one
            // every request goes to, so a name cannot point somewhere else a moment later.
            val address = home.ipv4Of(host)
            val addressText = address?.hostAddress
            if (address == null || addressText == null ||
                !home.range.holdsInWhole(addressText)
            ) {
                return@withContext StreamsResult.OutsideHomeNetwork
            }
            val deadline = System.nanoTime() + TOTAL_MS * 1_000_000L
            val candidates = (announced.mapNotNull(::endpointOf) + USUAL_PORTS.map { Endpoint(it, DEVICE_PATH) }).distinct()

            // Where is the ONVIF service? This question carries no sign-in. Only what answers it as
            // a SOAP service is asked further; a web page on the same port is not.
            var service: Endpoint? = null
            for (candidate in candidates.take(MAX_CANDIDATES)) {
                currentCoroutineContext().ensureActive()
                val answer = post(home, address, candidate, OnvifMedia.capabilities(), deadline) ?: continue
                if (!OnvifHttp.isSoap(answer.body)) continue
                service = OnvifMedia.mediaAddress(answer.body)?.let(::endpointOf) ?: candidate
                break
            }
            if (service == null) return@withContext StreamsResult.NoAnswer

            currentCoroutineContext().ensureActive()
            val listed = post(home, address, service, OnvifMedia.profiles(signIn(user, password)), deadline)
                ?: return@withContext StreamsResult.NoAnswer
            if (OnvifMedia.isSignInRefused(listed.status, listed.body)) return@withContext StreamsResult.SignInRefused
            val streams = OnvifMedia.profilesOf(listed.body).take(MAX_STREAMS).mapNotNull { profile ->
                currentCoroutineContext().ensureActive()
                val answer = post(home, address, service, OnvifMedia.streamUri(signIn(user, password), profile.token), deadline)
                val uri = answer?.body?.let(OnvifMedia::streamUriOf) ?: return@mapNotNull null
                // The camera says port and path; where it is, the user has said.
                val url = PickedAddress.streamAt(uri, host) ?: return@mapNotNull null
                FoundStream(
                    profile.name,
                    profile.width,
                    profile.height,
                    url,
                    videoEncoding = profile.videoEncoding,
                    announcesAudio = profile.announcesAudio,
                )
            }.distinctBy { it.url }
            if (streams.isEmpty()) StreamsResult.NoAnswer else StreamsResult.Found(streams)
        }

    private fun signIn(user: String, password: String): String {
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        return OnvifMedia.signIn(user, password, nonce, Instant.now().truncatedTo(ChronoUnit.SECONDS).toString())
    }

    private data class Endpoint(val port: Int, val path: String)

    /** Port and path of an `http://host:port/path` address. Plain HTTP and IPv4 or names only. */
    private fun endpointOf(address: String): Endpoint? {
        val match = HTTP_ADDRESS.find(address.trim()) ?: return null
        val port = match.groupValues[1].ifEmpty { DEFAULT_HTTP_PORT.toString() }.toIntOrNull() ?: return null
        val path = match.groupValues[2].ifEmpty { "/" }
        if (port !in 1..65535 || path.any { it <= ' ' }) return null
        return Endpoint(port, path)
    }

    /** One request through the network of the camera. Null if nothing that is HTTP came back. */
    private fun post(home: HomeNetwork.Found, address: Inet4Address, endpoint: Endpoint, body: String, deadlineNanos: Long): HttpAnswer? {
        if (System.nanoTime() >= deadlineNanos) return null
        return runCatching {
            home.socket().use { socket ->
                socket.connect(InetSocketAddress(address, endpoint.port), CONNECT_MS)
                home.check(socket)
                socket.soTimeout = READ_MS
                val content = body.toByteArray(Charsets.UTF_8)
                val head = OnvifHttp.head(address.hostAddress.orEmpty(), endpoint.port, endpoint.path, content.size)
                socket.getOutputStream().apply {
                    write(head.toByteArray(Charsets.US_ASCII))
                    write(content)
                    flush()
                }
                val input = socket.getInputStream()
                val received = ByteArray(OnvifMedia.MAX_ANSWER_CHARS)
                var length = 0
                while (length < received.size && System.nanoTime() < deadlineNanos) {
                    val count = try {
                        input.read(received, length, received.size - length)
                    } catch (_: SocketTimeoutException) {
                        // What has arrived so far still counts.
                        break
                    }
                    if (count < 0) break
                    length += count
                    if (OnvifHttp.isComplete(received, length)) break
                }
                OnvifHttp.answerOf(received, length)
            }
        }.getOrNull()
    }

    private companion object {
        const val TOTAL_MS = 12_000L
        const val CONNECT_MS = 1_500
        const val READ_MS = 3_000
        const val NONCE_BYTES = 16
        const val MAX_STREAMS = 6
        const val MAX_CANDIDATES = 6
        const val DEFAULT_HTTP_PORT = 80
        const val DEVICE_PATH = "/onvif/device_service"

        /** Where cameras usually offer ONVIF: the standard port, then Tapo, Reolink and others. */
        val USUAL_PORTS = listOf(80, 2020, 8000, 8080, 8899)
        val HTTP_ADDRESS = Regex("^http://[^/:?#\\[\\]@]+(?::(\\d{1,5}))?(/[^?#]*)?(?:[?#].*)?$", RegexOption.IGNORE_CASE)
    }
}

/**
 * F37: why a camera is asked nowhere: it is reached only through a VPN app, or the phone has a
 * hotspot and the camera is not in it, or the phone is in no network at all.
 */
internal fun noNetworkFor(homeNetwork: HomeNetwork): StreamsResult = when {
    homeNetwork.onlyThroughVpn() -> StreamsResult.ThroughVpn
    homeNetwork.hasHotspot() -> StreamsResult.OutsideHomeNetwork
    else -> StreamsResult.NoWifi
}
