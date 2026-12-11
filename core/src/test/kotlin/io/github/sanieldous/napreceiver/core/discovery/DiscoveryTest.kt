package io.github.sanieldous.napreceiver.core.discovery

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DiscoveryTest {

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
        val device = WsDiscovery.parseAnswer(answer())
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
        assertEquals("urn:uuid:3fa1fe68-b915-4053-a3e1-0123456789ab", WsDiscovery.parseAnswer(answer())?.deviceId)
    }

    @Test
    fun `of several addresses the first usable one counts`() {
        val device = WsDiscovery.parseAnswer(
            answer(xaddrs = "http://[fe80::1]:2020/onvif/device_service http://192.0.2.11/onvif/device_service"),
        )
        assertEquals("192.0.2.11", device?.host)
        assertEquals(2, device?.serviceAddresses?.size)
    }

    @Test
    fun `with only an address the app cannot use, the sender counts`() {
        val xaddrs = "http://[fe80::1]:2020/onvif/device_service"
        assertEquals("192.0.2.12", WsDiscovery.parseAnswer(answer(xaddrs = xaddrs), sender = "192.0.2.12")?.host)
        assertNull(WsDiscovery.parseAnswer(answer(xaddrs = xaddrs)))
    }

    @Test
    fun `an answer without name and model is still a device`() {
        val device = WsDiscovery.parseAnswer(answer(scopes = "onvif://www.onvif.org/type/video_encoder"))
        assertEquals("", device?.name)
        assertEquals("", device?.model)
        assertEquals("192.0.2.10", device?.host)
    }

    @Test
    fun `names are decoded, cleaned and cut`() {
        val long = "A".repeat(200)
        val device = WsDiscovery.parseAnswer(
            answer(scopes = "onvif://www.onvif.org/name/K%C3%BCche%0A%26%20Flur onvif://www.onvif.org/hardware/$long"),
        )
        assertEquals("Küche& Flur", device?.name)
        assertEquals(60, device?.model?.length)
    }

    @Test
    fun `a broken percent sign does not break the name`() {
        assertEquals("100%", WsDiscovery.parseAnswer(answer(scopes = "onvif://www.onvif.org/name/100%"))?.name)
        assertEquals("a%zzb", WsDiscovery.parseAnswer(answer(scopes = "onvif://www.onvif.org/name/a%zzb"))?.name)
    }

    @Test
    fun `what is no answer to a search is ignored`() {
        assertNull(WsDiscovery.parseAnswer(""))
        assertNull(WsDiscovery.parseAnswer("hello"))
        assertNull(WsDiscovery.parseAnswer(WsDiscovery.probe("x")))
        assertNull(WsDiscovery.parseAnswer(answer(xaddrs = "")))
        assertNull(WsDiscovery.parseAnswer(answer(xaddrs = "ftp://192.0.2.10/")))
        assertNull(WsDiscovery.parseAnswer(answer() + " ".repeat(WsDiscovery.MAX_ANSWER_CHARS)))
    }

    @Test
    fun `a host with strange characters is not taken`() {
        assertNull(WsDiscovery.parseAnswer(answer(xaddrs = "http://192.0.2.10@evil/onvif")))
        assertNull(WsDiscovery.parseAnswer(answer(xaddrs = "http://bad!host/onvif")))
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
        found.add(WsDiscovery.parseAnswer(answer())!!)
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
        found.add(WsDiscovery.parseAnswer(answer(xaddrs = "http://192.0.2.200/onvif"))!!)
        assertEquals(listOf("192.0.2.200", "192.0.2.9", "192.0.2.10"), found.list.map { it.host })
    }

    @Test
    fun `a second answer without a name keeps the name`() {
        val found = FoundCameras()
        found.add(WsDiscovery.parseAnswer(answer())!!)
        found.add(WsDiscovery.parseAnswer(answer(scopes = ""))!!)
        assertEquals("Nursery Cam", found.list.single().name)
    }
}
