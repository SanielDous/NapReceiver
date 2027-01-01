package io.github.sanieldous.napreceiver.core.discovery

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RelocationTest {

    private fun device(id: String, host: String) = OnvifDevice(id, host, listOf("http://$host/onvif"), "", "")

    @Test
    fun `it looks only after several failed attempts`() {
        val policy = RelocationPolicy()
        assertFalse(policy.due(hasDeviceId = true, attempt = 1, refused = false, nowMs = 0))
        assertFalse(policy.due(hasDeviceId = true, attempt = 2, refused = false, nowMs = 0))
        assertTrue(policy.due(hasDeviceId = true, attempt = 3, refused = false, nowMs = 0))
    }

    /** Issue #436: one entry for home and hotspot, started in the other place. */
    @Test
    fun `it looks after the first failed attempt when the address is in none of the networks`() {
        val policy = RelocationPolicy()
        fun due(attempt: Int, outside: Boolean, hasId: Boolean = true, refused: Boolean = false, nowMs: Long = 0) =
            policy.due(hasDeviceId = hasId, attempt = attempt, refused = refused, nowMs = nowMs, outsideAllNetworks = { outside })
        assertFalse(due(attempt = 0, outside = true), "never before an attempt has failed")
        assertTrue(due(attempt = 1, outside = true))
        assertFalse(due(attempt = 1, outside = false))
        assertFalse(due(attempt = 2, outside = false))
        assertTrue(due(attempt = 3, outside = false))
        // Nothing else changes: no id, a refusal and the gaps hold here too.
        assertFalse(due(attempt = 1, outside = true, hasId = false))
        assertFalse(due(attempt = 1, outside = true, refused = true))
        policy.looked(0)
        assertFalse(due(attempt = 2, outside = true, nowMs = 14_999))
        assertTrue(due(attempt = 2, outside = true, nowMs = 15_000))
    }

    @Test
    fun `the networks are not read where they do not decide`() {
        val policy = RelocationPolicy()
        fun ask(hasId: Boolean, attempt: Int) =
            policy.due(hasId, attempt, refused = false, nowMs = 0, outsideAllNetworks = { error("read") })
        assertFalse(ask(hasId = false, attempt = 1))
        assertTrue(ask(hasId = true, attempt = 3))
    }

    @Test
    fun `it does not look without an id or when the camera refuses`() {
        val policy = RelocationPolicy()
        assertFalse(policy.due(hasDeviceId = false, attempt = 9, refused = false, nowMs = 0))
        assertFalse(policy.due(hasDeviceId = true, attempt = 9, refused = true, nowMs = 0))
    }

    @Test
    fun `the gaps between looks grow, so that a long outage is no permanent search`() {
        val policy = RelocationPolicy()
        fun due(nowMs: Long) = policy.due(hasDeviceId = true, attempt = 9, refused = false, nowMs = nowMs)
        policy.looked(10_000)
        assertFalse(due(24_999))
        assertTrue(due(25_000))
        policy.looked(25_000)
        assertFalse(due(54_999))
        assertTrue(due(55_000))
        policy.looked(55_000)
        assertFalse(due(114_999))
        assertTrue(due(115_000))
        policy.looked(115_000)
        assertFalse(due(414_999))
        assertTrue(due(415_000))
        policy.looked(415_000)
        assertFalse(due(714_999))
        assertTrue(due(715_000))
    }

    @Test
    fun `a new outage or a network that came back starts fresh`() {
        val policy = RelocationPolicy()
        policy.looked(10_000)
        policy.looked(25_000)
        policy.reset()
        assertTrue(policy.due(hasDeviceId = true, attempt = 3, refused = false, nowMs = 26_000))
        policy.looked(26_000)
        assertTrue(policy.due(hasDeviceId = true, attempt = 3, refused = false, nowMs = 41_000))
    }

    @Test
    fun `port and kind of host are read from an address`() {
        assertEquals(8554, PickedAddress.portOf("rtsp://user:pw@192.0.2.10:8554/cam"))
        assertEquals(554, PickedAddress.portOf("rtsp://192.0.2.10/cam"))
        assertEquals(554, PickedAddress.portOf("nonsense"))
        assertTrue(PickedAddress.isIpv4("192.0.2.10"))
        assertFalse(PickedAddress.isIpv4("camera.example.org"))
        assertFalse(PickedAddress.isIpv4("192.0.2.256"))
        assertFalse(PickedAddress.isIpv4("192.0.2"))
    }

    @Test
    fun `the camera is where its id answers`() {
        val answers = listOf(device("urn:uuid:a", "192.0.2.31"), device("urn:uuid:b", "192.0.2.40"))
        assertEquals("192.0.2.31", RelocationPolicy.addressOf("urn:uuid:a", answers))
        assertNull(RelocationPolicy.addressOf("urn:uuid:c", answers))
        assertNull(RelocationPolicy.addressOf("", listOf(device("", "192.0.2.31"))))
    }

    @Test
    fun `the same answer twice is one address`() {
        val answers = listOf(device("urn:uuid:a", "192.0.2.31"), device("urn:uuid:a", "192.0.2.31"))
        assertEquals("192.0.2.31", RelocationPolicy.addressOf("urn:uuid:a", answers))
    }

    @Test
    fun `two addresses that claim to be the camera are both not believed`() {
        val answers = listOf(device("urn:uuid:a", "192.0.2.31"), device("urn:uuid:a", "192.0.2.66"))
        assertNull(RelocationPolicy.addressOf("urn:uuid:a", answers))
    }

    /** Issue #436: the answers of the Wi-Fi and of the hotspot are judged together. */
    @Test
    fun `one address in the Wi-Fi and one in the hotspot with the same id are both not believed`() {
        val inWifi = listOf(device("urn:uuid:a", "192.168.1.31"))
        val inHotspot = listOf(device("urn:uuid:a", "192.168.43.31"))
        assertEquals("192.168.43.31", RelocationPolicy.addressOf("urn:uuid:a", inHotspot))
        assertNull(RelocationPolicy.addressOf("urn:uuid:a", inWifi + inHotspot))
    }
}
