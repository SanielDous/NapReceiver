package io.github.sanieldous.napreceiver.core.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ImportedPasswordTest {

    private val stored = "rtsp://192.0.2.10:554/stream1"

    @Test
    fun `the same camera with its background stream keeps the password`() {
        assertTrue(ImportedPassword.mayStay(stored, stored, "rtsp://192.0.2.10:554/stream2"))
        assertTrue(ImportedPassword.mayStay(stored, "rtsp://192.0.2.10/other", ""))
    }

    @Test
    fun `another main host drops the password`() {
        assertFalse(ImportedPassword.mayStay(stored, "rtsp://192.0.2.99:554/stream1", ""))
        assertFalse(ImportedPassword.mayStay(stored, "rtsp://192.0.2.99:554/stream1", "rtsp://192.0.2.10:554/stream2"))
    }

    @Test
    fun `a background stream at another host drops the password`() {
        assertFalse(ImportedPassword.mayStay(stored, stored, "rtsp://198.51.100.7:554/x"))
        assertFalse(ImportedPassword.mayStay(stored, stored, "rtsp://other-host/x"))
        assertFalse(ImportedPassword.mayStay(stored, stored, "rtsp://[2001:db8::7]/x"))
    }

    @Test
    fun `two different IPv6 literals are two hosts`() {
        val v6 = "rtsp://[2001:db8::10]:554/stream1"
        assertFalse(ImportedPassword.mayStay(v6, "rtsp://[2001:db8::99]:554/stream1", ""))
        assertFalse(ImportedPassword.mayStay(v6, v6, "rtsp://[2001:db8::99]/stream2"))
        assertTrue(ImportedPassword.mayStay(v6, "rtsp://[2001:DB8::10]/stream1", "rtsp://[2001:db8::10]:8554/stream2"))
    }

    @Test
    fun `an address without a host that can be told never keeps the password`() {
        listOf("", "not an address", "http://192.0.2.10/stream1", "rtsp://", "rtsp://[2001:db8::10/x", "rtsp://192.0.2.10:x/y")
            .forEach { broken ->
                assertFalse(ImportedPassword.mayStay(broken, broken, ""), broken)
                assertFalse(ImportedPassword.mayStay(stored, broken, ""), broken)
                assertFalse(ImportedPassword.mayStay(stored, stored, broken.ifBlank { "rtsp://" }), broken)
            }
        // An @ behind the host hides where the address really goes.
        assertFalse(ImportedPassword.mayStay(stored, stored, "rtsp://192.0.2.10/x@198.51.100.7/y"))
    }

    @Test
    fun `case, port and a user name in the address do not count`() {
        val named = "rtsp://Camera.Local:554/stream1"
        assertTrue(ImportedPassword.mayStay(named, "RTSP://camera.local/stream1", "rtsp://CAMERA.local:8554/stream2"))
        assertTrue(ImportedPassword.mayStay(stored, "rtsp://viewer@192.0.2.10:8554/stream1", ""))
    }

    @Test
    fun `the host is told as the app writes it`() {
        assertEquals("192.0.2.10", ImportedPassword.hostOf(" rtsp://192.0.2.10:554/a "))
        assertEquals("[2001:db8::1]", ImportedPassword.hostOf("rtsps://[2001:DB8::1]:322"))
        assertEquals("camera", ImportedPassword.hostOf("rtsp://u:p@Camera?x"))
        assertNull(ImportedPassword.hostOf("rtsp://:554/a"))
        assertNull(ImportedPassword.hostOf("rtsp://[]/a"))
    }
}
