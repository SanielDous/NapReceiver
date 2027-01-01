package io.github.sanieldous.napreceiver.core.stream

import java.io.DataInputStream
import java.io.IOException
import java.net.ConnectException
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Assumptions.assumeTrue

class TimedSocketFactoryTest {

    private val loopback: InetAddress = InetAddress.getLoopbackAddress()
    private val ipv4: InetAddress = InetAddress.getByName("127.0.0.1")

    /** Loopback addresses nobody listens at: the servers of these tests bind 127.0.0.1 only. */
    private val nobody: InetAddress = InetAddress.getByName("127.0.0.2")
    private val otherNobody: InetAddress = InetAddress.getByName("127.0.0.3")

    /** An address of the camera that is not loopback; [RedirectedSocket] connects to this machine instead. */
    private val elsewhere: InetAddress = InetAddress.getByName("192.0.2.10")

    /** The tests connect on this machine: any network, nothing bound. */
    private class PlainNetwork(private val lookUp: (String) -> List<InetAddress>) : CameraNetwork {
        override fun resolve(host: String): List<InetAddress> = lookUp(host)
        override fun bind(socket: Socket) = Unit
        override fun bind(socket: DatagramSocket) = Unit
    }

    private val plain = PlainNetwork { host -> InetAddress.getAllByName(host).toList() }

    @Test
    fun `issue 316 the connect is told from before the lookup of the name to its end, also when it fails`() {
        val told = mutableListOf<Boolean>()
        var connectingAtLookup = false
        val network = PlainNetwork { host ->
            connectingAtLookup = told.lastOrNull() == true
            InetAddress.getAllByName(host).toList()
        }
        ServerSocket(0, 1, loopback).use { server ->
            val factory = TimedSocketFactory(LIMIT_MS) { network }.also { it.onConnecting = { on -> told += on } }
            factory.createSocket("localhost", server.localPort).close()
            assertTrue(connectingAtLookup, "the lookup of the name is part of the connect")
            assertEquals(listOf(true, false), told)
            told.clear()
            val refused = server.localPort
            server.close()
            assertFailsWith<IOException> { factory.createSocket(loopback.hostAddress, refused) }
            assertEquals(listOf(true, false), told)
        }
    }

    @Test
    fun `a camera that answers is connected`() {
        ServerSocket(0, 1, loopback).use { server ->
            TimedSocketFactory(LIMIT_MS) { plain }.createSocket(loopback.hostAddress, server.localPort).use { socket ->
                assertTrue(socket.isConnected)
            }
        }
    }

    @Test
    fun `a connect that gets no answer gives up after the time limit`() {
        blackHole { port ->
            val startedAt = System.nanoTime()
            // A ConnectTimeoutException: monitoring tells "the camera does not answer" by it.
            assertFailsWith<ConnectTimeoutException> {
                // Without the limit this waits for the system, about two minutes on Linux.
                assertTimeoutPreemptively(Duration.ofMillis((LIMIT_MS + MARGIN_MS).toLong())) {
                    TimedSocketFactory(LIMIT_MS) { plain }.createSocket(loopback.hostAddress, port)
                }
            }
            val tookMs = (System.nanoTime() - startedAt) / NANOS_PER_MS
            assertTrue(tookMs >= LIMIT_MS - TOLERANCE_MS, "gave up after $tookMs ms, before the limit")
        }
    }

    @Test
    fun `every address of a name is tried, in the order the system gives them`() {
        ServerSocket(0, 1, ipv4).use { server ->
            val asked = mutableListOf<String>()
            // Nothing listens at the first address: as a camera with RTSP on IPv4 only, asked at
            // its IPv6 address first.
            val factory = TimedSocketFactory(LIMIT_MS * 5) { PlainNetwork { host -> asked += host; listOf(nobody, ipv4) } }
            factory.createSocket("camera.example", server.localPort).use { socket ->
                assertTrue(socket.isConnected)
                assertEquals(ipv4, socket.inetAddress)
            }
            assertEquals(listOf("camera.example"), asked)
        }
    }

    @Test
    fun `if no address connects, the error of the last one is thrown and the others are kept`() {
        ServerSocket(0, 1, ipv4).use { server ->
            val factory = TimedSocketFactory(LIMIT_MS * 5) { PlainNetwork { listOf(nobody, otherNobody) } }
            val error = assertFailsWith<IOException> { factory.createSocket("camera.example", server.localPort) }
            assertEquals(1, error.suppressed.size)
        }
    }

    @Test
    fun `several addresses share the time limit of one attempt`() {
        blackHole { port ->
            val startedAt = System.nanoTime()
            val factory = TimedSocketFactory(LIMIT_MS * 2) { PlainNetwork { listOf(loopback, loopback) } }
            val error = assertFailsWith<ConnectTimeoutException> {
                assertTimeoutPreemptively(Duration.ofMillis((LIMIT_MS * 2 + MARGIN_MS).toLong())) {
                    factory.createSocket("camera.example", port)
                }
            }
            val tookMs = (System.nanoTime() - startedAt) / NANOS_PER_MS
            // Each address got half, not the whole limit.
            assertTrue(tookMs < LIMIT_MS * 2 + SHARE_TOLERANCE_MS, "took $tookMs ms for two addresses")
            assertTrue(tookMs >= LIMIT_MS * 2 - TOLERANCE_MS, "took $tookMs ms, less than the limit")
            assertTrue(error.suppressed.single() is ConnectTimeoutException)
        }
    }

    @Test
    fun `a time limit that ran out is found in the causes and in the suppressed errors`() {
        val timeout = ConnectTimeoutException("no answer", SocketTimeoutException())
        // A name with two addresses: the first swallowed the connect, the last refused it.
        val refused = ConnectException("refused").apply { addSuppressed(timeout) }
        assertTrue(refused.connectTimedOut())
        assertTrue(IOException("Source error", refused).connectTimedOut())
        assertTrue(timeout.connectTimedOut())
        assertFalse(ConnectException("refused").connectTimedOut())
        assertFalse(SocketTimeoutException("a read, not the connect").connectTimedOut())
        // An error that names itself among its suppressed ones does not loop.
        val odd = IOException("odd")
        odd.addSuppressed(IOException("other", odd))
        assertFalse(odd.connectTimedOut())
    }

    @Test
    fun `a socket that fails with an error that is no IOException is closed`() {
        val sockets = mutableListOf<Socket>()
        val factory = TimedSocketFactory(
            LIMIT_MS,
            newSocket = {
                object : Socket() {
                    override fun connect(endpoint: SocketAddress?, timeout: Int) = throw IllegalStateException("broken")
                }.also { sockets += it }
            },
            network = { PlainNetwork { listOf(ipv4) } },
        )
        assertFailsWith<IllegalStateException> { factory.createSocket("camera.example", 554) }
        assertTrue(sockets.single().isClosed)
    }

    @Test
    fun `without a home network nothing is connected and the attempt fails at once`() {
        ServerSocket(0, 1, ipv4).use { server ->
            server.soTimeout = SETTLE_MS.toInt()
            val factory = TimedSocketFactory(LIMIT_MS) { null }
            val error = assertFailsWith<NoHomeNetworkException> { factory.createSocket(ipv4.hostAddress, server.localPort) }
            assertFailsWith<NoHomeNetworkException> { factory.createSocket("camera.example", server.localPort) }
            assertFailsWith<NoHomeNetworkException> { factory.createSocket(ipv4, server.localPort) }
            assertFailsWith<NoHomeNetworkException> { factory.createSocket() }
            // Nothing reached the listening port.
            assertFailsWith<SocketTimeoutException> { server.accept() }
            assertTrue(IOException("Source error", error).homeNetworkMissing())
            assertFalse(IOException("Source error", error).cameraUnreachable())
        }
    }

    @Test
    fun `every socket is bound to the home network before it connects, and names are looked up there`() {
        val events = mutableListOf<String>()
        val camera = InetAddress.getByName("192.0.2.10")
        val network = object : CameraNetwork {
            override fun resolve(host: String): List<InetAddress> = listOf(camera).also { events += "resolve $host" }
            override fun bind(socket: Socket) {
                events += "bind"
            }
            override fun bind(socket: DatagramSocket) = Unit
        }
        val asked = mutableListOf<String?>()
        val factory = TimedSocketFactory(
            LIMIT_MS,
            newSocket = {
                object : Socket() {
                    override fun connect(endpoint: SocketAddress?, timeout: Int) {
                        events += "connect $endpoint"
                    }
                }
            },
            network = { host -> asked += host; network },
        )
        factory.createSocket("camera.example", 554)
        assertEquals(listOf("resolve camera.example", "bind", "connect /192.0.2.10:554"), events)
        events.clear()
        factory.createSocket(camera, 554)
        assertEquals(listOf("bind", "connect /192.0.2.10:554"), events)
        events.clear()
        factory.createSocket()
        assertEquals(listOf("bind"), events)
        // The way is chosen for the camera's host: a hotspot is only found for an address.
        assertEquals(listOf("camera.example", "192.0.2.10", null), asked)
    }

    @Test
    fun `an address of the phone itself is not bound, it never leaves the phone`() {
        ServerSocket(0, 1, ipv4).use { server ->
            val bound = AtomicInteger()
            val network = object : CameraNetwork {
                override fun resolve(host: String): List<InetAddress> = listOf(ipv4)
                override fun bind(socket: Socket) {
                    bound.incrementAndGet()
                }
                override fun bind(socket: DatagramSocket) = Unit
            }
            TimedSocketFactory(LIMIT_MS) { network }.createSocket(ipv4.hostAddress, server.localPort).use { socket ->
                assertTrue(socket.isConnected)
            }
            assertEquals(0, bound.get())
        }
    }

    @Test
    fun `a socket the home network does not take is closed and the attempt fails`() {
        val sockets = mutableListOf<Socket>()
        val network = object : CameraNetwork {
            override fun resolve(host: String): List<InetAddress> = listOf(InetAddress.getByName("192.0.2.10"))
            override fun bind(socket: Socket) = throw SocketException("Binding socket to network failed: EPERM")
            override fun bind(socket: DatagramSocket) = Unit
        }
        val factory = TimedSocketFactory(LIMIT_MS, newSocket = { Socket().also { sockets += it } }, network = { network })
        assertFailsWith<SocketException> { factory.createSocket("camera.example", 554) }
        assertFailsWith<SocketException> { factory.createSocket() }
        assertEquals(2, sockets.size)
        assertTrue(sockets.all { it.isClosed })
    }

    @Test
    fun `a connection through the VPN is kept from its own addresses and closed from any other before a byte goes out`() {
        ServerSocket(0, 2, ipv4).use { server ->
            server.soTimeout = LIMIT_MS
            fun factory(vararg allowed: String) = TimedSocketFactory(
                LIMIT_MS,
                newSocket = { RedirectedSocket(InetSocketAddress(ipv4, server.localPort)) },
                network = {
                    object : CameraNetwork {
                        private val sources = SourceAddresses(allowed.map { InetAddress.getByName(it) })
                        override fun resolve(host: String): List<InetAddress> = listOf(elsewhere)
                        override fun bind(socket: Socket) = Unit
                        override fun bind(socket: DatagramSocket) = Unit
                        override fun checkConnected(socket: Socket) = sources.check(socket)
                    }
                },
            )
            // The connection left from 127.0.0.1, which stands for mobile data here.
            assertFailsWith<NoHomeNetworkException> { factory("192.168.1.20", "10.66.0.2").createSocket("camera.example", 554) }
            server.accept().use { seen ->
                seen.soTimeout = LIMIT_MS
                assertEquals(-1, seen.getInputStream().read())
            }
            // From an address of the home network or the VPN it is handed on.
            factory("10.66.0.2", "127.0.0.1").createSocket("camera.example", 554).use { socket ->
                assertTrue(socket.isConnected)
                assertFalse(socket.isClosed)
                server.accept().close()
            }
        }
    }

    @Test
    fun `a way that went elsewhere ends the attempt, closes the socket and tries no other address`() {
        ServerSocket(0, 2, ipv4).use { server ->
            val sockets = mutableListOf<Socket>()
            val checked = AtomicInteger()
            val network = object : CameraNetwork {
                // Not loopback for the factory, so it checks; the connect itself goes to this machine.
                override fun resolve(host: String): List<InetAddress> = listOf(elsewhere, elsewhere)
                override fun bind(socket: Socket) = Unit
                override fun bind(socket: DatagramSocket) = Unit
                override fun checkConnected(socket: Socket) {
                    checked.incrementAndGet()
                    SourceAddresses(listOf(InetAddress.getByName("192.168.1.20"))).check(socket)
                }
            }
            val factory = TimedSocketFactory(
                LIMIT_MS,
                newSocket = { RedirectedSocket(InetSocketAddress(ipv4, server.localPort)).also { sockets += it } },
                network = { network },
            )
            assertFailsWith<NoHomeNetworkException> { factory.createSocket("camera.example", 554) }
            assertEquals(1, checked.get())
            assertEquals(1, sockets.size)
            assertTrue(sockets.single().isClosed)
            assertTrue(IOException("Source error", NoHomeNetworkException()).homeNetworkMissing())
        }
    }

    @Test
    fun `a way that checks after the connect gives no unconnected socket`() {
        val sockets = mutableListOf<Socket>()
        val throughVpn = object : CameraNetwork {
            override fun resolve(host: String): List<InetAddress> = listOf(elsewhere)
            override fun bind(socket: Socket) = Unit
            override fun bind(socket: DatagramSocket) = Unit
            override val checksAfterConnect: Boolean get() = true
        }
        val factory = TimedSocketFactory(LIMIT_MS, newSocket = { Socket().also { sockets += it } }, network = { throughVpn })
        assertFailsWith<NoHomeNetworkException> { factory.createSocket() }
        assertTrue(sockets.isEmpty())
        // A bound way still gives one.
        TimedSocketFactory(LIMIT_MS) { plain }.createSocket().use { assertFalse(it.isConnected) }
    }

    /** Connects to [target] whatever address it is asked for, as if the camera were there. */
    private class RedirectedSocket(private val target: SocketAddress) : Socket() {
        override fun connect(endpoint: SocketAddress, timeout: Int) = super.connect(target, timeout)
    }

    @Test
    fun `a VPN that blocks the way stops the attempt before anything is connected`() {
        val factory = TimedSocketFactory(LIMIT_MS) { throw VpnBlocksHomeNetworkException() }
        val error = assertFailsWith<VpnBlocksHomeNetworkException> { factory.createSocket("192.0.2.10", 554) }
        assertTrue(IOException("Source error", error).vpnBlocksHomeNetwork())
        assertFalse(IOException("Source error", error).homeNetworkMissing())
        assertFalse(IOException("Source error", error).cameraUnreachable())
    }

    @Test
    fun `a camera that refuses or has no route is unreachable, as one that does not answer`() {
        assertTrue(IOException("Source error", ConnectException("ECONNREFUSED (Connection refused)")).cameraUnreachable())
        assertTrue(IOException("Source error", NoRouteToHostException("EHOSTUNREACH (No route to host)")).cameraUnreachable())
        assertTrue(ConnectException("EHOSTUNREACH (No route to host)").cameraUnreachable())
        assertTrue(ConnectTimeoutException("no answer", SocketTimeoutException()).cameraUnreachable())
        // A name with two addresses: the first had no route, the last swallowed the connect.
        val timedOut = ConnectTimeoutException("no answer", SocketTimeoutException()).apply {
            addSuppressed(NoRouteToHostException("no route"))
        }
        assertTrue(timedOut.cameraUnreachable())
        assertFalse(UnknownHostException("camera.example").cameraUnreachable())
        assertFalse(IOException("Source error", SocketException("Connection reset")).cameraUnreachable())
        assertFalse(SocketTimeoutException("a read, not the connect").cameraUnreachable())
    }

    @Test
    fun `what the camera sends counts for the session the socket was opened in`() {
        ServerSocket(0, 1, ipv4).use { server ->
            val factory = TimedSocketFactory(LIMIT_MS) { plain }
            val first = SessionTraffic()
            factory.traffic = first
            factory.createSocket(ipv4.hostAddress, server.localPort).use { socket ->
                server.accept().use { camera ->
                    // The next session begins; this socket still belongs to the first one.
                    val next = SessionTraffic()
                    factory.traffic = next
                    camera.getOutputStream().apply { write(ByteArray(1_000) { it.toByte() }); flush() }
                    val input = DataInputStream(socket.getInputStream())
                    input.readFully(ByteArray(1_000))
                    assertEquals(1_000, first.bytesReceived)
                    camera.getOutputStream().apply { write(7); flush() }
                    assertEquals(7, socket.getInputStream().read())
                    assertEquals(1_001, first.bytesReceived)
                    assertEquals(0, next.bytesReceived)
                    assertFalse(first.endedByCamera)
                }
            }
        }
    }

    @Test
    fun `skipped bytes count as received`() {
        ServerSocket(0, 1, ipv4).use { server ->
            val factory = TimedSocketFactory(LIMIT_MS) { plain }
            val traffic = SessionTraffic()
            factory.traffic = traffic
            factory.createSocket(ipv4.hostAddress, server.localPort).use { socket ->
                server.accept().use { camera ->
                    camera.getOutputStream().apply { write(ByteArray(10)); flush() }
                    val input = DataInputStream(socket.getInputStream())
                    var skipped = 0L
                    while (skipped < 4) skipped += input.skip(4 - skipped)
                    input.readFully(ByteArray(6))
                    assertEquals(10, traffic.bytesReceived)
                }
            }
        }
    }

    @Test
    fun `the camera ending the connection is told once, the app closing it is not`() {
        ServerSocket(0, 2, ipv4).use { server ->
            val factory = TimedSocketFactory(LIMIT_MS) { plain }
            val ended = AtomicInteger()
            val traffic = SessionTraffic { ended.incrementAndGet() }
            factory.traffic = traffic
            factory.createSocket(ipv4.hostAddress, server.localPort).use { socket ->
                server.accept().close()
                assertEquals(-1, socket.getInputStream().read())
                assertEquals(-1, socket.getInputStream().read(ByteArray(10), 0, 10))
            }
            assertEquals(1, ended.get())
            assertTrue(traffic.endedByCamera)

            val closedHere = AtomicInteger()
            factory.traffic = SessionTraffic { closedHere.incrementAndGet() }
            val socket = factory.createSocket(ipv4.hostAddress, server.localPort)
            server.accept().use {
                val reading = thread { runCatching { socket.getInputStream().read() } }
                // The reader waits for the camera; the app ends the session itself.
                Thread.sleep(SETTLE_MS)
                socket.close()
                reading.join(LIMIT_MS.toLong())
                assertFalse(reading.isAlive)
            }
            assertEquals(0, closedHere.get())
        }
    }

    @Test
    fun `a connection the camera resets is told as ended`() {
        ServerSocket(0, 1, ipv4).use { server ->
            val factory = TimedSocketFactory(LIMIT_MS) { plain }
            val traffic = SessionTraffic()
            factory.traffic = traffic
            factory.createSocket(ipv4.hostAddress, server.localPort).use { socket ->
                server.accept().apply { setSoLinger(true, 0) }.close()
                assertFailsWith<IOException> {
                    // Some systems report the reset as the end of the stream; then it is told as that.
                    if (socket.getInputStream().read() < 0) throw IOException("end of stream")
                }
            }
            assertTrue(traffic.endedByCamera)
        }
    }

    @Test
    fun `without a session the sockets count nothing and work as plain ones`() {
        ServerSocket(0, 1, ipv4).use { server ->
            TimedSocketFactory(LIMIT_MS) { plain }.createSocket(ipv4.hostAddress, server.localPort).use { socket ->
                server.accept().use { camera ->
                    camera.getOutputStream().apply { write(42); flush() }
                    assertEquals(42, socket.getInputStream().read())
                }
            }
        }
    }

    @Test
    fun `F1 a Basic sign-in that Media3 broke into lines reaches the camera on one line`() {
        val sign = "viewer:" + "p".repeat(70)
        val base64 = java.util.Base64.getEncoder().encodeToString(sign.toByteArray())
        // As Media3 1.11.1 sends it: Android's Base64.DEFAULT, the last line break trimmed.
        val broken = base64.chunked(76).joinToString("\n")
        val request = "DESCRIBE rtsp://192.0.2.10/live RTSP/1.0\r\nCSeq: 2\r\nAuthorization: Basic $broken\r\n\r\n"
        ServerSocket(0, 1, ipv4).use { server ->
            TimedSocketFactory(LIMIT_MS) { plain }.createSocket(ipv4.hostAddress, server.localPort).use { socket ->
                server.accept().use { camera ->
                    socket.getOutputStream().apply { write(request.toByteArray()); flush() }
                    val expected = "DESCRIBE rtsp://192.0.2.10/live RTSP/1.0\r\nCSeq: 2\r\nAuthorization: Basic $base64\r\n\r\n"
                    val read = ByteArray(expected.length).also(DataInputStream(camera.getInputStream())::readFully)
                    assertEquals(expected, read.toString(Charsets.US_ASCII))
                }
            }
        }
    }

    /** Two interleaved RTP packets of two frames, near the wrap of their sequence numbers. */
    private val nearTheWrap: ByteArray = listOf(65_100 to 1, 65_101 to 2).fold(ByteArray(0)) { bytes, (sequence, timestamp) ->
        val packet = ByteArray(20).also {
            it[0] = 0x80.toByte()
            it[1] = 96
            it[2] = (sequence ushr 8).toByte()
            it[3] = sequence.toByte()
            it[7] = timestamp.toByte()
        }
        bytes + byteArrayOf('$'.code.toByte(), 0, 0, packet.size.toByte()) + packet
    }

    private fun sequenceAt(bytes: ByteArray, at: Int): Int = ((bytes[at].toInt() and 0xFF) shl 8) or (bytes[at + 1].toInt() and 0xFF)

    @Test
    fun `the player reads the RTP of a connection renumbered ahead of the wrap, and the session counts every byte`() {
        ServerSocket(0, 1, ipv4).use { server ->
            val jumps = mutableListOf<String>()
            val factory = TimedSocketFactory(LIMIT_MS, onRenumbered = { channel, from, to, firstPacket -> jumps += "$channel $from $to $firstPacket" }) { plain }
            val session = SessionTraffic()
            factory.traffic = session
            factory.createSocket(ipv4.hostAddress, server.localPort).use { socket ->
                server.accept().use { camera ->
                    camera.getOutputStream().apply { write(nearTheWrap); flush() }
                    val read = ByteArray(nearTheWrap.size).also(DataInputStream(socket.getInputStream())::readFully)
                    assertEquals(RtpWrapGuard.RESTART_AT, sequenceAt(read, 6))
                    assertEquals(RtpWrapGuard.RESTART_AT + 1, sequenceAt(read, 30))
                    assertEquals(listOf("0 65100 ${RtpWrapGuard.RESTART_AT} true"), jumps)
                    assertEquals(nearTheWrap.size.toLong(), session.bytesReceived)
                }
            }
        }
    }

    @Test
    fun `without the guard the numbers stay as the camera sent them`() {
        ServerSocket(0, 1, ipv4).use { server ->
            TimedSocketFactory(LIMIT_MS, guardRtp = false) { plain }.createSocket(ipv4.hostAddress, server.localPort).use { socket ->
                server.accept().use { camera ->
                    camera.getOutputStream().apply { write(nearTheWrap); flush() }
                    val read = ByteArray(nearTheWrap.size).also(DataInputStream(socket.getInputStream())::readFully)
                    assertTrue(read.contentEquals(nearTheWrap))
                }
            }
        }
    }

    /**
     * Runs [test] with a port at which connects get no answer. A listening socket that never
     * accepts answers until its queue is full. Linux then drops further attempts without an
     * answer, like an address that swallows the packets. Other systems refuse them instead;
     * there is nothing to test then.
     */
    private fun blackHole(test: (port: Int) -> Unit) {
        ServerSocket(0, 1, loopback).use { server ->
            val address = InetSocketAddress(loopback, server.localPort)
            val queued = mutableListOf<Socket>()
            try {
                val blackHole = (1..MAX_QUEUE).any {
                    val socket = Socket()
                    try {
                        socket.connect(address, PROBE_MS)
                        queued += socket
                        false
                    } catch (e: SocketTimeoutException) {
                        socket.close()
                        true
                    } catch (e: IOException) {
                        socket.close()
                        false
                    }
                }
                assumeTrue(blackHole, "this system refuses a full queue instead of dropping the attempt")
                test(server.localPort)
            } finally {
                queued.forEach { it.close() }
            }
        }
    }

    private companion object {
        const val LIMIT_MS = 1_000
        const val MARGIN_MS = 4_000
        const val TOLERANCE_MS = 50
        const val SHARE_TOLERANCE_MS = 700
        const val NANOS_PER_MS = 1_000_000L
        const val PROBE_MS = 500
        const val MAX_QUEUE = 20
        const val SETTLE_MS = 200L
    }
}
