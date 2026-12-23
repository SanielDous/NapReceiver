package io.github.sanieldous.napreceiver

import android.net.Uri
import android.os.SystemClock
import android.util.Base64
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest

/**
 * The paths "format-..." of e2e/mediamtx.yml start their sender only when asked for, and the
 * first answer waits for it. [wake] asks the test camera for the description of an address with
 * an RTSP DESCRIBE of its own, with the credentials of the address (Digest, RFC 2617, or Basic),
 * until the camera answers 200. The path's sender then runs for the test
 * (`runOnDemandCloseAfter`), so that a slow start of ffmpeg does not eat into the grace period.
 */
object CameraWake {

    fun wake(address: String) {
        val uri = Uri.parse(address)
        val (user, password) = checkNotNull(uri.userInfo).split(':', limit = 2)
        val plain = address.replaceFirst("${uri.userInfo}@", "")
        val deadline = SystemClock.elapsedRealtime() + WAKE_MS
        var last = ""
        while (SystemClock.elapsedRealtime() < deadline) {
            last = runCatching { describe(uri, plain, user, password) }.getOrElse { it.toString() }
            if (" 200 " in last) return
            SystemClock.sleep(WAKE_RETRY_MS)
        }
        throw AssertionError("the test camera does not serve ${uri.path}: $last (see camera.log)")
    }

    /** The status line of the camera's answer to a DESCRIBE, after one challenge if it asks for one. */
    private fun describe(uri: Uri, plain: String, user: String, password: String): String =
        Socket().use { socket ->
            socket.connect(InetSocketAddress(uri.host, uri.port.takeIf { it > 0 } ?: RTSP_PORT), SOCKET_MS)
            socket.soTimeout = WAKE_MS.toInt()
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.US_ASCII))
            val writer = socket.getOutputStream()
            fun ask(cseq: Int, authorization: String?): List<String> {
                val request = "DESCRIBE $plain RTSP/1.0\r\nCSeq: $cseq\r\nAccept: application/sdp\r\n" +
                    (authorization?.let { "Authorization: $it\r\n" } ?: "") + "\r\n"
                writer.write(request.toByteArray(Charsets.US_ASCII))
                writer.flush()
                val head = generateSequence { reader.readLine() }.takeWhile { it.isNotEmpty() }.toList()
                val length = head.firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
                    ?.substringAfter(':')?.trim()?.toInt() ?: 0
                repeat(length) { reader.read() }
                return head
            }
            var head = ask(1, null)
            if (" 401 " in head.first()) {
                val challenge = head.firstOrNull { it.startsWith("WWW-Authenticate: Digest", ignoreCase = true) }
                head = if (challenge == null) {
                    val basic = Base64.encodeToString("$user:$password".toByteArray(), Base64.NO_WRAP)
                    ask(2, "Basic $basic")
                } else {
                    fun field(name: String) = checkNotNull(Regex("""$name="([^"]*)"""").find(challenge)).groupValues[1]
                    val realm = field("realm")
                    val nonce = field("nonce")
                    val response = md5("${md5("$user:$realm:$password")}:$nonce:${md5("DESCRIBE:$plain")}")
                    ask(2, "Digest username=\"$user\", realm=\"$realm\", nonce=\"$nonce\", uri=\"$plain\", response=\"$response\"")
                }
            }
            head.first()
        }

    private fun md5(text: String): String =
        MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private const val RTSP_PORT = 554
    private const val WAKE_MS = 20_000L
    private const val WAKE_RETRY_MS = 1_000L
    private const val SOCKET_MS = 5_000
}
