package io.github.sanieldous.napreceiver.core.stream

import java.io.ByteArrayOutputStream
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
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

    /** Counts the calls that reach the stream below and keeps their bytes. */
    private class CountingStream : java.io.OutputStream() {
        val bytes = ByteArrayOutputStream()
        var calls = 0

        override fun write(b: Int) {
            calls++
            bytes.write(b)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            calls++
            bytes.write(b, off, len)
        }
    }

    private fun broken(): ByteArray = media3Request("viewer:" + "p".repeat(80)).toByteArray(Charsets.US_ASCII)

    @Test
    fun `bytes written one at a time pass as they are`() {
        val request = broken()
        val wire = ByteArrayOutputStream()
        OneLineHeaders(wire).use { stream -> request.forEach { stream.write(it.toInt()) } }
        assertContentEquals(request, wire.toByteArray())
    }

    @Test
    fun `the head is repaired and the body with its lone LFs stays`() {
        val body = "v=0\no=- 1 1 IN IP4 192.0.2.10\n\nm=audio 0 RTP/AVP 8\n"
        val head = media3Request("viewer:" + "p".repeat(80)).removeSuffix("\r\n\r\n")
        val request = "$head\r\nContent-Length: ${body.length}\r\n\r\n$body".toByteArray(Charsets.US_ASCII)
        val wire = sent(request).toString(Charsets.US_ASCII)
        assertFalse(Regex("(?<!\r)\n").containsMatchIn(wire.substringBefore("\r\n\r\n")), "the head has no lone LF")
        assertEquals(body, wire.substringAfter("\r\n\r\n"))
        assertEquals(request.size - 1, wire.length)
    }

    @Test
    fun `each call reaches the stream below as exactly one call`() {
        for (request in listOf(broken(), "OPTIONS rtsp://192.0.2.10/live RTSP/1.0\r\nCSeq: 1\r\n\r\n".toByteArray())) {
            val below = CountingStream()
            OneLineHeaders(below).write(request)
            assertEquals(1, below.calls)
        }
    }

    @Test
    fun `of two messages in one call only the first head is repaired`() {
        val first = broken()
        val both = first + broken()
        val wire = sent(both)
        assertContentEquals(sent(first) + first, wire)
    }

    @Test
    fun `bytes that are no RTSP message pass untouched`() {
        val probe = byteArrayOf(0x41, 0x0A, 0x01, 0x0D, 0x0A, 0x0D, 0x0A, 0x0A)
        assertContentEquals(probe, sent(probe))
        // A body written in a call of its own, beginning with a capital letter and holding an empty line.
        val bodyPart = "Some text\nmore\r\n\r\nrest\n".toByteArray(Charsets.US_ASCII)
        assertContentEquals(bodyPart, sent(bodyPart))
        // The tail of a head split over two calls, cut after its first lone LF.
        val tail = "BBBB\nCC==\r\nAccept: application/sdp\r\n\r\n".toByteArray(Charsets.US_ASCII)
        assertContentEquals(tail, sent(tail))
    }

    @Test
    fun `bytes without a lone LF pass whole wherever the calls cut them, also between CR and LF`() {
        val request = media3Request("viewer:secret").toByteArray(Charsets.US_ASCII)
        val stream = request + byteArrayOf('$'.code.toByte(), 1, 0, 3, 0x0D, 0x0A, 0x0A) + request
        for (cut in 0..stream.size) {
            assertContentEquals(stream, sent(stream.copyOfRange(0, cut), stream.copyOfRange(cut, stream.size)), "cut at $cut")
        }
    }

    @Test
    fun `a broken head cut over two calls loses nothing but line breaks of its value`() {
        val request = broken()
        val repaired = sent(request)
        for (cut in 0..request.size) {
            val wire = sent(request.copyOfRange(0, cut), request.copyOfRange(cut, request.size))
            assertTrue(wire.contentEquals(request) || wire.contentEquals(repaired), "cut at $cut")
        }
    }

    @Test
    fun `an error of the connection reaches the player at once, also from a repaired request`() {
        for (request in listOf(broken(), media3Request("viewer:secret").toByteArray(Charsets.US_ASCII))) {
            var calls = 0
            val lost = java.io.IOException("connection lost")
            val below = object : java.io.OutputStream() {
                override fun write(b: Int) = throw AssertionError("not byte by byte")
                override fun write(b: ByteArray, off: Int, len: Int) {
                    calls++
                    throw lost
                }
            }
            assertSame(lost, assertFailsWith<java.io.IOException> { OneLineHeaders(below).write(request) })
            assertEquals(1, calls, "tried once")
        }
    }

    @Test
    fun `an answer of the player keeps its form`() {
        val answer = "RTSP/1.0 405 Method Not Allowed\r\nCSeq: 7\r\nUser-Agent: ExoPlayerLib/1.11.1\r\n\r\n".toByteArray(Charsets.US_ASCII)
        assertContentEquals(answer, sent(answer))
    }

    private companion object {
        const val BASE64_LINE = 76
    }
}
