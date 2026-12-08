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
        assertEquals("rtsp://192.0.2.10/a@b", RtspUrl.redacted("rtsp://192.0.2.10/a@b"))
        assertEquals("nonsense", RtspUrl.redacted("nonsense"))
    }

    @Test
    fun `only rtsp addresses with a host are accepted`() {
        assertTrue(RtspUrl.isRtsp("rtsp://192.0.2.10:554/stream1"))
        assertTrue(RtspUrl.isRtsp("RTSPS://camera.local"))
        assertFalse(RtspUrl.isRtsp("http://192.0.2.10/"))
        assertFalse(RtspUrl.isRtsp("rtsp://"))
        assertFalse(RtspUrl.isRtsp("192.0.2.10"))
    }
}
