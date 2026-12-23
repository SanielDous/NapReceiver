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
    }

    @After
    fun tearDown() {
        if (arguments.getString("audibleSound") != "true") return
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
        HostEar.waitUntilHeard("the ear hears silence before the tone", QUIET_MS) { it.silent }
        val track = HostEar.testTone()
        try {
            track.play()
            val heard = HostEar.waitUntilHeard("the ear hears the tone of the test", HEARD_MS) { it.toneHeard }
            Log.i(TAG, "test tone at full media volume: $heard")
            setVolume(AudioManager.STREAM_MUSIC, 0)
            HostEar.waitUntilHeard("the tone is gone at a media volume of zero", HEARD_MS) { it.silent }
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
            HostEar.waitUntilHeard("the speaker is silent while muted", QUIET_MS) { it.silent }
            // It stays silent, also while the stream goes on.
            val muted = HostEar.listen(STEADY_MS)
            assertTrue("silent while muted: $muted", muted.silent)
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
            // It goes on: every stretch of the next seconds is loud, none is silent.
            repeat(ALARM_STRETCHES) { stretch ->
                val heard = HostEar.listen(STRETCH_MS)
                assertTrue("stretch ${stretch + 1} of the alarm is loud: $heard", heard.rmsDbfs >= ALARM_AUDIBLE_DBFS)
            }
            assertEquals(WatchdogState.ALARM, MonitorMode.state)

            waitUntil("the card offers only to acknowledge", UI_MS) { card.buttons.size == 1 }
            HostEar.mark("acknowledge")
            card.tap(card.buttons.single())
            HostEar.waitUntilHeard("the alarm is no longer heard after acknowledging", QUIET_MS) { it.silent }
            val after = HostEar.listen(STEADY_MS)
            assertTrue("it stays silent after acknowledging: $after", after.silent)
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
        HostEar.waitUntilHeard("the camera is not heard at a media volume of zero", QUIET_MS) { it.silent }
        val quiet = HostEar.listen(STEADY_MS)
        assertTrue("no camera at a media volume of zero: $quiet", quiet.silent)
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)

        raiseTheAlarm()
        val loud = HostEar.waitUntilHeard("the alarm is heard at a media volume of zero", HEARD_MS) {
            it.rmsDbfs >= ALARM_AUDIBLE_DBFS
        }
        val full = HostEar.listen(STRETCH_MS)
        assertTrue("the alarm goes on: $full", full.rmsDbfs >= ALARM_AUDIBLE_DBFS)
        Log.i(TAG, "alarm at full alarm volume and media volume 0: $loud, then $full")

        // The alarm volume governs it: at the lowest step above zero it is much quieter, still heard.
        val lowest = audio.getStreamMinVolume(AudioManager.STREAM_ALARM).coerceAtLeast(1)
        HostEar.mark("alarm volume to $lowest")
        setVolume(AudioManager.STREAM_ALARM, lowest)
        SystemClock.sleep(VOLUME_SETTLE_MS)
        val low = HostEar.listen(STRETCH_MS)
        Log.i(TAG, "alarm at alarm volume $lowest: $low")
        assertTrue("the alarm is still heard at alarm volume $lowest: $low", low.rmsDbfs > HostEar.SILENT_DBFS)
        assertTrue(
            "the alarm is quieter at alarm volume $lowest than at full alarm volume: $low against $full",
            low.rmsDbfs <= full.rmsDbfs - QUIETER_DB,
        )
        assertEquals(0, audio.getStreamVolume(AudioManager.STREAM_MUSIC))
    }

    /**
     * Issue #292: the alarm loops without a pause. Android's own player stopped at the end of the
     * file, rewound and started again at every loop, with pauses of up to 1.5 s in the emulator.
     * The chosen alarm sound here is a steady tone without silence of its own
     * ([ContinuousAlarmTone]), so over a minute of alarm no quarter second may fall more than
     * [LOOP_DIP_DB] below the tone's own level.
     */
    @Test
    fun theAlarmLoopsItsSoundWithoutAPauseForAMinute() {
        val tone = ContinuousAlarmTone.insert(context)
        try {
            SettingsStore(context).save(SETTINGS.copy(alarmSoundUri = tone.toString()))
            startThroughTheRelay()
            HostEar.waitUntilHeard("the camera's tone is heard", HEARD_MS) { it.toneHeard }
            raiseTheAlarm()
            val first = HostEar.waitUntilHeard("the alarm is heard", HEARD_MS) { it.rmsDbfs >= ALARM_AUDIBLE_DBFS && it.soundAllThrough }
            assertTrue("the chosen steady tone plays, not the phone's sound: $first", first.toneHeard)
            val level = first.loudestDbfs
            HostEar.mark("a minute of alarm, steady at $level dBFS")
            repeat(LOOP_STRETCHES) { stretch ->
                val since = System.currentTimeMillis()
                val heard = HostEar.listen(LOOP_STRETCH_MS)
                assertTrue(
                    "stretch ${stretch + 1} of ${LOOP_STRETCHES}: no quarter second more than $LOOP_DIP_DB dB below the tone's " +
                        "level of $level dBFS: $heard. ${HostEar.driverErrorsSince(since)}",
                    heard.quietestDbfs >= level - LOOP_DIP_DB,
                )
            }
            assertEquals(WatchdogState.ALARM, MonitorMode.state)
            context.startService(MonitorService.acknowledgeIntent(context))
            waitUntil("acknowledged", UI_MS) { !MonitorMode.alarmSounding }
            HostEar.waitUntilHeard("the alarm is no longer heard after acknowledging", QUIET_MS) { it.silent }
        } finally {
            Cleanup.stopMonitoring(context)
            ContinuousAlarmTone.remove(context, tone)
        }
    }

    private fun cameraToneIsHeard(url: String, what: String) {
        HostEar.mark("$what: start")
        start(url)
        val heard = HostEar.waitUntilHeard("the $what's tone is heard", HEARD_MS) { it.toneHeard }
        Log.i(TAG, "$what at full media volume: $heard")
        // It stays: a longer stretch, with the tone all through and at a steady level.
        val steady = HostEar.listen(STEADY_MS)
        assertTrue("the $what's tone goes on: $steady", steady.toneHeard)
        assertTrue("the $what's tone does not fall silent in between: $steady", steady.quietestDbfs >= HostEar.SOUND_AUDIBLE_DBFS)

        HostEar.mark("$what: stop")
        Cleanup.stopMonitoring(context)
        HostEar.waitUntilHeard("nothing is heard after the stop", QUIET_MS) { it.silent }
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
         */
        @JvmStatic
        @BeforeClass
        fun waitForASteadySpeaker() {
            assumeTrue(
                "the audible-sound tests run in audible-sound.yml only",
                InstrumentationRegistry.getArguments().getString("audibleSound") == "true",
            )
            HostEar.waitUntilTheSpeakerIsSteady(InstrumentationRegistry.getInstrumentation().targetContext)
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
        private const val STRETCH_MS = 2_000L
        private const val ALARM_STRETCHES = 4

        /** Issue #292: six stretches of 10 s, a minute of alarm, about 30 loops of the 2 s tone. */
        private const val LOOP_STRETCHES = 6
        private const val LOOP_STRETCH_MS = 10_000L

        /**
         * A steady tone keeps every quarter second within a few tenths of a dB. Android's ringtone
         * player paused 100 to 130 ms at every loop of this tone (recording of run 51278746124,
         * API 36): the quietest quarter seconds fell 3.2 dB. A pause of 60 ms, half of one split
         * over two quarter seconds, still takes 1.2 dB from one of them. The pauses with the
         * emulator's own alarm sound were 0.7 to 1.5 s long.
         */
        private const val LOOP_DIP_DB = 1.0

        /** The alarm sound of the emulator at full alarm volume is far louder; silence is -120. */
        private const val ALARM_AUDIBLE_DBFS = -50.0

        /** The lowest alarm volume step is at least this much quieter than the highest. */
        private const val QUIETER_DB = 10.0
        private const val VOLUME_SETTLE_MS = 500L
        private const val AUDIO_FLINGER_LINES = 80
        private const val ANDROID_17 = 37
        private const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
