package io.github.sanieldous.napreceiver.core.stream

import io.github.sanieldous.napreceiver.core.reconnect.FailureKind
import io.github.sanieldous.napreceiver.core.watchdog.RejectReason
import java.io.IOException
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** F4b: RTSP over TLS through [TimedSocketFactory] with a [CameraTls]. */
class CameraTlsTest {

    private val ipv4: InetAddress = InetAddress.getByName("127.0.0.1")
    private val elsewhere: InetAddress = InetAddress.getByName("192.0.2.10")

    private class PlainNetwork(private val addresses: List<InetAddress>) : CameraNetwork {
        override fun resolve(host: String): List<InetAddress> = addresses
        override fun bind(socket: Socket) = Unit
        override fun bind(socket: DatagramSocket) = Unit
    }

    private fun factory(tls: CameraTls, limitMs: Int = LIMIT_MS) =
        TimedSocketFactory(connectTimeoutMs = limitMs, guardRtp = false, tls = tls) { PlainNetwork(listOf(ipv4)) }

    /**
     * A camera with RTSPS: shows [keys], then reads one request line and answers it. What it read
     * is in [received]; null if the client never sent a byte of RTSP.
     */
    private class TlsCamera(keys: TestCertificates.TestKeys, protocols: Array<String>? = null) : AutoCloseable {
        private val server = (keys.serverContext().serverSocketFactory.createServerSocket(0, 5, InetAddress.getByName("127.0.0.1")) as SSLServerSocket)
            .apply { protocols?.let { enabledProtocols = it } }
        val port: Int get() = server.localPort
        val received = AtomicReference<String?>(null)

        /** The second line of the request, read up to its LF as a lenient camera does. */
        val secondLine = AtomicReference<String?>(null)
        val errors = CopyOnWriteArrayList<Throwable>()
        private val worker = thread(isDaemon = true) {
            while (!server.isClosed) {
                val client = try {
                    server.accept() as SSLSocket
                } catch (_: IOException) {
                    break
                }
                client.use {
                    try {
                        it.soTimeout = 5_000
                        val reader = it.inputStream.bufferedReader()
                        val line = reader.readLine()
                        received.set(line)
                        if (line != null) {
                            secondLine.set(reader.readLine())
                            it.outputStream.write("RTSP/1.0 200 OK\r\nCSeq: 1\r\n\r\n".toByteArray())
                            it.outputStream.flush()
                        }
                    } catch (e: IOException) {
                        errors += e
                    }
                }
            }
        }

        override fun close() {
            server.close()
            worker.join(5_000)
        }
    }

    private fun Socket.ask(): String {
        outputStream.write("OPTIONS rtsp://192.0.2.10:322/cam RTSP/1.0\r\nCSeq: 1\r\n\r\n".toByteArray())
        outputStream.flush()
        return inputStream.bufferedReader().readLine()
    }

    @Test
    fun `a camera without a remembered certificate is refused with its fingerprint, before a byte of RTSP`() {
        TlsCamera(TestCertificates.camera).use { camera ->
            val error = assertFailsWith<CertificateNotConfirmedException> {
                factory(CameraTls()).createSocket(ipv4.hostAddress, camera.port)
            }
            assertEquals(TestCertificates.camera.fingerprint, error.fingerprint)
            assertEquals(TlsProblem.NOT_CONFIRMED, IOException("Source error", error).tlsProblem())
            assertEquals(TestCertificates.camera.fingerprint, IOException("Source error", error).refusedCertificate())
            Thread.sleep(SETTLE_MS)
            assertNull(camera.received.get())
        }
    }

    @Test
    fun `the remembered certificate is accepted, and the stream is read decrypted and counted`() {
        TlsCamera(TestCertificates.camera).use { camera ->
            val peers = mutableListOf<TlsPeer>()
            val tls = CameraTls(TestCertificates.camera.fingerprint, onSecured = { peers += it })
            val traffic = SessionTraffic()
            val factory = factory(tls).also { it.traffic = traffic }
            factory.createSocket("camera.local", camera.port).use { socket ->
                assertEquals("RTSP/1.0 200 OK", socket.ask())
                assertTrue(socket.isConnected)
            }
            assertEquals("OPTIONS rtsp://192.0.2.10:322/cam RTSP/1.0", camera.received.get())
            // The decrypted answer, not the TLS records: what the player reads.
            assertTrue(traffic.bytesReceived >= "RTSP/1.0 200 OK\r\n".length, "${traffic.bytesReceived} bytes")
            assertTrue(traffic.bytesReceived < 200, "${traffic.bytesReceived} bytes: the encrypted ones were counted")
            val peer = peers.single()
            assertEquals(TestCertificates.camera.fingerprint, peer.fingerprint)
            assertFalse(peer.trustedBySystem)
            assertTrue(peer.protocol == "TLSv1.3" || peer.protocol == "TLSv1.2", peer.protocol)
        }
    }

    @Test
    fun `F1 over TLS too a Basic sign-in that Media3 broke into lines goes out on one line`() {
        TlsCamera(TestCertificates.camera).use { camera ->
            val base64 = java.util.Base64.getEncoder().encodeToString(("viewer:" + "p".repeat(70)).toByteArray())
            // As Media3 1.11.1 sends it: Android's Base64.DEFAULT, the last line break trimmed.
            val broken = base64.chunked(76).joinToString("\n")
            factory(CameraTls(TestCertificates.camera.fingerprint)).createSocket("camera.local", camera.port).use { socket ->
                socket.outputStream.write("OPTIONS rtsp://192.0.2.10:322/cam RTSP/1.0\r\nAuthorization: Basic $broken\r\n\r\n".toByteArray())
                socket.outputStream.flush()
                assertEquals("RTSP/1.0 200 OK", socket.inputStream.bufferedReader().readLine())
            }
            assertEquals("Authorization: Basic $base64", camera.secondLine.get())
        }
    }

    @Test
    fun `another certificate than the remembered one is refused and named`() {
        TlsCamera(TestCertificates.other).use { camera ->
            val tls = CameraTls(TestCertificates.camera.fingerprint)
            val error = assertFailsWith<CertificateChangedException> { factory(tls).createSocket(ipv4.hostAddress, camera.port) }
            assertEquals(TestCertificates.other.fingerprint, error.fingerprint)
            assertEquals(TestCertificates.camera.fingerprint, error.remembered)
            assertEquals(TlsProblem.CHANGED, error.tlsProblem())
            assertEquals(FailureKind.CERTIFICATE, FailureKind.of(IOException("Source error", error)))
            assertEquals(RejectReason.CERTIFICATE_CHANGED, RejectReason.ofTls(IOException("Source error", error)))
            Thread.sleep(SETTLE_MS)
            assertNull(camera.received.get())
        }
    }

    @Test
    fun `a remembered certificate whose time ran out is still the same certificate`() {
        TlsCamera(TestCertificates.expired).use { camera ->
            val tls = CameraTls(TestCertificates.expired.fingerprint)
            factory(tls).createSocket(ipv4.hostAddress, camera.port).use { assertEquals("RTSP/1.0 200 OK", it.ask()) }
        }
    }

    @Test
    fun `a certificate Android trusts for the host needs no question and is not remembered`() {
        TlsCamera(TestCertificates.signed).use { camera ->
            val peers = mutableListOf<TlsPeer>()
            val tls = CameraTls(systemTrust = trusting(TestCertificates.authority.certificate), onSecured = { peers += it })
            factory(tls).createSocket("camera.example", camera.port).use { assertEquals("RTSP/1.0 200 OK", it.ask()) }
            assertTrue(peers.single().trustedBySystem)
            // For another host name the same certificate is not trusted, and the question comes.
            assertFailsWith<CertificateNotConfirmedException> {
                factory(tls).createSocket("other.example", camera.port)
            }
        }
    }

    @Test
    fun `with a remembered certificate another one is refused as changed even if Android trusts it`() {
        TlsCamera(TestCertificates.signed).use { camera ->
            val peers = mutableListOf<TlsPeer>()
            val tls = CameraTls(TestCertificates.camera.fingerprint, trusting(TestCertificates.authority.certificate), onSecured = { peers += it })
            val error = assertFailsWith<CertificateChangedException> { factory(tls).createSocket("camera.example", camera.port) }
            assertEquals(TestCertificates.signed.fingerprint, error.fingerprint)
            assertEquals(TestCertificates.camera.fingerprint, error.remembered)
            assertTrue(peers.isEmpty())
            assertNull(camera.received.get(), "no RTSP before the decision")
        }
    }

    @Test
    fun `a self-signed certificate is not trusted by the system rule`() {
        TlsCamera(TestCertificates.camera).use { camera ->
            val tls = CameraTls(systemTrust = trusting(TestCertificates.authority.certificate))
            assertFailsWith<CertificateNotConfirmedException> { factory(tls).createSocket("camera", camera.port) }
        }
    }

    @Test
    fun `a system trust that fails is no trust`() {
        TlsCamera(TestCertificates.camera).use { camera ->
            val tls = CameraTls(systemTrust = { _, _, _, _ -> throw IllegalStateException("broken trust store") })
            assertFailsWith<CertificateNotConfirmedException> { factory(tls).createSocket("camera", camera.port) }
        }
    }

    @Test
    fun `a port with plain RTSP is told apart`() {
        ServerSocket(0, 1, ipv4).use { server ->
            val answering = thread(isDaemon = true) {
                runCatching {
                    server.accept().use { client ->
                        client.getInputStream().read(ByteArray(512))
                        client.getOutputStream().write("RTSP/1.0 400 Bad Request\r\nCSeq: 0\r\n\r\n".toByteArray())
                        client.getOutputStream().flush()
                        Thread.sleep(SETTLE_MS)
                    }
                }
            }
            val error = assertFailsWith<TlsHandshakeException> {
                factory(CameraTls(TestCertificates.camera.fingerprint)).createSocket(ipv4.hostAddress, server.localPort)
            }
            assertTrue(error.plainServer, "$error")
            assertEquals(TlsProblem.PLAIN_SERVER, error.tlsProblem())
            assertEquals(FailureKind.TLS, FailureKind.of(error))
            assertEquals(RejectReason.TLS_FAILED, RejectReason.ofTls(error))
            answering.join(5_000)
        }
    }

    @Test
    fun `a camera that ends the connection during the handshake is a lost connection, retried like a plain one`() {
        ServerSocket(0, 1, ipv4).use { server ->
            val closing = thread(isDaemon = true) {
                runCatching { server.accept().use { it.getInputStream().read(ByteArray(64)) } }
            }
            val error = assertFailsWith<IOException> {
                factory(CameraTls(TestCertificates.camera.fingerprint)).createSocket(ipv4.hostAddress, server.localPort)
            }
            assertTrue(error.anyInChain { it is TlsConnectionLostException }, "$error")
            assertNull(error.tlsProblem(), "$error")
            assertNull(RejectReason.ofTls(error), "no reason to give up")
            assertEquals(FailureKind.PLAYER_ERROR, FailureKind.of(error))
            closing.join(5_000)
        }
    }

    @Test
    fun `a camera that resets the connection during the handshake is a lost connection`() {
        ServerSocket(0, 1, ipv4).use { server ->
            val resetting = thread(isDaemon = true) {
                runCatching {
                    server.accept().let {
                        it.getInputStream().read(ByteArray(64))
                        it.setSoLinger(true, 0)
                        it.close()
                    }
                }
            }
            val error = assertFailsWith<IOException> {
                factory(CameraTls(TestCertificates.camera.fingerprint)).createSocket(ipv4.hostAddress, server.localPort)
            }
            assertNull(error.tlsProblem(), "$error")
            assertNull(RejectReason.ofTls(error))
            resetting.join(5_000)
        }
    }

    @Test
    fun `a camera that drips its handshake cannot stretch the time limit`() {
        ServerSocket(0, 1, ipv4).use { server ->
            val dripping = thread(isDaemon = true) {
                runCatching {
                    server.accept().use { client ->
                        client.getInputStream().read(ByteArray(512))
                        // The head of a TLS handshake record of 12 kB, then one byte every 100 ms:
                        // every read gets something long before its own time limit.
                        val out = client.getOutputStream()
                        out.write(byteArrayOf(0x16, 0x03, 0x03, 0x30, 0x00))
                        out.flush()
                        repeat(DRIP_BYTES) {
                            Thread.sleep(DRIP_MS)
                            out.write(0x02)
                            out.flush()
                        }
                    }
                }
            }
            val startedAt = System.nanoTime()
            val error = assertFailsWith<IOException> {
                factory(CameraTls(TestCertificates.camera.fingerprint)).createSocket(ipv4.hostAddress, server.localPort)
            }
            val tookMs = (System.nanoTime() - startedAt) / 1_000_000
            assertTrue(error.connectTimedOut(), "$error")
            assertTrue(tookMs < LIMIT_MS + 1_500, "took $tookMs ms")
            server.close()
            dripping.interrupt()
        }
    }

    @Test
    fun `a camera that never answers the handshake times out within the limit`() {
        ServerSocket(0, 1, ipv4).use { server ->
            val silent = thread(isDaemon = true) { runCatching { server.accept().use { Thread.sleep(LIMIT_MS * 3L) } } }
            val startedAt = System.nanoTime()
            val error = assertFailsWith<IOException> {
                factory(CameraTls(TestCertificates.camera.fingerprint)).createSocket(ipv4.hostAddress, server.localPort)
            }
            val tookMs = (System.nanoTime() - startedAt) / 1_000_000
            assertTrue(error.connectTimedOut(), "$error")
            assertEquals(FailureKind.TIMEOUT, FailureKind.of(error))
            assertTrue(tookMs < LIMIT_MS + 1_500, "took $tookMs ms")
            server.close()
            silent.interrupt()
        }
    }

    @Test
    fun `a camera that offers only old TLS is refused with its alert`() {
        ServerSocket(0, 1, ipv4).use { server ->
            // What a camera that speaks only TLS 1.1 or older answers: a fatal alert "protocol_version".
            val refusing = thread(isDaemon = true) {
                runCatching {
                    server.accept().use { client ->
                        client.getInputStream().read(ByteArray(512))
                        client.getOutputStream().write(byteArrayOf(0x15, 0x03, 0x01, 0x00, 0x02, 0x02, 0x46))
                        client.getOutputStream().flush()
                        Thread.sleep(SETTLE_MS)
                    }
                }
            }
            val error = assertFailsWith<IOException> {
                factory(CameraTls(TestCertificates.camera.fingerprint)).createSocket(ipv4.hostAddress, server.localPort)
            }
            assertEquals(TlsProblem.HANDSHAKE_FAILED, error.tlsProblem(), "$error")
            assertEquals(RejectReason.TLS_FAILED, RejectReason.ofTls(error))
            refusing.join(5_000)
        }
    }

    @Test
    fun `N4a the TLS goes over the socket that was bound and checked, and nothing goes out without the way`() {
        TlsCamera(TestCertificates.camera).use { camera ->
            val events = CopyOnWriteArrayList<String>()
            val sockets = mutableListOf<Socket>()
            val network = object : CameraNetwork {
                override fun resolve(host: String): List<InetAddress> = listOf(elsewhere).also { events += "resolve" }
                override fun bind(socket: Socket) {
                    events += "bind ${sockets.indexOf(socket)}"
                }
                override fun bind(socket: DatagramSocket) = Unit
                override fun checkConnected(socket: Socket) {
                    events += "check ${sockets.indexOf(socket)} connected=${socket.isConnected}"
                }
            }
            val tls = CameraTls(TestCertificates.camera.fingerprint, onSecured = { events += "secured" })
            val factory = TimedSocketFactory(
                LIMIT_MS,
                newSocket = { error("a TLS camera gets no plain socket that reads for the player") },
                network = { network },
                tls = tls,
                plainSocket = { RedirectedSocket(InetSocketAddress(ipv4, camera.port), events).also { sockets += it } },
            )
            factory.createSocket("camera.local", 322).use { socket ->
                assertEquals("RTSP/1.0 200 OK", socket.ask())
                // The encrypted connection is the one that was bound and checked.
                assertEquals(sockets.single().localPort, socket.localPort)
            }
            assertEquals(listOf("resolve", "bind 0", "connect", "check 0 connected=true", "secured"), events)

            // Without a way nothing is connected; with a way that went elsewhere the socket is
            // closed before the TLS begins.
            assertFailsWith<NoHomeNetworkException> {
                TimedSocketFactory(LIMIT_MS, newSocket = { Socket() }, network = { null }, tls = tls).createSocket("camera.local", 322)
            }
            val refusing = object : CameraNetwork by network {
                override fun checkConnected(socket: Socket) = throw NoHomeNetworkException()
            }
            sockets.clear()
            assertFailsWith<NoHomeNetworkException> {
                TimedSocketFactory(
                    LIMIT_MS,
                    newSocket = { Socket() },
                    network = { refusing },
                    tls = tls,
                    plainSocket = { RedirectedSocket(InetSocketAddress(ipv4, camera.port), events).also { sockets += it } },
                ).createSocket("camera.local", 322)
            }
            assertTrue(sockets.single().isClosed)
        }
    }

    @Test
    fun `a TLS camera that refuses at one address is not asked at the next`() {
        TlsCamera(TestCertificates.other).use { camera ->
            val connects = CopyOnWriteArrayList<String>()
            val factory = TimedSocketFactory(
                LIMIT_MS,
                newSocket = { Socket() },
                network = { PlainNetwork(listOf(elsewhere, elsewhere)) },
                tls = CameraTls(TestCertificates.camera.fingerprint),
                plainSocket = { RedirectedSocket(InetSocketAddress(ipv4, camera.port), connects) },
            )
            assertFailsWith<CertificateChangedException> { factory.createSocket("camera.local", 322) }
            assertEquals(listOf("connect"), connects)
        }
    }

    /** Connects to [target] whatever address it is asked for, as if the camera were there. */
    private class RedirectedSocket(private val target: SocketAddress, private val events: MutableList<String>) : Socket() {
        override fun connect(endpoint: SocketAddress, timeout: Int) {
            events += "connect"
            super.connect(target, timeout)
        }
    }

    /** The trust of a system whose store holds [authority], with the host name checked as HTTPS does. */
    private fun trusting(authority: X509Certificate): SystemTrust {
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("authority", authority)
        }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
            .trustManagers.filterIsInstance<X509TrustManager>().single()
        return SystemTrust { chain, authType, host, _ ->
            runCatching {
                trust.checkServerTrusted(chain, if (authType == "GENERIC") "ECDHE_ECDSA" else authType)
                chain.first().subjectAlternativeNames.orEmpty().any { it[1] == host }
            }.getOrDefault(false)
        }
    }

    @Test
    fun `fingerprints are stored as hex and shown as browsers show them`() {
        val hex = "00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff"
        assertEquals(hex, CertificateFingerprint.normalized(hex.uppercase().chunked(2).joinToString(":")))
        assertEquals(hex, CertificateFingerprint.normalized(" $hex "))
        assertNull(CertificateFingerprint.normalized("00:11"))
        assertNull(CertificateFingerprint.normalized(hex.dropLast(1) + "g"))
        assertEquals(
            "00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:FF\n00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:FF",
            CertificateFingerprint.display(hex),
        )
        assertEquals(hex.uppercase().chunked(2).joinToString(":"), CertificateFingerprint.display(hex, lines = 1))
        assertEquals("", CertificateFingerprint.display("nonsense"))
        assertEquals("00:11:22:33…", CertificateFingerprint.short(hex))
        assertEquals("none", CertificateFingerprint.short(""))
        // A remembered fingerprint that is no fingerprint counts as none.
        assertEquals("", CameraTls("nonsense").pin)
        assertEquals(hex, CameraTls(hex.uppercase()).pin)
        // SHA-256 of the whole certificate, as `openssl x509 -fingerprint -sha256` gives it.
        val certificate = TestCertificates.camera.certificate
        assertContentEquals(
            java.security.MessageDigest.getInstance("SHA-256").digest(certificate.encoded),
            TestCertificates.camera.fingerprint.chunked(2).map { it.toInt(16).toByte() }.toByteArray(),
        )
    }

    @Test
    fun `errors that are no TLS problem are none`() {
        assertNull(IOException("Source error", SocketTimeoutException()).tlsProblem())
        assertNull(IOException("x").refusedCertificate())
        assertNull(RejectReason.ofTls(IOException("x")))
        assertEquals(TlsProblem.HANDSHAKE_FAILED, TlsHandshakeException("x", plainServer = false).tlsProblem())
        assertNull(TlsHandshakeException("x", plainServer = false).refusedCertificate())
        assertEquals(RejectReason.CERTIFICATE_NOT_CONFIRMED, RejectReason.ofTls(CertificateNotConfirmedException("ab".repeat(32))))
    }

    private companion object {
        const val LIMIT_MS = 2_000
        const val SETTLE_MS = 300L
        const val DRIP_MS = 100L
        const val DRIP_BYTES = 50
    }
}
