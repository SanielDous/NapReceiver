package io.github.sanieldous.napreceiver.core.discovery

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DiscoveryTest {

    private val SENDER = "192.0.2.10"

    private fun answer(
        xaddrs: String = "http://192.0.2.10:2020/onvif/device_service",
        scopes: String = "onvif://www.onvif.org/name/Nursery%20Cam onvif://www.onvif.org/hardware/C110 " +
            "onvif://www.onvif.org/type/video_encoder",
    ) = """<?xml version="1.0" encoding="UTF-8"?>
        <SOAP-ENV:Envelope xmlns:SOAP-ENV="http://www.w3.org/2003/05/soap-envelope"
            xmlns:wsa="http://schemas.xmlsoap.org/ws/2004/08/addressing"
            xmlns:d="http://schemas.xmlsoap.org/ws/2005/04/discovery">
          <SOAP-ENV:Header>
            <wsa:To>http://schemas.xmlsoap.org/ws/2004/08/addressing/role/anonymous</wsa:To>
            <wsa:Action>http://schemas.xmlsoap.org/ws/2005/04/discovery/ProbeMatches</wsa:Action>
          </SOAP-ENV:Header>
          <SOAP-ENV:Body><d:ProbeMatches><d:ProbeMatch>
            <wsa:EndpointReference><wsa:Address>urn:uuid:3fa1fe68-b915-4053-a3e1-0123456789ab</wsa:Address></wsa:EndpointReference>
            <d:Types>dn:NetworkVideoTransmitter</d:Types>
            <d:Scopes>$scopes</d:Scopes>
            <d:XAddrs>$xaddrs</d:XAddrs>
            <d:MetadataVersion>1</d:MetadataVersion>
          </d:ProbeMatch></d:ProbeMatches></SOAP-ENV:Body>
        </SOAP-ENV:Envelope>"""

    @Test
    fun `the question asks for video devices and carries the message id`() {
        val probe = WsDiscovery.probe("11111111-2222-3333-4444-555555555555")
        assertTrue("uuid:11111111-2222-3333-4444-555555555555" in probe)
        assertTrue("NetworkVideoTransmitter" in probe)
        assertTrue("discovery/Probe<" in probe)
    }

    @Test
    fun `an answer gives id, address, name and model`() {
        val device = WsDiscovery.parseAnswer(answer(), SENDER)
        assertEquals(
            OnvifDevice(
                deviceId = "urn:uuid:3fa1fe68-b915-4053-a3e1-0123456789ab",
                host = "192.0.2.10",
                serviceAddresses = listOf("http://192.0.2.10:2020/onvif/device_service"),
                name = "Nursery Cam",
                model = "C110",
            ),
            device,
        )
    }

    @Test
    fun `the id is the one of the device, not the address the answer goes to`() {
        assertEquals("urn:uuid:3fa1fe68-b915-4053-a3e1-0123456789ab", WsDiscovery.parseAnswer(answer(), SENDER)?.deviceId)
    }

    @Test
    fun `the address is the one the answer came from, whatever the device claims`() {
        val device = WsDiscovery.parseAnswer(answer(xaddrs = "http://camera.example.org/onvif/device_service"), "192.0.2.12")
        assertEquals("192.0.2.12", device?.host)
        assertEquals(listOf("http://camera.example.org/onvif/device_service"), device?.serviceAddresses)
        assertNull(WsDiscovery.parseAnswer(answer(), sender = ""))
    }

    @Test
    fun `an address in the header is not taken for the id of the device`() {
        val withReplyTo = answer().replace(
            "</SOAP-ENV:Header>",
            "<wsa:ReplyTo><wsa:Address>http://schemas.xmlsoap.org/ws/2004/08/addressing/role/anonymous</wsa:Address></wsa:ReplyTo></SOAP-ENV:Header>",
        )
        assertEquals("urn:uuid:3fa1fe68-b915-4053-a3e1-0123456789ab", WsDiscovery.parseAnswer(withReplyTo, SENDER)?.deviceId)
    }

    @Test
    fun `an answer without name and model is still a device`() {
        val device = WsDiscovery.parseAnswer(answer(scopes = "onvif://www.onvif.org/type/video_encoder"), SENDER)
        assertEquals("", device?.name)
        assertEquals("", device?.model)
        assertEquals("192.0.2.10", device?.host)
    }

    @Test
    fun `names are decoded, cleaned and cut`() {
        val long = "A".repeat(200)
        val device = WsDiscovery.parseAnswer(
            answer(scopes = "onvif://www.onvif.org/name/K%C3%BCche%0A%26%20Flur%E2%80%AE onvif://www.onvif.org/hardware/$long"),
            SENDER,
        )
        assertEquals("Küche& Flur", device?.name)
        assertEquals(60, device?.model?.length)
    }

    @Test
    fun `a broken percent sign does not break the name`() {
        assertEquals("100%", WsDiscovery.parseAnswer(answer(scopes = "onvif://www.onvif.org/name/100%"), SENDER)?.name)
        assertEquals("a%zzb", WsDiscovery.parseAnswer(answer(scopes = "onvif://www.onvif.org/name/a%zzb"), SENDER)?.name)
    }

    @Test
    fun `what is no answer to a search is ignored`() {
        assertNull(WsDiscovery.parseAnswer("", SENDER))
        assertNull(WsDiscovery.parseAnswer("hello", SENDER))
        assertNull(WsDiscovery.parseAnswer(WsDiscovery.probe("x"), SENDER))
        assertNull(WsDiscovery.parseAnswer(answer(xaddrs = ""), SENDER))
        assertNull(WsDiscovery.parseAnswer(answer(xaddrs = "ftp://192.0.2.10/"), SENDER))
        assertNull(WsDiscovery.parseAnswer(answer() + " ".repeat(WsDiscovery.MAX_ANSWER_CHARS), SENDER))
    }

    @Test
    fun `only addresses of the own network count as such`() {
        assertTrue(PortProbe.inOwnNetwork("192.0.2.57", 24, "192.0.2.10"))
        assertTrue(PortProbe.inOwnNetwork("10.20.30.40", 16, "10.20.30.7"))
        assertFalse(PortProbe.inOwnNetwork("10.20.30.40", 16, "10.20.31.7"))
        assertFalse(PortProbe.inOwnNetwork("192.0.2.57", 24, "198.51.100.10"))
        assertFalse(PortProbe.inOwnNetwork("192.0.2.57", 24, "192.0.2.57"))
        assertFalse(PortProbe.inOwnNetwork("192.0.2.57", 24, "camera.example.org"))
        assertFalse(PortProbe.inOwnNetwork("192.0.2.57", 24, "fe80::1"))
        assertTrue(PortProbe.inOwnNetwork("192.0.2.66", 29, "192.0.2.70"))
        assertFalse(PortProbe.inOwnNetwork("192.0.2.66", 29, "192.0.2.80"))
    }

    @Test
    fun `for a sign-in the whole home network counts, and nothing beyond`() {
        assertTrue(PortProbe.inOwnNetwork("10.20.30.40", 16, "10.20.31.7", wholeNetwork = true))
        assertFalse(PortProbe.inOwnNetwork("10.20.30.40", 16, "10.21.31.7", wholeNetwork = true))
        assertFalse(PortProbe.inOwnNetwork("10.20.30.40", 8, "10.99.0.1", wholeNetwork = true))
        assertFalse(PortProbe.inOwnNetwork("192.0.2.57", 24, "203.0.113.5", wholeNetwork = true))
        assertFalse(PortProbe.inOwnNetwork("192.0.2.57", 0, "203.0.113.5", wholeNetwork = true))
    }

    @Test
    fun `a stream the camera names is put at the place the user knows`() {
        assertEquals("rtsp://192.0.2.10:554/stream1", PickedAddress.streamAt("rtsp://10.0.0.5:554/stream1", "192.0.2.10"))
        assertEquals("rtsp://192.0.2.10:554/stream2", PickedAddress.streamAt("RTSP://10.0.0.5/stream2", "192.0.2.10"))
        assertEquals("rtsp://192.0.2.10:8554/a?b=1", PickedAddress.streamAt("rtsp://user:pw@10.0.0.5:8554/a?b=1", "192.0.2.10"))
        assertEquals("rtsp://192.0.2.10:554/", PickedAddress.streamAt("rtsp://10.0.0.5", "192.0.2.10"))
        assertNull(PickedAddress.streamAt("rtsp://a:b@c@elsewhere.example/x", "192.0.2.10"))
        assertNull(PickedAddress.streamAt("rtsp://[fe80::1]/x", "192.0.2.10"))
        assertNull(PickedAddress.streamAt("rtsp://10.0.0.5:99999/x", "192.0.2.10"))
        assertNull(PickedAddress.streamAt("http://10.0.0.5/x", "192.0.2.10"))
    }

    @Test
    fun `the list does not grow without end`() {
        val found = FoundCameras()
        repeat(300) { found.addRtspPort("192.0.2.$it", 554) }
        assertEquals(FoundCameras.MAX_ENTRIES, found.list.size)
        found.addRtspPort("192.0.2.0", 8554)
        assertEquals(listOf(554, 8554), found.list.first { it.host == "192.0.2.0" }.rtspPorts)
    }

    @Test
    fun `a picked camera fills an empty address with its place`() {
        assertEquals("rtsp://192.0.2.10:8554/", PickedAddress.moved("", "192.0.2.10", listOf(8554)))
        assertEquals("rtsp://192.0.2.10:554/", PickedAddress.moved("  ", "192.0.2.10", emptyList()))
        assertEquals("rtsp://192.0.2.10:554/", PickedAddress.moved("http://192.0.2.9/x", "192.0.2.10", listOf(554, 8554)))
    }

    @Test
    fun `a picked camera moves a typed address and keeps its path`() {
        assertEquals("rtsp://192.0.2.31:554/stream1", PickedAddress.moved("rtsp://192.0.2.20:554/stream1", "192.0.2.31", listOf(554)))
        assertEquals("rtsp://192.0.2.31:554/stream1", PickedAddress.moved("rtsp://192.0.2.20/stream1", "192.0.2.31", listOf(554, 8554)))
        assertEquals("rtsp://192.0.2.31:8554/cam?x=1", PickedAddress.moved("rtsp://192.0.2.20:554/cam?x=1", "192.0.2.31", listOf(8554)))
        assertEquals("rtsp://192.0.2.31:7447/a", PickedAddress.moved("rtsp://192.0.2.20:7447/a", "192.0.2.31", emptyList()))
        assertEquals("rtsp://user@192.0.2.31:554/a", PickedAddress.moved("rtsp://user@192.0.2.20/a", "192.0.2.31", listOf(554)))
        assertEquals("rtsp://192.0.2.31:554/", PickedAddress.moved("rtsp://192.0.2.20", "192.0.2.31", listOf(554)))
    }

    @Test
    fun `host and path of an address are told apart`() {
        assertEquals("192.0.2.20", PickedAddress.hostOf("rtsp://user:secret@192.0.2.20:554/stream2"))
        assertEquals("camera.example.org", PickedAddress.hostOf(" rtsp://camera.example.org/a "))
        assertNull(PickedAddress.hostOf(""))
        assertNull(PickedAddress.hostOf("192.0.2.20"))
        assertTrue(PickedAddress.hasPath("rtsp://192.0.2.20:554/stream1"))
        assertFalse(PickedAddress.hasPath("rtsp://192.0.2.20:554/"))
        assertFalse(PickedAddress.hasPath("rtsp://192.0.2.20"))
        assertFalse(PickedAddress.hasPath(""))
    }

    @Test
    fun `the port search asks every address of the own network but the phone`() {
        val hosts = PortProbe.hosts("192.0.2.57", 24)
        assertEquals(253, hosts.size)
        assertEquals("192.0.2.1", hosts.first())
        assertEquals("192.0.2.254", hosts.last())
        assertFalse("192.0.2.57" in hosts)
        assertFalse("192.0.2.0" in hosts)
        assertFalse("192.0.2.255" in hosts)
    }

    @Test
    fun `a larger network is cut down to the part around the phone`() {
        val hosts = PortProbe.hosts("10.20.30.40", 16)
        assertEquals(253, hosts.size)
        assertTrue(hosts.all { it.startsWith("10.20.30.") })
    }

    @Test
    fun `a smaller network is searched as it is`() {
        assertEquals(listOf("192.0.2.65", "192.0.2.67", "192.0.2.68", "192.0.2.69", "192.0.2.70"), PortProbe.hosts("192.0.2.66", 29))
        assertEquals(listOf("192.0.2.2"), PortProbe.hosts("192.0.2.1", 30))
        assertEquals(emptyList(), PortProbe.hosts("192.0.2.1", 31))
        assertEquals(emptyList(), PortProbe.hosts("192.0.2.1", 32))
    }

    @Test
    fun `addresses in the upper half of the range work`() {
        val hosts = PortProbe.hosts("203.0.113.200", 24)
        assertEquals("203.0.113.1", hosts.first())
        assertEquals(253, hosts.size)
    }

    @Test
    fun `what is no IPv4 address gives nothing to search`() {
        assertEquals(emptyList(), PortProbe.hosts("fe80::1", 64))
        assertEquals(emptyList(), PortProbe.hosts("192.0.2", 24))
        assertEquals(emptyList(), PortProbe.hosts("192.0.2.256", 24))
        assertEquals(emptyList(), PortProbe.hosts("", 24))
    }

    @Test
    fun `the question to a port is a complete RTSP request without sign-in`() {
        val request = PortProbe.optionsRequest("192.0.2.10", 554)
        assertTrue(request.startsWith("OPTIONS rtsp://192.0.2.10:554/ RTSP/1.0\r\n"))
        assertTrue(request.endsWith("\r\n\r\n"))
        assertFalse("Authorization" in request)
    }

    @Test
    fun `any RTSP status line counts as a camera, other protocols do not`() {
        assertTrue(PortProbe.isRtspAnswer("RTSP/1.0 200 OK"))
        assertTrue(PortProbe.isRtspAnswer("RTSP/1.0 401 Unauthorized"))
        assertFalse(PortProbe.isRtspAnswer("HTTP/1.1 400 Bad Request"))
        assertFalse(PortProbe.isRtspAnswer(""))
    }

    @Test
    fun `both searches fill one entry per address`() {
        val found = FoundCameras()
        found.addRtspPort("192.0.2.10", 8554)
        found.add(WsDiscovery.parseAnswer(answer(), SENDER)!!)
        found.addRtspPort("192.0.2.10", 554)
        found.addRtspPort("192.0.2.10", 554)
        assertEquals(
            listOf(
                FoundCamera(
                    host = "192.0.2.10",
                    name = "Nursery Cam",
                    model = "C110",
                    deviceId = "urn:uuid:3fa1fe68-b915-4053-a3e1-0123456789ab",
                    rtspPorts = listOf(554, 8554),
                    onvif = true,
                    onvifAddresses = listOf("http://192.0.2.10:2020/onvif/device_service"),
                ),
            ),
            found.list,
        )
    }

    @Test
    fun `named devices come first, then by address in numeric order`() {
        val found = FoundCameras()
        found.addRtspPort("192.0.2.10", 554)
        found.addRtspPort("192.0.2.9", 554)
        found.add(WsDiscovery.parseAnswer(answer(), "192.0.2.200")!!)
        assertEquals(listOf("192.0.2.200", "192.0.2.9", "192.0.2.10"), found.list.map { it.host })
    }

    @Test
    fun `a second answer without a name keeps the name`() {
        val found = FoundCameras()
        found.add(WsDiscovery.parseAnswer(answer(), SENDER)!!)
        found.add(WsDiscovery.parseAnswer(answer(scopes = ""), SENDER)!!)
        assertEquals("Nursery Cam", found.list.single().name)
    }
}
