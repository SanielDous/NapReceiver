package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.alarm.AlarmToneCheck
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.start.StartChecks
import io.github.sanieldous.napreceiver.core.start.StartProblem
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.device.DeviceChecks
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import io.github.sanieldous.napreceiver.playback.NotificationChannels
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #261, points 2 and 4, against the test camera of `e2e/start-camera.sh` (13.3, scenario
 * 30): "Do not disturb" that silences alarms, before a start and while monitoring runs, and the
 * sound on a Bluetooth device while monitoring runs. Both are notes in amber, never an alarm.
 * "Do not disturb" is switched by Android's own shell command and always switched off again; the
 * emulator has no Bluetooth device, so a hook of the debug build says where the sound goes. That
 * Android reports a real Bluetooth output this way stays a device test (section 9).
 */
@RunWith(AndroidJUnit4::class)
class DeviceNotesE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private val audio = context.getSystemService(AudioManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private lateinit var scenario: ActivityScenario<MainActivity>
    private var mediaVolumeBefore = 0

    /** The home screen of the real app, which the test opens itself (see setUp). */
    @get:Rule
    val compose = createEmptyComposeRule()

    @Before
    fun setUp() {
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        }
        setDnd("off", NotificationManager.INTERRUPTION_FILTER_ALL)
        // The camera is heard unless the test says otherwise, whatever another test left behind.
        mediaVolumeBefore = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        setMediaVolume(audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC) / 2 + 1)
        MonitorService.bluetoothOutputForTests = null
        DeviceChecks.fixedForTests = null
        Cleanup.clearStores(context)
        // O8: these tests begin on the home screen, past the guided first start.
        SetupMarker(context).finished = true
        notifications.cancelAll()
        // The app must be on screen, otherwise Android does not let it start the service.
        scenario = ActivityScenario.launch(MainActivity::class.java)
        MonitorMode.notice = ""
        DiagnosticLog.clear()
    }

    @After
    fun tearDown() {
        try {
            // Whatever happened: "Do not disturb" off, so that no other test runs under it.
            setDnd("off", NotificationManager.INTERRUPTION_FILTER_ALL)
            MonitorService.bluetoothOutputForTests = null
            setMediaVolume(mediaVolumeBefore)
            Cleanup.stopMonitoring(context)
        } finally {
            scenario.close()
            notifications.cancelAll()
            MonitorMode.notice = ""
            Cleanup.clearStores(context)
        }
        // Issue #183: the next class may start the service in its first second; it must not reach
        // the instance that is still being destroyed.
        Cleanup.waitUntilServiceIsGone(context)
    }

    /**
     * Issue #261, point 2: the check before a start reads "Do not disturb" from the phone as the
     * app does, without access to the notification policy. Total silence warns, alarms only does
     * not, and priority mode follows its policy.
     */
    @Test
    fun theCheckBeforeAStartWarnsWhenDoNotDisturbSilencesAlarms() {
        val checks = DeviceChecks(context)

        setDnd("on", NotificationManager.INTERRUPTION_FILTER_NONE)
        // Android passes the change on to the audio system in its own time.
        waitUntil("total silence reads as silencing alarms", UI_MS) { checks.alarmsSilencedByDnd() }
        // AOSP (AudioService.updateZenModeAffectedStreams, muteRingerModeStreams): total silence
        // mutes the alarm and the media stream, besides the restrictions of AppOps. The app reads
        // the media stream for "volume zero", so the camera's silence is said as well.
        waitUntil("total silence mutes the alarm stream", UI_MS) { audio.isStreamMute(AudioManager.STREAM_ALARM) }
        waitUntil("total silence mutes the media stream", UI_MS) { audio.isStreamMute(AudioManager.STREAM_MUSIC) }
        val problems = StartChecks.problems(checks.state(), AppSettings())
        assertTrue(problems.toString(), StartProblem.ALARMS_SILENCED_BY_DND in problems)
        assertFalse("it does not block", StartProblem.ALARMS_SILENCED_BY_DND.blocking)
        // Review of #284, S1: Android reports the silenced alarm stream as volume zero and refuses
        // to raise it; "the alarm volume is off, the phone only vibrates" with "turn up" would be
        // wrong twice. The mode stands alone.
        Log.i(TAG, "total silence: alarm volume reads ${audio.getStreamVolume(AudioManager.STREAM_ALARM)}")
        for (volume in listOf(StartProblem.ALARM_VOLUME_OFF, StartProblem.ALARM_VOLUME_LOW, StartProblem.ALARM_VOLUME_FIXED)) {
            assertFalse(problems.toString(), volume in problems)
        }

        setDnd("alarms", NotificationManager.INTERRUPTION_FILTER_ALARMS)
        waitUntil("alarms only lets the alarm through", UI_MS) { !checks.alarmsSilencedByDnd() }
        assertFalse(StartProblem.ALARMS_SILENCED_BY_DND in StartChecks.problems(checks.state(), AppSettings()))

        // Android's default policy of priority mode lets alarms through.
        setDnd("priority", NotificationManager.INTERRUPTION_FILTER_PRIORITY)
        val policy = notifications.consolidatedNotificationPolicy
        val allowsAlarms = (policy.priorityCategories and NotificationManager.Policy.PRIORITY_CATEGORY_ALARMS) != 0
        Log.i(TAG, "priority mode: policy allows alarms=$allowsAlarms, alarm stream muted=${audio.isStreamMute(AudioManager.STREAM_ALARM)}")
        // Review of #284, L6: the emulator's default; a changed default must not pass silently.
        assertTrue("the default priority policy lets alarms through", allowsAlarms)
        waitUntil("priority mode follows its policy", UI_MS) { checks.alarmsSilencedByDnd() == !allowsAlarms }

        setDnd("off", NotificationManager.INTERRUPTION_FILTER_ALL)
        waitUntil("off says nothing", UI_MS) { !checks.alarmsSilencedByDnd() }
    }

    /**
     * Issue #261, point 2: switched on while monitoring runs, as a schedule at night would, total
     * silence becomes a note on the home screen, on the card and in the notification. The state
     * stays connected, nothing sounds on the alarm stream, and the note goes again once alarms
     * get through.
     */
    @Test
    fun doNotDisturbThatSilencesAlarmsDuringMonitoringIsANoteWithoutAlarm() {
        start()
        val card = connectLikeTheCard()
        try {
            val note = context.getString(R.string.notification_dnd)
            assertFalse(MonitorMode.alarmSilencedByDnd)

            setDnd("on", NotificationManager.INTERRUPTION_FILTER_NONE)
            waitUntil("the home screen notes it", UI_MS) { MonitorMode.alarmSilencedByDnd }
            waitUntil("the card says it", UI_MS) { note in subtitleOf(card) }
            // Total silence mutes the media stream too: the camera is not heard either, and the
            // state says so, as for a media volume of zero (F27).
            val zero = context.getString(R.string.watchdog_connected_volume_zero)
            waitUntil("the state says the camera is not heard", UI_MS) { MonitorMode.mediaVolumeZero && titleOf(card) == zero }
            assertEquals(zero, MonitorMode.watchdogText)
            // Owner decision of 23.12.2026: the home screen names "Do not disturb" as the cause and
            // offers no "turn up", which cannot help; the way out is the button of the note.
            waitForTag("home_volume_zero_dnd_hint")
            assertGone("home_volume_zero_hint")
            assertGone("home_raise_volume")
            waitForTag("home_open_dnd")
            // Review of #284, M1: such a mode drops every vibration with the usage of an alarm, the
            // noise vibration among them. None is promised: not on the home screen, the card or
            // the notification, which before said "vibrates on a noise" here.
            val noNoise = context.getString(R.string.home_volume_zero_dnd_hint) + " " + context.getString(R.string.home_call_noise_off)
            compose.waitUntil(UI_MS) { hintText("home_volume_zero_dnd_hint") == noNoise }
            compose.onNodeWithTag("home_volume_zero_dnd_hint").assertTextEquals(noNoise)
            val vibrates = context.getString(R.string.notification_noise_vibrates)
            assertFalse(subtitleOf(card), vibrates in subtitleOf(card))
            assertFalse(ongoingText(), vibrates in ongoingText())
            waitUntil("the notification says it", UI_MS) { note in ongoingText() }
            assertTrue(DiagnosticLog.text(), "notes about the phone: [ALARM_SILENCED_BY_DND]" in DiagnosticLog.text())
            assertQuietAndConnected()

            setDnd("alarms", NotificationManager.INTERRUPTION_FILTER_ALARMS)
            waitUntil("the note goes with alarms only", UI_MS) { !MonitorMode.alarmSilencedByDnd && note !in subtitleOf(card) }
            waitUntil("the notification no longer says it", UI_MS) { note !in ongoingText() }
            // Alarms only lets media through: the camera is heard again.
            waitUntil("the camera is heard again", UI_MS) { !MonitorMode.mediaVolumeZero && titleOf(card) == context.getString(R.string.watchdog_connected) }
            waitForGone("home_volume_zero_dnd_hint")
            waitForGone("home_open_dnd")

            setDnd("on", NotificationManager.INTERRUPTION_FILTER_NONE)
            waitUntil("the note comes back", UI_MS) { MonitorMode.alarmSilencedByDnd && note in subtitleOf(card) }
            setDnd("off", NotificationManager.INTERRUPTION_FILTER_ALL)
            waitUntil("the note goes with do not disturb off", UI_MS) { !MonitorMode.alarmSilencedByDnd && note !in subtitleOf(card) }
            assertQuietAndConnected()
        } finally {
            instrumentation.runOnMainSync { card.release() }
        }
    }

    /**
     * Owner decision of 23.12.2026 (issue #261): a mode that silences alarms coming on while
     * monitoring runs posts one notification on the channel of the notices, with "open setting".
     * It stays one while the mode stays on, goes when the mode goes off, comes again with the next
     * switch-on and goes at the stop.
     */
    @Test
    fun aModeThatSilencesAlarmsComingOnPostsOneNotificationThatGoesWithIt() {
        start()
        settle(SystemClock.elapsedRealtime() + NOTICE_SETTLE_MS)
        assertNull("no notification about a mode while none is on", dndNotice())

        setDnd("on", NotificationManager.INTERRUPTION_FILTER_NONE)
        waitUntil("the notification about the mode is posted", UI_MS) { dndNotice() != null }
        val posted = checkNotNull(dndNotice()).notification
        assertEquals(NotificationChannels.NOTICES, posted.channelId)
        assertEquals(context.getString(R.string.start_problem_dnd_title), posted.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
        assertEquals(context.getString(R.string.start_problem_dnd_text), posted.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
        assertEquals(listOf(context.getString(R.string.action_open_setting)), posted.actions.orEmpty().map { it.title.toString() })

        // One per switch-on: the mode staying on for several ticks of the service posts no other.
        settle(SystemClock.elapsedRealtime() + NOTICE_SETTLE_MS)
        assertEquals(DiagnosticLog.text(), 1, postedNotices())
        assertEquals(1, notifications.activeNotifications.count { it.id == MonitorService.NOTIFICATION_DND })
        AppGroups.assertOnlyTheAlarmUngrouped(notifications)
        assertQuietAndConnected()

        setDnd("off", NotificationManager.INTERRUPTION_FILTER_ALL)
        waitUntil("the notification goes with the mode", UI_MS) { dndNotice() == null }

        setDnd("on", NotificationManager.INTERRUPTION_FILTER_NONE)
        waitUntil("the next switch-on posts it again", UI_MS) { dndNotice() != null }
        assertEquals(DiagnosticLog.text(), 2, postedNotices())

        Cleanup.stopMonitoring(context)
        waitUntil("the notification goes at the stop", UI_MS) { dndNotice() == null }
    }

    /**
     * Review of #284, round 3, N1: a notification about a mode that a process left behind when it
     * died, with the flag of the new process false. The test posts it itself, from the app's
     * process, with the service's id, as the dead process had. With the mode off, the start of a
     * run removes it (or already the creation of the service, if the open home screen has not
     * created it yet), and so does the stop of a run, also when this run never posted one.
     */
    @Test
    fun aNotificationAboutAModeLeftByADeadProcessGoesAtTheStartAndAtTheStop() {
        assertEquals(NotificationManager.INTERRUPTION_FILTER_ALL, notifications.currentInterruptionFilter)
        postLeftOverNotice()
        assertTrue(dndNotice() != null)
        start()
        waitUntil("the start (or the new service) removes the left-over notification", UI_MS) { dndNotice() == null }
        settle(SystemClock.elapsedRealtime() + NOTICE_SETTLE_MS)
        assertNull("with the mode off the run posts none", dndNotice())

        postLeftOverNotice()
        Cleanup.stopMonitoring(context)
        waitUntil("the stop removes it, though this run never posted it", UI_MS) { dndNotice() == null }
        assertEquals(DiagnosticLog.text(), 0, postedNotices())
    }

    private fun postLeftOverNotice() {
        NotificationChannels.ensure(context)
        notifications.notify(
            MonitorService.NOTIFICATION_DND,
            Notification.Builder(context, NotificationChannels.NOTICES)
                .setSmallIcon(R.drawable.ic_stat_monitor)
                .setContentTitle(context.getString(R.string.start_problem_dnd_title))
                .build(),
        )
        waitUntil("the left-over notification stands", UI_MS) { dndNotice() != null }
    }

    private fun dndNotice(): StatusBarNotification? =
        notifications.activeNotifications.firstOrNull { it.id == MonitorService.NOTIFICATION_DND }

    private fun postedNotices(): Int =
        DiagnosticLog.text().lines().count { "a mode that silences alarms came on: notification posted" in it }

    /**
     * Issue #261, point 4: the sound moves to a Bluetooth device while monitoring runs. A note
     * beside the state, which still says that sound arrives (it is heard there), and no alarm.
     */
    @Test
    fun soundOnBluetoothDuringMonitoringIsANoteWithoutAlarm() {
        start()
        val card = connectLikeTheCard()
        try {
            val note = context.getString(R.string.notification_bluetooth)
            val receiving = context.getString(R.string.watchdog_connected)
            waitUntil("the card says that sound arrives", UI_MS) { titleOf(card) == receiving }

            MonitorService.bluetoothOutputForTests = true
            waitUntil("the home screen notes it", UI_MS) { MonitorMode.soundOnBluetooth }
            waitUntil("the card says it", UI_MS) { note in subtitleOf(card) }
            waitUntil("the notification says it", UI_MS) { note in ongoingText() }
            assertEquals("the state still says that sound arrives", receiving, titleOf(card))
            assertFalse("no hearing state of its own", MonitorMode.hearingInState)
            assertQuietAndConnected()

            MonitorService.bluetoothOutputForTests = false
            waitUntil("the note goes", UI_MS) { !MonitorMode.soundOnBluetooth && note !in subtitleOf(card) }
            waitUntil("the notification no longer says it", UI_MS) { note !in ongoingText() }
            assertQuietAndConnected()
        } finally {
            instrumentation.runOnMainSync { card.release() }
        }
    }

    /**
     * Issue #261, point 4: whoever switched off the warning about Bluetooth listens through it on
     * purpose; the note does not come. The note about "Do not disturb" has no such setting, and
     * since both are read in one go, its arrival shows that the output was read as well.
     */
    @Test
    fun theNoteAboutBluetoothFollowsTheSettingOfItsWarning() {
        SettingsStore(context).save(AppSettings(warnOnBluetoothOutput = false))
        MonitorService.bluetoothOutputForTests = true
        start()
        setDnd("on", NotificationManager.INTERRUPTION_FILTER_NONE)
        waitUntil("the note about do not disturb comes", UI_MS) { MonitorMode.alarmSilencedByDnd }
        assertFalse("no note about Bluetooth with its warning off", MonitorMode.soundOnBluetooth)
        assertFalse(ongoingText(), context.getString(R.string.notification_bluetooth) in ongoingText())
        assertQuietAndConnected()
    }

    /**
     * Review of #284, S2: the warning about Bluetooth applies during the run (14.3, "before the
     * start and during monitoring"). Switched off in the settings while the note stands, the note
     * goes at once; switched on again, it comes back. Before, the service read the setting only
     * at the start, and the note stayed all night.
     */
    @Test
    fun switchingTheBluetoothWarningOffDuringARunRemovesTheNote() {
        MonitorService.bluetoothOutputForTests = true
        start()
        val note = context.getString(R.string.notification_bluetooth)
        waitUntil("the note about Bluetooth comes", UI_MS) { MonitorMode.soundOnBluetooth && note in ongoingText() }

        val store = SettingsStore(context)
        store.save(store.load().copy(warnOnBluetoothOutput = false))
        waitUntil("the note goes with the warning off", UI_MS) { !MonitorMode.soundOnBluetooth && note !in ongoingText() }
        assertTrue(DiagnosticLog.text(), "notes about the phone: none" in DiagnosticLog.text())

        store.save(store.load().copy(warnOnBluetoothOutput = true))
        waitUntil("the note comes back with the warning on", UI_MS) { MonitorMode.soundOnBluetooth && note in ongoingText() }
        assertQuietAndConnected()
    }

    /**
     * Review of #284, S1 (and M1): a real outage while a mode silences alarms. The alarm comes,
     * as state and screen, but Android starts no tone and drops the vibration. The alarm screen
     * names the mode as the cause, with its way out, instead of "the alarm volume is off, the
     * phone vibrates, turn it up"; the tone check of #281 keeps trying, three quick new starts and
     * then once a minute, never more; and once the mode ends, the tone starts.
     */
    @Test
    fun anAlarmUnderAModeThatSilencesAlarmsNamesTheModeAndStaysBounded() {
        SettingsStore(context).save(SHORT)
        val camera = Uri.parse(cameraUrl)
        val relay = TcpRelay(checkNotNull(camera.host), camera.port.takeIf { it > 0 } ?: RTSP_PORT)
        var alarmScreen: ActivityScenario<AlarmActivity>? = null
        try {
            ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay.route(cameraUrl), ""))
            waitUntil("state is CONNECTED", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
            setDnd("on", NotificationManager.INTERRUPTION_FILTER_NONE)
            waitUntil("the note about the alarm", UI_MS) { MonitorMode.alarmSilencedByDnd }

            relay.cut()
            waitUntil("the alarm", ALARM_MS) { MonitorMode.state == WatchdogState.ALARM && MonitorMode.alarmSounding }
            // Review of #284, R1: the times of the tone check count from the alarm, not from when
            // this test, after bringing up the screen, notices the restarts. A check every
            // CONFIRM_MS after each start: the quick new starts are done by about alarm + 6 s.
            val quickDone = SystemClock.elapsedRealtime() + AlarmToneCheck.QUICK_ATTEMPTS * AlarmToneCheck.CONFIRM_MS
            waitUntil("the tone is reported missing", UI_MS) { MonitorMode.alarmToneMissing }
            assertFalse("Android plays no alarm tone under the mode", Phone.anyAlarmPlayer())
            assertTrue("the note stands during the alarm", MonitorMode.alarmSilencedByDnd)

            alarmScreen = ActivityScenario.launch(AlarmActivity::class.java)
            // The screen polls in an effect that runs on the clock of the compose test.
            compose.waitUntil(UI_MS) { present("alarm_open_dnd") }
            compose.waitUntil(UI_MS) { hintText("alarm_tone_missing") == context.getString(R.string.alarm_tone_missing_dnd) }
            compose.onNodeWithTag("alarm_tone_missing").assertTextEquals(context.getString(R.string.alarm_tone_missing_dnd))
            compose.onNodeWithTag("alarm_open_dnd").assertTextEquals(context.getString(R.string.action_open_setting))

            // #281's tone check stays bounded: the quick new starts, then nothing for most of a minute.
            waitUntil("the quick new starts", UI_MS) { restarts() >= AlarmToneCheck.QUICK_ATTEMPTS }
            assertEquals(log(), AlarmToneCheck.QUICK_ATTEMPTS, restarts())
            settle(quickDone + AlarmToneCheck.SLOW_ATTEMPT_MS - QUIET_MARGIN_MS)
            assertEquals("no new start for most of a minute: ${log()}", AlarmToneCheck.QUICK_ATTEMPTS, restarts())
            settle(quickDone + AlarmToneCheck.SLOW_ATTEMPT_MS + AlarmToneCheck.INTERVAL_MS + QUIET_MARGIN_MS)
            assertEquals("one slow new start after the minute: ${log()}", AlarmToneCheck.QUICK_ATTEMPTS + 1, restarts())
            assertTrue("the alarm runs on", MonitorMode.alarmSounding && MonitorMode.state == WatchdogState.ALARM)

            // The mode ends: the alarm volume reads above zero again, and the tone starts.
            setDnd("off", NotificationManager.INTERRUPTION_FILTER_ALL)
            waitUntil("the alarm sound plays once the mode is off", AlarmToneCheck.INTERVAL_MS + UI_MS) { Phone.alarmSoundPlays() }
            compose.waitUntil(UI_MS) { !present("alarm_open_dnd") }
        } finally {
            alarmScreen?.close()
            Cleanup.stopMonitoring(context)
            relay.close()
        }
    }

    private fun restarts(): Int = DiagnosticLog.text().lines().count { "starting it again" in it }

    private fun log(): String = DiagnosticLog.text().lines().takeLast(LOG_LINES).joinToString("\n")

    /** Lets the time pass until [untilMs], on the clock of the device; the screens keep working. */
    private fun settle(untilMs: Long) {
        val left = untilMs - SystemClock.elapsedRealtime()
        if (left > 0) runCatching { compose.waitUntil(left) { false } }
    }

    private fun assertQuietAndConnected() {
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
        assertFalse("no alarm", MonitorMode.alarm)
        assertFalse("no alarm sound", MonitorMode.alarmSounding)
        assertFalse(
            "no tone on the alarm stream",
            audio.activePlaybackConfigurations.any { it.audioAttributes.usage == AudioAttributes.USAGE_ALARM },
        )
    }

    /** Switches "Do not disturb" with Android's own command and waits until the phone says so. */
    private fun setDnd(mode: String, filter: Int) {
        shell("cmd notification set_dnd $mode")
        waitUntil("do not disturb is $mode", UI_MS) { notifications.currentInterruptionFilter == filter }
    }

    /**
     * Sets the media volume once Android lets the test do it again after "Do not disturb".
     *
     * Total silence also puts the ringer into silent mode and makes the media stream follow it.
     * Android reports the mode as off a moment before it has set the ringer back to normal: in
     * that gap a media volume above zero would end the silent ringer, and Android refuses it with
     * "Not allowed to change Do Not Disturb state" (seen on API 37.2 in run 51523643807, where
     * the ringer came back about 50 ms after the mode). So this tries again for a short while.
     */
    private fun setMediaVolume(index: Int) {
        val deadline = SystemClock.elapsedRealtime() + VOLUME_MS
        while (true) {
            try {
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, index, 0)
                return
            } catch (refused: SecurityException) {
                if (SystemClock.elapsedRealtime() >= deadline) {
                    throw AssertionError(
                        "Android still refused the media volume $index $VOLUME_MS ms after \"Do not disturb\" " +
                            "went off: ringer mode ${audio.ringerMode}, filter ${notifications.currentInterruptionFilter}",
                        refused,
                    )
                }
                SystemClock.sleep(POLL_MS)
            }
        }
    }

    private fun shell(command: String) {
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes() }
    }

    private fun present(tag: String): Boolean =
        // While a system window covers the app for a moment there is no screen to look at.
        runCatching { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)

    /** The text of the node with [tag], empty while there is none. */
    private fun hintText(tag: String): String = runCatching {
        compose.onAllNodesWithTag(tag).fetchSemanticsNodes().firstOrNull()
            ?.config?.getOrNull(SemanticsProperties.Text)
            ?.joinToString("") { it.text }.orEmpty()
    }.getOrDefault("")

    // The home screen polls the state in an effect whose delays run on the clock of the compose
    // test; only a wait of the compose rule lets that clock go on (see AlarmToneE2eTest).
    private fun waitForTag(tag: String) = compose.waitUntil(UI_MS) { present(tag) }

    private fun waitForGone(tag: String) = compose.waitUntil(UI_MS) { !present(tag) }

    private fun assertGone(tag: String) {
        assertTrue("$tag is not on the home screen", compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty())
    }

    private fun start() {
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, cameraUrl, ""))
        waitUntil("state is CONNECTED", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
    }

    private fun ongoing(): Notification? =
        notifications.activeNotifications.firstOrNull { it.id == NOTIFICATION_ONGOING }?.notification

    private fun ongoingText(): String = ongoing()?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()

    private fun connectLikeTheCard(): MediaController {
        val token = SessionToken(context, ComponentName(context, MonitorService::class.java))
        val future = AtomicReference<com.google.common.util.concurrent.ListenableFuture<MediaController>>()
        instrumentation.runOnMainSync { future.set(MediaController.Builder(context, token).buildAsync()) }
        return future.get().get(10, TimeUnit.SECONDS)
    }

    private fun titleOf(card: MediaController): String = onMainValue { card.mediaMetadata.title?.toString().orEmpty() }

    private fun subtitleOf(card: MediaController): String = onMainValue { card.mediaMetadata.artist?.toString().orEmpty() }

    private fun <T> onMainValue(read: () -> T): T {
        val value = AtomicReference<T>()
        instrumentation.runOnMainSync { value.set(read()) }
        return value.get()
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
                "State ${MonitorMode.state}, watchdog \"${MonitorMode.watchdogText}\", " +
                "filter ${notifications.currentInterruptionFilter}, notification \"${ongoingText()}\"\n" +
                DiagnosticLog.text().lines().takeLast(LOG_LINES).joinToString("\n"),
        )
    }

    private companion object {
        /** Three ticks of the service, which reads the mode once a second. */
        const val NOTICE_SETTLE_MS = 3_000L

        const val TAG = "DeviceNotesE2eTest"
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"

        /** The id the service posts its ongoing notification with. */
        const val NOTIFICATION_ONGOING = 1

        /** What the service and the card need to follow a change; generous for slow runners. */
        const val UI_MS = 15_000L
        const val CONNECT_MS = 30_000L
        const val POLL_MS = 100L

        /** How long Android may take to leave the silent ringer after "Do not disturb" went off. */
        const val VOLUME_MS = 5_000L
        const val LOG_LINES = 40
        const val ANDROID_17 = 37
        const val RTSP_PORT = 554

        /** T3: the shortest detection time and grace period the settings allow. */
        val SHORT = AppSettings(detectionTimeSeconds = 3, gracePeriodSeconds = 10, maxReconnectDelaySeconds = 5)

        /** Detection time and grace period, with a generous margin for slow runners. */
        const val ALARM_MS = 45_000L

        /** Keeps the counts of the new starts away from the moments the checks run. */
        const val QUIET_MARGIN_MS = 5_000L
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
