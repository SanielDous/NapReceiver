package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.audio.AudioLevel
import io.github.sanieldous.napreceiver.core.camera.ConnectionFailure
import io.github.sanieldous.napreceiver.core.camera.ConnectionTestResult
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.stream.CameraNetwork
import io.github.sanieldous.napreceiver.core.stream.SourceAddresses
import io.github.sanieldous.napreceiver.core.stream.TimedSocketFactory
import io.github.sanieldous.napreceiver.core.stream.WayKind
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.discovery.BoundNetwork
import io.github.sanieldous.napreceiver.discovery.CameraLocating
import io.github.sanieldous.napreceiver.discovery.CameraRoutes
import io.github.sanieldous.napreceiver.discovery.Located
import io.github.sanieldous.napreceiver.discovery.ThroughVpnOverMobileDataNetwork
import io.github.sanieldous.napreceiver.playback.ConnectionTester
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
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
 * Spec section 13: the real app against the test camera of `e2e/start-camera.sh`.
 * Scenario numbers refer to section 13.3.
 */
@RunWith(AndroidJUnit4::class)
class MonitoringE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL

    /** The same tone as AAC, the path "aac" of e2e/mediamtx.yml. */
    private val aacUrl: String =
        InstrumentationRegistry.getArguments().getString("aacCameraUrl") ?: (cameraUrl.substringBeforeLast('/') + "/aac")
    private lateinit var scenario: ActivityScenario<MainActivity>

    @Before
    fun setUp() {
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        }
        // The scenarios count on the default settings, whatever another test left behind.
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().commit()
        // O8: these tests begin on the home screen, past the guided first start.
        SetupMarker(context).finished = true
        // The app must be on screen, otherwise Android does not let it start the service.
        scenario = ActivityScenario.launch(MainActivity::class.java)
        // Nothing of an earlier test may look like a result of this one.
        MonitorMode.notice = ""
    }

    @After
    fun tearDown() {
        try {
            Cleanup.stopMonitoring(context)
        } finally {
            scenario.close()
            context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().commit()
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    /** Scenario 1: monitoring starts, the state is connected and the test tone is recognised. */
    @Test
    fun startConnectsAndTheTestToneArrives() {
        start(cameraUrl)

        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        val meter = checkNotNull(MonitorMode.levelMeter) { "the service publishes its level meter" }

        // T2: the tone arrives with the expected frequency and loudness ...
        meter.probeHz = TEST_TONE_HZ
        waitUntil("the 1000 Hz test tone has its expected level", 10_000) { meter.probeDbfs in TONE_LEVEL_DBFS }
        val toneDbfs = meter.probeDbfs
        // ... and it is this tone, not noise: another frequency is far quieter.
        meter.probeHz = OTHER_HZ
        waitUntil("1500 Hz is far quieter than the test tone", 10_000) {
            meter.probeDbfs < toneDbfs - OTHER_TONE_MARGIN_DB
        }
        meter.probeHz = TEST_TONE_HZ
        // The meter sits in front of the player's volume and its sink: the sound must also play
        // at the output, unmuted (G1 of the review of the tests).
        AudioOutput.waitUntilAudible("the camera's sound plays at the audio output")

        // It stays connected: no outage, no alarm within the detection time, and audio keeps coming.
        val buffersBefore = meter.totalBuffers
        SystemClock.sleep(8_000)
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
        assertTrue("audio was decoded during the wait", meter.totalBuffers != buffersBefore)
        assertTrue("the tone still arrives, level ${meter.probeDbfs}", meter.probeDbfs in TONE_LEVEL_DBFS)
        assertFalse(MonitorMode.alarm)
        // F8, issue #323: a camera with a picture track is never told as one without.
        assertFalse("a picture track is there", MonitorMode.noPictureTrack)
    }

    /**
     * A camera with AAC sound and no picture. Its first connection also comes from decoded sound
     * (issue #102), and the decoded sound reaches the level meter. More formats, and what happens
     * when their sound stops, are in [StreamFormatsE2eTest].
     */
    @Test
    fun anAacCameraConnectsAndItsToneArrives() {
        DiagnosticLog.clear()
        start(aacUrl)

        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        assertTrue("the camera sends AAC: ${DiagnosticLog.text()}", "audio/mp4a-latm" in DiagnosticLog.text())
        // F8, issue #323: the home screen is told that no picture can come (it says so in place of the picture).
        assertTrue("no picture track is told: ${DiagnosticLog.text()}", MonitorMode.noPictureTrack)
        // Issue #356: no picture described at all, not one without a decoder.
        assertFalse("not told as a picture without a decoder", MonitorMode.pictureUnplayable)
        val meter = checkNotNull(MonitorMode.levelMeter) { "the service publishes its level meter" }
        meter.probeHz = TEST_TONE_HZ
        waitUntil("the 1000 Hz test tone has its expected level", 10_000) { meter.probeDbfs in TONE_LEVEL_DBFS }
        val toneDbfs = meter.probeDbfs
        meter.probeHz = OTHER_HZ
        waitUntil("1500 Hz is far quieter than the test tone", 10_000) { meter.probeDbfs < toneDbfs - OTHER_TONE_MARGIN_DB }

        val buffersBefore = meter.totalBuffers
        SystemClock.sleep(8_000)
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
        assertTrue("audio was decoded during the wait", meter.totalBuffers != buffersBefore)
        assertFalse(MonitorMode.alarm)
        assertTrue("still no picture track", MonitorMode.noPictureTrack)
        // Issue #280: without a picture track no first frame is awaited.
        assertFalse("no picture is awaited", MonitorMode.pictureAwaited)
    }

    /**
     * F16, F22a: the address of the camera swallows the connect, no answer at all. The connect
     * gives up after its time limit, and the start fails as "the camera does not answer", every
     * time: not as a failed connection, whether the limit of the connect or the detection time of
     * the watchdog runs out first. Default settings, so both are 5 seconds.
     */
    @Test
    fun aCameraThatSwallowsTheConnectDoesNotAnswer() {
        SilentPort().use { silent ->
            assumeOnPhonesRequireOnThePipeline("the kernel drops connects to a full queue", silent.silent)
            DiagnosticLog.clear()
            start(silent.route(cameraUrl))
            waitUntil("the app reports the failed start", START_FAILURE_MS) { MonitorMode.notice.isNotEmpty() }
            val cause = context.getString(R.string.cause_connect_timeout)
            assertEquals(
                DiagnosticLog.text(),
                context.getString(R.string.notice_start_failed_title) + ": " + cause,
                MonitorMode.notice,
            )
            // The limit held: attempts followed one another, none waited for minutes.
            assertTrue("the app tried again: ${DiagnosticLog.text()}", "reconnect attempt 3 " in DiagnosticLog.text())
            assertFalse(MonitorMode.alarm)
        }
    }

    /**
     * N4a: without Wi-Fi and without a network cable the app never connects to the camera, not
     * over mobile data or any other network either. The emulator has Wi-Fi; the test takes it from
     * the player alone. Every attempt fails at once and reaches nothing, and the start fails as
     * "no Wi-Fi" with the app's rule after the grace period, as any failed start: a notice, no alarm.
     */
    @Test
    fun withoutWifiTheCameraIsNeverAsked() {
        ServerSocket(0, LISTEN_QUEUE, InetAddress.getByName(LOOPBACK)).use { listener ->
            val reached = AtomicInteger()
            thread(isDaemon = true) {
                while (!listener.isClosed) runCatching { listener.accept().close() }.onSuccess { reached.incrementAndGet() }
            }
            MonitorService.noHomeNetworkForTests = true
            try {
                DiagnosticLog.clear()
                start(cameraUrl.replaceFirst(Regex("@[^/@]+/"), "@$LOOPBACK:${listener.localPort}/"))
                waitUntil("the app reports the failed start", START_FAILURE_MS) { MonitorMode.notice.isNotEmpty() }
                // In the app the long text: the app's own rule, not a fault of the network.
                val cause = context.getString(R.string.camera_test_no_wifi)
                assertEquals(
                    DiagnosticLog.text(),
                    context.getString(R.string.notice_start_failed_title) + ": " + cause,
                    MonitorMode.notice,
                )
                assertTrue("the app tried again: ${DiagnosticLog.text()}", "reconnect attempt 3 " in DiagnosticLog.text())
                assertEquals("no attempt reached the address", 0, reached.get())
                assertFalse(MonitorMode.alarm)
            } finally {
                MonitorService.noHomeNetworkForTests = false
            }
        }
    }

    /**
     * N4a, device test of 13.12.2026: with a VPN app in the home Wi-Fi the connection went into
     * the tunnel and the camera did not answer; the app knew it went through a VPN but said only
     * "the camera does not answer". The test gives the player a way of the kind "through a VPN"
     * and an address where nothing listens: the cause of the state names the VPN app, the notice
     * of the failed start gives the long text, the log names the way, and no alarm sounds.
     */
    @Test
    fun aCameraThatDoesNotAnswerThroughAVpnNamesTheVpn() {
        val port = ServerSocket(0, 1, InetAddress.getByName(LOOPBACK)).use { it.localPort }
        MonitorService.throughVpnForTests = true
        try {
            DiagnosticLog.clear()
            start(cameraUrl.replaceFirst(Regex("@[^/@]+/"), "@$LOOPBACK:$port/"))
            val short = context.getString(R.string.cause_connect_timeout_vpn)
            waitUntil("the cause names the VPN app", START_FAILURE_MS) { MonitorMode.causeText == short }
            waitUntil("the app reports the failed start", START_FAILURE_MS) { MonitorMode.notice.isNotEmpty() }
            assertEquals(
                DiagnosticLog.text(),
                context.getString(R.string.notice_start_failed_title) + ": " + context.getString(R.string.cause_connect_timeout_vpn_long),
                MonitorMode.notice,
            )
            val log = DiagnosticLog.text()
            assertTrue("the log names the way: $log", "monitoring did not start, cause CONNECT_TIMEOUT, through a VPN" in log)
            assertFalse(MonitorMode.alarm)
        } finally {
            MonitorService.throughVpnForTests = false
        }
    }

    /** N4a: the connection test names the VPN app as well, and only for a way through one. */
    @Test
    fun theConnectionTestNamesAVpnThroughWhichTheCameraDoesNotAnswer() {
        val port = ServerSocket(0, 1, InetAddress.getByName(LOOPBACK)).use { it.localPort }
        val url = cameraUrl.replaceFirst(Regex("@[^/@]+/"), "@$LOOPBACK:$port/")
        fun way(kind: WayKind) = object : CameraNetwork {
            override fun resolve(host: String): List<InetAddress> = InetAddress.getAllByName(host).toList()
            override fun bind(socket: Socket) = Unit
            override fun bind(socket: DatagramSocket) = Unit
            override val kind: WayKind get() = kind
        }
        fun test(kind: WayKind): ConnectionTestResult = runBlocking {
            withContext(Dispatchers.Main) { ConnectionTester(context) { way(kind) }.test(url) }
        }
        val throughVpn = test(WayKind.THROUGH_VPN)
        assertEquals("$throughVpn", ConnectionFailure.NO_ANSWER_THROUGH_VPN, (throughVpn as? ConnectionTestResult.Failed)?.reason)
        val bound = test(WayKind.BOUND)
        assertEquals("$bound", ConnectionFailure.NO_ANSWER, (bound as? ConnectionTestResult.Failed)?.reason)
        // Issue #131: through a VPN app over mobile data the text asks whether the VPN leads to the camera.
        val overMobileData = test(WayKind.THROUGH_VPN_OVER_MOBILE_DATA)
        assertEquals(
            "$overMobileData",
            ConnectionFailure.NO_ANSWER_THROUGH_VPN_OVER_MOBILE_DATA,
            (overMobileData as? ConnectionTestResult.Failed)?.reason,
        )
    }

    /**
     * N4a, issue #131: without any way the connection test asks nothing. With the setting for the
     * VPN over mobile data off, the text is the one of before; with it on, the text names the VPN
     * app as a way as well and does not say "never through a VPN app".
     */
    @Test
    fun theConnectionTestWithoutAWayNamesTheVpnOnlyWhereItIsAllowed() {
        fun test(): ConnectionTestResult = runBlocking {
            withContext(Dispatchers.Main) { ConnectionTester(context) { null }.test(cameraUrl) }
        }
        assertEquals(ConnectionFailure.NO_WIFI, (test() as? ConnectionTestResult.Failed)?.reason)
        SettingsStore(context).save(AppSettings(vpnOverMobileData = true))
        assertEquals(ConnectionFailure.NO_WIFI_OR_VPN, (test() as? ConnectionTestResult.Failed)?.reason)
    }

    /**
     * N4a, issue #131, the real way through a VPN app over mobile data and its check. The emulator
     * has no VPN; its default network stands in for it, and its addresses for those of the VPN. A
     * connection that leaves from one of them goes on: monitoring connects to the test camera. The
     * camera is stored by its address, so it is reached even though the VPN names no DNS server.
     */
    @Test
    fun theWayThroughAVpnOverMobileDataKeepsAConnectionFromAnAddressOfTheVpn() {
        SettingsStore(context).save(AppSettings(vpnOverMobileData = true))
        MonitorService.throughVpnOverMobileDataForTests = SourceAddresses(ownAddresses())
        MonitorService.vpnWithoutNameServerForTests = true
        try {
            DiagnosticLog.clear()
            start(cameraUrl)
            waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
            assertFalse("no connection was closed: ${DiagnosticLog.text()}", "did not go into the VPN" in DiagnosticLog.text())
            assertFalse("an address is never looked up: ${DiagnosticLog.text()}", "names no DNS server" in DiagnosticLog.text())
        } finally {
            MonitorService.throughVpnOverMobileDataForTests = null
            MonitorService.vpnWithoutNameServerForTests = false
        }
    }

    /**
     * N4a, issue #131: on the way through a VPN app over mobile data, a camera stored by name is
     * not looked up when the VPN names no DNS server, since the lookup could go to the resolver of
     * the mobile network. Nothing is sent; the cause says why and what to do, the start fails with
     * the long text, without an alarm, and the log does not name the camera.
     */
    @Test
    fun aCameraNameIsNotLookedUpThroughAVpnWithoutDnsServer() {
        val byName = cameraUrl.replaceFirst(Regex("@[^/@]+/"), "@$CAMERA_NAME:${Uri.parse(cameraUrl).port}/")
        SettingsStore(context).save(AppSettings(vpnOverMobileData = true))
        MonitorService.throughVpnOverMobileDataForTests = SourceAddresses(ownAddresses())
        MonitorService.vpnWithoutNameServerForTests = true
        try {
            DiagnosticLog.clear()
            start(byName)
            val short = context.getString(R.string.cause_vpn_without_name_server)
            waitUntil("the cause says the VPN names no DNS server", START_FAILURE_MS) { MonitorMode.causeText == short }
            waitUntil("the app reports the failed start", START_FAILURE_MS) { MonitorMode.notice.isNotEmpty() }
            val log = DiagnosticLog.text()
            assertEquals(
                log,
                context.getString(R.string.notice_start_failed_title) + ": " + context.getString(R.string.camera_test_vpn_without_name_server),
                MonitorMode.notice,
            )
            assertTrue("the log says why: $log", "the VPN names no DNS server" in log)
            assertTrue("the log names the cause: $log", "monitoring did not start, cause VPN_WITHOUT_NAME_SERVER" in log)
            assertFalse(MonitorMode.alarm)
        } finally {
            MonitorService.throughVpnOverMobileDataForTests = null
            MonitorService.vpnWithoutNameServerForTests = false
        }
        // The connection test asks nothing either, and says why.
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val vpn = checkNotNull(connectivity.activeNetwork) { "the emulator has a network" }
        val result = runBlocking {
            withContext(Dispatchers.Main) {
                ConnectionTester(context) { ThroughVpnOverMobileDataNetwork(vpn, SourceAddresses(ownAddresses()), hasNameServers = false) }
                    .test(byName)
            }
        }
        assertEquals("$result", ConnectionFailure.VPN_WITHOUT_NAME_SERVER, (result as? ConnectionTestResult.Failed)?.reason)
    }

    /**
     * N4a, issue #131: a connection on the way through a VPN app over mobile data that does not
     * leave from an address of the VPN (the VPN went, or it leaves the camera's address out of its
     * tunnel) is closed before a byte is sent. The test lets the check know only an address that
     * is none of the phone's, and listens at the phone's own address, so the check runs: nothing
     * arrives there, the cause says "not in the VPN", the start fails with the long text, no alarm.
     */
    @Test
    fun aConnectionThatDoesNotGoIntoTheVpnIsClosedBeforeAByteIsSent() {
        val own = ownAddresses().first { it is Inet4Address }
        ServerSocket(0, LISTEN_QUEUE, own).use { listener ->
            val accepted = AtomicInteger()
            val received = AtomicInteger()
            thread(isDaemon = true) {
                while (!listener.isClosed) {
                    runCatching {
                        listener.accept().use { socket ->
                            accepted.incrementAndGet()
                            socket.soTimeout = 2_000
                            val read = runCatching { socket.getInputStream().readBytes().size }.getOrDefault(0)
                            received.addAndGet(read)
                        }
                    }
                }
            }
            SettingsStore(context).save(AppSettings(vpnOverMobileData = true))
            MonitorService.throughVpnOverMobileDataForTests = SourceAddresses(listOf(InetAddress.getByName(NOT_THE_PHONE)))
            try {
                DiagnosticLog.clear()
                start(cameraUrl.replaceFirst(Regex("@[^/@]+/"), "@${own.hostAddress}:${listener.localPort}/"))
                val short = context.getString(R.string.cause_not_in_vpn)
                waitUntil("the cause says the connection was not in the VPN", START_FAILURE_MS) { MonitorMode.causeText == short }
                waitUntil("the app reports the failed start", START_FAILURE_MS) { MonitorMode.notice.isNotEmpty() }
                val log = DiagnosticLog.text()
                assertEquals(log, context.getString(R.string.notice_start_failed_title) + ": " + context.getString(R.string.camera_test_not_in_vpn), MonitorMode.notice)
                assertTrue("the check closed it: $log", "a connection did not go into the VPN and was closed before use" in log)
                assertTrue("the log names the way: $log", "cause NETWORK_LOST, through the VPN over mobile data" in log)
                assertTrue("the connects did reach the address: $log", accepted.get() > 0)
                assertEquals("not a byte arrived", 0, received.get())
                assertFalse(MonitorMode.alarm)
            } finally {
                MonitorService.throughVpnOverMobileDataForTests = null
            }
        }
    }

    /** The addresses of the emulator's default network. */
    private fun ownAddresses(): List<InetAddress> {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        return checkNotNull(connectivity.getLinkProperties(connectivity.activeNetwork)) { "the emulator has a network" }
            .linkAddresses.map { it.address }
    }

    /**
     * N4a, spec 13.5: the premise of all tests against the test camera. The emulator reports its
     * network as Wi-Fi, and the test camera on the machine it runs on is reached through it, with
     * the sockets bound as the player binds them.
     */
    @Test
    fun theTestCameraIsReachedThroughTheWifi() {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val capabilities = checkNotNull(connectivity.getNetworkCapabilities(connectivity.activeNetwork)) { "the emulator has a network" }
        assertTrue("the default network is Wi-Fi or a cable: $capabilities", CameraRoutes.reachesCamera(capabilities))
        assertFalse("no mobile data: $capabilities", capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR))
        val routes = CameraRoutes(context)
        val camera = Uri.parse(cameraUrl)
        val way = routes.routeFor(camera.host)
        assertTrue("bound to the home network: $way", way is BoundNetwork)
        // Issue #131: with the VPN over mobile data allowed, the home network keeps its way.
        val allowed = CameraRoutes(context) { true }.routeFor(camera.host)
        assertTrue("still bound to the home network: $allowed", allowed is BoundNetwork)
        TimedSocketFactory(network = routes::routeFor)
            .createSocket(checkNotNull(camera.host), camera.port)
            .use { socket -> assertTrue(socket.isConnected) }
    }

    /**
     * Scenario 4, acceptance test 5, F12: the app is swiped away from the recent apps. Its task is
     * removed, the process stays, and monitoring goes on: the tone still arrives.
     */
    @Test
    fun swipingTheAppAwayKeepsMonitoring() {
        start(cameraUrl)
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }

        // What the recent apps screen does on a swipe: the task goes, and the service is told.
        val activities = context.getSystemService(ActivityManager::class.java)
        activities.appTasks.forEach { it.finishAndRemoveTask() }
        waitUntil("the task is gone", 10_000) { activities.appTasks.isEmpty() }

        val meter = checkNotNull(MonitorMode.levelMeter) { "the service publishes its level meter" }
        val buffersBefore = meter.totalBuffers
        DiagnosticLog.clear()
        // The service has seen that the app is gone: after its delay it stops decoding the picture
        // (F10c). That is past the detection time as well, so an outage would have been seen.
        waitUntil("the service runs on in the background", BACKGROUND_SEEN_MS) {
            "video decoder switched off" in DiagnosticLog.text()
        }
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
        assertFalse("no outage after the swipe: ${DiagnosticLog.text()}", "-> INTERRUPTED" in DiagnosticLog.text())
        assertTrue("audio was decoded after the swipe", meter.totalBuffers != buffersBefore)
        meter.probeHz = TEST_TONE_HZ
        waitUntil("the tone still arrives", 10_000) { meter.probeDbfs in TONE_LEVEL_DBFS }
        val notifications = context.getSystemService(NotificationManager::class.java)
        assertTrue(
            "the notification of the running monitoring stays",
            notifications.activeNotifications.any { it.notification.flags and Notification.FLAG_FOREGROUND_SERVICE != 0 },
        )
        assertFalse(MonitorMode.alarm)
    }

    /** Scenario 2: wrong credentials give a clear message, no alarm and no endless retries. */
    @Test
    fun wrongPasswordEndsMonitoringWithoutAlarm() {
        start(cameraUrl.replace(":secret@", ":wrong@"))

        waitUntil("the app reports the failed start", 20_000) { MonitorMode.notice.isNotEmpty() }
        val expected = context.getString(R.string.cause_authentication_failed)
        assertTrue("the message names the cause: ${MonitorMode.notice}", MonitorMode.notice.contains(expected))
        assertEquals(WatchdogState.OFF, MonitorMode.state)
        assertFalse(MonitorMode.alarm)
        assertFalse(MonitorMode.alarmSounding)

        // No endless retries: it stays off.
        SystemClock.sleep(5_000)
        assertEquals(WatchdogState.OFF, MonitorMode.state)
    }

    /**
     * F38: the camera no longer answers at its address, the look finds it at another one. The app
     * connects there, the tone arrives, and it says so.
     */
    @Test
    fun aCameraAtANewAddressIsFoundAgain() {
        val asked = AtomicInteger()
        MonitorService.locatorForTests = object : CameraLocating {
            override fun locate(deviceId: String, oldHost: String, oldPort: Int): Located {
                asked.incrementAndGet()
                return if (deviceId == "urn:uuid:test-camera" && oldHost == "127.0.0.1") Located.At("10.0.2.2") else Located.NotFound
            }

            override fun idAt(host: String): String? = null
        }
        try {
            DiagnosticLog.clear()
            // Nothing listens on the phone itself: every attempt fails at once.
            val moved = cameraUrl.replace("10.0.2.2", "127.0.0.1")
            ContextCompat.startForegroundService(
                context,
                MonitorService.startIntent(context, moved, "", deviceId = "urn:uuid:test-camera"),
            )

            waitUntil("the camera is found at its new address", 60_000) { MonitorMode.state == WatchdogState.CONNECTED }
            assertEquals(1, asked.get())
            // The service confirms the move right after it has published the state.
            waitUntil("the move is confirmed", 5_000) { "camera found again at a new address" in DiagnosticLog.text() }
            assertTrue("the notice names both addresses: ${MonitorMode.notice}", "127.0.0.1" in MonitorMode.notice && "10.0.2.2" in MonitorMode.notice)
            assertFalse(MonitorMode.alarm)
            val meter = checkNotNull(MonitorMode.levelMeter)
            meter.probeHz = TEST_TONE_HZ
            waitUntil("the test tone arrives from the new address", 10_000) { meter.probeDbfs in TONE_LEVEL_DBFS }
        } finally {
            MonitorService.locatorForTests = null
        }
    }

    /**
     * F19: bytes the app receives are no connection to the camera unless a session with it is set
     * up. Nothing listens at the address, every attempt is refused, and the answers of the refusals
     * are bytes the traffic counter of the app counts; here the test adds a steady stream of its
     * own over the loopback. The state must never say "connected". Before the fix, two refusals in
     * a row of ticks were enough, and the look for the camera of the test above found nothing to do.
     */
    @Test
    fun bytesThatAreNoStreamDoNotCountAsAConnection() {
        LoopbackChatter().use { chatter ->
            val rxBefore = TrafficStats.getUidRxBytes(Process.myUid())
            start(cameraUrl.replace("10.0.2.2", "127.0.0.1"))
            // Watched, not slept: a connection that shows up fails the test at once.
            val deadline = SystemClock.elapsedRealtime() + NOT_CONNECTED_WATCH_MS
            while (SystemClock.elapsedRealtime() < deadline) {
                assertFalse("received bytes alone are no connection", MonitorMode.state == WatchdogState.CONNECTED)
                SystemClock.sleep(50)
            }
            // The premise: the traffic counter of the app counts bytes over the loopback.
            val received = TrafficStats.getUidRxBytes(Process.myUid()) - rxBefore
            assertTrue("the counter saw the bytes: $received of ${chatter.sent}", received >= chatter.sent / 2)
            assertTrue("monitoring still tries", MonitorMode.state != WatchdogState.OFF)
        }
    }

    /**
     * A start that reaches the service right behind its stop, as when "start" is tapped at the
     * moment a failed start ends, is not lost. Android hands both to the same instance; the stop
     * must not end the service after the start began monitoring. Afterwards monitoring runs as a
     * started service, so it goes on once the app is closed.
     */
    @Test
    fun aStartRightBehindAStopIsNotLost() {
        start(cameraUrl)
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        repeat(STOP_START_ROUNDS) { round ->
            DiagnosticLog.clear()
            // Both reach Android before the service can handle the stop: the main thread is busy.
            instrumentation.runOnMainSync {
                context.startService(MonitorService.stopIntent(context))
                ContextCompat.startForegroundService(context, MonitorService.startIntent(context, cameraUrl, ""))
            }
            waitUntil("round $round: the stop and the start are handled", 10_000) {
                val log = DiagnosticLog.text()
                "stop monitoring after" in log && "start monitoring," in log
            }
            assertTrue(
                "round $round: the start was on its way when the service stopped: ${DiagnosticLog.text()}",
                "another start is on its way" in DiagnosticLog.text(),
            )
            waitUntil("round $round: connected again", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        }
        // The app goes away; only a started service outlives it.
        scenario.moveToState(Lifecycle.State.DESTROYED)
        SystemClock.sleep(SERVICE_SETTLE_MS)
        assertEquals("monitoring goes on: ${DiagnosticLog.text()}", WatchdogState.CONNECTED, MonitorMode.state)
        @Suppress("DEPRECATION")
        val service = context.getSystemService(ActivityManager::class.java).getRunningServices(Int.MAX_VALUE)
            .firstOrNull { it.service.className == MonitorService::class.java.name }
        assertTrue("the service runs in front", service?.foreground == true)
        assertFalse(MonitorMode.alarm)
    }

    /**
     * F33, F33a: a call pauses the sound of the monitor, a noise from the camera makes the phone
     * vibrate, and after the call the sound is back by itself. The watchdog stays connected.
     */
    @Test
    fun aCallPausesTheSoundAndItComesBack() {
        try {
            DiagnosticLog.clear()
            start(cameraUrl)
            waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
            assertEquals(1f, MonitorMode.volume)
            AudioOutput.waitUntilAudible("the camera's sound plays at the audio output", SOUND_AT_OUTPUT_MS)

            val card = connectLikeTheCard()
            try {
                MonitorService.callForTests = true
                waitUntil("the sound is paused", 5_000) { MonitorMode.volume == 0f }
                // At the output too: the player runs on at the volume 0, not only the flag says so.
                AudioOutput.waitUntilSilencedByTheApp("the call silences the player at the output")
                assertTrue(MonitorMode.callText.isNotEmpty())
                // Issue #93: the state says that the call pauses the sound, the line below it that
                // a noise still makes the phone vibrate.
                val paused = context.getString(R.string.watchdog_connected_call_paused)
                val vibrates = context.getString(R.string.notification_noise_vibrates)
                waitUntil("the card says the sound is paused", 5_000) {
                    titleOf(card) == paused && subtitleOf(card).startsWith(vibrates)
                }
            } finally {
                instrumentation.runOnMainSync { card.release() }
            }
            // The test tone is a noise as loud as a crying child.
            waitUntil("the noise is reported by a vibration", 10_000) { "noise from the camera, vibrating (call=true" in DiagnosticLog.text() }
            assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
            assertTrue("the hint names the vibration: ${MonitorMode.callText}", MonitorMode.callText.isNotEmpty())

            MonitorService.callForTests = false
            waitUntil("the sound is back", 5_000) { MonitorMode.volume == 1f }
            AudioOutput.waitUntilAudible("after the call the sound plays at the output again")
            // The service writes the volume first and the hint right after it.
            waitUntil("the hint about the call is gone", 5_000) { MonitorMode.callText.isEmpty() }
            assertFalse(MonitorMode.alarm)
        } finally {
            MonitorService.callForTests = null
        }
    }

    /**
     * F11: muting on the media card takes two taps, the first one asks and "confirm" mutes.
     * "Cancel" leaves the sound on, and unmuting takes one tap.
     */
    @Test
    fun mutingOnTheCardTakesTwoTapsAndUnmutingOne() {
        start(cameraUrl)
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        val card = connectLikeTheCard()
        try {
            // Heard: the title says that sound arrives.
            val receiving = context.getString(R.string.watchdog_connected)
            waitUntil("the card says that sound arrives", 5_000) { titleOf(card) == receiving }
            AudioOutput.waitUntilAudible("the camera's sound plays at the audio output", SOUND_AT_OUTPUT_MS)

            // F30: the test tone fills at least one step of the level bar below the title.
            val levelPrefix = context.getString(R.string.notification_level, AudioLevel.BAR_FULL)
            waitUntil("the card shows the level of the test tone", 15_000) { levelPrefix in subtitleOf(card) }

            // The service has handled a command before its result comes back, so there is
            // nothing to wait for where a tap must not act.
            tap(card, MonitorService.ACTION_MUTE)
            assertEquals("one tap only asks", 1f, MonitorMode.volume)

            tap(card, MonitorService.ACTION_CANCEL)
            tap(card, MonitorService.ACTION_CONFIRM)
            assertEquals("a cancelled question cannot be confirmed", 1f, MonitorMode.volume)

            tap(card, MonitorService.ACTION_MUTE)
            tap(card, MonitorService.ACTION_CONFIRM)
            waitUntil("the monitor is muted", 5_000) { MonitorMode.volume == 0f }
            AudioOutput.waitUntilSilencedByTheApp("the mute silences the player at the output")
            // Issue #93: the title says that the monitor is muted, the line below it what still
            // tells of a noise.
            val vibrates = context.getString(R.string.notification_noise_vibrates)
            waitUntil("the card says muted", 5_000) {
                titleOf(card) == context.getString(R.string.watchdog_connected_muted) && subtitleOf(card).startsWith(vibrates)
            }

            // The same button now means "unmute" and asks nothing.
            tap(card, MonitorService.ACTION_MUTE)
            waitUntil("the sound is back", 5_000) { MonitorMode.volume == 1f }
            AudioOutput.waitUntilAudible("unmuted, the sound plays at the output again")
            waitUntil("the card no longer says muted", 5_000) { vibrates !in subtitleOf(card) }
            assertEquals(receiving, titleOf(card))
            assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
            assertFalse(MonitorMode.alarm)
        } finally {
            instrumentation.runOnMainSync { card.release() }
        }
    }

    /**
     * F12: stopping on the media card takes two taps. One tap, a cancelled question and a
     * question nobody answered in time all leave the monitoring running.
     */
    @Test
    fun stoppingOnTheCardTakesTwoTaps() {
        start(cameraUrl)
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        val card = connectLikeTheCard()
        try {
            tap(card, MonitorService.ACTION_STOP)
            SystemClock.sleep(500)
            assertEquals("one tap only asks", WatchdogState.CONNECTED, MonitorMode.state)

            tap(card, MonitorService.ACTION_CANCEL)
            tap(card, MonitorService.ACTION_CONFIRM)
            SystemClock.sleep(500)
            assertEquals("a cancelled question cannot be confirmed", WatchdogState.CONNECTED, MonitorMode.state)

            tap(card, MonitorService.ACTION_STOP)
            SystemClock.sleep(MonitorService.CARD_QUESTION_MS + QUESTION_MARGIN_MS)
            tap(card, MonitorService.ACTION_CONFIRM)
            SystemClock.sleep(500)
            assertEquals("the question has run out", WatchdogState.CONNECTED, MonitorMode.state)
            assertFalse(MonitorMode.alarm)

            tap(card, MonitorService.ACTION_STOP)
            tap(card, MonitorService.ACTION_CONFIRM)
            waitUntil("monitoring is off", 10_000) { MonitorMode.state == WatchdogState.OFF }
        } finally {
            instrumentation.runOnMainSync { card.release() }
        }
    }

    /**
     * F11, F33: a confirmed "mute" mutes, also when a call has paused the sound between the two
     * taps. An answer without a question does nothing and leaves the card working.
     */
    @Test
    fun aConfirmedMuteStaysAMuteAcrossACall() {
        try {
            DiagnosticLog.clear()
            start(cameraUrl)
            waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
            val card = connectLikeTheCard()
            try {
                tap(card, MonitorService.ACTION_CONFIRM)
                tap(card, MonitorService.ACTION_CANCEL)
                assertEquals("an answer without a question does nothing", 1f, MonitorMode.volume)
                assertEquals(WatchdogState.CONNECTED, MonitorMode.state)

                tap(card, MonitorService.ACTION_MUTE)
                MonitorService.callForTests = true
                waitUntil("the call pauses the sound", 5_000) { MonitorMode.volume == 0f }
                tap(card, MonitorService.ACTION_CONFIRM)
                assertEquals("the sound stays off during the call", 0f, MonitorMode.volume)

                MonitorService.callForTests = false
                waitUntil("the end of the call is seen", 5_000) { "call ended" in DiagnosticLog.text() }
                // The log line comes before the new volume, both on the main thread.
                instrumentation.runOnMainSync {}
                assertEquals("the monitor is still muted after the call", 0f, MonitorMode.volume)

                tap(card, MonitorService.ACTION_MUTE)
                waitUntil("the sound is back", 5_000) { MonitorMode.volume == 1f }
                tap(card, MonitorService.ACTION_STOP)
                tap(card, MonitorService.ACTION_CONFIRM)
                waitUntil("monitoring is off", 10_000) { MonitorMode.state == WatchdogState.OFF }
                assertFalse(MonitorMode.alarm)
            } finally {
                instrumentation.runOnMainSync { card.release() }
            }
        } finally {
            MonitorService.callForTests = null
        }
    }

    /**
     * A controller of the app's own package may send what the media card of Android sends. The
     * controller lives on the main thread, like the one of the card.
     */
    private fun connectLikeTheCard(): MediaController {
        val token = SessionToken(context, ComponentName(context, MonitorService::class.java))
        return onMain { MediaController.Builder(context, token).buildAsync() }
    }

    /** The title of the card, read on the main thread where the controller lives. */
    private fun titleOf(card: MediaController): String = onMainValue { card.mediaMetadata.title?.toString().orEmpty() }

    private fun subtitleOf(card: MediaController): String = onMainValue { card.mediaMetadata.artist?.toString().orEmpty() }

    private fun <T> onMainValue(read: () -> T): T {
        val value = AtomicReference<T>()
        instrumentation.runOnMainSync { value.set(read()) }
        return value.get()
    }

    /** Sends the command of a button of the card and waits until the service has handled it. */
    private fun tap(card: MediaController, action: String) {
        val result = onMain { card.sendCustomCommand(SessionCommand(action, Bundle.EMPTY), Bundle.EMPTY) }
        assertEquals("the service accepts $action", SessionResult.RESULT_SUCCESS, result.resultCode)
    }

    private fun <T> onMain(ask: () -> Future<T>): T {
        val future = AtomicReference<Future<T>>()
        instrumentation.runOnMainSync { future.set(ask()) }
        return future.get().get(10, TimeUnit.SECONDS)
    }

    private fun start(url: String) {
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, url, ""))
    }

    /** T6: waits against the clock of the device, with a generous limit for slow runners. */
    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(100)
        }
        throw AssertionError(
            "Timed out after $timeoutMs ms waiting until $what. " +
                "State ${MonitorMode.state}, watchdog \"${MonitorMode.watchdogText}\", notice \"${MonitorMode.notice}\"",
        )
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"

        /** CONNECTED comes as the player plays; its first sound may still be on its way to the output. */
        const val SOUND_AT_OUTPUT_MS = 10_000L
        const val TEST_TONE_HZ = 1000.0

        const val OTHER_HZ = 1500.0

        /** The service waits ten seconds before it treats the app as gone; with room for a slow runner. */
        const val BACKGROUND_SEEN_MS = 30_000L

        /** ffmpeg's sine source has an amplitude of 1/8, which is -18 dBFS. */
        val TONE_LEVEL_DBFS = -24.0..-12.0
        const val OTHER_TONE_MARGIN_DB = 12.0

        /** The default grace period of 30 seconds counts from the start, and a slow runner. */
        const val START_FAILURE_MS = 60_000L

        /** Long enough for several attempts to connect and their refusals. */
        const val NOT_CONNECTED_WATCH_MS = 12_000L
        const val STOP_START_ROUNDS = 5
        const val SERVICE_SETTLE_MS = 3_000L

        /** Past the end of the question on the card, also on a slow runner. */
        const val QUESTION_MARGIN_MS = 1_500L
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

        // Not getLoopbackAddress(): on Android that is ::1; see TcpRelay.
        const val LOOPBACK = "127.0.0.1"
        const val LISTEN_QUEUE = 50

        /** A documentation address (RFC 5737), never one of the phone's. */
        const val NOT_THE_PHONE = "192.0.2.1"

        /** A name that is never looked up here (RFC 2606), for the camera stored by name. */
        const val CAMERA_NAME = "camera.example"
    }
}
