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

    @Test
    fun `it does not look without an id or when the camera refuses`() {
        val policy = RelocationPolicy()
        assertFalse(policy.due(hasDeviceId = false, attempt = 9, refused = false, nowMs = 0))
        assertFalse(policy.due(hasDeviceId = true, attempt = 9, refused = true, nowMs = 0))
    }

    @Test
    fun `after a look it waits before the next one`() {
        val policy = RelocationPolicy()
        policy.looked(10_000)
        assertFalse(policy.due(hasDeviceId = true, attempt = 4, refused = false, nowMs = 12_000))
        assertFalse(policy.due(hasDeviceId = true, attempt = 8, refused = false, nowMs = 69_999))
        assertTrue(policy.due(hasDeviceId = true, attempt = 9, refused = false, nowMs = 70_000))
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
}
