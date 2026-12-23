package io.github.sanieldous.napreceiver.core.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ImportedPasswordTest {

    private val stored = "rtsp://192.0.2.10:554/stream1"

    @Test
    fun `a file that takes the encryption away does not keep the password`() {
        val secure = "rtsps://192.0.2.10:322/stream1"
        assertFalse(ImportedPassword.mayStay(secure, "rtsp://192.0.2.10:554/stream1", ""))
        assertFalse(ImportedPassword.mayStay(secure, secure, "rtsp://192.0.2.10/stream2"))
        assertFalse(ImportedPassword.mayStay(stored, stored, "rtsp://192.0.2.10/stream2", storedBackgroundUrl = "rtsps://192.0.2.10/stream2"))
        // A background stream the camera did not have follows the main stream's encryption.
        assertFalse(ImportedPassword.mayStay(secure, secure, "rtsp://192.0.2.10/stream2"))
        assertTrue(ImportedPassword.mayStay(secure, "RTSPS://192.0.2.10/stream1", "rtsps://192.0.2.10:7322/stream2"))
        // rtsp:// to rtsps:// adds the encryption, and the password may stay.
        assertTrue(ImportedPassword.mayStay(stored, secure, ""))
        assertTrue(ImportedPassword.mayStay(stored, stored, "rtsps://192.0.2.10/stream2"))
    }

    @Test
    fun `encryption is compared per role`() {
        // Review of PR #276, round 2, R1: a plain main stream and an encrypted background stream;
        // the camera's own unchanged backup keeps the password.
        val background = "rtsps://192.0.2.10:322/stream2"
        assertTrue(ImportedPassword.mayStay(stored, stored, background, storedBackgroundUrl = background))
        assertTrue(ImportedPassword.mayStay(stored, stored, "", storedBackgroundUrl = background))
        assertFalse(ImportedPassword.mayStay(stored, stored, "rtsp://192.0.2.10/stream2", storedBackgroundUrl = background))
        // An encrypted main stream with a plain background stream: the same.
        val secure = "rtsps://192.0.2.10:322/stream1"
        val plainBackground = "rtsp://192.0.2.10/stream2"
        assertTrue(ImportedPassword.mayStay(secure, secure, plainBackground, storedBackgroundUrl = plainBackground))
        assertFalse(ImportedPassword.mayStay(secure, "rtsp://192.0.2.10/stream1", plainBackground, storedBackgroundUrl = plainBackground))
    }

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
    fun `tricks that name another host in a background address drop the password`() {
        listOf(
            "rtsp://192.0.2.10@198.51.100.7/x",
            "rtsp://192.0.2.10:554@198.51.100.7/x",
            "rtsp://192.0.2.10\\@198.51.100.7/x",
            "rtsp://192.0.2.10./x",
            "rtsp://3221225994/x",
            "rtsp://[::ffff:192.0.2.10]/x",
            "rtsp://192.0.2.10:554:1/x",
            "rtsp://192.0.2.10%2e/x",
            "rtsp://192.0.2.10\\/x",
        ).forEach { background -> assertFalse(ImportedPassword.mayStay(stored, stored, background), background) }
        val v6 = "rtsp://[2001:db8::10]/stream1"
        assertFalse(ImportedPassword.mayStay(v6, v6, "rtsp://[2001:db8::10]evil/x"))
    }

    @Test
    fun `only ASCII counts, as other parsers read the address`() {
        // The Kelvin sign lowercases to "k" in Unicode.
        assertFalse(ImportedPassword.mayStay("rtsp://kamera.local/a", "rtsp://\u212Aamera.local/a", ""))
        assertNull(ImportedPassword.hostOf("rtsp://\u212Aamera.local/a"))
        assertNull(ImportedPassword.hostOf("rtsp://kämera.local/a"))
        // Arabic-Indic digits are no port.
        assertNull(ImportedPassword.hostOf("rtsp://192.0.2.10:\u0665\u0665\u0664/a"))
        assertFalse(ImportedPassword.mayStay(stored, "rtsp://192.0.2.10:\u0665\u0665\u0664/stream1", ""))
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
