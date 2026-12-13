package io.github.sanieldous.napreceiver.core.discovery

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ManualAddressTest {

    @Test
    fun `the parts make an address`() {
        assertEquals("rtsp://192.0.2.10:554/stream1", ManualAddress.compose("192.0.2.10", "554", "/stream1"))
        assertEquals("rtsp://192.0.2.10:554/stream1", ManualAddress.compose(" 192.0.2.10 ", "", "stream1"))
        assertEquals("rtsp://192.0.2.10:8554/", ManualAddress.compose("192.0.2.10", "8554", ""))
        assertEquals(
            "rtsp://192.0.2.10:554/cam/realmonitor?channel=1&subtype=0",
            ManualAddress.compose("192.0.2.10", "554", "/cam/realmonitor?channel=1&subtype=0"),
        )
    }

    @Test
    fun `parts without a usable address make none`() {
        assertEquals("", ManualAddress.compose("", "554", "/stream1"))
        assertEquals("", ManualAddress.compose("192.0.2.10", "0", "/stream1"))
        assertEquals("", ManualAddress.compose("192.0.2.10", "70000", "/stream1"))
        assertEquals("", ManualAddress.compose("192.0.2.10", "port", "/stream1"))
        // F4: credentials never come in through the field of the address.
        assertEquals("", ManualAddress.compose("tester:secret@192.0.2.10", "554", "/stream1"))
        assertEquals("", ManualAddress.compose("192.0.2.10/stream1", "554", ""))
    }

    @Test
    fun `an address splits into its parts, without credentials`() {
        assertEquals(ManualAddress.Parts("192.0.2.10", "554", "/stream1"), ManualAddress.split("rtsp://192.0.2.10:554/stream1"))
        assertEquals(ManualAddress.Parts("192.0.2.10", "554", ""), ManualAddress.split("rtsp://192.0.2.10"))
        assertEquals(ManualAddress.Parts("192.0.2.10", "8554", "/cam"), ManualAddress.split("rtsp://tester:secret@192.0.2.10:8554/cam"))
        assertNull(ManualAddress.split("http://192.0.2.10/"))
    }

    @Test
    fun `split and compose give the same address back`() {
        val url = "rtsp://192.0.2.10:554/h264Preview_01_main"
        val parts = checkNotNull(ManualAddress.split(url))
        assertEquals(url, ManualAddress.compose(parts.host, parts.port, parts.path))
    }

    @Test
    fun `only manufacturers with known paths get a suggestion`() {
        assertEquals(listOf("Tapo", "Reolink", "Hikvision", "Dahua"), ManualAddress.makers)
        assertEquals("/stream1", ManualAddress.suggestedPath("Tapo"))
        assertEquals("/h264Preview_01_main", ManualAddress.suggestedPath("Reolink"))
        assertNull(ManualAddress.suggestedPath("Other"))
    }
}
