package io.github.sanieldous.napreceiver

import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * The ONVIF side of a camera at [address], an address of the phone itself (issue #430): it answers
 * the question to all devices (F34) that arrives on the interface [listensOn], and names one
 * stream when asked (F37). [id] is what it is known by at every address (F38). The test camera of `e2e/start-camera.sh` has no ONVIF.
 */
class OnvifCamera(private val address: String, listensOn: NetworkInterface, private val id: String = ID) : AutoCloseable {

    /** How many questions to all devices arrived. */
    val questions = AtomicInteger()

    private val group = InetSocketAddress(InetAddress.getByName("239.255.255.250"), 0)
    private val discovery = MulticastSocket(DISCOVERY_PORT).apply { joinGroup(group, listensOn) }
    private val answers = DatagramSocket(InetSocketAddress(InetAddress.getByName(address), 0))
    private val service = ServerSocket().apply {
        reuseAddress = true
        bind(InetSocketAddress(InetAddress.getByName(address), SERVICE_PORT))
    }

    init {
        // Both end with their sockets.
        thread(name = "onvif-discovery", isDaemon = true) { runCatching { while (true) answerQuestion() } }
        thread(name = "onvif-service", isDaemon = true) { runCatching { while (true) answerRequest() } }
    }

    override fun close() {
        discovery.close()
        answers.close()
        service.close()
    }

    private fun answerQuestion() {
        val packet = DatagramPacket(ByteArray(MAX_BYTES), MAX_BYTES)
        discovery.receive(packet)
        if ("discovery/Probe<" !in String(packet.data, 0, packet.length, Charsets.UTF_8)) return
        questions.incrementAndGet()
        val answer = envelope(
            "<d:ProbeMatches><d:ProbeMatch><a:EndpointReference><a:Address>$id</a:Address></a:EndpointReference>" +
                "<d:Scopes>onvif://www.onvif.org/name/${NAME.replace(" ", "%20")}</d:Scopes>" +
                "<d:XAddrs>http://$address:$SERVICE_PORT/onvif/device_service</d:XAddrs></d:ProbeMatch></d:ProbeMatches>",
        ).toByteArray()
        answers.send(DatagramPacket(answer, answer.size, packet.socketAddress))
    }

    private fun answerRequest() = service.accept().use { socket ->
        // A request that breaks off is none; the next one is taken.
        runCatching {
            socket.soTimeout = READ_MS
            val request = read(socket.getInputStream())
            val body = when {
                "GetCapabilities" in request ->
                    "<c:Capabilities><c:Media><c:XAddr>http://$address:$SERVICE_PORT/onvif/media</c:XAddr></c:Media></c:Capabilities>"
                "GetProfiles" in request ->
                    "<m:Profiles token=\"one\"><m:Name>$STREAM</m:Name><m:VideoEncoderConfiguration token=\"v\"><m:Encoding>H264</m:Encoding>" +
                        "<m:Resolution><m:Width>640</m:Width><m:Height>360</m:Height></m:Resolution></m:VideoEncoderConfiguration>" +
                        "<m:AudioEncoderConfiguration token=\"a\"/></m:Profiles>"
                "GetStreamUri" in request -> "<m:Uri>rtsp://$address:$STREAM_PORT/cam</m:Uri>"
                else -> ""
            }
            val content = envelope(body).toByteArray()
            socket.getOutputStream().write("HTTP/1.0 200 OK\r\nContent-Length: ${content.size}\r\n\r\n".toByteArray() + content)
        }
        Unit
    }

    /** One request up to the end of its envelope. */
    private fun read(input: InputStream): String {
        val text = StringBuilder()
        val buffer = ByteArray(MAX_BYTES)
        while ("Envelope>" !in text) {
            val count = input.read(buffer)
            if (count < 0) break
            text.append(String(buffer, 0, count, Charsets.UTF_8))
        }
        return text.toString()
    }

    private fun envelope(body: String) = "<e:Envelope><e:Body>$body</e:Body></e:Envelope>"

    companion object {
        const val NAME = "Hotspot camera"
        const val STREAM = "main"
        const val ID = "urn:uuid:00000000-0000-0000-0000-000000000430"

        /** The id of another device. */
        const val OTHER_ID = "urn:uuid:00000000-0000-0000-0000-000000000436"

        private const val DISCOVERY_PORT = 3702
        private const val SERVICE_PORT = 2020
        private const val STREAM_PORT = 8554
        private const val MAX_BYTES = 16_384
        private const val READ_MS = 3_000
    }
}
