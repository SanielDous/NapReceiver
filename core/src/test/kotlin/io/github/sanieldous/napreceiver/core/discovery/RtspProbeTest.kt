package io.github.sanieldous.napreceiver.core.discovery

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RtspProbeTest {

    @Test
    fun `the digest is the one of the standard and never holds the password`() {
        // The example of RFC 2069 with its corrected result.
        val challenge = DigestChallenge("testrealm@host.com", "dcd98b7102dd2f0e8b11d0f600bfb0c093", qopAuth = false, opaque = "5ccc069c403ebaf9f0171e9517f40e41")
        val value = assertNotNull(RtspProbe.authorization("Mufasa", "CircleOfLife", challenge, "GET", "/dir/index.html", "0a4f113b"))
        assertTrue("response=\"1949323746fe6a43ef61f9606e7febea\"" in value, value)
        assertTrue("opaque=\"5ccc069c403ebaf9f0171e9517f40e41\"" in value)
        assertFalse("CircleOfLife" in value)
        assertFalse("qop" in value)
    }

    @Test
    fun `a server that asks for it gets the digest with a client nonce`() {
        // The example of RFC 2617.
        val challenge = DigestChallenge("testrealm@host.com", "dcd98b7102dd2f0e8b11d0f600bfb0c093", qopAuth = true, opaque = null)
        val value = assertNotNull(RtspProbe.authorization("Mufasa", "Circle Of Life", challenge, "GET", "/dir/index.html", "0a4f113b"))
        assertTrue("response=\"6629fae49393a05397450978507c4ef1\"" in value, value)
        assertTrue("qop=auth, nc=00000001, cnonce=\"0a4f113b\"" in value)
    }

    @Test
    fun `a user name that would break the line is not sent`() {
        val challenge = DigestChallenge("r", "n", qopAuth = false, opaque = null)
        assertNull(RtspProbe.authorization("a\"b", "p", challenge, "DESCRIBE", "rtsp://192.0.2.10/stream1", "c"))
        assertNull(RtspProbe.authorization("a\r\nb", "p", challenge, "DESCRIBE", "rtsp://192.0.2.10/stream1", "c"))
    }

    @Test
    fun `the challenge is read from the answer`() {
        val head = "RTSP/1.0 401 Unauthorized\r\nCSeq: 1\r\nWWW-Authenticate: Digest realm=\"IP Camera\", nonce=\"abc123\"\r\n\r\n"
        assertEquals(401, RtspProbe.statusOf(head))
        assertEquals(DigestChallenge("IP Camera", "abc123", qopAuth = false, opaque = null), RtspProbe.challengeOf(head))
        val both = "RTSP/1.0 401 Unauthorized\r\nWWW-Authenticate: Basic realm=\"x\"\r\nwww-authenticate: Digest realm=\"x\", nonce=\"n\", qop=\"auth,auth-int\", algorithm=MD5\r\n\r\n"
        assertEquals(DigestChallenge("x", "n", qopAuth = true, opaque = null), RtspProbe.challengeOf(both))
    }

    @Test
    fun `a server that wants the password itself or an unknown digest is not answered`() {
        assertNull(RtspProbe.challengeOf("RTSP/1.0 401 Unauthorized\r\nWWW-Authenticate: Basic realm=\"x\"\r\n\r\n"))
        assertNull(RtspProbe.challengeOf("RTSP/1.0 401 Unauthorized\r\nWWW-Authenticate: Digest realm=\"x\", nonce=\"n\", algorithm=SHA-256\r\n\r\n"))
        assertNull(RtspProbe.challengeOf("RTSP/1.0 401 Unauthorized\r\nWWW-Authenticate: Digest realm=\"x\", nonce=\"n\", qop=\"auth-int\"\r\n\r\n"))
        assertNull(RtspProbe.challengeOf("RTSP/1.0 401 Unauthorized\r\nWWW-Authenticate: Digest realm=\"x\"\r\n\r\n"))
    }

    @Test
    fun `a second challenge in the same line and look-alike names change nothing`() {
        val head = "RTSP/1.0 401 Unauthorized\r\nWWW-Authenticate: Digest realm=\"a\", x-nonce=\"wrong\", nonce=\"n\", Basic realm=\"b\"\r\n\r\n"
        assertEquals(DigestChallenge("a", "n", qopAuth = false, opaque = null), RtspProbe.challengeOf(head))
    }

    @Test
    fun `an old nonce is told apart from a wrong password`() {
        assertTrue(RtspProbe.isStale("RTSP/1.0 401 Unauthorized\r\nWWW-Authenticate: Digest realm=\"a\", nonce=\"n2\", stale=true\r\n\r\n"))
        assertTrue(RtspProbe.isStale("RTSP/1.0 401 Unauthorized\r\nWWW-Authenticate: Digest realm=\"a\", nonce=\"n2\", stale=\"TRUE\"\r\n\r\n"))
        assertFalse(RtspProbe.isStale("RTSP/1.0 401 Unauthorized\r\nWWW-Authenticate: Digest realm=\"a\", nonce=\"n2\", stale=false\r\n\r\n"))
        assertFalse(RtspProbe.isStale("RTSP/1.0 401 Unauthorized\r\nWWW-Authenticate: Digest realm=\"stale=true\", nonce=\"n2\"\r\n\r\n"))
    }

    @Test
    fun `the length of the body is read and a host cannot end the line`() {
        assertEquals(312, RtspProbe.contentLengthOf("RTSP/1.0 200 OK\r\ncontent-length: 312\r\n\r\n"))
        assertEquals(0, RtspProbe.contentLengthOf("RTSP/1.0 404 Not Found\r\n\r\n"))
        assertFalse('\n' in RtspProbe.url("a\r\nb", 554, "/stream1"))
    }

    @Test
    fun `what is no RTSP answer has no status`() {
        assertEquals(200, RtspProbe.statusOf("RTSP/1.0 200 OK\r\nCSeq: 1\r\n\r\n"))
        assertEquals(404, RtspProbe.statusOf("RTSP/1.0 404 Not Found\r\n\r\n"))
        assertNull(RtspProbe.statusOf("HTTP/1.1 200 OK\r\n\r\n"))
        assertNull(RtspProbe.statusOf(""))
    }

    @Test
    fun `requests and addresses are written as cameras expect them`() {
        assertEquals("rtsp://192.0.2.10/stream1", RtspProbe.url("192.0.2.10", 554, "/stream1"))
        assertEquals("rtsp://192.0.2.10:8554/stream1", RtspProbe.url("192.0.2.10", 8554, "/stream1"))
        assertEquals(
            "DESCRIBE rtsp://192.0.2.10/stream1 RTSP/1.0\r\nCSeq: 2\r\nAccept: application/sdp\r\nAuthorization: Digest x\r\n\r\n",
            RtspProbe.describe("rtsp://192.0.2.10/stream1", 2, "Digest x"),
        )
        assertTrue(RtspProbe.TEMPLATES.all { it.mainPath.startsWith("/") && it.backgroundPath.startsWith("/") && it.mainPath != it.backgroundPath })
    }
}
