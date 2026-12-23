package io.github.sanieldous.napreceiver.core.discovery

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ManualAddressTest {

    @Test
    fun `a found stream of an encrypted camera keeps the encrypted address of the same stream`() {
        val current = listOf("rtsps://Camera.local:7322/stream1", "")
        assertEquals("rtsps://Camera.local:7322/stream1", PickedAddress.keepingEncryption("rtsp://camera.local:554/stream1", current))
        // Another stream, or another host, stays as found: unencrypted, and the page says so.
        assertEquals("rtsp://camera.local:554/stream2", PickedAddress.keepingEncryption("rtsp://camera.local:554/stream2", current))
        assertEquals("rtsp://192.0.2.10/stream1", PickedAddress.keepingEncryption("rtsp://192.0.2.10/stream1", current))
        // A plain camera is not touched.
        assertEquals("rtsp://camera.local/stream1", PickedAddress.keepingEncryption("rtsp://camera.local/stream1", listOf("rtsp://camera.local:8554/stream1")))
        assertTrue(PickedAddress.plainBeside(listOf("rtsps://camera.local:7322/stream1", "rtsp://camera.local/stream2"), current))
        assertFalse(PickedAddress.plainBeside(listOf("rtsps://camera.local:7322/stream1"), current))
        assertFalse(PickedAddress.plainBeside(listOf("rtsp://camera.local/stream2"), listOf("rtsp://camera.local/stream1")))
    }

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

    @Test
    fun `credentials in a pasted address go to their fields`() {
        val taken = ManualAddress.takeCredentials("rtsp://tester:secret@192.0.2.10:554/stream1", "", "")
        assertEquals(ManualAddress.Taken("rtsp://192.0.2.10:554/stream1", "tester", "secret", moved = true), taken)
    }

    @Test
    fun `a password with an at sign, a colon or encoded characters stays whole`() {
        // The sign-in ends at the last @ before the host.
        assertEquals(
            ManualAddress.Taken("rtsp://192.0.2.10/stream1", "tester", "se@cret", moved = true),
            ManualAddress.takeCredentials("rtsp://tester:se@cret@192.0.2.10/stream1", "", ""),
        )
        // Only the first colon divides user name and password.
        assertEquals("se:cr:et", ManualAddress.takeCredentials("rtsp://tester:se:cr:et@192.0.2.10/stream1", "", "").password)
        // Percent-encoded characters are decoded, as the app encodes them.
        val encoded = ManualAddress.takeCredentials("rtsp://test%40er:s%2Fe%3Fc%23r%25et@192.0.2.10/stream1", "", "")
        assertEquals("test@er", encoded.user)
        assertEquals("s/e?c#r%et", encoded.password)
        assertEquals("rtsp://192.0.2.10/stream1", encoded.url)
    }

    @Test
    fun `an empty part never empties a filled field`() {
        val userOnly = ManualAddress.takeCredentials("rtsp://tester@192.0.2.10/stream1", "old", "typed before")
        assertEquals(ManualAddress.Taken("rtsp://192.0.2.10/stream1", "tester", "typed before", moved = true), userOnly)
        val empty = ManualAddress.takeCredentials("rtsp://:@192.0.2.10/stream1", "tester", "secret")
        assertEquals("tester", empty.user)
        assertEquals("secret", empty.password)
    }

    @Test
    fun `an address without credentials leaves everything as it is`() {
        val typed = "rtsp://192.0.2.10/stream1"
        assertEquals(ManualAddress.Taken(typed, "tester", "secret", moved = false), ManualAddress.takeCredentials(typed, "tester", "secret"))
        // An @ behind the host may hide a password with a /: nothing is taken out of it (F4).
        val behind = "rtsp://tester:se/cret@192.0.2.10/stream1"
        assertEquals(false, ManualAddress.takeCredentials(behind, "", "").moved)
    }

    @Test
    fun `F4b an rtsps address keeps its scheme and the port of RTSPS through the fields`() {
        val parts = ManualAddress.split("rtsps://tester:secret@192.0.2.10/stream1")
        assertEquals(ManualAddress.Parts("192.0.2.10", "322", "/stream1", secure = true), parts)
        assertEquals("rtsps://192.0.2.10:322/stream1", ManualAddress.compose(parts!!.host, parts.port, parts.path, parts.secure))
        assertEquals("rtsps://192.0.2.10:322/", ManualAddress.compose("192.0.2.10", "", "", secure = true))
        assertEquals(false, ManualAddress.split("rtsp://192.0.2.10/stream1")?.secure)
        assertEquals(322, PickedAddress.portOf("rtsps://192.0.2.10/cam"))
        assertEquals(8322, PickedAddress.portOf("rtsps://192.0.2.10:8322/cam"))
        assertEquals("rtsps://192.0.2.20:322/cam", PickedAddress.moved("rtsps://192.0.2.10/cam", "192.0.2.20", listOf(554)))
        assertEquals("rtsps://192.0.2.20:322/cam", PickedAddress.streamAt("RTSPS://192.0.2.10/cam", "192.0.2.20"))
    }
}
