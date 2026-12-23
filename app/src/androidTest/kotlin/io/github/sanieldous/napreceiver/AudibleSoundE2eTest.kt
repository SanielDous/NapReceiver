package io.github.sanieldous.napreceiver

import android.Manifest
import android.content.Context
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Block "audible sound" (review of the tests, G1 and O4): the sound really leaves the phone. All
 * other tests read the app's own meter and flags, which sit in front of the player's volume, the
 * stream volumes and Android's mixer. Here an ear on the runner ([HostEar], `e2e/host-ear.py`)
 * records what the emulator plays at its speaker, and the tests assert on that recording:
 *
 * - the camera's 1000 Hz tone is heard while connected, for the G.711 and the AAC camera, and
 *   nothing is heard once monitoring stops;
 * - the app's own mute makes the speaker silent, and unmute brings the tone back;
 * - after an outage the alarm is heard, all the time until it is acknowledged, and then nothing;
 * - with the media volume at zero the camera is not heard but the alarm is, and the alarm follows
 *   the alarm volume: it plays on the alarm stream at alarm volume.
 *
 * Runs only in `.github/workflows/audible-sound.yml`, which gives the emulator a speaker and starts
 * the ear, with the instrumentation argument `audibleSound=true`; in every other run it is skipped.
 */
@RunWith(AndroidJUnit4::class)
class AudibleSoundE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val arguments = InstrumentationRegistry.getArguments()
    private val cameraUrl: String = arguments.getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private val aacUrl: String = arguments.getString("aacCameraUrl") ?: (cameraUrl.substringBeforeLast('/') + "/aac")
    private val audio = context.getSystemService(AudioManager::class.java)
    private var relay: TcpRelay? = null
    private var scenario: ActivityScenario<MainActivity>? = null
    private var mediaVolumeBefore: Int? = null
    private var alarmVolumeBefore: Int? = null

    @Before
    fun setUp() {
        assumeTrue("the audible-sound tests run in audible-sound.yml only", arguments.getString("audibleSound") == "true")
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        }
        Cleanup.clearStores(context)
        SettingsStore(context).save(SETTINGS)
        SetupMarker(context).finished = true
        val camera = Uri.parse(cameraUrl)
        relay = TcpRelay(checkNotNull(camera.host), camera.port.takeIf { it > 0 } ?: RTSP_PORT)
        mediaVolumeBefore = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        alarmVolumeBefore = audio.getStreamVolume(AudioManager.STREAM_ALARM)
        setVolume(AudioManager.STREAM_MUSIC, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC))
        setVolume(AudioManager.STREAM_ALARM, audio.getStreamMaxVolume(AudioManager.STREAM_ALARM))
        // The instrument first: the speaker must work right now, so that a silence below is the app's.
        HostEar.waitUntilTheSpeakerIsSteady(context, seconds = SPEAKER_CHECK_S, settleMs = SPEAKER_CHECK_MS)
        scenario = ActivityScenario.launch(MainActivity::class.java)
        DiagnosticLog.clear()
        // The detailed log, for "sound output ran dry": a gap of the app's own output at a break
        // of the emulator's driver would be a question of N8, not of the emulator.
        DiagnosticLog.verbose = true
    }

    @After
    fun tearDown() {
        if (arguments.getString("audibleSound") != "true") return
        DiagnosticLog.text().lines().filter { "ran dry" in it }.forEach { Log.i(TAG, "app log: $it") }
        DiagnosticLog.verbose = false
        try {
            Cleanup.stopMonitoring(context)
        } finally {
            try {
                relay?.close()
            } finally {
                scenario?.close()
                mediaVolumeBefore?.let { setVolume(AudioManager.STREAM_MUSIC, it) }
                alarmVolumeBefore?.let { setVolume(AudioManager.STREAM_ALARM, it) }
                Cleanup.clearStores(context)
            }
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    /**
     * The ear itself: a tone the test plays on the media stream is heard, and not at a media
     * volume of zero. Without this, "silent" in the tests below could mean a deaf ear.
     */
    @Test
    fun theEarHearsAToneOnTheMediaStreamAndFollowsItsVolume() {
        HostEar.mark("test tone of the test itself")
        HostEar.waitUntilHeard("the ear hears silence before the tone", QUIET_MS, sound = false) { it.silent }
        val track = HostEar.testTone()
        try {
            track.play()
            val heard = HostEar.waitUntilHeard("the ear hears the tone of the test", HEARD_MS) { it.toneHeard }
            Log.i(TAG, "test tone at full media volume: $heard")
            setVolume(AudioManager.STREAM_MUSIC, 0)
            HostEar.waitUntilHeard("the tone is gone at a media volume of zero", HEARD_MS, sound = false) { it.silent }
        } finally {
            track.stop()
            track.release()
        }
    }

    /** The G.711 camera of the test: its tone comes out of the speaker, and stops with monitoring. */
    @Test
    fun theCameraToneIsHeardWhileConnectedAndNotAfterTheStop() = cameraToneIsHeard(cameraUrl, "G.711 camera")

    /** The AAC camera (F19a): the same tone, sent in packets with pauses, comes out all the same. */
    @Test
    fun theToneOfAnAacCameraIsHeardWhileConnectedAndNotAfterTheStop() = cameraToneIsHeard(aacUrl, "AAC camera")

    /** The app's own mute silences the speaker, not only a flag; unmute brings the tone back. */
    @Test
    fun theAppsMuteSilencesTheSpeakerAndUnmuteBringsTheToneBack() {
        start(cameraUrl)
        HostEar.waitUntilHeard("the camera's tone is heard", HEARD_MS) { it.toneHeard }
        MediaCard(instrumentation).use { card ->
            HostEar.mark("mute")
            card.tap(MonitorService.ACTION_MUTE)
            card.tap(MonitorService.ACTION_CONFIRM)
            waitUntil("the monitor is muted", UI_MS) { MonitorMode.volume == 0f }
            HostEar.waitUntilHeard("the speaker is silent while muted", QUIET_MS, sound = false) { it.silent }
            // It stays silent, also while the stream goes on.
            val muted = HostEar.listen(STEADY_MS)
            HostEar.assertSilence("silent while muted", muted)
            assertEquals(WatchdogState.CONNECTED, MonitorMode.state)

            HostEar.mark("unmute")
            card.tap(MonitorService.ACTION_MUTE)
            waitUntil("the sound is back", UI_MS) { MonitorMode.volume == 1f }
            HostEar.waitUntilHeard("the camera's tone is heard again after unmute", HEARD_MS) { it.toneHeard }
        }
    }

    /**
     * Scenario 5, F23: the camera goes away; after the grace period the alarm sounds at the speaker,
     * all the time, until it is acknowledged; then the speaker is silent (the camera is still away).
     */
    @Test
    fun theAlarmOfAnOutageIsHeardUntilAcknowledgedAndThenNothing() {
        startThroughTheRelay()
        HostEar.waitUntilHeard("the camera's tone is heard", HEARD_MS) { it.toneHeard }
        MediaCard(instrumentation).use { card ->
            raiseTheAlarm()
            val alarm = HostEar.waitUntilHeard("the alarm is heard", HEARD_MS) { it.rmsDbfs >= ALARM_AUDIBLE_DBFS }
            Log.i(TAG, "alarm at full alarm volume: $alarm")
            // It goes on: over at least three loops, no gap is longer than AlarmGaps allows.
            assertAlarmGoesOn("the alarm goes on", HostEar.listen(AlarmGaps.SPAN_MS), ALARM_AUDIBLE_DBFS)
            assertEquals(WatchdogState.ALARM, MonitorMode.state)

            waitUntil("the card offers only to acknowledge", UI_MS) { card.buttons.size == 1 }
            HostEar.mark("acknowledge")
            card.tap(card.buttons.single())
            HostEar.waitUntilHeard("the alarm is no longer heard after acknowledging", QUIET_MS, sound = false) { it.silent }
            val after = HostEar.listen(STEADY_MS)
            HostEar.assertSilence("it stays silent after acknowledging", after)
            assertEquals("acknowledged is not over: the camera is still away", WatchdogState.ALARM, MonitorMode.state)
        }
    }

    /**
     * F23: the alarm does not depend on the media volume. At a media volume of zero the camera is
     * not heard, the alarm is; and the alarm follows the alarm volume, so it plays on the alarm
     * stream at alarm volume.
     */
    @Test
    fun theAlarmIsHeardAtAMediaVolumeOfZeroAndFollowsTheAlarmVolume() {
        setVolume(AudioManager.STREAM_MUSIC, 0)
        startThroughTheRelay()
        // The control: the media stream is silent, the ear hears no camera.
        HostEar.waitUntilHeard("the camera is not heard at a media volume of zero", QUIET_MS, sound = false) { it.silent }
        val quiet = HostEar.listen(STEADY_MS)
        HostEar.assertSilence("no camera at a media volume of zero", quiet)
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)

        raiseTheAlarm()
        val loud = HostEar.waitUntilHeard("the alarm is heard at a media volume of zero", HEARD_MS) {
            it.rmsDbfs >= ALARM_AUDIBLE_DBFS
        }
        val full = HostEar.listen(AlarmGaps.SPAN_MS)
        assertAlarmGoesOn("the alarm goes on", full, ALARM_AUDIBLE_DBFS)
        Log.i(TAG, "alarm at full alarm volume and media volume 0: $loud, then $full")

        // The alarm volume governs it: at the lowest step above zero it is much quieter, still heard.
        val lowest = audio.getStreamMinVolume(AudioManager.STREAM_ALARM).coerceAtLeast(1)
        HostEar.mark("alarm volume to $lowest")
        val changedAtMs = System.currentTimeMillis()
        setVolume(AudioManager.STREAM_ALARM, lowest)
        // On this path the level changes only at the next loop of Android's looping player, and
        // Android applies a stream volume to the mixer after getStreamVolume already reports it:
        // on the emulator the next loop once still came at full level, about 3 s after the change
        // (run 51292419061, run 3; in the 8 other cases within 2.5 s). So the alarm is judged from
        // the first beep heard at the new level, within VOLUME_EFFECT_MS.
        val first = HostEar.waitUntilHeard("the alarm at alarm volume $lowest", VOLUME_EFFECT_MS) {
            it.loudestDbfs > HostEar.SILENT_DBFS && it.loudestDbfs <= full.loudestDbfs - QUIETER_DB
        }
        // At the latest by the end of the recording that heard it.
        HostEar.mark("volume took effect: within ${first.toMs - changedAtMs} ms of the change")
        val low = HostEar.listen(AlarmGaps.SPAN_MS)
        Log.i(TAG, "alarm at alarm volume $lowest: $low")
        assertAlarmGoesOn("the alarm is still heard at alarm volume $lowest", low, HostEar.SILENT_DBFS)
        // The loudest quarters are the beeps of the looping alarm; the average would depend on
        // where the gaps between them fall.
        assertTrue(
            "the alarm is quieter at alarm volume $lowest than at full alarm volume: $low against $full",
            low.loudestDbfs <= full.loudestDbfs - QUIETER_DB,
        )
        assertEquals(0, audio.getStreamVolume(AudioManager.STREAM_MUSIC))
    }

    private fun cameraToneIsHeard(url: String, what: String) {
        HostEar.mark("$what: start")
        start(url)
        val heard = HostEar.waitUntilHeard("the $what's tone is heard", HEARD_MS) { it.toneHeard }
        Log.i(TAG, "$what at full media volume: $heard")
        // It stays: a longer stretch, with the tone all through and at a steady level.
        val steady = HostEar.listen(STEADY_MS)
        HostEar.assertSound("the $what's tone goes on", steady) { it.toneHeard }
        HostEar.assertSound("the $what's tone does not fall silent in between", steady) {
            it.quietestDbfs >= HostEar.SOUND_AUDIBLE_DBFS
        }

        HostEar.mark("$what: stop")
        Cleanup.stopMonitoring(context)
        HostEar.waitUntilHeard("nothing is heard after the stop", QUIET_MS, sound = false) { it.silent }
    }

    private fun start(url: String) {
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, url, ""))
        waitUntil("state is CONNECTED", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
    }

    private fun startThroughTheRelay() = start(checkNotNull(relay).route(cameraUrl))

    private fun raiseTheAlarm() {
        HostEar.mark("cut the camera")
        checkNotNull(relay).cut()
        waitUntil("the alarm", GRACE_MS + DETECTION_MS + SLOW_MARGIN_MS) { MonitorMode.state == WatchdogState.ALARM }
        waitUntil("the alarm sounds", UI_MS) { MonitorMode.alarmSounding }
        HostEar.mark("alarm")
        Log.i(TAG, "audio flinger during the alarm:\n${audioFlingerTracks()}")
    }

    /**
     * The alarm goes on in [heard]: a quarter second at or above [loudDbfs] at least every
     * [AlarmGaps.MAX_GAP_MS]. The longest gap goes into the marks, for the summary of the run.
     */
    private fun assertAlarmGoesOn(what: String, heard: HostEar.Heard, loudDbfs: Double) {
        val gapMs = AlarmGaps.longestGapMs(heard.quartersDbfs, loudDbfs)
        HostEar.mark("alarm gap: longest $gapMs ms below $loudDbfs dBFS in ${heard.quartersDbfs.size} quarters ($what)")
        HostEar.assertSound("$what, with no gap over ${AlarmGaps.MAX_GAP_MS} ms (longest $gapMs ms)", heard) {
            AlarmGaps.goesOn(it.quartersDbfs, loudDbfs)
        }
    }

    /** The tracks of Android's mixer, for the log: stream type, volume and state of each. */
    private fun audioFlingerTracks(): String =
        instrumentation.uiAutomation.executeShellCommand("dumpsys media.audio_flinger").let { descriptor ->
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes().toString(Charsets.UTF_8) }
        }.lines().filter { line ->
            "Output thread" in line || line.trimStart().startsWith("Type ") ||
                ("removeTrack" !in line && Regex("\\d+/\\s*${android.os.Process.myUid()}\\s").containsMatchIn(line))
        }.distinct().take(AUDIO_FLINGER_LINES).joinToString("\n")

    private fun setVolume(stream: Int, index: Int) {
        audio.setStreamVolume(stream, index, 0)
        waitUntil("the volume of stream $stream is $index", UI_MS) { audio.getStreamVolume(stream) == index }
    }

    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MS)
        }
        throw AssertionError(
            "Timed out after $timeoutMs ms waiting until $what. State ${MonitorMode.state}, " +
                "watchdog \"${MonitorMode.watchdogText}\"\n${DiagnosticLog.text().lines().takeLast(LOG_LINES).joinToString("\n")}",
        )
    }

    companion object {
        /**
         * Before anything is measured, the emulator's speaker must play steadily ([HostEar]); in
         * the first minutes after boot it does not always.
         *
         * Outside audible-sound.yml it does nothing, and each test skips itself in [setUp]: an
         * assumption here would skip the class as a whole, which the runner does not count as its
         * tests ("Expected 244 tests, received 239" in the shards), and the summary could not name
         * them against `e2e/expected-skips.txt`.
         */
        @JvmStatic
        @BeforeClass
        fun waitForASteadySpeaker() {
            if (InstrumentationRegistry.getArguments().getString("audibleSound") != "true") return
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            // The ear answers on the host (10.0.2.2), in the local network: from Android 17 on that
            // needs the permission already here, before the first test grants it (run 51276641932).
            if (Build.VERSION.SDK_INT >= ANDROID_17) {
                instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, PERMISSION_LOCAL_NETWORK)
            }
            HostEar.waitUntilTheSpeakerIsSteady(instrumentation.targetContext)
        }

        private const val TAG = "AudibleSound"
        private const val SPEAKER_CHECK_S = 3
        private const val SPEAKER_CHECK_MS = 90_000L
        private const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        private const val RTSP_PORT = 554

        /** Short times, as in OutageE2eTest; the alarm at once at its full volume, no ramp. */
        private val SETTINGS = AppSettings(
            detectionTimeSeconds = 3,
            gracePeriodSeconds = 10,
            maxReconnectDelaySeconds = 5,
            alarmRampSeconds = null,
            lowMediaVolumePercent = null,
            warnOnLowAlarmVolume = false,
        )
        private const val DETECTION_MS = 3_000L
        private const val GRACE_MS = 10_000L
        private const val SLOW_MARGIN_MS = 15_000L
        private const val CONNECT_MS = 30_000L
        private const val UI_MS = 15_000L
        private const val POLL_MS = 100L
        private const val LOG_LINES = 30

        /** From the start of a sound until the ear hears it, with room for a slow runner. */
        private const val HEARD_MS = 10_000L

        /** From the end of a sound until the ear hears silence. */
        private const val QUIET_MS = 5_000L
        private const val STEADY_MS = 4_000L

        /** The alarm sound of the emulator at full alarm volume is far louder; silence is -120. */
        private const val ALARM_AUDIBLE_DBFS = -50.0

        /** The lowest alarm volume step is at least this much quieter than the highest. */
        private const val QUIETER_DB = 10.0

        /**
         * How long a new alarm volume may take until it is heard. 10 s because of Android's
         * looping player, which changes the level only at its next loop: a known limit of the
         * platform player, which the alarm keeps by the owner's decision (issue #292).
         */
        private const val VOLUME_EFFECT_MS = 10_000L
        private const val AUDIO_FLINGER_LINES = 80
        private const val ANDROID_17 = 37
        private const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
