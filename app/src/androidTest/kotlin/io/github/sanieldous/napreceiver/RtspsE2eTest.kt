package io.github.sanieldous.napreceiver

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.camera.AcceptedCertificate
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.ConnectionFailure
import io.github.sanieldous.napreceiver.core.camera.ConnectionTestResult
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.discovery.PickedAddress
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.settings.CameraSettings
import io.github.sanieldous.napreceiver.core.start.DeviceState
import io.github.sanieldous.napreceiver.core.stream.CertificateFingerprint
import io.github.sanieldous.napreceiver.core.stream.RtspUrl
import io.github.sanieldous.napreceiver.core.stream.TlsProblem
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.CameraStore
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.device.DeviceChecks
import io.github.sanieldous.napreceiver.playback.ConnectionTester
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.cert.X509Certificate
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * F4b, N4a: `rtsps://` against the test camera of `e2e/start-camera.sh`, which serves RTSP over
 * TLS at port 8322 with one self-signed certificate and, as a second server that pulls the same
 * stream, at port 8323 with another one. Both key pairs are made at the start of each run and are
 * never part of the repository. A relay on the phone stands in for the camera's address and
 * switches between the two servers: a camera that suddenly shows another certificate.
 */
@RunWith(AndroidJUnit4::class)
class RtspsE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val arguments = InstrumentationRegistry.getArguments()
    private val plainUrl: String = arguments.getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private val host: String = checkNotNull(Uri.parse(plainUrl).host) { "the test camera has a host" }
    private var scenario: ActivityScenario<MainActivity>? = null
    private var relay: SwitchingRelay? = null

    @get:Rule
    val compose = createEmptyComposeRule()

    @Before
    fun setUp() {
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        Cleanup.clearStores(context)
        SetupMarker(context).finished = true
        DeviceChecks.fixedForTests = READY
        MonitorMode.notice = ""
        DiagnosticLog.clear()
    }

    @After
    fun tearDown() {
        try {
            Cleanup.stopMonitoring(context)
            scenario?.close()
        } finally {
            relay?.close()
            Cleanup.clearStores(context)
            DeviceChecks.fixedForTests = null
            MonitorMode.notice = ""
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    /**
     * F4b, the way of a user: a new camera with `rtsps://` asks before its certificate is
     * remembered, shows the fingerprint of the camera's certificate, and with it monitoring
     * connects and the test tone arrives, encrypted. Later the camera shows another certificate:
     * the test of its page says so, shows both, and accepting the new one makes it work again.
     */
    @Test
    fun aNewCameraAsksForItsCertificateMonitorsWithSoundAndAcceptsAChangedOne() {
        val first = fingerprintAt(FIRST_PORT)
        val second = fingerprintAt(SECOND_PORT)
        assertNotEquals("the two servers have different certificates", first, second)
        val relay = SwitchingRelay(host, FIRST_PORT).also { relay = it }
        val url = relay.url()
        open()

        waitForTag("home_setup_camera")
        compose.onNodeWithTag("home_setup_camera").performClick()
        compose.enterCamera("Test camera", RtspUrl.redacted(url), USER, PASSWORD)
        // The check meets a certificate the app does not know: it asks, and shows the camera's.
        waitForTag("camera_certificate_question", CHECK_WAIT_MS)
        compose.onNodeWithTag("camera_certificate_shown").assertTextEquals(CertificateFingerprint.display(first))
        compose.onNodeWithTag("camera_certificate_accept").performClick()
        waitUntilGone("camera_certificate_question")
        compose.onNodeWithTag("camera_check_again").inReach().performClick()
        compose.waitUntil(CHECK_WAIT_MS) { compose.hasCameraTag("camera_check_passed") }
        compose.onNodeWithTag("camera_save").inReach().performClick()
        waitForTag("home_start")
        val camera = CameraStore(context).all().single()
        fun remembered() = CameraStore(context).certificates(camera.id).pinFor(url)
        assertEquals("the certificate is remembered with the camera", first, remembered())

        // Monitoring with it: connected, and the tone arrives.
        DiagnosticLog.clear()
        compose.onNodeWithTag("home_start").performClick()
        waitUntil("state is CONNECTED", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        assertToneArrives()
        val log = DiagnosticLog.text()
        assertTrue("the log says the connection is encrypted: $log", "encrypted connection: TLSv1." in log)
        assertTrue("with the remembered certificate: $log", "remembered ${CertificateFingerprint.short(first)}" in log)
        assertFalse("never the whole fingerprint in the log", first in log.replace(":", "").lowercase())
        Cleanup.stopMonitoring(context)

        // Now the camera shows another certificate. The page of the camera shows the one remembered,
        // and its test refuses the new one and asks, with both.
        relay.switchTo(SECOND_PORT)
        waitForTag("home_camera")
        compose.onNodeWithTag("home_camera").performClick()
        waitForTag("camera_certificate")
        compose.onNodeWithTag("camera_certificate_fingerprint").assertTextEquals(CertificateFingerprint.display(first))
        compose.onNodeWithTag("camera_test").performScrollTo().performClick()
        waitForTag("camera_certificate_changed", CHECK_WAIT_MS)
        compose.onNodeWithTag("camera_certificate_remembered").assertTextEquals(CertificateFingerprint.display(first))
        compose.onNodeWithTag("camera_certificate_shown").assertTextEquals(CertificateFingerprint.display(second))
        waitForText(context.getString(R.string.camera_test_certificate_changed))
        compose.onNodeWithTag("camera_certificate_place").assertTextEquals(context.getString(R.string.certificate_place, "$LOOPBACK:${relay.port}"))
        assertEquals("nothing changes before the user accepts", first, remembered())
        compose.onNodeWithTag("camera_certificate_accept").performClick()
        waitUntil("the new certificate is remembered", UI_MS) { remembered() == second }
        compose.onNodeWithTag("camera_certificate_fingerprint").assertTextEquals(CertificateFingerprint.display(second))
        compose.onNodeWithTag("camera_test").performScrollTo().performClick()
        waitForText(context.getString(R.string.camera_test_ok))
    }

    /**
     * F4b: a camera whose certificate changes while monitoring runs is not used. The first
     * connection works, and so does a reconnect after the connection broke; once the address
     * shows another certificate, every attempt is refused before a byte of RTSP is sent, the
     * state names the reason and the alarm comes after the grace period, as for any outage that
     * does not end. Never a silent acceptance.
     */
    @Test
    fun aChangedCertificateOnReconnectEndsInTheAlarmWithItsReason() {
        SettingsStore(context).save(SHORT)
        val relay = SwitchingRelay(host, FIRST_PORT).also { relay = it }
        val url = relay.url()
        val camera = store(url, fingerprintAt(FIRST_PORT))
        open()

        start(url, camera)
        waitUntil("state is CONNECTED", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        assertToneArrives()

        // A broken connection: the app connects again, with the same certificate.
        val before = relay.opened.get()
        relay.switchTo(FIRST_PORT)
        waitUntil("the app connected again", CONNECT_MS) { relay.opened.get() > before && MonitorMode.state == WatchdogState.CONNECTED }
        assertFalse(MonitorMode.alarm)

        // Another certificate at the same address.
        val changedAt = relay.opened.get()
        relay.switchTo(SECOND_PORT)
        val reason = context.getString(R.string.cause_certificate_changed)
        waitUntil("the state names the changed certificate", ALARM_MS) { MonitorMode.causeText == reason }
        // The reason shows at once; the alarm waits for the grace period (owner question 2 of
        // PR #276, Auslegung), as for a camera that is gone.
        assertFalse("no alarm yet when the reason first shows", MonitorMode.alarm)
        waitUntil("the alarm sounds", ALARM_MS) { MonitorMode.alarm }
        assertEquals(reason, MonitorMode.causeText)
        assertNotEquals(WatchdogState.CONNECTED, MonitorMode.state)
        val log = DiagnosticLog.text()
        assertTrue("the log says why: $log", "TLS: ${TlsProblem.CHANGED.words}" in log)
        // It keeps trying, and keeps refusing.
        waitUntil("the app tried again", CONNECT_MS) { relay.opened.get() > changedAt + 1 }
        assertNotEquals(WatchdogState.CONNECTED, MonitorMode.state)
    }

    /**
     * F4b (review of PR #276, round 2): a hand edit of a stored `rtsps://` address to `rtsp://`
     * keeps the password, and the page says in one line that it now goes unencrypted. Back at
     * `rtsps://`, the line goes. The background stream follows the same rule.
     */
    @Test
    fun aHandEditFromRtspsToRtspSaysThePasswordGoesUnencrypted() {
        val store = CameraStore(context)
        store.save(
            Camera(
                id = store.newId(),
                settings = CameraSettings(name = "Test camera", mainUrl = "rtsps://192.0.2.10/live"),
                credentials = Credentials(USER, PASSWORD),
            ),
        )
        open()
        waitForTag("home_camera")
        compose.onNodeWithTag("home_camera").performClick()
        waitForTag("camera_main_url")
        assertEquals(0, count("camera_url_unencrypted"))

        compose.onNodeWithTag("camera_main_url").performScrollTo().performTextReplacement("rtsp://192.0.2.10/live")
        waitForTag("camera_url_unencrypted")
        compose.onNodeWithTag("camera_url_unencrypted").assertTextEquals(context.getString(R.string.camera_url_unencrypted))
        compose.onNodeWithTag("camera_main_url").performScrollTo().performTextReplacement("rtsps://192.0.2.10/live")
        waitUntilGone("camera_url_unencrypted")

        // A background stream the camera did not have counts like the main stream.
        compose.onNodeWithTag("camera_background_url").performScrollTo().performTextReplacement("rtsp://192.0.2.10/sub")
        waitForTag("camera_url_unencrypted")
        compose.onNodeWithTag("camera_background_url").performScrollTo().performTextReplacement("rtsps://192.0.2.10/sub")
        waitUntilGone("camera_url_unencrypted")
    }

    /**
     * F4b, F38, review of PR 282: while the page of an `rtsps://` camera is open, the service finds
     * the camera at another address and remembers its certificate there. The page's fields follow,
     * and so does what it shows and tests with: the certificate remembered at the new place, not
     * "none yet" (which would ask the user again for a certificate that is already remembered).
     */
    @Test
    fun thePageOfAMovedCameraKnowsTheCertificateRememberedAtItsNewPlace() {
        val store = CameraStore(context)
        val first = "rtsps://192.0.2.10:322/live"
        val moved = "rtsps://192.0.2.11:322/live"
        val camera = Camera(
            id = store.newId(),
            settings = CameraSettings(name = "Test camera", mainUrl = first),
            credentials = Credentials(USER, PASSWORD),
        )
        store.save(camera)
        store.rememberCertificate(camera.id, checkNotNull(AcceptedCertificate.at(first, FINGERPRINT_A)))
        open()
        waitForTag("home_camera")
        compose.onNodeWithTag("home_camera").performClick()
        waitForTag("camera_certificate_fingerprint")
        assertEquals(0, count("camera_certificate_none"))

        // As the service does (MonitorService, F38): the camera stored at its new address, then
        // the certificate it showed there remembered, then the screens told.
        val changed = camera.copy(settings = camera.settings.copy(mainUrl = moved))
        store.save(changed)
        store.rememberCertificate(camera.id, checkNotNull(AcceptedCertificate.at(moved, FINGERPRINT_B)))
        MonitorMode.storedCameraVersion++

        compose.waitUntil(UI_MS) {
            runCatching { compose.onNodeWithTag("camera_main_url").fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text == moved }
                .getOrDefault(false)
        }
        waitForTag("camera_certificate_fingerprint")
        assertEquals("no question for a certificate already remembered", 0, count("camera_certificate_none"))
        compose.onNodeWithTag("camera_certificate_fingerprint").assertTextContains(FINGERPRINT_B.take(2).uppercase(), substring = true, ignoreCase = true)
    }

    /**
     * F4b, N4a: the connection test with `rtsps://` reports the encryption, a plain `rtsp://`
     * address of the same camera stays as it was, `rtsps://` at the plain port fails as TLS, and
     * without Wi-Fi nothing is asked at all, not even a TLS handshake.
     */
    @Test
    fun theConnectionTestTellsEncryptedPlainAndNoWayApart() {
        val first = fingerprintAt(FIRST_PORT)
        val secure = secureUrl(host, FIRST_PORT)

        val unknown = test(secure)
        assertEquals("$unknown", ConnectionFailure.CERTIFICATE_NOT_CONFIRMED, (unknown as? ConnectionTestResult.Failed)?.reason)
        assertEquals("the failure carries the camera's certificate", first, (unknown as ConnectionTestResult.Failed).certificate)

        val known = test(secure, first)
        assertTrue("$known", known is ConnectionTestResult.Reachable)
        val tls = checkNotNull((known as ConnectionTestResult.Reachable).tls) { "the test reports the encryption" }
        assertEquals(first, tls.fingerprint)
        assertFalse("a self-signed certificate is no one Android trusts", tls.trustedBySystem)
        assertTrue("audio is described: $known", known.hasAudio)

        val plain = test(plainUrl)
        assertTrue("$plain", plain is ConnectionTestResult.Reachable)
        assertNull("no encryption for rtsp://", (plain as ConnectionTestResult.Reachable).tls)

        val wrongPort = test(secureUrl(host, PickedAddress.portOf(plainUrl)), first)
        assertTrue(
            "$wrongPort",
            (wrongPort as? ConnectionTestResult.Failed)?.reason in setOf(ConnectionFailure.NO_TLS, ConnectionFailure.TLS_FAILED),
        )

        ServerSocket(0, LISTEN_QUEUE, InetAddress.getByName(LOOPBACK)).use { listener ->
            val reached = AtomicInteger()
            thread(isDaemon = true) {
                while (!listener.isClosed) runCatching { listener.accept().close() }.onSuccess { reached.incrementAndGet() }
            }
            val noWay = runBlocking {
                withContext(Dispatchers.Main) { ConnectionTester(context) { null }.test(secureUrl(LOOPBACK, listener.localPort), first) }
            }
            assertEquals("$noWay", ConnectionFailure.NO_WIFI, (noWay as? ConnectionTestResult.Failed)?.reason)
            assertEquals("nothing reached the address", 0, reached.get())
        }

        // Review of PR #276, S6: main and background stream at two places, each with its own
        // certificate, and each works with its own.
        val second = fingerprintAt(SECOND_PORT)
        val background = secureUrl(host, SECOND_PORT)
        assertTrue(test(background, second) is ConnectionTestResult.Reachable)
        val changed = test(background, first)
        assertEquals("$changed", ConnectionFailure.CERTIFICATE_CHANGED, (changed as? ConnectionTestResult.Failed)?.reason)
        assertEquals("the test names the one it had", first, (changed as ConnectionTestResult.Failed).rememberedCertificate)
        val store = CameraStore(context)
        val camera = Camera(
            id = store.newId(),
            settings = CameraSettings(name = "Test camera", mainUrl = RtspUrl.redacted(secure), backgroundUrl = RtspUrl.redacted(background)),
            credentials = Credentials(USER, PASSWORD),
        )
        store.save(camera)
        store.rememberCertificate(camera.id, checkNotNull(AcceptedCertificate.at(secure, first)))
        store.rememberCertificate(camera.id, checkNotNull(AcceptedCertificate.at(background, second)))
        assertEquals(first, store.certificates(camera.id).pinFor(secure))
        assertEquals(second, store.certificates(camera.id).pinFor(background))
        // Without the background stream its certificate goes; the main's stays.
        store.save(camera.copy(settings = camera.settings.copy(backgroundUrl = "")))
        assertEquals(first, store.certificates(camera.id).pinFor(secure))
        assertEquals("", store.certificates(camera.id).pinFor(background))
        // Plain RTSP at the same host keeps no certificate.
        store.save(camera.copy(settings = camera.settings.copy(mainUrl = RtspUrl.redacted(plainUrl), backgroundUrl = "")))
        assertTrue(store.certificates(camera.id).isEmpty())
    }

    private fun test(url: String, certificate: String = ""): ConnectionTestResult = runBlocking {
        withContext(Dispatchers.Main) { ConnectionTester(context).test(url, certificate) }
    }

    private fun assertToneArrives() {
        val meter = checkNotNull(MonitorMode.levelMeter) { "the service publishes its level meter" }
        meter.probeHz = TONE_HZ
        waitUntil("the test tone arrives", TONE_MS) { meter.probeDbfs in TONE_LEVEL_DBFS }
        val buffers = meter.totalBuffers
        SystemClock.sleep(LISTEN_MS)
        assertTrue("sound keeps coming", meter.totalBuffers > buffers)
    }

    private fun store(url: String, fingerprint: String): Camera {
        val store = CameraStore(context)
        val camera = Camera(
            id = store.newId(),
            settings = CameraSettings(name = "Test camera", mainUrl = RtspUrl.redacted(url)),
            credentials = Credentials(USER, PASSWORD),
        )
        store.save(camera)
        store.rememberCertificate(camera.id, checkNotNull(AcceptedCertificate.at(url, fingerprint)))
        assertEquals(fingerprint, store.certificates(camera.id).pinFor(url))
        return camera
    }

    private fun start(url: String, camera: Camera) {
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, url, "", cameraId = camera.id))
    }

    /** The certificate a server shows, read without the app: a handshake that trusts anything. */
    private fun fingerprintAt(port: Int): String {
        val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(AnyCertificate), null) }
        (context.socketFactory.createSocket() as SSLSocket).use { socket ->
            socket.connect(InetSocketAddress(host, port), SOCKET_MS)
            socket.soTimeout = SOCKET_MS
            socket.startHandshake()
            return CertificateFingerprint.of(socket.session.peerCertificates.first() as X509Certificate)
        }
    }

    // Only for reading the test camera's certificate in this test; the app never trusts this way.
    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private object AnyCertificate : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private fun open() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    private fun count(tag: String): Int =
        runCatching { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size }.getOrDefault(0)

    private fun waitForTag(tag: String, timeoutMs: Long = UI_MS) {
        compose.waitUntil(timeoutMs) { count(tag) > 0 }
    }

    private fun waitUntilGone(tag: String) {
        compose.waitUntil(UI_MS) { count(tag) == 0 }
    }

    private fun waitForText(text: String) {
        compose.waitUntil(CHECK_WAIT_MS) {
            runCatching { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
        }
    }

    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MS)
        }
        throw AssertionError(
            "timed out waiting until $what; state ${MonitorMode.state}, cause \"${MonitorMode.causeText}\"; log:\n" +
                DiagnosticLog.text().lines().takeLast(LOG_LINES).joinToString("\n"),
        )
    }

    /**
     * A port of the phone that passes every byte on to one of the test camera's TLS servers.
     * [switchTo] drops every connection and leads the next ones to [port]: a connection that broke,
     * or, at another port, a camera that came back with another certificate.
     */
    private class SwitchingRelay(private val host: String, port: Int) : AutoCloseable {
        @Volatile
        private var target = port
        private val server = ServerSocket(0, LISTEN_QUEUE, InetAddress.getByName(LOOPBACK))
        private val sockets = CopyOnWriteArrayList<Socket>()

        /** The connections the relay took. */
        val opened = AtomicInteger()

        init {
            thread(isDaemon = true, name = "rtsps-relay") {
                while (!server.isClosed) {
                    val client = runCatching { server.accept() }.getOrNull() ?: continue
                    opened.incrementAndGet()
                    sockets += client
                    thread(isDaemon = true, name = "rtsps-relay-open") { open(client) }
                }
            }
        }

        val port: Int get() = server.localPort

        fun url(): String = secureUrl(LOOPBACK, server.localPort)

        fun switchTo(port: Int) {
            target = port
            sockets.forEach { quietly { it.close() } }
            sockets.clear()
        }

        private fun open(client: Socket) {
            val upstream = Socket()
            sockets += upstream
            try {
                upstream.connect(InetSocketAddress(host, target), SOCKET_MS)
            } catch (_: IOException) {
                quietly { client.close() }
                return
            }
            pump(client, upstream)
            pump(upstream, client)
        }

        private fun pump(from: Socket, to: Socket) = thread(isDaemon = true, name = "rtsps-relay-pump") {
            quietly { from.getInputStream().copyTo(to.getOutputStream()) }
            quietly { from.close() }
            quietly { to.close() }
        }

        override fun close() {
            quietly { server.close() }
            switchTo(target)
        }
    }

    private companion object {
        /** Closing and copying in the relay may fail once the other side is gone; that is the end of it. */
        inline fun quietly(block: () -> Unit) {
            try {
                block()
            } catch (_: IOException) {
            }
        }

        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val USER = "tester"
        const val PASSWORD = "secret"

        /** The TLS servers of e2e/start-camera.sh: the camera's, and another with its own certificate. */
        const val FIRST_PORT = 8322
        const val SECOND_PORT = 8323
        const val LOOPBACK = "127.0.0.1"
        const val LISTEN_QUEUE = 50
        const val SOCKET_MS = 5_000
        const val TONE_HZ = 1000.0

        /** ffmpeg's sine source has an amplitude of 1/8, which is -18 dBFS. */
        val TONE_LEVEL_DBFS = -24.0..-12.0
        const val UI_MS = 15_000L
        const val CONNECT_MS = 30_000L
        const val TONE_MS = 10_000L
        const val LISTEN_MS = 3_000L

        /** Grace period of 10 s, attempts, and room for a slow runner. */
        const val ALARM_MS = 60_000L
        const val POLL_MS = 100L
        const val LOG_LINES = 40
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        val SHORT = AppSettings(detectionTimeSeconds = 3, gracePeriodSeconds = 10, maxReconnectDelaySeconds = 5)
        val READY = DeviceState(
            mediaVolumePercent = 80,
            alarmVolumePercent = 70,
            bluetoothOutput = false,
            batteryOptimized = false,
            batteryPercent = 90,
            charging = true,
            localNetworkAllowed = true,
            notificationsAllowed = true,
        )

        /** Two made-up fingerprints, 64 hex digits each, for the page alone (no connection is made). */
        val FINGERPRINT_A = "a1".repeat(32)
        val FINGERPRINT_B = "b2".repeat(32)

        fun secureUrl(host: String, port: Int): String = "rtsps://$USER:$PASSWORD@$host:$port/cam"
    }
}
