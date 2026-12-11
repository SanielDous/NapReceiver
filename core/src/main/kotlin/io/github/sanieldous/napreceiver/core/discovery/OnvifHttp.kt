package io.github.sanieldous.napreceiver.core.discovery

import java.io.ByteArrayOutputStream

/** What came back for one request: the HTTP status and the text after the head. */
public class HttpAnswer(public val status: Int, public val body: String)

/**
 * The little bit of HTTP that the ONVIF questions need (F37), by hand: one request, one answer,
 * no redirects, no stored cookies, nothing that follows what a device says.
 */
public object OnvifHttp {

    /** HTTP/1.0, so that a camera closes the connection after its answer. */
    public fun head(host: String, port: Int, path: String, contentLength: Int): String =
        "POST $path HTTP/1.0\r\n" +
            "Host: $host:$port\r\n" +
            "Content-Type: application/soap+xml; charset=utf-8\r\n" +
            "Content-Length: $contentLength\r\n" +
            "Connection: close\r\n\r\n"

    /**
     * Whether the answer is all there although the camera keeps the connection open: the closing
     * tag of the envelope is near the end. After it only the end of a chunked answer may follow.
     */
    public fun isComplete(received: ByteArray, length: Int = received.size): Boolean {
        val from = maxOf(0, length - TAIL_BYTES)
        return ENVELOPE_END.containsMatchIn(String(received, from, length - from, Charsets.ISO_8859_1))
    }

    /** Reads status and body, null if this is no HTTP answer. A body sent in chunks is put together. */
    public fun answerOf(received: ByteArray, length: Int = received.size): HttpAnswer? {
        val text = String(received, 0, length, Charsets.ISO_8859_1)
        val status = STATUS_LINE.find(text)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        val headEnd = text.indexOf("\r\n\r\n")
        if (headEnd < 0) return HttpAnswer(status, "")
        val chunked = CHUNKED.containsMatchIn(text.substring(0, headEnd))
        val bodyStart = headEnd + 4
        val body = if (chunked) joined(received, bodyStart, length) else received.copyOfRange(bodyStart, length)
        return HttpAnswer(status, String(body, Charsets.UTF_8))
    }

    /** Whether a body is an answer of a SOAP service at all, and not some web page. */
    public fun isSoap(body: String): Boolean = ENVELOPE_START.containsMatchIn(body)

    private fun joined(data: ByteArray, start: Int, end: Int): ByteArray {
        val out = ByteArrayOutputStream()
        var position = start
        while (position < end) {
            var lineEnd = position
            while (lineEnd < end - 1 && !(data[lineEnd] == CR && data[lineEnd + 1] == LF)) lineEnd++
            if (lineEnd >= end - 1) break
            val size = String(data, position, lineEnd - position, Charsets.ISO_8859_1)
                .substringBefore(';').trim().toIntOrNull(16) ?: break
            position = lineEnd + 2
            if (size <= 0) break
            val take = minOf(size, end - position)
            out.write(data, position, take)
            position += take + 2
        }
        return out.toByteArray()
    }

    private const val CR = '\r'.code.toByte()
    private const val LF = '\n'.code.toByte()
    private const val TAIL_BYTES = 128
    private val STATUS_LINE = Regex("^HTTP/1\\.[01] (\\d{3})")
    private val CHUNKED = Regex("(?im)^Transfer-Encoding:[^\\r\\n]*chunked")
    private val ENVELOPE_START = Regex("<(?:[A-Za-z0-9_.-]+:)?Envelope[\\s>]")
    private val ENVELOPE_END = Regex("</(?:[A-Za-z0-9_.-]+:)?Envelope>")
}
