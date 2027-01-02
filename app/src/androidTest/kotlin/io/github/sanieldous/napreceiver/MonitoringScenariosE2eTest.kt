package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.discovery.CameraLocating
import io.github.sanieldous.napreceiver.discovery.Located
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Scenarios 3, 16 and 18 of section 13.3 where the other tests left a part open (issue #183): what
 * the server is asked for in the background, a stream without an audio track at the start, and a
 * camera whose address changes while monitoring runs. Default settings: a grace period of 30 s and
 * a detection time of 5 s.
 */
@RunWith(AndroidJUnit4::class)
class MonitoringScenariosE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL

    /** A stream with a picture and no audio track, the path "silent" of e2e/mediamtx.yml. */
    private val silentUrl: String = cameraUrl.substringBeforeLast('/') + "/silent"
    private var relay: TcpRelay? = null
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun setUp() {
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        }
        Cleanup.clearStores(context)
        notifications.cancelAll()
        SetupMarker(context).finished = true
        // The app must be on screen, otherwise Android does not let it start the service.
        scenario = ActivityScenario.launch(MainActivity::class.java)
        MonitorMode.notice = ""
        DiagnosticLog.clear()
    }

    @After
    fun tearDown() {
        MonitorService.locatorForTests = null
        MonitorService.backgroundDelayForTestsMs = null
        try {
            instrumentation.runOnMainSync { MonitorMode.set(true) }
            Cleanup.stopMonitoring(context)
        } finally {
            try {
                relay?.close()
            } finally {
                scenario?.close()
                notifications.cancelAll()
                Cleanup.clearStores(context)
            }
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    /**
     * Scenario 3, F10, F10b, P1: in the background the server is asked for the audio track alone,
     * and the sound goes on. The relay stands where the server is and reads the requests of the
     * app: in front a session sets up both tracks, in the background only the one the camera
     * describes as audio, and back in front both again. The camera passed the test of F10b (the
     * switch "audio only in the background" is on); without it both tracks stay requested (F10a).
     */
    @Test
    fun inTheBackgroundTheServerIsAskedForTheSoundAlone() {
        val relay = useRelay(TcpRelay(cameraHost(), cameraPort(), recording = true))
        MonitorService.backgroundDelayForTestsMs = BACKGROUND_DELAY_MS
        start(MonitorService.startIntent(context, relay.route(cameraUrl), "", audioOnlyInBackground = true))
        waitUntil("state is CONNECTED", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        assertTracks("in front", playedSessions(relay).last(), video = true)

        val beforeBackground = relay.openedConnections.get()
        val inFront = playedSessions(relay).filter { it <= beforeBackground }
        var beforeFront = 0
        DiagnosticLog.clear()
        instrumentation.runOnMainSync { MonitorMode.set(false) }
        try {
            waitUntil("a session for the sound alone plays", MODE_CHANGE_MS) {
                "stream (audio only)" in DiagnosticLog.text() &&
                    MonitorMode.state == WatchdogState.CONNECTED &&
                    playedSessions(relay).any { it > beforeBackground }
            }
            // The session with the picture is over, not left playing beside the new one.
            waitUntil("the sessions in front are over: ${endOf(relay, inFront)}", UI_MS) {
                relay.closedConnections.containsAll(inFront)
            }
            Log.i(LOG_TAG, "scenario 3, the end of the sessions in front: ${endOf(relay, inFront)}")
            // The sound keeps coming for longer than the watchdog needs to miss it.
            val meter = checkNotNull(MonitorMode.levelMeter) { "the service publishes its level meter" }
            val buffersBefore = meter.totalBuffers
            val watchedFrom = SystemClock.elapsedRealtime()
            while (SystemClock.elapsedRealtime() - watchedFrom < DETECTION_MS + TICKS_MS) {
                assertEquals("still connected: ${DiagnosticLog.text()}", WatchdogState.CONNECTED, MonitorMode.state)
                SystemClock.sleep(POLL_MS)
            }
            assertTrue("sound was decoded in the background", meter.totalBuffers != buffersBefore)
            meter.probeHz = TEST_TONE_HZ
            waitUntil("the test tone arrives in the background", UI_MS) { meter.probeDbfs in TONE_LEVEL_DBFS }
            assertFalse(MonitorMode.alarm)
            assertFalse("the app stayed in the background", MonitorMode.foreground)
            val background = playedSessions(relay).filter { it > beforeBackground }
            background.forEach { assertTracks("in the background", it, video = false) }
        } finally {
            // Before the switch: the service follows it at once, and its new connection must not
            // be counted among the ones before.
            beforeFront = relay.openedConnections.get()
            instrumentation.runOnMainSync { MonitorMode.set(true) }
        }

        // Back in front, the next session asks for both tracks again: the picture is needed.
        waitUntil("a session with the picture plays again", MODE_CHANGE_MS) {
            MonitorMode.state == WatchdogState.CONNECTED && playedSessions(relay).any { it > beforeFront }
        }
        assertTracks("back in front", playedSessions(relay).last(), video = true)
        assertFalse(MonitorMode.alarm)
    }

    /**
     * Scenario 16, F22a: the camera describes a stream with a picture and no audio track. That is
     * no monitoring: the start ends at once, not after the grace period, with the cause named in
     * the app and in the notification, without an alarm and without further attempts.
     */
    @Test
    fun aStreamWithoutAnAudioTrackEndsTheStartAtOnceWithAClearMessage() {
        val relay = useRelay(TcpRelay(cameraHost(), cameraPort()))
        val startedAt = SystemClock.elapsedRealtime()
        start(MonitorService.startIntent(context, relay.route(silentUrl), ""))
        // Well within the grace period of 30 s: a start that waited for it would not make it.
        waitUntil("the app reports the failed start", NO_TRACK_MS) { MonitorMode.notice.isNotEmpty() }
        val endedAfterMs = SystemClock.elapsedRealtime() - startedAt
        val log = DiagnosticLog.text()
        val cause = context.getString(R.string.cause_no_audio_track)
        assertEquals(log, context.getString(R.string.notice_start_failed_title) + ": " + cause, MonitorMode.notice)
        assertTrue("ended after $endedAfterMs ms, before the grace period", endedAfterMs < GRACE_MS)
        // The camera did describe its stream: a picture, and no sound.
        val tracks = log.lines().filter { "tracks: " in it }
        assertTrue("the stream was described: $log", tracks.any { "video/" in it })
        assertTrue("without an audio track: $tracks", tracks.none { "audio/" in it })
        assertFalse("never connected: $log", "-> CONNECTED" in log)
        assertFalse("no alarm: $log", "-> ALARM" in log)
        assertEquals(WatchdogState.OFF, MonitorMode.state)
        assertFalse(MonitorMode.alarm)
        assertFalse(MonitorMode.alarmSounding)
        waitUntil("the notification of the failed start is posted", UI_MS) {
            notifications.activeNotifications.any {
                it.id == NOTIFICATION_START_FAILURE &&
                    it.notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ==
                    context.getString(R.string.notice_start_failed_text, cause)
            }
        }

        // No endless attempts: nothing connects anew afterwards, as the camera sees it too.
        val attempts = attemptsIn(DiagnosticLog.text())
        val connects = relay.acceptedAtMs.size
        SystemClock.sleep(RETRY_WATCH_MS)
        assertEquals(WatchdogState.OFF, MonitorMode.state)
        assertEquals("no attempt after the end: ${DiagnosticLog.text()}", attempts, attemptsIn(DiagnosticLog.text()))
        assertEquals("no connection to the camera after the end", connects, relay.acceptedAtMs.size)
    }

    /**
     * Scenario 18, F38: the camera plays, then it has a new address. Its old one stays silent, the
     * look in the home network finds it at the new one (the answer is the test's, as in
     * MonitoringE2eTest.aCameraAtANewAddressIsFoundAgain, because the emulator has no ONVIF
     * device), and the app connects there within the grace period: no alarm, the notice names
     * both addresses, and the tone comes from the new address.
     *
     * The old address is a relay on the phone at the camera's own port, the new one the test
     * camera itself; the app keeps the port when it moves (F38).
     */
    @Test
    fun aCameraThatMovesDuringMonitoringIsFoundAgainWithoutAlarm() {
        val bound = runCatching { TcpRelay(cameraHost(), cameraPort(), listenPort = cameraPort()) }
        assumeOnPhonesRequireOnThePipeline(
            "the relay needs port ${cameraPort()} on $LOOPBACK, the camera's port, free in the phone: ${bound.exceptionOrNull()}",
            bound.isSuccess,
        )
        val relay = useRelay(bound.getOrThrow())
        val oldUrl = relay.route(cameraUrl)
        assertTrue("the relay keeps the port of the camera: $oldUrl", "@$LOOPBACK:${cameraPort()}/" in oldUrl)
        val asked = AtomicInteger()
        val moved = AtomicBoolean(false)
        MonitorService.locatorForTests = object : CameraLocating {
            override fun locate(deviceId: String, oldHost: String, oldPort: Int): Located {
                asked.incrementAndGet()
                if (!moved.get()) return Located.StillThere
                return if (deviceId == DEVICE_ID && oldHost == LOOPBACK && oldPort == cameraPort()) Located.At(cameraHost()) else Located.NotFound
            }

            override fun idAt(host: String): String? = null
        }
        start(MonitorService.startIntent(context, oldUrl, "", deviceId = DEVICE_ID))
        waitUntil("state is CONNECTED", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        val meter = checkNotNull(MonitorMode.levelMeter) { "the service publishes its level meter" }
        meter.probeHz = TEST_TONE_HZ
        waitUntil("the test tone arrives at the old address", UI_MS) { meter.probeDbfs in TONE_LEVEL_DBFS }
        assertEquals("nothing looked while the camera played", 0, asked.get())

        DiagnosticLog.clear()
        moved.set(true)
        relay.cut()
        val movedAt = SystemClock.elapsedRealtime()
        var outageSeen = false
        var foundAfterMs = -1L
        var buffersAtFound = 0L
        // Watched, not slept: an alarm at any moment fails the test.
        while (SystemClock.elapsedRealtime() - movedAt < GRACE_MS + TICKS_MS) {
            val log = DiagnosticLog.text()
            assertNotEquals("no alarm: $log", WatchdogState.ALARM, MonitorMode.state)
            assertFalse("no alarm: $log", MonitorMode.alarm)
            if (MonitorMode.state != WatchdogState.CONNECTED) outageSeen = true
            if (foundAfterMs < 0 && outageSeen && MonitorMode.state == WatchdogState.CONNECTED &&
                "camera found again at a new address" in log
            ) {
                foundAfterMs = SystemClock.elapsedRealtime() - movedAt
                buffersAtFound = checkNotNull(MonitorMode.levelMeter).totalBuffers.toLong()
            }
            SystemClock.sleep(POLL_MS)
        }
        val log = DiagnosticLog.text()
        assertTrue("the move was seen as an outage: $log", outageSeen)
        assertTrue("found again within the grace period, not after $foundAfterMs ms: $log", foundAfterMs in 0 until GRACE_MS)
        assertTrue("the app looked for the camera: $log", asked.get() >= 1 && "looking for the camera at another address" in log)
        assertFalse("no alarm: $log", "-> ALARM" in log)
        assertEquals(log, WatchdogState.CONNECTED, MonitorMode.state)
        assertTrue(
            "the notice names both addresses: ${MonitorMode.notice}",
            LOOPBACK in MonitorMode.notice && cameraHost() in MonitorMode.notice,
        )
        // The sound comes from the new address: since the move the relay at the old one closes every
        // connection it is offered (cut), so whatever sound is decoded now came from the camera at
        // its new address. Counted from the moment it was found, so a level left over from before
        // the move cannot pass.
        val newMeter = checkNotNull(MonitorMode.levelMeter) { "the service publishes its level meter" }
        newMeter.probeHz = TEST_TONE_HZ
        waitUntil("the test tone arrives from the new address", UI_MS) {
            newMeter.totalBuffers.toLong() >= buffersAtFound + FRESH_BUFFERS && newMeter.probeDbfs in TONE_LEVEL_DBFS
        }
        // The notice of the move (id 5, posted with the notice above) stands in a group of the app.
        waitUntil("the notification of the move is posted", UI_MS) { notifications.activeNotifications.any { it.id == NOTIFICATION_MOVED } }
        AppGroups.assertOnlyTheAlarmUngrouped(notifications)
    }

    /**
     * F21, F22, F38 (review of #438): a look that is still going on when the alarm is due does not
     * hold it up. The camera goes, the look begins and never ends by itself, and the alarm comes
     * after the grace period as always. Nothing of the look has come back by then.
     */
    @Test
    fun aLookThatIsStillGoingOnDoesNotDelayTheAlarm() {
        val relay = useRelay(TcpRelay(cameraHost(), cameraPort()))
        val begun = AtomicInteger()
        val ended = AtomicInteger()
        val release = CountDownLatch(1)
        MonitorService.locatorForTests = object : CameraLocating {
            override fun locate(deviceId: String, oldHost: String, oldPort: Int): Located {
                begun.incrementAndGet()
                release.await(LOOK_LIMIT_MS, TimeUnit.MILLISECONDS)
                ended.incrementAndGet()
                return Located.NotFound
            }

            override fun idAt(host: String): String? = null
        }
        try {
            start(MonitorService.startIntent(context, relay.route(cameraUrl), "", deviceId = DEVICE_ID))
            waitUntil("state is CONNECTED", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
            relay.cut()
            val goneAt = SystemClock.elapsedRealtime()
            waitUntil("the look has begun", GRACE_MS) { begun.get() == 1 }
            val lookAfter = SystemClock.elapsedRealtime() - goneAt
            waitUntil("the alarm sounds", GRACE_MS + TICKS_MS) { MonitorMode.alarmSounding }
            val alarmAfter = SystemClock.elapsedRealtime() - goneAt
            Log.i(LOG_TAG, "MEASURED alarm during a look: $alarmAfter ms after the camera went, the look began after $lookAfter ms")
            val log = DiagnosticLog.text()
            assertEquals("one look, still going on at the alarm: $log", 1 to 0, begun.get() to ended.get())
            assertTrue("the alarm within its bounds, not after $alarmAfter ms: $log", alarmAfter in GRACE_MS..GRACE_MS + TICKS_MS)
        } finally {
            // The worker of the service is free again before monitoring is stopped.
            release.countDown()
        }
    }

    private fun useRelay(relay: TcpRelay): TcpRelay {
        this.relay?.close()
        this.relay = relay
        return relay
    }

    private fun start(intent: Intent) {
        ContextCompat.startForegroundService(context, intent)
    }

    private fun cameraHost(): String = checkNotNull(Uri.parse(cameraUrl).host)

    private fun cameraPort(): Int = Uri.parse(cameraUrl).port.takeIf { it > 0 } ?: RTSP_PORT

    /** The connections in which the app asked the camera to play, in the order they were opened. */
    private fun playedSessions(relay: TcpRelay): List<Int> =
        relay.rtsp.filter { it.fromApp && it.method == "PLAY" }.map { it.connection }.distinct().sorted()

    /**
     * The tracks [connection] set up, as the server sees them: the audio track the camera described
     * always, and the video track if and only if [video].
     */
    private fun assertTracks(where: String, connection: Int, video: Boolean) {
        val relay = checkNotNull(this.relay)
        val messages = relay.rtsp.filter { it.connection == connection }
        val requests = messages.filter { it.fromApp }.map { it.text.substringBefore("\r\n") }
        val description = messages.firstOrNull { !it.fromApp && "\nm=audio" in it.text }?.text
        checkNotNull(description) { "$where: the camera described its stream in connection $connection: $requests" }
        val controls = controlsOf(description)
        val audio = checkNotNull(controls["audio"]) { "$where: the description names the audio track: $description" }
        val picture = checkNotNull(controls["video"]) { "$where: the description names the video track: $description" }
        val setUp = messages.filter { it.fromApp && it.method == "SETUP" }.map { it.uri }.distinct()
        assertTrue("$where: the audio track is set up, $requests", setUp.any { names(it, audio) })
        assertEquals("$where: the video track is set up: $video, $requests", video, setUp.any { names(it, picture) })
        assertEquals("$where: no other track, $requests", if (video) 2 else 1, setUp.size)
    }

    /** The control address of each media of a session description (RFC 4566), by kind of media. */
    private fun controlsOf(description: String): Map<String, String> {
        val controls = mutableMapOf<String, String>()
        var media: String? = null
        for (line in description.substringAfter("\r\n\r\n").lines().map { it.trim() }) {
            if (line.startsWith("m=")) media = line.removePrefix("m=").substringBefore(' ')
            if (line.startsWith("a=control:") && media != null) controls.putIfAbsent(media, line.removePrefix("a=control:"))
        }
        return controls
    }

    /** Whether the address of a SETUP names [control], absolute or relative to the session. */
    private fun names(uri: String, control: String): Boolean =
        if (control.startsWith("rtsp://", ignoreCase = true)) uri == control else uri.endsWith("/$control")

    /** How each connection ended, for scenario 3: whether the app sent TEARDOWN, and who closed it. */
    private fun endOf(relay: TcpRelay, connections: List<Int>): String = connections.joinToString { connection ->
        val teardown = relay.rtsp.any { it.connection == connection && it.fromApp && it.method == "TEARDOWN" }
        "connection $connection: TEARDOWN $teardown, over ${connection in relay.closedConnections}, " +
            "closed by the app ${connection in relay.closedByApp}, by the camera ${connection in relay.closedByCamera}"
    }

    private fun attemptsIn(log: String): Int = log.lines().count { "connecting to " in it || "reconnect attempt" in it }

    /** T6: waits against the clock of the device, with a generous limit for slow runners. */
    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MS)
        }
        throw AssertionError(
            "Timed out after $timeoutMs ms waiting until $what. " +
                "State ${MonitorMode.state}, watchdog \"${MonitorMode.watchdogText}\", notice \"${MonitorMode.notice}\"\n" +
                DiagnosticLog.text().lines().takeLast(LOG_LINES).joinToString("\n"),
        )
    }

    private companion object {
        /** `MonitorService.NOTIFICATION_MOVED`: the camera answers at a new address (F38). */
        const val NOTIFICATION_MOVED = 5
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val RTSP_PORT = 554
        const val DEVICE_ID = "urn:uuid:test-camera"

        // Not getLoopbackAddress(): on Android that is ::1; see TcpRelay.
        const val LOOPBACK = "127.0.0.1"
        const val NOTIFICATION_START_FAILURE = 3
        const val TEST_TONE_HZ = 1000.0

        /** ffmpeg's sine source has an amplitude of 1/8, which is -18 dBFS. */
        val TONE_LEVEL_DBFS = -24.0..-12.0

        /** The default settings. */
        const val GRACE_MS = 30_000L
        const val DETECTION_MS = 5_000L

        /** A few ticks of the watchdog and the time to publish the state, with room for a slow runner. */
        const val TICKS_MS = 5_000L
        const val CONNECT_MS = 30_000L

        /** Far past the alarm, so that a look ends only when the test lets it. */
        const val LOOK_LIMIT_MS = 120_000L

        /** The service changes to the background stream this long after the app went there. */
        const val BACKGROUND_DELAY_MS = 1_000L

        /** The delay, the new session and its first sound, with room for a slow runner. */
        const val MODE_CHANGE_MS = 30_000L

        /** A start without an audio track ends as soon as the camera has described its stream. */
        const val NO_TRACK_MS = 20_000L
        const val RETRY_WATCH_MS = 5_000L
        const val UI_MS = 15_000L
        const val POLL_MS = 100L
        const val LOG_LINES = 40
        const val LOG_TAG = "MonitoringScenarios"

        /** Sound buffers decoded after the camera was found again: well past anything left over. */
        const val FRESH_BUFFERS = 20L
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
