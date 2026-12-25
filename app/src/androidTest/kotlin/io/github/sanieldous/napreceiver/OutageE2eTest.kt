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
import io.github.sanieldous.napreceiver.core.alarm.AlarmToneCheck
import io.github.sanieldous.napreceiver.core.reconnect.AttemptTime
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import io.github.sanieldous.napreceiver.playback.NotificationChannels
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Section 13.3, "Ausfälle", and acceptance tests 1 and 2 of section 9: the test camera goes away
 * and comes back, played by a [TcpRelay] between the app and the camera of `e2e/start-camera.sh`.
 * With it, what the media card shows during an outage and an alarm (section 8.1, "Medienkarte").
 * Detection time and grace period are the shortest the settings allow (T3).
 */
@RunWith(AndroidJUnit4::class)
class OutageE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL

    /** The same tone as AAC, the path "aac" of e2e/mediamtx.yml, on the same server. */
    private val aacUrl: String =
        InstrumentationRegistry.getArguments().getString("aacCameraUrl") ?: (cameraUrl.substringBeforeLast('/') + "/aac")

    /**
     * The same tone as 16-bit linear PCM (L16) beside a picture, the path "format-l16" of
     * e2e/mediamtx.yml: a format that keeps F19a (data alone keeps a standing connection). Since
     * issue #261 AAC counts as sent continuously, like G.711; Opus does not play with Media3 1.11.1
     * (StreamFormatsE2eTest). The path starts its sender only when asked for ([CameraWake]).
     */
    private val pcmUrl: String = cameraUrl.substringBeforeLast('/') + "/format-l16"
    private val notifications = context.getSystemService(NotificationManager::class.java)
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
        SettingsStore(context).save(SHORT)
        // O8: these tests begin on the home screen, past the guided first start.
        SetupMarker(context).finished = true
        val camera = Uri.parse(cameraUrl)
        relay = TcpRelay(checkNotNull(camera.host), camera.port.takeIf { it > 0 } ?: RTSP_PORT)
        notifications.cancelAll()
        // The app must be on screen, otherwise Android does not let it start the service.
        scenario = ActivityScenario.launch(MainActivity::class.java)
        MonitorMode.notice = ""
        DiagnosticLog.clear()
    }

    @After
    fun tearDown() {
        try {
            Cleanup.stopMonitoring(context)
        } finally {
            try {
                // Also a hang ends here: every socket and thread of the relay.
                relay?.close()
            } finally {
                scenario?.close()
                Cleanup.clearStores(context)
                notifications.cancelAll()
                MonitorMode.notice = ""
            }
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    /**
     * Scenario 5, acceptance test 1, F22 to F24: the camera goes away. The outage is seen, the
     * alarm comes after the grace period, names the cause, sounds on the alarm channel and shows
     * its notification. The card then offers to acknowledge and nothing else; once acknowledged it
     * shows no button for eight seconds, so that a finger on its way does not hit mute or stop.
     */
    @Test
    fun aCameraThatGoesAwayRaisesTheAlarmAndTheCardOffersOnlyToAcknowledgeIt() {
        startConnected()
        MediaCard(instrumentation).use { card ->
            waitUntil("the card offers mute and stop", 10_000) { card.buttons == NORMAL }

            val cutAt = SystemClock.elapsedRealtime()
            relay().cut()
            waitUntil("the outage is seen", DETECTION_MS + SLOW_MARGIN_MS) { MonitorMode.state == WatchdogState.INTERRUPTED }
            assertFalse("no alarm before the grace period", MonitorMode.alarm)
            waitUntil("the card says interrupted and why", UI_MS) {
                MonitorMode.causeText.isNotEmpty() &&
                    card.title == context.getString(R.string.card_interrupted) &&
                    card.subtitle.startsWith(MonitorMode.causeText)
            }

            waitUntil("the alarm", GRACE_MS + DETECTION_MS + SLOW_MARGIN_MS) { MonitorMode.state == WatchdogState.ALARM }
            assertTrue(
                "the alarm waited for the grace period",
                SystemClock.elapsedRealtime() - cutAt >= GRACE_MS - CLOCK_TOLERANCE_MS,
            )
            // The service publishes the state first and starts the sound right after it.
            waitUntil("the alarm sounds", UI_MS) { MonitorMode.alarmSounding }
            // F23: the alarm is heard, and at once: a player of the alarm has started, not only
            // been created. The tone check asks a silent tone to play again by itself some seconds
            // later, which hid a first start that never played (counter-proof alarm-silent, big run
            // 51456837247: this test passed); the bound is shorter than that.
            waitUntil("the alarm sound plays, at once with the alarm", FIRST_TONE_MS) { Phone.alarmSoundPlays() }
            // F24: the cause is named.
            assertTrue(MonitorMode.causeText.isNotEmpty())
            assertTrue(MonitorMode.watchdogText, MonitorMode.causeText in MonitorMode.watchdogText)
            // T4: the notification of the alarm is visible ...
            waitUntil("the alarm notification is shown", UI_MS) {
                notifications.activeNotifications.any { it.notification.category == Notification.CATEGORY_ALARM }
            }
            // ... and the sound runs on the alarm channel. The emulator of the tests has alarm sounds,
            // so this is not left to chance: the service must say it found one, and it must play.
            // The service sets the flag before it writes the line.
            waitUntil("the service says whether it found an alarm sound", UI_MS) { "sound available=" in DiagnosticLog.text() }
            assertTrue("the service found an alarm sound", "sound available=true" in DiagnosticLog.text())
            // N3, F23: on the alarm stream, at a volume above zero and not muted.
            waitUntil("the alarm sound is audible", UI_MS) { Phone.alarmAudibleProblem().isEmpty() }

            waitUntil("the card says alarm", UI_MS) { card.title == context.getString(R.string.card_alarm) }
            waitUntil("the card offers one button", UI_MS) { card.buttons.size == 1 }
            assertEquals(listOf(context.getString(R.string.action_acknowledge)), card.buttonNames)
            val acknowledge = card.buttons.single()
            // F11: the plain notification has the title of the card and no button beside the alarm.
            // The service writes it twice, with the new state and once the sound started without
            // the buttons: the second one counts.
            waitUntil("the notification says alarm, without a button", UI_MS) {
                ongoingTitle() == context.getString(R.string.card_alarm) && ongoingActions().isEmpty()
            }

            // Mute and stop are not on offer, and sent anyway they do nothing.
            card.tap(MonitorService.ACTION_MUTE)
            card.tap(MonitorService.ACTION_STOP)
            card.tap(MonitorService.ACTION_CONFIRM)
            // A mute or stop that was taken would ask first: the card would change its buttons and text.
            assertEquals(listOf(acknowledge), card.buttons)
            assertEquals(context.getString(R.string.card_alarm), card.title)
            assertFalse(card.subtitle, card.subtitle == context.getString(R.string.card_confirm_mute))
            assertFalse(card.subtitle, card.subtitle == context.getString(R.string.card_confirm_stop))
            assertEquals(1f, MonitorMode.volume)
            assertEquals(WatchdogState.ALARM, MonitorMode.state)
            assertTrue("the alarm still sounds", MonitorMode.alarmSounding)

            val acknowledgedAt = SystemClock.elapsedRealtime()
            card.tap(acknowledge)
            waitUntil("the alarm sound ends", UI_MS) { !MonitorMode.alarmSounding }
            // The tone itself, not only the flag of the app.
            waitUntil("the alarm tone stops", UI_MS) { !Phone.anyAlarmPlayer() }
            waitUntil("the card shows no button", UI_MS) { card.buttons.isEmpty() }
            // Nor does the plain notification during the lock, and its "stop" sent anyway asks nothing.
            assertEquals(emptyList<String>(), ongoingActions())
            context.startService(Intent(context, MonitorService::class.java).setAction(MonitorService.ACTION_ASK_STOP))
            // A tap that lands during the lock asks nothing.
            card.tap(MonitorService.ACTION_MUTE)
            assertTrue(card.buttons.isEmpty())
            assertEquals(1f, MonitorMode.volume)
            assertFalse(card.subtitle, card.subtitle == context.getString(R.string.card_confirm_mute))
            assertEquals(emptyList<String>(), ongoingActions())
            assertFalse(card.subtitle, card.subtitle == context.getString(R.string.card_confirm_stop))

            waitUntil("the buttons come back", CARD_LOCK_MS + SLOW_MARGIN_MS) { card.buttons == NORMAL }
            waitUntil("the notification offers stop again", UI_MS) {
                ongoingActions() == listOf(context.getString(R.string.action_stop))
            }
            assertTrue(
                "the card stayed without buttons for eight seconds",
                SystemClock.elapsedRealtime() - acknowledgedAt >= CARD_LOCK_MS - CLOCK_TOLERANCE_MS,
            )
            // Acknowledged is not over: the camera is still away.
            assertEquals(WatchdogState.ALARM, MonitorMode.state)
            assertEquals(context.getString(R.string.card_alarm), card.title)

            relay().pass()
            waitUntil("the camera is back", RECONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
            waitUntil("the card says so", UI_MS) { card.title == context.getString(R.string.watchdog_connected) }
        }
    }

    /**
     * Scenario 6, acceptance test 2, F25: the camera comes back while the alarm sounds. The app
     * reconnects by itself, the sound stops, and the notice about the outage stays. The card keeps
     * its buttons back for eight seconds after the sound, as after an acknowledgement.
     */
    @Test
    fun whenTheCameraComesBackTheAlarmStopsAndTheNoticeStays() {
        startConnected()
        MediaCard(instrumentation).use { card ->
            relay().cut()
            waitUntil("the alarm", GRACE_MS + DETECTION_MS + SLOW_MARGIN_MS) { MonitorMode.state == WatchdogState.ALARM }
            waitUntil("the alarm sounds", UI_MS) { MonitorMode.alarmSounding }
            waitUntil("the alarm sound plays", UI_MS) { Phone.alarmSoundPlays() }

            val backAt = SystemClock.elapsedRealtime()
            relay().pass()
            waitUntil("the camera is back without a tap", RECONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
            waitUntil("the alarm sound ends", UI_MS) { !MonitorMode.alarmSounding }
            waitUntil("the alarm tone stops", UI_MS) { !Phone.anyAlarmPlayer() }
            assertFalse(MonitorMode.alarm)
            // The service stops the sound first and writes the notice right after it.
            waitUntil("the notice says how long it was", UI_MS) { isBackNotice(MonitorMode.notice) }
            // An information: after a stop it would leave "off" calm on the home screen.
            assertFalse("the notice is no failed start", MonitorMode.noticeStartFailed)
            waitUntil("the notification about the outage stands", UI_MS) {
                notifications.activeNotifications.any {
                    it.notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ==
                        context.getString(R.string.notice_back_title)
                }
            }
            assertFalse(
                "the alarm notification is gone",
                notifications.activeNotifications.any { it.notification.category == Notification.CATEGORY_ALARM },
            )
            // Issue #93: the notice has an id of its own on the channel of the notices, and the alarm
            // notification is cancelled, not replaced: a post on a switched-off channel is dropped.
            val back = checkNotNull(notifications.activeNotifications.firstOrNull { it.id == MonitorService.NOTIFICATION_BACK })
            assertEquals(NotificationChannels.NOTICES, back.notification.channelId)
            assertEquals(context.getString(R.string.notice_back_title), back.notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
            assertFalse("no notification left under the id of the alarm", notifications.activeNotifications.any { it.id == NOTIFICATION_ALARM_ID })
            // "Connection is back" and the notification of monitoring each stand in a group of the app.
            AppGroups.assertOnlyTheAlarmUngrouped(notifications)

            waitUntil("the card says that sound arrives", UI_MS) { card.title == context.getString(R.string.watchdog_connected) }
            waitUntil("the buttons come back", CARD_LOCK_MS + SLOW_MARGIN_MS) { card.buttons == NORMAL }
            assertTrue(
                "no button for eight seconds after the sound",
                SystemClock.elapsedRealtime() - backAt >= CARD_LOCK_MS - CLOCK_TOLERANCE_MS,
            )

            val meter = checkNotNull(MonitorMode.levelMeter)
            meter.probeHz = TEST_TONE_HZ
            waitUntil("the test tone arrives again", 10_000) { meter.probeDbfs > TONE_HEARD_DBFS }

            // A new alarm takes the old "connection is back" away.
            relay().cut()
            waitUntil("the next alarm", GRACE_MS + DETECTION_MS + SLOW_MARGIN_MS) { MonitorMode.alarmSounding }
            waitUntil("the old notice is gone", UI_MS) {
                notifications.activeNotifications.none { it.id == MonitorService.NOTIFICATION_BACK }
            }
        }
    }

    /**
     * Scenarios 7 and 10: the connection stays open but nothing comes through. The watchdog sees it
     * like a disconnect; back within the grace period, there is no alarm.
     */
    @Test
    fun aHangWithoutADisconnectIsAnOutageAndAShortOneRaisesNoAlarm() {
        SettingsStore(context).save(SHORT.copy(gracePeriodSeconds = LONG_GRACE_S))
        startConnected()
        MediaCard(instrumentation).use { card ->
            relay().hang()
            waitUntil("the hang is seen", DETECTION_MS + SLOW_MARGIN_MS) { MonitorMode.state == WatchdogState.INTERRUPTED }
            waitUntil("the card says interrupted and why", UI_MS) {
                MonitorMode.causeText.isNotEmpty() &&
                    card.title == context.getString(R.string.card_interrupted) &&
                    card.subtitle.startsWith(MonitorMode.causeText)
            }

            relay().pass()
            waitUntil("the camera is back", RECONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
            val log = DiagnosticLog.text()
            // The log holds the outage and its end, so that no alarm in it means none came.
            assertTrue("the outage is logged: $log", "CONNECTED -> INTERRUPTED" in log)
            assertTrue("its end is logged: $log", "INTERRUPTED -> CONNECTED" in log)
            assertFalse("no alarm: $log", "-> ALARM" in log)
            assertFalse(MonitorMode.alarm)
            assertFalse(MonitorMode.alarmSounding)
            waitUntil("the card says that sound arrives", UI_MS) { card.title == context.getString(R.string.watchdog_connected) }
            waitUntil("the card offers mute and stop", UI_MS) { card.buttons == NORMAL }
        }
    }

    /**
     * F19, F22b, decision of 23.12.2026 (issue #301), review of PR #302: the link stops while the
     * player still holds seconds of sound. The outage counts from the last packet that arrived, not
     * from that sound: "Unterbrochen" comes the detection time after the link stopped, plus at most
     * a tick, while the held sound still plays. That held sound brings nothing back: no "Verbunden"
     * until the camera is back, and the alarm comes the grace period after the outage was seen.
     *
     * The delay is made as a bandwidth shortage makes it (PR #298): the relay passes half of what
     * the camera sends for a while, then all of it; the backlog arrives at once, and the player holds
     * it. Then the relay stops passing anything.
     *
     * On main the outage came the detection time after the last sound the player played, so never
     * before `lastSoundAt + DETECTION_MS`; this test asserts it comes at least
     * [BEFORE_LAST_SOUND_MS] before that. The positive control: the player still played at least
     * [HELD_SOUND_MS] after the link stopped.
     */
    @Test
    fun theOutageCountsFromTheLastPacketNotFromTheSoundThePlayerStillHolds() {
        SettingsStore(context).save(SHORT)
        useRelay(TcpRelay(cameraHost(), cameraPort(), filtering = true))
        startConnected()
        // The camera's rate as it reaches the app; then half of it, then all of it again.
        val bytesBefore = relay().bytesToApp.get()
        SystemClock.sleep(RATE_SAMPLE_MS)
        val rate = (relay().bytesToApp.get() - bytesBefore) * 1_000 / RATE_SAMPLE_MS
        assertTrue("the camera sends: $rate bytes/s", rate > 0)
        relay().cameraBytesPerSecond = rate / 2
        SystemClock.sleep(SHORTAGE_MS)
        relay().cameraBytesPerSecond = 0
        SystemClock.sleep(AFTER_SHORTAGE_MS)
        assertFalse("no outage while the delay was built: ${DiagnosticLog.text()}", "-> INTERRUPTED" in DiagnosticLog.text())
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
        val meter = checkNotNull(MonitorMode.levelMeter)
        DiagnosticLog.clear()

        val hangAt = SystemClock.elapsedRealtime()
        relay().hang()
        var buffers = meter.totalBuffers
        var lastSoundAt = hangAt
        var outageAt = 0L
        var alarmAt = 0L
        val deadline = hangAt + DETECTION_MS + GRACE_MS + TICKS_MS
        // Until the alarm: the held sound plays meanwhile, until the first attempt replaces the session.
        while (SystemClock.elapsedRealtime() < deadline && alarmAt == 0L) {
            val now = SystemClock.elapsedRealtime()
            val count = meter.totalBuffers
            if (count != buffers) {
                buffers = count
                lastSoundAt = now
            }
            val state = MonitorMode.state
            if (outageAt == 0L && state == WatchdogState.INTERRUPTED) outageAt = now
            if (state == WatchdogState.ALARM) alarmAt = now
            SystemClock.sleep(SOUND_POLL_MS)
        }
        val log = DiagnosticLog.text()
        val outageMs = outageAt - hangAt
        val heldSoundMs = lastSoundAt - hangAt
        val numbers = "link stopped at 0, outage at $outageMs ms, last sound at $heldSoundMs ms, alarm at ${alarmAt - hangAt} ms"
        Log.i(LOG_TAG, "issue #301: $numbers")
        assertTrue("the outage is seen ($numbers): $log", outageAt > 0)
        assertTrue("the player still played what it held, $numbers (positive control): $log", heldSoundMs >= HELD_SOUND_MS)
        assertTrue("not before the detection time, $numbers: $log", outageMs >= DETECTION_MS - CLOCK_TOLERANCE_MS)
        assertTrue("within the detection time and a tick of the link, $numbers: $log", outageMs <= DETECTION_MS + LAST_PACKET_MARGIN_MS)
        assertTrue(
            "while the held sound still played, not the detection time after it as before, $numbers: $log",
            outageAt < lastSoundAt + DETECTION_MS - BEFORE_LAST_SOUND_MS,
        )
        assertTrue("an outage of no data, not of no sound: $log", "CONNECTED -> INTERRUPTED, cause NO_DATA" in log)
        // F22b: the held sound brought nothing back, and the grace period ran once, from the outage.
        assertFalse("the held sound is no return, $numbers: $log", "INTERRUPTED -> CONNECTED" in log)
        assertTrue("the alarm comes, $numbers: $log", alarmAt > 0)
        assertTrue(
            "the alarm the grace period after the outage, not later, $numbers: $log",
            alarmAt - outageAt in GRACE_MS - CLOCK_TOLERANCE_MS..GRACE_MS + LAST_PACKET_MARGIN_MS,
        )

        relay().pass()
        waitUntil("the camera is back", RECONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
    }
    /**
     * F22a (decided by the owner on 23.12.2026): the first sound of a start
     * comes after the detection time (the camera holds its picture and sound for
     * [SLOW_FIRST_SOUND_AT_START_MS] after the connection opens; detection 3 s). The start still
     * says "Verbindet …", with no cause while it only waits, and is "Verbunden" with its first sound
     * at once; no outage told, no alarm, no failed start. Before, its first sound began a return of
     * 3 s, and below "Verbindet …" stood "Die Kamera sendet keinen Ton".
     */
    @Test
    fun aSlowFirstSoundConnectsWithItAndTellsNoOutage() {
        SettingsStore(context).save(SLOW_START)
        useRelay(TcpRelay(cameraHost(), cameraPort(), mediaDelayMs = SLOW_FIRST_SOUND_AT_START_MS))
        val connecting = context.getString(R.string.watchdog_connecting)
        val startedAt = SystemClock.elapsedRealtime()
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay().route(cameraUrl), ""))
        var firstSoundAt = 0L
        var connectedAt = 0L
        var startingSeen = false
        val texts = mutableSetOf<String>()
        while (SystemClock.elapsedRealtime() - startedAt < START_WATCH_MS && (connectedAt == 0L || SystemClock.elapsedRealtime() - connectedAt < AFTER_CONNECTED_MS)) {
            val now = SystemClock.elapsedRealtime()
            // The text first, then the state: the service writes the state before the words, so a
            // text read while the state read after it is not "connected" is no text of "connected".
            val text = MonitorMode.watchdogText
            val state = MonitorMode.state
            if (connectedAt == 0L && state != WatchdogState.CONNECTED) texts += text
            if (state == WatchdogState.INTERRUPTED && connectedAt == 0L) startingSeen = true
            val meter = MonitorMode.levelMeter
            if (firstSoundAt == 0L && meter != null && meter.totalBuffers > 0) firstSoundAt = now
            if (connectedAt == 0L && state == WatchdogState.CONNECTED) connectedAt = now
            SystemClock.sleep(SOUND_POLL_MS)
        }
        val log = DiagnosticLog.text()
        val numbers = "first sound at ${firstSoundAt - startedAt} ms, connected at ${connectedAt - startedAt} ms after the start"
        Log.i(LOG_TAG, "slow first start: $numbers")
        assertTrue("the start went past the detection time (positive control), $numbers: $log", startingSeen)
        assertTrue("connected, $numbers: $log", connectedAt > 0 && firstSoundAt > 0)
        assertEquals("only \"Verbindet …\" before, with no cause, $numbers: $log", setOf("", connecting), texts + "")
        assertTrue(
            "connected with the first sound at once, not after a return of 3 s, $numbers: $log",
            connectedAt - firstSoundAt <= CONNECTED_AT_ONCE_MS,
        )
        assertFalse("no alarm: $log", "-> ALARM" in log)
        assertFalse("no failed start: $log", "monitoring did not start" in log)
        assertTrue("no notice of an outage: ${MonitorMode.notice}", MonitorMode.notice.isEmpty())
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
    }

    /**
     * F16: the camera ends a stream that plays, once, and serves it again at once. The session
     * that ended cannot come back by itself, so the first attempt follows after its wait of one
     * second, though the sound of that session was less than two seconds old; it is not left out
     * in the hope of a return. Before, the next attempt came only once the time of an attempt
     * without sound was over, plus the wait of the second attempt: some 6 to 7 seconds after the
     * end, and with the shortest grace period the return came close to the alarm.
     */
    @Test
    fun aPlayingStreamThatTheCameraEndsIsTriedAgainAfterOneSecond() {
        useRelay(TcpRelay(cameraHost(), cameraPort(), filtering = true))
        // Only the first connection ends, this long after its first sound.
        relay().mediaLifetimeMs = PLAYING_LIFE_MS
        startConnected()
        DiagnosticLog.clear()
        relay().mediaLifetimeMs = TcpRelay.NEVER
        val playing = relay().openedConnections.get()

        waitUntil("the camera ends the stream", PLAYING_LIFE_MS + SLOW_MARGIN_MS) { relay().endedConnections.get() == 1 }
        val endedAt = relay().lastEndedAtMs
        waitUntil("the next attempt", SLOW_MARGIN_MS) { relay().openedConnections.get() > playing }
        val attemptAfterMs = relay().lastOpenedAtMs - endedAt
        waitUntil("connected again", GRACE_MS + SLOW_MARGIN_MS) { "INTERRUPTED -> CONNECTED" in DiagnosticLog.text() }
        val log = DiagnosticLog.text()
        assertTrue("the end is seen: $log", "the camera ended the connection" in log || "player error" in log)
        assertTrue("the first attempt waits one second: $log", "reconnect attempt 1 in 1 s" in log)
        // The wait of one second, and not the time of an attempt without sound and a second wait.
        assertTrue(
            "the next attempt $attemptAfterMs ms after the end: $log",
            attemptAfterMs in FIRST_RECONNECT_DELAY_MS - CLOCK_TOLERANCE_MS..PROMPT_ATTEMPT_MS,
        )
        assertFalse("the first attempt was enough: $log", "reconnect attempt 2 " in log)
        assertFalse("no alarm: $log", "-> ALARM" in log)
        assertFalse(MonitorMode.alarm)
        assertEquals(log, playing + 1, relay().openedConnections.get())
        assertEquals(log, 1, relay().endedConnections.get())
    }

    /**
     * F16, the other side: a session that still stands and brings its sound while the next attempt
     * waits is left alone; no new connection tears down a session that plays. Here a camera that
     * comes back after an outage and needs longer to its first sound than one attempt may wait
     * (F22a): the next attempt is scheduled, the sound arrives during its wait, and the attempt
     * does nothing.
     *
     * The relay holds the sound of the slow session until the test has seen the attempt scheduled
     * and lets it through then, so the test does not depend on which tick of the watchdog sees
     * what. The attempt is the third one, with a wait of 4 s. What remains: the sound must reach
     * the watchdog before that wait is over, which takes the test's poll (0.1 s), the relay and the
     * decoder (some 0.5 s) and at most one tick (1 s): about 2.4 s of margin. The grace period
     * (16 s) leaves the attempt 8 s for its sound (the session is held some 8 to 9 s, about as
     * long as the slow first sound of the other tests), and the sound arrives some 13.5 s after
     * the outage began at the latest on time: about 2.5 s before the alarm would be due.
     */
    @Test
    fun aSessionWhoseSoundArrivesDuringTheWaitIsLeftAlone() {
        SettingsStore(context).save(SHORT.copy(gracePeriodSeconds = SLOW_RETURN_GRACE_S))
        useRelay(TcpRelay(cameraHost(), cameraPort(), filtering = true))
        startConnected()
        DiagnosticLog.clear()
        relay().cut()
        waitUntil("the app tries again", RECONNECT_MS) { "reconnect attempt 2 " in DiagnosticLog.text() }
        // The camera is back, but its sound comes only when the test lets it.
        relay().holdingMedia = true
        val before = relay().openedConnections.get()
        relay().pass()
        waitUntil("the slow session opens", RECONNECT_MS) { relay().openedConnections.get() > before }
        val connections = relay().openedConnections.get()
        val attemptsBefore = attemptLines()

        // The positive control: an attempt is scheduled while the session has no sound.
        waitUntil("an attempt is scheduled during the slow session", AttemptTime.longestMs(SLOW_RETURN_GRACE_S) + TICKS_MS) {
            attemptLines() > attemptsBefore
        }
        relay().holdingMedia = false
        val scheduled = DiagnosticLog.text()
        assertEquals("one attempt scheduled: $scheduled", attemptsBefore + 1, attemptLines())
        assertTrue("it waits 4 s: $scheduled", "reconnect attempt 3 in 4 s" in scheduled)
        assertEquals("still the slow session: $scheduled", connections, relay().openedConnections.get())
        assertTrue("no sound before the attempt was scheduled: $scheduled", MonitorMode.state != WatchdogState.CONNECTED)

        waitUntil("back with the sound", RECONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        // Past the end of the longest wait of the settings, with room for a slow runner.
        SystemClock.sleep(SHORT.maxReconnectDelaySeconds * 1_000L + TICKS_MS)
        // N3 (#309): the relay passes on the 8 to 9 s of sound it held, and the app may reconnect to
        // the live stream for that lag, as a renewal; that is no attempt (CI run 51568341982: one
        // at 10 s after "Verbunden"). Every connection beyond those is an attempt that tore down
        // the session.
        val lagReconnects = { Regex("reconnecting to the live stream").findAll(DiagnosticLog.text()).count() }
        // A reconnect for lag that is just under way opens its connection right after its log line.
        waitUntil("the connections settle", UI_MS) { relay().openedConnections.get() == connections + lagReconnects() }
        val log = DiagnosticLog.text()
        assertTrue("at most one reconnect for the 8 to 9 s held (${lagReconnects()}): $log", lagReconnects() <= 1)
        assertEquals("no further attempt: $log", attemptsBefore + 1, attemptLines())
        assertEquals(
            "the session that brought its sound was left alone by the attempts (reconnects for lag: ${lagReconnects()}): $log",
            connections + lagReconnects(),
            relay().openedConnections.get(),
        )
        assertEquals(log, WatchdogState.CONNECTED, MonitorMode.state)
    }

    /**
     * F16, F18: a start while the camera is away. The app keeps trying by itself, without an alarm
     * and without giving up within the grace period, and connects once the camera is there.
     */
    @Test
    fun aStartWhileTheCameraIsAwayConnectsOnceItIsThere() {
        SettingsStore(context).save(SHORT.copy(gracePeriodSeconds = LONG_GRACE_S))
        relay().cut()
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay().route(cameraUrl), ""))
        MediaCard(instrumentation).use { card ->
            waitUntil("the app tries again by itself", RECONNECT_MS) { "reconnect attempt 2 " in DiagnosticLog.text() }
            assertFalse(MonitorMode.alarm)
            assertTrue("no failed start: ${MonitorMode.notice}", MonitorMode.notice.isEmpty())
            waitUntil("the card offers mute and stop", UI_MS) { card.buttons == NORMAL }

            relay().pass()
            // The tone, not only the state: it shows that the camera itself is back.
            val meter = checkNotNull(MonitorMode.levelMeter)
            meter.probeHz = TEST_TONE_HZ
            waitUntil("connected without a tap", RECONNECT_MS) {
                MonitorMode.state == WatchdogState.CONNECTED && meter.probeDbfs > TONE_HEARD_DBFS
            }
            assertFalse(MonitorMode.alarm)
            assertTrue("no failed start: ${MonitorMode.notice}", MonitorMode.notice.isEmpty())
            waitUntil("the card says that sound arrives", UI_MS) { card.title == context.getString(R.string.watchdog_connected) }
        }
    }

    /**
     * F19, F22: a camera whose sound is not counted as sent continuously (L16) goes away while the app
     * receives other bytes: here the test itself, over the loopback, as any traffic of the app
     * would. Its attempts to reconnect are refused. None of that is the camera: the outage stands,
     * and the alarm comes after the grace period. Before, every received byte counted as data of
     * the stream, and for such a format data alone is a sign of life: the app took itself for
     * connected again, and the alarm never came.
     */
    @Test
    fun bytesThatAreNotTheCameraDoNotHideAnOutage() {
        CameraWake.wake(pcmUrl)
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay().route(pcmUrl), ""))
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        assertTrue("the camera sends PCM: ${DiagnosticLog.text()}", "audio/raw" in DiagnosticLog.text())

        LoopbackChatter().use {
            DiagnosticLog.clear()
            val cutAt = SystemClock.elapsedRealtime()
            relay().cut()
            // Review item 6: the end of the connection is seen at once, no later than the
            // detection time; the alarm follows the grace period, with a few ticks to spare.
            waitUntil("the outage is seen", DETECTION_MS + TICKS_MS) { MonitorMode.state == WatchdogState.INTERRUPTED }
            waitUntil("the alarm", GRACE_MS + DETECTION_MS + TICKS_MS - (SystemClock.elapsedRealtime() - cutAt)) {
                MonitorMode.state == WatchdogState.ALARM
            }
            assertTrue(
                "the alarm waited for the grace period",
                SystemClock.elapsedRealtime() - cutAt >= GRACE_MS - CLOCK_TOLERANCE_MS,
            )
            val log = DiagnosticLog.text()
            // The log holds the outage and the alarm, so that no connection in it means none came.
            assertTrue("the outage is logged: $log", "CONNECTED -> INTERRUPTED" in log)
            assertTrue("the alarm is logged: $log", "INTERRUPTED -> ALARM" in log)
            assertFalse("never connected in between: $log", "-> CONNECTED" in log)
            waitUntil("the alarm sounds", UI_MS) { MonitorMode.alarmSounding }
        }
        relay().pass()
        waitUntil("the camera is back", RECONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
    }

    /**
     * F22a, issue #102: the camera answers, but neither sound nor picture ever comes. That is no
     * connection: the app never says it is connected, and after the grace period it reports that
     * monitoring did not start, because the camera sends no sound. No alarm.
     */
    @Test
    fun aCameraThatAnswersButSendsNoSoundDoesNotStart() {
        relay?.close()
        val camera = Uri.parse(cameraUrl)
        relay = TcpRelay(checkNotNull(camera.host), camera.port.takeIf { it > 0 } ?: RTSP_PORT, media = false)
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay().route(cameraUrl), ""))

        waitUntil("the app reports the failed start", GRACE_MS + SLOW_MARGIN_MS) { MonitorMode.notice.isNotEmpty() }
        val log = DiagnosticLog.text()
        // The camera did answer, and it did send: the relay held back what it sent.
        assertTrue("the camera answered", relay().answers.get() > 0)
        assertTrue("the camera sent picture and sound", relay().withheldFrames.get() > 0)
        // The log holds the start and its end, so that no connection and no alarm in it means none came.
        assertTrue("the start is logged: $log", "start monitoring," in log)
        assertTrue("the failed start is logged: $log", "monitoring did not start, cause " in log)
        assertFalse("never connected: $log", "-> CONNECTED" in log)
        assertFalse("no alarm: $log", "-> ALARM" in log)
        val cause = context.getString(R.string.cause_no_audio)
        assertEquals(context.getString(R.string.notice_start_failed_title) + ": " + cause, MonitorMode.notice)
        assertEquals(WatchdogState.OFF, MonitorMode.state)
        assertFalse(MonitorMode.alarm)
        assertFalse(MonitorMode.alarmSounding)
        // The notification says it as well: "The camera sends no sound. Monitoring did not start. ..."
        waitUntil("the notification of the failed start is posted", UI_MS) {
            notifications.activeNotifications.any {
                it.id == NOTIFICATION_START_FAILURE &&
                    it.notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ==
                    context.getString(R.string.notice_start_failed_text, cause)
            }
        }
        AppGroups.assertOnlyTheAlarmUngrouped(notifications)
    }

    /**
     * Decision of 12.12.2026, review D4: after an outage the camera answers again, but sends no
     * sound. That is no return: the outage goes on and says that the camera sends no sound, the
     * alarm comes after the grace period, and only the sound ends it. G.711, sent continuously.
     */
    @Test
    fun aCameraBackWithoutSoundStaysAnOutageG711() = backWithoutSound(cameraUrl)

    /**
     * As [aCameraBackWithoutSoundStaysAnOutageG711], for 16-bit linear PCM, which is not counted as
     * sent continuously: also there only sound brings the connection back (F22b).
     */
    @Test
    fun aCameraBackWithoutSoundStaysAnOutagePcm() {
        CameraWake.wake(pcmUrl)
        backWithoutSound(pcmUrl)
    }

    private fun backWithoutSound(url: String) {
        useRelay(TcpRelay(cameraHost(), cameraPort(), filtering = true))
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay().route(url), ""))
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }

        DiagnosticLog.clear()
        relay().media = false
        relay().cut()
        waitUntil("the outage is seen", DETECTION_MS + TICKS_MS) { MonitorMode.state == WatchdogState.INTERRUPTED }
        relay().pass()
        val noSound = context.getString(R.string.cause_no_audio)
        waitUntil("the camera answers again and is said to send no sound", GRACE_MS + SLOW_MARGIN_MS) {
            MonitorMode.causeText == noSound
        }
        waitUntil("the alarm", GRACE_MS + SLOW_MARGIN_MS) { MonitorMode.state == WatchdogState.ALARM }
        waitUntil("the alarm says why", UI_MS) { noSound in MonitorMode.watchdogText }
        assertTrue("the camera answered", relay().answers.get() > 0)
        assertFalse("never back without sound: ${DiagnosticLog.text()}", "-> CONNECTED" in DiagnosticLog.text())

        relay().media = true
        val meter = checkNotNull(MonitorMode.levelMeter)
        meter.probeHz = TEST_TONE_HZ
        waitUntil("back with the sound", RECONNECT_MS) {
            MonitorMode.state == WatchdogState.CONNECTED && meter.probeDbfs > TONE_HEARD_DBFS
        }
        waitUntil("the alarm sound ends", UI_MS) { !MonitorMode.alarmSounding }
    }

    /**
     * Review of PR 110, item 8: after a connection the camera's connection still trickles (RTCP),
     * but neither picture nor sound comes. Each attempt waits at most the bound for one attempt,
     * the next follows, and the alarm comes on time.
     */
    @Test
    fun aTricklingConnectionWithoutSoundIsBoundedAndAlarmsOnTime() {
        SettingsStore(context).save(SHORT.copy(gracePeriodSeconds = TRICKLE_GRACE_S))
        useRelay(TcpRelay(cameraHost(), cameraPort(), filtering = true))
        startConnected()
        DiagnosticLog.clear()
        val cutAt = SystemClock.elapsedRealtime()
        relay().rtcpOnly = true
        waitUntil("the outage is seen", DETECTION_MS + TICKS_MS) { MonitorMode.state == WatchdogState.INTERRUPTED }
        // The session of the connection and the next attempt each wait 15 s, not less, not much more.
        waitUntil("a first attempt follows", LONGEST_ATTEMPT_MS + TICKS_MS) { "reconnect attempt 1 " in DiagnosticLog.text() }
        val firstAt = SystemClock.elapsedRealtime()
        waitUntil("a second attempt follows", FIRST_RECONNECT_DELAY_MS + LONGEST_ATTEMPT_MS + TICKS_MS) {
            "reconnect attempt 2 " in DiagnosticLog.text()
        }
        val attemptMs = SystemClock.elapsedRealtime() - firstAt - FIRST_RECONNECT_DELAY_MS
        assertTrue(
            "the attempt waited for its sound for 15 s, not $attemptMs ms",
            attemptMs in LONGEST_ATTEMPT_MS - POLL_MS - CLOCK_TOLERANCE_MS..LONGEST_ATTEMPT_MS + ATTEMPT_MARGIN_MS,
        )
        assertFalse("no alarm yet", MonitorMode.alarm)
        waitUntil("the alarm", TRICKLE_GRACE_S * 1_000L + DETECTION_MS + TICKS_MS - (SystemClock.elapsedRealtime() - cutAt)) {
            MonitorMode.state == WatchdogState.ALARM
        }
        assertTrue(
            "the alarm waited for the grace period",
            SystemClock.elapsedRealtime() - cutAt >= TRICKLE_GRACE_S * 1_000L - CLOCK_TOLERANCE_MS,
        )
        // The alarm that comes is heard: its tone has started on the alarm stream (F23, N3).
        waitUntil("the alarm sound plays on the alarm stream", UI_MS) { Phone.alarmAudibleProblem().isEmpty() }
        relay().rtcpOnly = false
        waitUntil("back with the sound", RECONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
    }

    /**
     * Decision of 12.12.2026, issue #93: a change of mode is complete only with sound of the new
     * stream, and while it runs the state says where it goes; card, notification and home screen
     * the same. To the background: AAC, back to the foreground: G.711.
     */
    @Test
    fun aChangeOfModeSaysWhereItGoesAndEndsOnlyWithSound() {
        useRelay(TcpRelay(cameraHost(), cameraPort(), filtering = true))
        ContextCompat.startForegroundService(
            context,
            MonitorService.startIntent(context, relay().route(cameraUrl), relay().route(aacUrl)),
        )
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        MediaCard(instrumentation).use { card ->
            try {
                // The session that runs keeps its sound; the next one gets none.
                DiagnosticLog.clear()
                relay().mediaDelayMs = TcpRelay.NEVER
                instrumentation.runOnMainSync { MonitorMode.set(false) }
                val toBackground = context.getString(R.string.watchdog_switching_background)
                waitUntil("the change to the background is said everywhere", BACKGROUND_DELAY_MS + UI_MS) {
                    MonitorMode.watchdogText == toBackground && card.title == toBackground && ongoingTitle() == toBackground
                }
                // Without sound the change does not complete: an outage of a camera without sound.
                waitUntil("the change without sound is an outage", DETECTION_MS + TICKS_MS + UI_MS) {
                    MonitorMode.state == WatchdogState.INTERRUPTED
                }
                assertFalse("no change on data alone: ${DiagnosticLog.text()}", "-> CONNECTED" in DiagnosticLog.text())
                waitUntil("the card says interrupted", UI_MS) { card.title == context.getString(R.string.card_interrupted) }

                relay().mediaDelayMs = 0
                waitUntil("the background stream connects with sound", RECONNECT_MS) {
                    MonitorMode.state == WatchdogState.CONNECTED
                }
                assertTrue("the background stream is AAC: ${DiagnosticLog.text()}", "audio/mp4a-latm" in DiagnosticLog.text())

                DiagnosticLog.clear()
                relay().mediaDelayMs = TcpRelay.NEVER
                instrumentation.runOnMainSync { MonitorMode.set(true) }
                val toForeground = context.getString(R.string.watchdog_switching_foreground)
                waitUntil("the change to the foreground is said everywhere", UI_MS) {
                    MonitorMode.watchdogText == toForeground && card.title == toForeground && ongoingTitle() == toForeground
                }
                waitUntil("the change without sound is an outage", DETECTION_MS + TICKS_MS + UI_MS) {
                    MonitorMode.state == WatchdogState.INTERRUPTED
                }
                assertFalse("no change on data alone: ${DiagnosticLog.text()}", "-> CONNECTED" in DiagnosticLog.text())
                relay().mediaDelayMs = 0
                waitUntil("the foreground stream connects with sound", RECONNECT_MS) {
                    MonitorMode.state == WatchdogState.CONNECTED
                }
                assertTrue("the foreground stream is G.711: ${DiagnosticLog.text()}", "audio/g711" in DiagnosticLog.text())
                waitUntil("the card says that sound arrives", UI_MS) { card.title == context.getString(R.string.watchdog_connected) }
            } finally {
                instrumentation.runOnMainSync { MonitorMode.set(true) }
            }
        }
    }

    /**
     * Review item 3: a camera that needs 9.5 seconds from every PLAY to its first sound, longer
     * than Media3 waits for a packet by default, still connects within the grace period, with its
     * first attempt. The app goes to the background right after the start: the change of mode,
     * due before the first sound (sooner than usual here), waits for the connection instead of
     * ending the attempt, and
     * follows once the camera is heard. The change and a return after an outage are just as slow
     * and are not cut either (review of PR 110, item 2).
     *
     * G.711 throughout: the background session is the same stream with sound alone (F10b).
     */
    @Test
    fun aSlowFirstSoundStillConnectsAlsoWhenTheAppGoesToTheBackground() {
        SettingsStore(context).save(AppSettings())
        useRelay(TcpRelay(cameraHost(), cameraPort(), mediaDelayMs = SLOW_FIRST_SOUND_MS))
        MonitorService.backgroundDelayForTestsMs = SOON_BACKGROUND_DELAY_MS
        try {
            ContextCompat.startForegroundService(
                context,
                MonitorService.startIntent(context, relay().route(cameraUrl), "", audioOnlyInBackground = true),
            )
            // The first attempt goes to the main stream; then the screen is locked.
            waitUntil("the first attempt runs", UI_MS) { "connecting to main stream" in DiagnosticLog.text() }
            instrumentation.runOnMainSync { MonitorMode.set(false) }
            // From the log: the change that waited follows within milliseconds, so the state may
            // say "connected" for too short a time to be seen.
            waitUntil("the first connection", DEFAULT_GRACE_MS) { "-> CONNECTED" in DiagnosticLog.text() }
            val log = DiagnosticLog.text()
            assertFalse("the first attempt was not cut: $log", "reconnect attempt" in log)
            assertTrue("the change of mode waited: $log", "mode change waits until the camera is connected" in log)
            assertTrue("no failed start: ${MonitorMode.notice}", MonitorMode.notice.isEmpty())
            assertTrue("the first connection is the main stream: $log", "audio/g711" in log)

            // The change it waited for follows, as slow as the start: an outage, but no cut attempt
            // and no alarm. The log is not cleared: the change may already have begun.
            waitUntil("the change of mode follows", UI_MS) { "mode change, reconnecting to main stream (audio only)" in DiagnosticLog.text() }
            waitUntil("the stream with sound alone connects", DEFAULT_GRACE_MS) {
                MonitorMode.state == WatchdogState.CONNECTED &&
                    "mode change to the background stream:" in DiagnosticLog.text()
            }
            val switchLog = DiagnosticLog.text()
            assertFalse("the change was not cut: $switchLog", "reconnect attempt" in switchLog)
            assertFalse("no alarm: $switchLog", "-> ALARM" in switchLog)
            assertTrue("the change says how long it took: $switchLog", "mode change to the background stream:" in switchLog)

            // A return after an outage is just as slow.
            DiagnosticLog.clear()
            relay().cut()
            waitUntil("the outage is seen", DETECTION_MS + TICKS_MS) { MonitorMode.state == WatchdogState.INTERRUPTED }
            relay().pass()
            waitUntil("the camera is back", DEFAULT_GRACE_MS) { MonitorMode.state == WatchdogState.CONNECTED }
            val returnLog = DiagnosticLog.text()
            assertFalse("the return was not cut: $returnLog", "reconnect attempt 2 " in returnLog)
            assertFalse("no alarm: $returnLog", "-> ALARM" in returnLog)
        } finally {
            MonitorService.backgroundDelayForTestsMs = null
            instrumentation.runOnMainSync { MonitorMode.set(true) }
        }
    }

    private fun relay(): TcpRelay = checkNotNull(relay)

    /** The lines of the log that schedule an attempt. */
    private fun attemptLines(): Int = DiagnosticLog.text().lines().count { "reconnect attempt " in it }

    private fun useRelay(next: TcpRelay) {
        relay?.close()
        relay = next
    }

    private fun cameraHost(): String = checkNotNull(Uri.parse(cameraUrl).host)

    private fun cameraPort(): Int = Uri.parse(cameraUrl).port.takeIf { it > 0 } ?: RTSP_PORT

    private fun startConnected() {
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay().route(cameraUrl), ""))
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
    }

    /** "The connection was interrupted for N s", whatever the words. */
    /** The ongoing notification of the service (its id 1). */
    private fun ongoing(): Notification? =
        notifications.activeNotifications.firstOrNull { it.id == NOTIFICATION_ONGOING }?.notification

    private fun ongoingTitle(): String = ongoing()?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()

    private fun ongoingActions(): List<String> = ongoing()?.actions.orEmpty().map { it.title.toString() }

    /** F24, F25: the notice names the time as the alarm screen counts it, "42 s" or "1 min 5 s". */
    private fun isBackNotice(text: String): Boolean {
        val marker = "98765"
        val (before, after) = context.getString(R.string.notice_back_text, marker).split(marker)
        val time = text.removePrefix(before).removeSuffix(after)
        val times = listOf(R.string.duration_seconds, R.string.duration_minutes, R.string.duration_hours).map { format ->
            Regex(
                context.getString(format, NUMBER_MARKER, NUMBER_MARKER).split(NUMBER_MARKER.toString())
                    .joinToString("\\d+") { Regex.escape(it) },
            )
        }
        return text.startsWith(before) && text.endsWith(after) && times.any { it.matches(time) }
    }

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
        /** Stands for any number in the formats of a duration. */
        const val NUMBER_MARKER = 97_531
        const val NOTIFICATION_ONGOING = 1
        const val NOTIFICATION_START_FAILURE = 3
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val RTSP_PORT = 554
        const val TEST_TONE_HZ = 1000.0
        const val TONE_HEARD_DBFS = -30.0

        /** T3: the shortest detection time and grace period the settings allow. */
        val SHORT = AppSettings(detectionTimeSeconds = 3, gracePeriodSeconds = 10, maxReconnectDelaySeconds = 5)
        const val DETECTION_MS = 3_000L
        const val NOTIFICATION_ALARM_ID = 2
        const val GRACE_MS = 10_000L
        const val LONG_GRACE_S = 60

        /** Section 8.1: the card has no buttons for eight seconds after the alarm sound. */
        const val CARD_LOCK_MS = 8_000L

        /**
         * F23: how long after the alarm its tone may take to play. A tone that starts plays at once.
         * One that does not is helped by the tone check: a new tone at its first check
         * ([AlarmToneCheck.CONFIRM_MS]), and the first tone asked to play again at the next check,
         * two checks after the alarm. The bound lies between: a first tone that never plays fails.
         */
        const val FIRST_TONE_MS = AlarmToneCheck.CONFIRM_MS + 1_000L
        const val RECONNECT_MS = 60_000L
        const val SLOW_MARGIN_MS = 15_000L

        /**
         * A few ticks of the watchdog, once a second, and the time to publish the state, with room
         * for a slow runner. An upper bound of a wait, not a sleep.
         */
        const val TICKS_MS = 8_000L

        /** The service changes to the background stream this long after the app went there. */
        const val BACKGROUND_DELAY_MS = 10_000L

        /**
         * Longer than Media3 waits for a packet by default (8 s), and well within the bound of one
         * attempt (15 s), with room for a slow runner.
         */
        const val SLOW_FIRST_SOUND_MS = 9_500L

        /** Shorter than [SLOW_FIRST_SOUND_MS]: the change of mode is due before the first sound. */
        const val SOON_BACKGROUND_DELAY_MS = 3_000L
        const val DEFAULT_GRACE_MS = 30_000L

        /** A grace period long enough for the bound of one attempt (15 s) to matter. */
        const val TRICKLE_GRACE_S = 45
        const val LONGEST_ATTEMPT_MS = 15_000L

        /** The ticks that notice an attempt is over, and a slow runner: an attempt ends by 20 s. */
        const val ATTEMPT_MARGIN_MS = 5_000L

        /** The wait before the first attempt after an outage. */
        const val FIRST_RECONNECT_DELAY_MS = 1_000L

        /** How long the stream plays before the camera ends it: well past the first connection. */
        const val PLAYING_LIFE_MS = 6_000L

        /**
         * The first attempt after the end of a session: its wait of one second, with room for a slow
         * runner, and well before the 6 s at which the next attempt came when it was left out.
         */
        const val PROMPT_ATTEMPT_MS = 4_000L

        /**
         * A grace period whose attempts wait 8 s for their sound, short enough that the relay holds
         * a session no longer than the other tests do, and long enough for the return before the
         * alarm.
         */
        const val SLOW_RETURN_GRACE_S = 16
        const val CLOCK_TOLERANCE_MS = 100L

        /**
         * Issue #301: the camera's rate is measured this long; then the relay passes half of it for
         * [SHORTAGE_MS], then all of it, and the backlog reaches the player within
         * [AFTER_SHORTAGE_MS]. Measured on API 36: 7 s let the player play on 2508 ms after the link
         * stopped (CI run 51573701659), 9 s 3111 ms (CI run 51584540570), and 11 s: "outage at
         * 4009 ms, last sound at 5115 ms" (CI run 51624289691), so the player held at least 5.1 s
         * of sound when the link stopped, over 2.5 s above [HELD_SOUND_MS]. The growth is not
         * linear in the shortage, so no figure is promised beyond the bound asserted. The reconnect
         * for lag cannot come first: the lag reaches 5 s only near the end of the shortage, and the
         * reconnect needs it for 10 s more and a tick at which packets arrive, so it is due some
         * 20 s after the shortage began, while the link stops 14 s after it began (11 s of shortage
         * and [AFTER_SHORTAGE_MS]) and the outage comes about 4 s later. A shortage of 20 s built
         * 9.5 s, reconnected, and left no held sound (CI run 51568341982).
         */
        const val RATE_SAMPLE_MS = 5_000L
        const val SHORTAGE_MS = 11_000L
        const val AFTER_SHORTAGE_MS = 3_000L

        /**
         * Issue #301: at least this much held sound after the link stopped, or the test shows
         * nothing. The first attempt (6 s after the link) ends the session and its sound.
         */
        const val HELD_SOUND_MS = 2_500L

        /**
         * Review of PR #302: the outage comes at least this long before the detection time after the
         * last sound played, which is the earliest it came before.
         */
        const val BEFORE_LAST_SOUND_MS = 1_000L

        /**
         * Issue #301: the data clock is set at the first tick after the last packet (once a second),
         * and the test polls every 50 ms; with room for a slow runner. The old count missed this by
         * the sound the player held: some seconds here.
         */
        const val LAST_PACKET_MARGIN_MS = 1_500L

        const val SOUND_POLL_MS = 50L
        const val LOG_TAG = "OutageE2eTest"

        /**
         * F22a: the first sound some 4 s after the attempt began: past the detection time (3 s),
         * well within the time of an attempt of [SLOW_START] (15 s with a grace period of 30 s), so
         * no second attempt, also on a slow runner.
         */
        const val SLOW_FIRST_SOUND_AT_START_MS = 3_800L

        /** The shortest detection time, and a grace period that leaves the attempt 15 s. */
        val SLOW_START = AppSettings(detectionTimeSeconds = 3, gracePeriodSeconds = 30, maxReconnectDelaySeconds = 5)
        const val START_WATCH_MS = 30_000L
        const val AFTER_CONNECTED_MS = 2_000L

        /**
         * Now: the tick that feeds the first sound (at most a second) and publishing it, so about
         * 1 s; 1.5 s of margin for the emulator. Before (main): the stabilisation of 3 s counted
         * from the tick that saw the first sound, which comes after it was decoded, so never sooner
         * than 3 s less one poll after the test saw it: the bound fails there by 0.5 s at least.
         */
        const val CONNECTED_AT_ONCE_MS = 2_500L

        /** What the service and the card need to follow a change; generous for slow runners. */
        const val UI_MS = 15_000L
        const val POLL_MS = 100L
        const val LOG_LINES = 40
        val NORMAL = listOf(MonitorService.ACTION_MUTE, MonitorService.ACTION_STOP)
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
