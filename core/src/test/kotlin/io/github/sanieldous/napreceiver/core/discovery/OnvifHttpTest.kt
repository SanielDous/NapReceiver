package io.github.sanieldous.napreceiver.core.discovery

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OnvifHttpTest {

    private fun bytes(text: String) = text.toByteArray(Charsets.UTF_8)

    @Test
    fun `the request names host, length and nothing else of interest`() {
        val head = OnvifHttp.head("192.0.2.10", 2020, "/onvif/device_service", 321)
        assertTrue(head.startsWith("POST /onvif/device_service HTTP/1.0\r\n"))
        assertTrue("Host: 192.0.2.10:2020\r\n" in head)
        assertTrue("Content-Length: 321\r\n" in head)
        assertTrue(head.endsWith("\r\n\r\n"))
        assertFalse("User-Agent" in head)
        assertFalse("Cookie" in head)
    }

    @Test
    fun `a plain answer gives status and body`() {
        val answer = OnvifHttp.answerOf(bytes("HTTP/1.1 200 OK\r\nContent-Type: application/soap+xml\r\n\r\n<e:Envelope>Küche</e:Envelope>"))
        assertEquals(200, answer?.status)
        assertEquals("<e:Envelope>Küche</e:Envelope>", answer?.body)
    }

    @Test
    fun `an answer in chunks is put together, also across a value`() {
        val raw = "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n" +
            "1b\r\n<e:Envelope><Uri>rtsp://192\r\n" +
            "22;ext=1\r\n.0.2.10/stream1</Uri></e:Envelope>\r\n" +
            "0\r\n\r\n"
        val answer = OnvifHttp.answerOf(bytes(raw))
        assertEquals("<e:Envelope><Uri>rtsp://192.0.2.10/stream1</Uri></e:Envelope>", answer?.body)
        assertTrue(OnvifHttp.isComplete(bytes(raw)))
    }

    @Test
    fun `a chunked answer that breaks off gives what is there`() {
        val raw = "HTTP/1.1 200 OK\r\ntransfer-encoding: Chunked\r\n\r\n10\r\n<e:Envelope>"
        assertEquals("<e:Envelope>", OnvifHttp.answerOf(bytes(raw))?.body)
        assertEquals("", OnvifHttp.answerOf(bytes("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\nzz\r\nabc"))?.body)
    }

    @Test
    fun `a refusal keeps its status, and what is no HTTP gives nothing`() {
        assertEquals(401, OnvifHttp.answerOf(bytes("HTTP/1.0 401 Unauthorized\r\nWWW-Authenticate: Digest\r\n\r\n"))?.status)
        assertEquals("", OnvifHttp.answerOf(bytes("HTTP/1.1 500 Internal"))?.body)
        assertNull(OnvifHttp.answerOf(bytes("RTSP/1.0 200 OK\r\n\r\n")))
        assertNull(OnvifHttp.answerOf(bytes("")))
    }

    @Test
    fun `only part of the buffer is read when a length is given`() {
        val raw = bytes("HTTP/1.1 200 OK\r\n\r\nabcdef")
        assertEquals("abc", OnvifHttp.answerOf(raw, raw.size - 3)?.body)
    }

    @Test
    fun `the end of the envelope ends the answer`() {
        assertTrue(OnvifHttp.isComplete(bytes("HTTP/1.1 200 OK\r\n\r\n<s:Envelope><s:Body/></s:Envelope>\r\n")))
        assertTrue(OnvifHttp.isComplete(bytes("x</Envelope>")))
        assertFalse(OnvifHttp.isComplete(bytes("HTTP/1.1 200 OK\r\n\r\n<s:Envelope><s:Body>")))
        assertFalse(OnvifHttp.isComplete(bytes("")))
    }

    @Test
    fun `a web page is no answer of a SOAP service`() {
        assertTrue(OnvifHttp.isSoap("<?xml version=\"1.0\"?><SOAP-ENV:Envelope xmlns:x=\"y\"><SOAP-ENV:Body/></SOAP-ENV:Envelope>"))
        assertTrue(OnvifHttp.isSoap("<Envelope><Body><Fault/></Body></Envelope>"))
        assertFalse(OnvifHttp.isSoap("<html><body>404 Not Found</body></html>"))
        assertFalse(OnvifHttp.isSoap(""))
    }
}
