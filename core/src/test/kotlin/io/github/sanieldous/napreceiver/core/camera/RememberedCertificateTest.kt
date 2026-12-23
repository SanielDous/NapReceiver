package io.github.sanieldous.napreceiver.core.camera

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** F4b, S7, review of PR #276 (S6): certificates remembered per host and port of a camera. */
class RememberedCertificateTest {

    private val first = "ab".repeat(32)
    private val second = "cd".repeat(32)

    @Test
    fun `the place of an rtsps address is its host and port`() {
        assertEquals("camera.local:322", RememberedCertificates.endpointOf("rtsps://user:pw@Camera.Local/cam"))
        assertEquals("192.0.2.10:7322", RememberedCertificates.endpointOf(" rtsps://192.0.2.10:7322/cam "))
        assertEquals("[2001:db8::1]:322", RememberedCertificates.endpointOf("rtsps://[2001:DB8::1]/cam"))
        assertNull(RememberedCertificates.endpointOf("rtsp://192.0.2.10/cam"), "plain RTSP has no certificate")
        assertNull(RememberedCertificates.endpointOf("nonsense"))
    }

    @Test
    fun `an accepted certificate belongs to its host and port`() {
        val accepted = AcceptedCertificate.at("rtsps://user:pw@Camera.Local:322/cam", first.uppercase())
        assertEquals(AcceptedCertificate("camera.local:322", first), accepted)
        assertTrue(accepted!!.holdsFor("rtsps://camera.local/other"))
        assertFalse(accepted.holdsFor("rtsps://camera.local:7322/other"), "another port")
        assertFalse(accepted.holdsFor("rtsps://192.0.2.10/cam"), "another host")
        assertFalse(accepted.holdsFor("rtsp://camera.local:322/cam"), "no longer encrypted")
        assertNull(AcceptedCertificate.at("rtsps://camera.local/cam", "not a fingerprint"))
        assertNull(AcceptedCertificate.at("rtsp://camera.local/cam", first))
        assertEquals("AcceptedCertificate(camera.local:322, AB:AB:AB:AB…)", accepted.toString())
    }

    @Test
    fun `main and background stream each have their own certificate`() {
        val main = "rtsps://192.0.2.10/stream1"
        val background = "rtsps://192.0.2.20:8322/audio"
        val both = RememberedCertificates()
            .with(AcceptedCertificate.at(main, first)!!)
            .with(AcceptedCertificate.at(background, second)!!)
        assertEquals(first, both.pinFor(main))
        assertEquals(second, both.pinFor(background))
        assertEquals("", both.pinFor("rtsps://192.0.2.30/x"))
        assertEquals(both, both.keptFor(main, background))
        // A new certificate at one place replaces only that one.
        val renewed = both.with(AcceptedCertificate.at(main, second)!!)
        assertEquals(second, renewed.pinFor(main))
        assertEquals(second, renewed.pinFor(background))
    }

    @Test
    fun `a certificate stays only while an address of the camera names its place`() {
        val main = "rtsps://192.0.2.10/stream1"
        val background = "rtsps://192.0.2.20:8322/audio"
        val both = RememberedCertificates(mapOf("192.0.2.10:322" to first, "192.0.2.20:8322" to second))
        // Another path keeps it.
        assertEquals(both, both.keptFor("rtsps://192.0.2.10/stream2", "rtsps://192.0.2.20:8322/other"))
        // Without the background stream its certificate goes.
        assertEquals(RememberedCertificates(mapOf("192.0.2.10:322" to first)), both.keptFor(main, ""))
        // Another host, another port, or plain RTSP take it away.
        assertTrue(both.keptFor("rtsps://192.0.2.11/stream1", "").isEmpty())
        assertTrue(both.keptFor("rtsps://192.0.2.10:7322/stream1", "").isEmpty())
        assertTrue(both.keptFor("rtsp://192.0.2.10:322/stream1", "rtsp://192.0.2.20:8322/audio").isEmpty())
        // The background address at the main's place keeps the main's.
        assertEquals(RememberedCertificates(mapOf("192.0.2.10:322" to first)), both.keptFor("", main))
        assertTrue(RememberedCertificates().keptFor(main, background).isEmpty())
        assertEquals(both, both.keptFor(main, background))
    }

    @Test
    fun `stored as text and read back, leaving out what is none`() {
        val both = RememberedCertificates(mapOf("192.0.2.10:322" to first, "[2001:db8::1]:322" to second))
        assertEquals("192.0.2.10:322=$first [2001:db8::1]:322=$second", both.encoded())
        assertEquals(both, RememberedCertificates.decoded(both.encoded()))
        assertTrue(RememberedCertificates.decoded(null).isEmpty())
        assertTrue(RememberedCertificates.decoded(first).isEmpty(), "a bare fingerprint has no place")
        assertTrue(RememberedCertificates.decoded("192.0.2.10:322=xyz").isEmpty())
        assertEquals("", RememberedCertificates().encoded())
        assertEquals("RememberedCertificates(192.0.2.10:322=AB:AB:AB:AB…)", RememberedCertificates(mapOf("192.0.2.10:322" to first)).toString())
    }
}
