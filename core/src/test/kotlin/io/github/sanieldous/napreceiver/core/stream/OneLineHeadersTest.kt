package io.github.sanieldous.napreceiver.core.stream

import java.io.ByteArrayOutputStream
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** F1: Media3's Basic sign-in of a long `user:password` goes out on one line. */
class OneLineHeadersTest {

    /** As Android's `Base64.DEFAULT` encodes: a line break after every 76 characters and at the end. */
    private fun androidDefault(bytes: ByteArray): String =
        Base64.getEncoder().encodeToString(bytes).chunked(BASE64_LINE).joinToString("") { "$it\n" }

    /**
     * A request as Media3 1.11.1 serialises it: the header values trimmed (`RtspHeaders.Builder.add`),
     * the lines joined with CR LF, an empty line and the empty body.
     */
    private fun media3Request(userAndPassword: String): String {
        val value = "Basic " + androidDefault(userAndPassword.toByteArray(Charsets.UTF_8))
        return listOf(
            "DESCRIBE rtsp://192.0.2.10:554/live RTSP/1.0",
            "CSeq: 2",
            "User-Agent: ExoPlayerLib/1.11.1",
            "Authorization: ${value.trim()}",
            "Accept: application/sdp",
            "",
            "",
        ).joinToString("\r\n")
    }

    private fun sent(vararg writes: ByteArray): ByteArray {
        val wire = ByteArrayOutputStream()
        OneLineHeaders(wire).use { stream -> writes.forEach { stream.write(it) } }
        return wire.toByteArray()
    }

    private fun lines(head: String) = head.substringBefore("\r\n\r\n").split("\r\n")

    @Test
    fun `a sign-in of 58 bytes and more goes out on one line, as the Base64 of user and password`() {
        for (size in listOf(58, 77, 100, 114, 115, 300)) {
            val userAndPassword = "viewer:" + "p".repeat(size - "viewer:".length)
            val request = media3Request(userAndPassword)
            assertTrue('\n' in request.substringAfter("Authorization: ").substringBefore("\r\n"), "Media3's request of $size bytes is broken")
            val wire = sent(request.toByteArray(Charsets.US_ASCII)).toString(Charsets.US_ASCII)
            assertFalse(Regex("(?<!\r)\n").containsMatchIn(wire), "a lone LF is left at $size bytes")
            val authorization = lines(wire).single { it.startsWith("Authorization: ") }
            val value = authorization.removePrefix("Authorization: Basic ")
            // The strict decoder refuses any line break.
            assertEquals(userAndPassword, String(Base64.getDecoder().decode(value), Charsets.UTF_8))
            assertEquals(lines(request).size - 1, lines(wire).size - 1, "the other headers stay")
            assertTrue(wire.endsWith("Accept: application/sdp\r\n\r\n"))
        }
    }

    @Test
    fun `a request without a lone LF passes byte for byte`() {
        for (size in listOf(10, 57)) {
            val request = media3Request("viewer:" + "p".repeat(size - "viewer:".length)).toByteArray(Charsets.US_ASCII)
            assertContentEquals(request, sent(request))
        }
        val options = "OPTIONS rtsp://192.0.2.10/live RTSP/1.0\r\nCSeq: 1\r\n\r\n".toByteArray(Charsets.US_ASCII)
        assertContentEquals(options, sent(options))
    }

    @Test
    fun `the body of a message and what is no request are left alone`() {
        val withBody = "SET_PARAMETER rtsp://192.0.2.10/live RTSP/1.0\r\nCSeq: 3\r\nContent-Length: 9\r\n\r\na: b\nc: d\n"
            .toByteArray(Charsets.US_ASCII)
        assertContentEquals(withBody, sent(withBody))
        // An interleaved frame (RFC 2326, 10.12) with LF bytes in it.
        val frame = byteArrayOf('$'.code.toByte(), 1, 0, 6, 0x0A, 0x41, 0x0A, 0x0D, 0x0A, 0x0A)
        assertContentEquals(frame, sent(frame))
        // A head that is not whole in one call.
        val part = "DESCRIBE rtsp://192.0.2.10/live RTSP/1.0\r\nAuthorization: Basic abc\ndef".toByteArray(Charsets.US_ASCII)
        assertContentEquals(part, sent(part))
    }

    @Test
    fun `only the bytes of the call are written, from its offset`() {
        val request = media3Request("viewer:" + "p".repeat(80)).toByteArray(Charsets.US_ASCII)
        val padded = byteArrayOf(1, 2, 3) + request + byteArrayOf(4, 5)
        val wire = ByteArrayOutputStream()
        OneLineHeaders(wire).use { it.write(padded, 3, request.size) }
        assertContentEquals(sent(request), wire.toByteArray())
        assertEquals(request.size - 1, wire.size(), "one lone LF less")
    }

    private companion object {
        const val BASE64_LINE = 76
    }
}
