package io.github.sanieldous.napreceiver

import android.Manifest
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.camera.ConnectionTestResult
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.stream.RtspUrl
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.playback.ConnectionTester
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * F1, spec 16.2: a camera that asks for the password itself (Basic, RFC 7617) and reads its
 * requests strictly, as RTSP writes them (RFC 2326, 4): every line ends with CR LF. Media3 1.11.1
 * encodes the Basic sign-in with Android's `Base64.DEFAULT`, which breaks a line after 76
 * characters; from 58 bytes of `user:password` on, the `Authorization` header went out over two
 * lines and such a camera refused it. The app now sends it on one line.
 *
 * The [StrictBasicCamera] stands on a port of the phone in front of the test camera: it asks the
 * app for its own account, answers 400 to a head with a lone LF or CR in it, checks the Base64 with
 * the strict decoder, and signs in at the test camera with the test camera's own account.
 */
@RunWith(AndroidJUnit4::class)
class BasicSignInE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String = InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private var camera: StrictBasicCamera? = null
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun setUp() {
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        Cleanup.clearStores(context)
        SettingsStore(context).save(SHORT)
        SetupMarker(context).finished = true
        MonitorMode.notice = ""
        DiagnosticLog.clear()
        val test = Uri.parse(cameraUrl)
        val (user, password) = checkNotNull(RtspUrl.credentialsIn(cameraUrl)) { "the test camera has an account" }
        camera = StrictBasicCamera(checkNotNull(test.host), test.port.takeIf { it > 0 } ?: RTSP_PORT, user, password, test.path.orEmpty())
        // The app must be on screen, otherwise Android does not let it start the service.
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    @After
    fun tearDown() {
        try {
            Cleanup.stopMonitoring(context)
        } finally {
            try {
                camera?.close()
                scenario?.close()
            } finally {
                Cleanup.clearStores(context)
                MonitorMode.notice = ""
            }
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    /**
     * The connection test passes with `user:password` of 57 bytes (one line of Base64, as before)
     * and of 58 and 71 bytes (two lines in Media3's encoding), each request on lines of CR LF.
     */
    @Test
    fun theConnectionTestSignsInWithBasicAtEveryLengthOfThePassword() {
        val camera = camera()
        for (bytes in listOf(57, 58, LONG_BYTES)) {
            val password = passwordFor(bytes)
            camera.account = USER to password
            val before = camera.signedIn.get()
            val result = runBlocking { withContext(Dispatchers.Main) { ConnectionTester(context).test(camera.url(USER, password)) } }
            assertEquals("no malformed request at $bytes bytes: ${camera.malformed}", 0, camera.malformed.size)
            assertTrue("at $bytes bytes: $result", result is ConnectionTestResult.Reachable)
            assertTrue("the app signed in with Basic at $bytes bytes", camera.signedIn.get() > before)
        }
        assertTrue("the camera asked for the sign-in", camera.refused.get() > 0)
    }

    /**
     * Monitoring with the long password: connected, the test tone arrives, the first keep-alive of
     * the session (Media3 sends it after half the session's timeout, about 30 s) is signed in and
     * well-formed too, or the camera would end the session a minute later; and after a dropped
     * connection the app signs in again by itself (F16). Neither the password nor its Base64, whole
     * or in the lines of 76 characters Media3 asks Android for, is in the diagnostic log (F4).
     */
    @Test
    fun monitoringWithALongPasswordConnectsAndSignsInAgain() {
        val camera = camera()
        val password = passwordFor(LONG_BYTES)
        camera.account = USER to password
        // The detailed log keeps the RTSP exchange, with its Authorization headers.
        SettingsStore(context).save(SHORT.copy(diagnosticLog = true))
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, camera.url(USER, password), ""))
        waitUntil("state is CONNECTED", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        assertToneArrives()
        assertTrue("the detailed log is on", DiagnosticLog.verbose)

        waitUntil("a keep-alive signed in", KEEP_ALIVE_MS) { camera.keepAlives.get() > 0 }
        assertEquals("no malformed request up to the keep-alive: ${camera.malformed}", 0, camera.malformed.size)

        val opened = camera.opened.get()
        camera.dropAll()
        waitUntil("a new connection signed in", CONNECT_MS) {
            camera.opened.get() > opened && MonitorMode.state == WatchdogState.CONNECTED
        }
        assertToneArrives()
        assertEquals("no malformed request: ${camera.malformed}", 0, camera.malformed.size)
        assertTrue("the RTSP exchange is in the log", "Authorization" in DiagnosticLog.text())
        assertNothingSecretInTheLog(password)
    }

    private fun assertNothingSecretInTheLog(password: String) {
        val log = DiagnosticLog.text()
        val basic = Base64.getEncoder().encodeToString("$USER:$password".toByteArray(Charsets.UTF_8))
        val secrets = listOf(password, "$USER:$password", basic, basic.trimEnd('=')) + basic.chunked(BASE64_LINE)
        val found = secrets.count { it in log }
        assertEquals("F4: no form of the credentials in the log (found $found, not shown)", 0, found)
    }

    private fun assertToneArrives() {
        val meter = checkNotNull(MonitorMode.levelMeter) { "the service publishes its level meter" }
        meter.probeHz = TONE_HZ
        waitUntil("the test tone arrives", TONE_MS) { meter.probeDbfs in TONE_LEVEL_DBFS }
        val buffers = meter.totalBuffers
        SystemClock.sleep(LISTEN_MS)
        assertTrue("sound keeps coming", meter.totalBuffers > buffers)
    }

    private fun camera(): StrictBasicCamera = checkNotNull(camera)

    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MS)
        }
        throw AssertionError(
            "timed out waiting until $what; state ${MonitorMode.state}, cause \"${MonitorMode.causeText}\", " +
                "malformed requests ${camera?.malformed}; log:\n" + DiagnosticLog.text().lines().takeLast(LOG_LINES).joinToString("\n"),
        )
    }

    /**
     * A camera with an account of its own, in front of the test camera at [upstreamHost]. Each
     * request of the app is read up to the CR LF CR LF that ends its head. A head with a lone LF or
     * CR, or with a line that is no header, is answered with 400, as a strict camera does. A request
     * without the right Basic sign-in for [account] (decoded with the strict decoder, which refuses
     * any line break) gets 401; one with it goes on with the test camera's own account. What the
     * test camera answers passes as it is.
     */
    private class StrictBasicCamera(
        private val upstreamHost: String,
        private val upstreamPort: Int,
        upstreamUser: String,
        upstreamPassword: String,
        private val path: String,
    ) : AutoCloseable {

        /** The user name and password the app must sign in with. */
        @Volatile
        var account: Pair<String, String> = "" to ""

        val signedIn = AtomicInteger()
        val refused = AtomicInteger()
        val opened = AtomicInteger()

        /** Signed-in OPTIONS requests on a connection after its PLAY: Media3's keep-alive. */
        val keepAlives = AtomicInteger()

        /** What was wrong with each request answered with 400, without the request itself. */
        val malformed = CopyOnWriteArrayList<String>()

        private val upstreamAuthorization =
            "Basic " + Base64.getEncoder().encodeToString("$upstreamUser:$upstreamPassword".toByteArray(Charsets.UTF_8))
        private val server = ServerSocket(0, LISTEN_QUEUE, InetAddress.getByName(LOOPBACK))
        private val sockets = CopyOnWriteArrayList<Socket>()
        private val threads = CopyOnWriteArrayList<Thread>()

        init {
            start("basic-camera-accept") {
                while (!server.isClosed) {
                    val client = runCatching { server.accept() }.getOrNull() ?: continue
                    opened.incrementAndGet()
                    sockets += client
                    start("basic-camera-open") { open(client) }
                }
            }
        }

        /** The address of this camera with [user] and [password], percent-encoded as the app puts them. */
        fun url(user: String, password: String): String =
            "rtsp://${Uri.encode(user)}:${Uri.encode(password)}@$LOOPBACK:${server.localPort}$path"

        /** Ends every connection: the camera dropped them. */
        fun dropAll() {
            sockets.forEach { closeQuietly(it) }
            sockets.clear()
        }

        override fun close() {
            closeQuietly(server)
            dropAll()
            threads.forEach { it.join(CLOSE_MS) }
        }

        private fun start(name: String, body: () -> Unit) {
            threads += thread(name = name, isDaemon = true) {
                try {
                    body()
                } catch (_: IOException) {
                    // A connection that ended.
                }
            }
        }

        private fun open(client: Socket) {
            val upstream = Socket()
            sockets += upstream
            try {
                upstream.connect(InetSocketAddress(upstreamHost, upstreamPort), SOCKET_MS)
            } catch (_: IOException) {
                closeQuietly(client)
                return
            }
            start("basic-camera-answers") {
                try {
                    // The answers of the test camera and those of this camera never interleave.
                    val buffer = ByteArray(BUFFER_BYTES)
                    val input = upstream.getInputStream()
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        synchronized(client) { client.getOutputStream().apply { write(buffer, 0, read); flush() } }
                    }
                } finally {
                    closeQuietly(client)
                    closeQuietly(upstream)
                }
            }
            try {
                val input = client.getInputStream()
                var played = false
                while (true) {
                    val head = head(input) ?: break
                    val body = ByteArray(contentLength(head)).also { readFully(input, it) }
                    val answer = answerTo(head)
                    if (answer != null) {
                        synchronized(client) { client.getOutputStream().apply { write(answer); flush() } }
                        continue
                    }
                    if (played && head.startsWith("OPTIONS ")) keepAlives.incrementAndGet()
                    if (head.startsWith("PLAY ")) played = true
                    val signed = head.split("\r\n").map { if (isAuthorization(it)) "Authorization: $upstreamAuthorization" else it }
                    upstream.getOutputStream().apply {
                        write((signed.joinToString("\r\n") + "\r\n\r\n").toByteArray(Charsets.UTF_8) + body)
                        flush()
                    }
                }
            } finally {
                closeQuietly(client)
                closeQuietly(upstream)
            }
        }

        /** The answer of this camera to a request it does not pass on, or null to pass it on. */
        private fun answerTo(head: String): ByteArray? {
            val cseq = CSEQ.find(head)?.groupValues?.get(1) ?: "0"
            val problem = when {
                Regex("(?<!\r)\n").containsMatchIn(head) -> "a lone LF in the head"
                Regex("\r(?!\n)").containsMatchIn(head) -> "a lone CR in the head"
                head.split("\r\n").drop(1).any { !HEADER.matches(it) } -> "a line that is no header"
                else -> null
            }
            if (problem != null) {
                malformed += problem
                return "RTSP/1.0 400 Bad Request\r\nCSeq: $cseq\r\n\r\n".toByteArray(Charsets.US_ASCII)
            }
            val value = head.split("\r\n").drop(1).firstOrNull(::isAuthorization)?.substringAfter(':')?.trim()
            val (user, password) = account
            val right = value != null && value.startsWith(BASIC) && runCatching {
                String(Base64.getDecoder().decode(value.removePrefix(BASIC)), Charsets.UTF_8)
            }.getOrNull() == "$user:$password"
            if (right) {
                signedIn.incrementAndGet()
                return null
            }
            refused.incrementAndGet()
            return "RTSP/1.0 401 Unauthorized\r\nCSeq: $cseq\r\nWWW-Authenticate: Basic realm=\"$REALM\"\r\n\r\n"
                .toByteArray(Charsets.US_ASCII)
        }

        /** Closing a socket that is already gone may fail; that is the end of it. */
        private fun closeQuietly(closeable: java.io.Closeable) {
            try {
                closeable.close()
            } catch (_: IOException) {
            }
        }

        private fun isAuthorization(line: String) = line.startsWith("Authorization:", ignoreCase = true)

        /** The head of the next request without its CR LF CR LF; null at the end of the connection. */
        private fun head(input: InputStream): String? {
            val bytes = ByteArrayOutputStream()
            while (true) {
                val next = input.read()
                if (next < 0) {
                    if (bytes.size() == 0) return null
                    throw EOFException()
                }
                bytes.write(next)
                if (bytes.size() > MAX_HEAD_BYTES) throw IOException("an RTSP head without end")
                val array = bytes.toByteArray()
                val size = array.size
                if (size >= 4 && array[size - 4] == CR && array[size - 3] == LF && array[size - 2] == CR && array[size - 1] == LF) {
                    return String(array, 0, size - 4, Charsets.UTF_8)
                }
            }
        }

        private fun contentLength(head: String): Int =
            CONTENT_LENGTH.find(head)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 0..MAX_HEAD_BYTES } ?: 0

        private fun readFully(input: InputStream, into: ByteArray) {
            var at = 0
            while (at < into.size) {
                val read = input.read(into, at, into.size - at)
                if (read < 0) throw EOFException()
                at += read
            }
        }

        private companion object {
            const val BASIC = "Basic "
            const val REALM = "NapReceiver strict camera"
            const val CR = '\r'.code.toByte()
            const val LF = '\n'.code.toByte()
            const val MAX_HEAD_BYTES = 16 * 1024
            const val BUFFER_BYTES = 16 * 1024
            val CSEQ = Regex("""(?im)^CSeq:\s*(\d+)""")
            val CONTENT_LENGTH = Regex("""(?im)^Content-Length:\s*(\d+)""")
            val HEADER = Regex("""[!-9;-~]+:.*""")
        }
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"

        const val RTSP_PORT = 554
        const val USER = "viewer"

        /** 7 bytes of `viewer:` and a password of 64 characters: two lines of Media3's Base64. */
        const val LONG_BYTES = 71
        const val BASE64_LINE = 76

        /** A password that makes `viewer:password` [bytes] long, of letters and digits. */
        fun passwordFor(bytes: Int): String {
            val letters = "Lz7qW2mXc9RkT4vNb8YhJ3sFd6GpA1eU0oKiS5"
            return (0 until bytes - USER.length - 1).map { letters[it % letters.length] }.joinToString("")
        }

        const val LOOPBACK = "127.0.0.1"
        const val LISTEN_QUEUE = 50
        const val SOCKET_MS = 5_000
        const val CLOSE_MS = 5_000L
        const val TONE_HZ = 1000.0

        /** ffmpeg's sine source has an amplitude of 1/8, which is -18 dBFS. */
        val TONE_LEVEL_DBFS = -24.0..-12.0
        const val CONNECT_MS = 30_000L
        const val TONE_MS = 10_000L

        /** Media3's keep-alive comes after half the session's timeout, by default 30 s. */
        const val KEEP_ALIVE_MS = 60_000L
        const val LISTEN_MS = 3_000L
        const val POLL_MS = 100L
        const val LOG_LINES = 40
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        val SHORT = AppSettings(detectionTimeSeconds = 3, gracePeriodSeconds = 10, maxReconnectDelaySeconds = 5)
    }
}
