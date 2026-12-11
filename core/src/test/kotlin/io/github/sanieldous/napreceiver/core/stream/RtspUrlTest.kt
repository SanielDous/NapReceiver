package io.github.sanieldous.napreceiver.core.stream

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RtspUrlTest {

    @Test
    fun `credentials are inserted before the host`() {
        assertEquals(
            "rtsp://user:secret@192.0.2.10:554/stream1",
            RtspUrl.withCredentials(" rtsp://192.0.2.10:554/stream1 ", "user", "secret"),
        )
        assertEquals("rtsp://user:secret@camera.local", RtspUrl.withCredentials("rtsp://camera.local", "user", "secret"))
    }

    @Test
    fun `special characters are percent-encoded`() {
        assertEquals(
            "rtsp://a%40b:p%3A%2F%40%20%C3%A4%25@192.0.2.10/s?x=1",
            RtspUrl.withCredentials("rtsp://192.0.2.10/s?x=1", "a@b", "p:/@ ä%"),
        )
    }

    @Test
    fun `existing credentials are replaced`() {
        assertEquals(
            "rtsp://new:pw@192.0.2.10:554/stream1",
            RtspUrl.withCredentials("rtsp://old:x@y@192.0.2.10:554/stream1", "new", "pw"),
        )
    }

    @Test
    fun `without user or scheme the address stays as it is`() {
        assertEquals("rtsp://192.0.2.10/s", RtspUrl.withCredentials("rtsp://192.0.2.10/s", "", "pw"))
        assertEquals("192.0.2.10/s", RtspUrl.withCredentials("192.0.2.10/s", "user", "pw"))
    }

    @Test
    fun `F4 redaction removes credentials and nothing else`() {
        assertEquals("rtsp://192.0.2.10:554/stream1", RtspUrl.redacted("rtsp://user:se@cret@192.0.2.10:554/stream1"))
        assertEquals("nonsense", RtspUrl.redacted("nonsense"))
    }

    @Test
    fun `an at sign behind the host makes the address unusable and is cut away in redaction`() {
        // A password with a `/`, `?` or `#` typed into the address: the host would be `admin:pa`.
        for (typed in listOf("pa/ss", "pa?ss", "pa#ss", "p/a@ss")) {
            val url = "rtsp://admin:$typed@192.0.2.5/stream1"
            assertFalse(RtspUrl.isRtsp(url), url)
            assertEquals(null, RtspUrl.credentialsIn(url), url)
            assertEquals("rtsp://192.0.2.5/stream1", RtspUrl.redacted(url), url)
            assertEquals(url, RtspUrl.withoutCredentials(url), url)
        }
        // Also a path with an `@`: rare in camera addresses, and refusing it costs less than guessing.
        assertFalse(RtspUrl.isRtsp("rtsp://192.0.2.10/a@b"))
        assertEquals("rtsp://b", RtspUrl.redacted("rtsp://192.0.2.10/a@b"))
        assertEquals("rtsp://192.0.2.10/a@b", RtspUrl.withoutCredentials("rtsp://192.0.2.10/a@b"))
        assertTrue(RtspUrl.isRtsp("rtsp://192.0.2.10/a%40b"))
        assertEquals("rtsp://u:p@192.0.2.10/a%40b", RtspUrl.withCredentials("rtsp://192.0.2.10/a%40b", "u", "p"))
    }

    @Test
    fun `a password with an at sign in it is read up to the last one`() {
        val url = "rtsp://admin:p@ss@192.0.2.5/stream1"
        assertTrue(RtspUrl.isRtsp(url))
        assertEquals("admin" to "p@ss", RtspUrl.credentialsIn(url))
        assertEquals("rtsp://192.0.2.5/stream1", RtspUrl.redacted(url))
        assertEquals("rtsp://192.0.2.5/stream1", RtspUrl.withoutCredentials(url))
        assertEquals("rtsp://admin:p%40ss@192.0.2.5/stream1", RtspUrl.withCredentials(RtspUrl.redacted(url), "admin", "p@ss"))
    }

    @Test
    fun `only rtsp addresses with a host are accepted`() {
        assertTrue(RtspUrl.isRtsp("rtsp://192.0.2.10:554/stream1"))
        assertTrue(RtspUrl.isRtsp("RTSPS://camera.local"))
        assertFalse(RtspUrl.isRtsp("http://192.0.2.10/"))
        assertFalse(RtspUrl.isRtsp("rtsp://"))
        assertFalse(RtspUrl.isRtsp("192.0.2.10"))
    }

    @Test
    fun `credentials in an address are found and decoded`() {
        assertEquals("user" to "p@ss word", RtspUrl.credentialsIn("rtsp://user:p%40ss%20word@192.0.2.10/s"))
        assertEquals("user" to "", RtspUrl.credentialsIn("rtsp://user@192.0.2.10/s"))
        assertEquals("user" to "a:b", RtspUrl.credentialsIn("rtsp://user:a:b@192.0.2.10"))
        assertEquals("user" to "50%", RtspUrl.credentialsIn("rtsp://user:50%@192.0.2.10/s"))
        assertEquals("user" to "pä", RtspUrl.credentialsIn("rtsp://user:p%C3%A4@192.0.2.10/s"))
        assertEquals(null, RtspUrl.credentialsIn("rtsp://192.0.2.10/s?x=a@b"))
        assertEquals(null, RtspUrl.credentialsIn("not an address"))
    }
}
