package io.github.sanieldous.napreceiver.core.stream

import java.io.FilterOutputStream
import java.io.OutputStream

/**
 * F1, F4: what the player sends to the camera, with every header of an RTSP request on one line.
 *
 * Media3 1.11.1 encodes the Basic sign-in with Android's `Base64.DEFAULT`
 * (`RtspAuthenticationInfo.getBasicAuthorizationHeaderValue`), which puts a line break (LF) after
 * every 76 characters and at the end. The headers builder trims the one at the end; the others stay
 * inside the value. So a `user:password` of 58 bytes or more goes out as
 * `Authorization: Basic <76 characters>` LF `<the rest>` CR LF: a request that RTSP does not allow
 * (RFC 2326, 4: a line ends with CR LF, and a header goes on over a line only if the next one
 * begins with a space). A camera that reads it strictly answers 400 or reads only the first 76
 * characters, and a parent with a long password cannot connect.
 *
 * This takes every LF out of the head of a request that does not end a line (that is, has no CR
 * before it). Base64 knows no line break, so the value is then the Base64 of `user:password` as
 * RFC 7617 asks. Nothing else in a request holds a lone LF, so nothing else changes.
 *
 * Media3 writes each RTSP message whole with one call of `write` (`RtspMessageChannel.Sender`),
 * and nothing else to this stream: the player sends no RTP or RTCP over the connection. So each
 * call is looked at by itself: a request is a call that begins with the capital letter of a method
 * and holds the empty line that ends its head. Anything else passes as it is, byte for byte, and so
 * does a request without a lone LF.
 */
internal class OneLineHeaders(out: OutputStream) : FilterOutputStream(out) {

    override fun write(b: ByteArray, off: Int, len: Int) {
        val repaired = repaired(b, off, len)
        if (repaired == null) out.write(b, off, len) else out.write(repaired)
    }

    override fun write(b: Int) {
        out.write(b)
    }

    internal companion object {
        private const val CR = '\r'.code.toByte()
        private const val LF = '\n'.code.toByte()

        /** [len] bytes of [bytes] from [off] with the lone LFs of a request's head taken out; null if there are none. */
        fun repaired(bytes: ByteArray, off: Int, len: Int): ByteArray? {
            if (len <= 0 || bytes[off] !in 'A'.code.toByte()..'Z'.code.toByte()) return null
            val headEnd = headEnd(bytes, off, len)
            if (headEnd < 0) return null
            var lone = 0
            for (i in off + 1 until headEnd) if (bytes[i] == LF && bytes[i - 1] != CR) lone++
            if (lone == 0) return null
            val result = ByteArray(len - lone)
            var at = 0
            for (i in off until off + len) {
                if (i < headEnd && i > off && bytes[i] == LF && bytes[i - 1] != CR) continue
                result[at++] = bytes[i]
            }
            return result
        }

        /** Where the CR LF CR LF that ends the head begins, or -1. */
        private fun headEnd(bytes: ByteArray, off: Int, len: Int): Int {
            for (i in off until off + len - 3) {
                if (bytes[i] == CR && bytes[i + 1] == LF && bytes[i + 2] == CR && bytes[i + 3] == LF) return i
            }
            return -1
        }
    }
}
