package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.watchdog.SoundFormats
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Spec 13.3, scenario 15; F19, F19a and the decision of 22.12.2026 (issue #261): one camera per
 * sound format that Media3 1.11.1 takes from RTSP (`RtpPayloadFormat.isFormatSupported`) and the
 * test camera can send, and an H.265 picture beside the H.264 of the others; the paths
 * "format-..." and "cam" of e2e/mediamtx.yml, each with the 1000 Hz test tone, led through a
 * [TrackRelay]. L8 and AC-3 are not here: MediaMTX 1.9.3 refuses what ffmpeg announces for them
 * ("clock rate not found"); nor AMR: the ffmpeg of the test camera has no encoder for it.
 *
 * For a format the app plays: monitoring connects, the decoded tone arrives, and the picture. Then
 * (b) the camera's sound stops while its picture goes on: for G.711 and AAC an outage with "the
 * camera sends no sound" and the alarm after the grace period, ended by the sound alone; for every
 * other format no outage and no alarm (F19a; the silence hint of F29a comes only after minutes).
 * Then (a) the whole stream stops: outage and alarm for every format.
 *
 * For a format the app cannot play ([Format.startFails]): monitoring never says "connected" and
 * ends as a failed start with its cause, no alarm, no hang (F22a). H.265 with a closed GOP (IDR key
 * frames) plays with a picture where the emulator image decodes H.265 (API 37.2), and its sound
 * without a picture where the image's decoder fails at its set-up and rests (API 33, 35, 36; issue
 * #180). Which of the two comes first after connecting chooses the checks, and the test says which
 * ran ([PictureDecoder.BY_IMAGE]). H.265 with an open GOP (CRA key frames) plays its sound and never
 * gets a picture on any image, because Media3 never hands its picture on (issue #280,
 * [PictureDecoder.NEVER]).
 */
@RunWith(Parameterized::class)
class StreamFormatsE2eTest(private val format: Format) {

    /** A camera of one format: its path on the test camera and the MIME types Media3 gives its tracks. */
    data class Format(
        val name: String,
        val path: String,
        /** The encoding of the sound the camera announces in its session description (`a=rtpmap`). */
        val encoding: String,
        val sound: String,
        val picture: String = H264,
        /** Digital silence instead of the tone: a camera in a quiet room. */
        val quiet: Boolean = false,
        /** For a format the app cannot play here, the cause of the failed start (a string resource). */
        val startFails: Int? = null,
        /** For a failed start: what the app's log names as the error, so that no other failure passes. */
        val startFailsWith: String? = null,
        /**
         * For a failed start that is a known defect of the app, not wanted behaviour: its issue. The
         * expectation is pinned to today's behaviour, and the test writes the app's log to the
         * test output for the search for its cause.
         */
        val openDefect: Int? = null,
        /** Whether the emulator decodes the picture, or whether its image decides ([PictureDecoder]). */
        val pictureDecoder: PictureDecoder = PictureDecoder.DECODES,
        /** For an H.265 picture: the kind of key frames the camera sends, checked in the relay. */
        val keyFrames: KeyFrames? = null,
    ) {
        val continuous: Boolean get() = SoundFormats.sentContinuously(sound)
        override fun toString() = name
    }

    /**
     * The picture decoder of the emulator for a format. [RESTS]: it fails at its set-up, rests and
     * is tried again, and the sound plays without a picture (F5a, F11a, issue #180). [BY_IMAGE]: the
     * emulator image decides; the first frame on the screen or the decoder resting, whichever comes
     * first after connecting, chooses between the checks of [DECODES] and of [RESTS]. [NEVER]: Media3
     * never hands the picture to the decoder (issue #280), so no image shows one; the decoder may
     * rest (API 33, 35, 36) or wait for input (API 37.2), and the test does not ask which.
     */
    enum class PictureDecoder { DECODES, RESTS, BY_IMAGE, NEVER }

    /** Key frames of an H.265 picture by their NAL unit type (RFC 7798): IDR (19, 20) or CRA (21). */
    enum class KeyFrames { IDR, CRA }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private val url: String = cameraUrl.substringBeforeLast('/') + "/" + format.path
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private var relay: TrackRelay? = null
    private var scenario: ActivityScenario<MainActivity>? = null

    /** For [PictureDecoder.BY_IMAGE], once chosen: the line that says which checks ran. */
    private var branchLine: String? = null

    @Before
    fun setUp() {
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        }
        Cleanup.clearStores(context)
        // An open defect or a picture the emulator cannot decode: the detailed log too (which
        // renderer holds the player), for the test output.
        val detailed = format.openDefect != null || format.pictureDecoder != PictureDecoder.DECODES
        SettingsStore(context).save(if (detailed) SHORT.copy(diagnosticLog = true) else SHORT)
        SetupMarker(context).finished = true
        val camera = Uri.parse(cameraUrl)
        relay = TrackRelay(checkNotNull(camera.host), camera.port.takeIf { it > 0 } ?: RTSP_PORT)
        notifications.cancelAll()
        // The app must be on screen, otherwise Android does not let it start the service; it stays
        // in front, so that the screen shows the picture.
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
                relay?.close()
            } finally {
                scenario?.close()
                Cleanup.clearStores(context)
                notifications.cancelAll()
                MonitorMode.notice = ""
                DiagnosticLog.verbose = false
            }
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    @Test
    fun soundPictureAndOutages() {
        try {
            checkFormat()
        } catch (failure: AssertionError) {
            // The checks that ran, in the JUnit output of every failure once they are chosen.
            val line = branchLine ?: throw failure
            throw AssertionError("$line\n${failure.message}", failure)
        }
    }

    private fun checkFormat() {
        // The paths "format-..." start their sender when asked for; the first answer waits for it.
        CameraWake.wake(url)
        format.startFails?.let {
            failedStart(context.getString(it))
            return
        }
        start()
        if (format.quiet) {
            quietRoom()
            return
        }
        soundStops()
        streamStops()
    }

    /** Connected, with the tone and the picture of this format. */
    private fun start() {
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay().route(url), ""))
        waitUntil("state is CONNECTED", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        val tracks = DiagnosticLog.text().lines().lastOrNull { "tracks: " in it }.orEmpty()
        assertTrue("the camera sends ${format.sound}: $tracks", "${format.sound} selected=true" in tracks)
        assertTrue("the camera sends ${format.picture}: $tracks", "${format.picture} selected=true" in tracks)
        val meter = checkNotNull(MonitorMode.levelMeter)
        meter.probeHz = TEST_TONE_HZ
        if (!format.quiet) waitUntil("the test tone arrives", UI_MS) { meter.probeDbfs > TONE_HEARD_DBFS }
        val decodes = when (format.pictureDecoder) {
            PictureDecoder.DECODES -> true
            PictureDecoder.RESTS -> false
            PictureDecoder.BY_IMAGE -> pictureByImage()
            PictureDecoder.NEVER -> false
        }
        if (decodes) {
            waitUntil("the picture is on the screen", UI_MS) { FIRST_FRAME_ON_SCREEN in DiagnosticLog.text() }
        } else if (format.pictureDecoder == PictureDecoder.NEVER) {
            // Issue #280: key frames passed the relay and a decoder would have had time for them;
            // still no picture.
            assertKeyFrames()
            SystemClock.sleep(NO_PICTURE_CHECK_MS)
        } else {
            // Issue #180: the decoder that fails rests, and the sound plays without it.
            waitUntil("the picture decoder rests", UI_MS) { DECODER_OFF in DiagnosticLog.text() }
        }
        if (!decodes) {
            // Issue #280: honest about the picture: none came, and the home screen says so.
            assertFalse("no picture: ${DiagnosticLog.text()}", FIRST_FRAME_ON_SCREEN in DiagnosticLog.text())
            assertTrue("the home screen says that there is no picture yet", MonitorMode.pictureAwaited)
            writeAppLog("connected without a picture")
        }
        assertEncodings()
        assertKeyFrames()
        // Issue #280: the sound of a new session never waits for its picture.
        val log = DiagnosticLog.text()
        Log.i(TAG, "${format.name}: ${log.lines().lastOrNull { "start plays: " in it }}")
        SessionTimes.assertPlayedSoonAfterSound(log, "start")
        assertTrue("the relay knows the sound track", relay().audioPackets.get() > 0)
        assertTrue("the relay knows the picture track", relay().videoPackets.get() > 0)
        Log.i(TAG, "${format.name}: connected, tone ${meter.probeDbfs} dBFS, $tracks")
    }

    /**
     * Spec section 7: a camera of a format sent continuously in a quiet room is no outage, as long
     * as its encoder sends frames in silence. Connected for longer than detection time and grace
     * period together, decoded sound all the time, and the room is quiet.
     */
    private fun quietRoom() {
        val meter = checkNotNull(MonitorMode.levelMeter)
        DiagnosticLog.clear()
        val connectedAt = SystemClock.elapsedRealtime()
        val buffers = meter.totalBuffers
        while (SystemClock.elapsedRealtime() < connectedAt + DETECTION_MS + GRACE_MS + TICKS_MS) {
            val log = DiagnosticLog.text()
            assertEquals("a quiet room is no outage: $log", WatchdogState.CONNECTED, MonitorMode.state)
            assertFalse("no outage in a quiet room: $log", "-> INTERRUPTED" in log)
            SystemClock.sleep(POLL_MS)
        }
        assertTrue("decoded sound arrives all the time", meter.totalBuffers > buffers)
        assertTrue("the room is quiet: ${meter.currentDbfs} dBFS", meter.currentDbfs < QUIET_DBFS)
        assertFalse(MonitorMode.alarm)
        Log.i(TAG, "${format.name}: connected in a quiet room, ${meter.totalBuffers - buffers} buffers, ${meter.currentDbfs} dBFS")
    }

    /**
     * [PictureDecoder.BY_IMAGE]: true if the first frame reached the screen before the decoder
     * rested, false if the decoder rested first. Says which in logcat and, through [branchLine], in
     * every later failure. Fails, naming both, if neither comes.
     */
    private fun pictureByImage(): Boolean {
        waitUntil("the picture is on the screen (\"$FIRST_FRAME_ON_SCREEN\") or the picture decoder rests (\"$DECODER_OFF\")", UI_MS) {
            DiagnosticLog.text().let { FIRST_FRAME_ON_SCREEN in it || DECODER_OFF in it }
        }
        // The log holds its lines oldest first: the earlier position is the earlier event.
        val log = DiagnosticLog.text()
        val frameAt = log.indexOf(FIRST_FRAME_ON_SCREEN)
        val restAt = log.indexOf(DECODER_OFF)
        val decodes = frameAt >= 0 && (restAt < 0 || frameAt < restAt)
        val line = "H.265 picture branch: ${if (decodes) "decodes" else "rests"} (${format.name})"
        branchLine = line
        Log.i(TAG, line)
        return decodes
    }

    /**
     * (b) The sound stops while the picture goes on: an outage and the alarm for a format sent
     * continuously, nothing for the others (F19a). The sound coming back ends it.
     */
    private fun soundStops() {
        val meter = checkNotNull(MonitorMode.levelMeter)
        DiagnosticLog.clear()
        val dropped = relay().droppedAudioPackets.get()
        val pictures = relay().videoPackets.get()
        val cutAt = SystemClock.elapsedRealtime()
        relay().audio = false
        if (format.continuous) {
            waitUntil("the outage is seen", DETECTION_MS + TICKS_MS) { MonitorMode.state == WatchdogState.INTERRUPTED }
            val noSound = context.getString(R.string.cause_no_audio)
            waitUntil("the cause is that the camera sends no sound", UI_MS) { MonitorMode.causeText == noSound }
            waitUntil("the alarm", GRACE_MS + DETECTION_MS + TICKS_MS - (SystemClock.elapsedRealtime() - cutAt)) {
                MonitorMode.state == WatchdogState.ALARM
            }
            // Missing sound is seen only after the detection time; the grace period counts from then.
            assertAlarmWaited(cutAt, DETECTION_MS + GRACE_MS)
            waitUntil("the alarm sounds", UI_MS) { MonitorMode.alarmSounding }
            assertTrue("the alarm says why: ${MonitorMode.watchdogText}", noSound in MonitorMode.watchdogText)
        } else {
            // Longer than detection time and grace period together: connected all the time.
            val until = cutAt + DETECTION_MS + GRACE_MS + TICKS_MS
            while (SystemClock.elapsedRealtime() < until) {
                val log = DiagnosticLog.text()
                assertEquals("F19a: data keeps the connection: $log", WatchdogState.CONNECTED, MonitorMode.state)
                assertFalse("no alarm: $log", MonitorMode.alarm)
                SystemClock.sleep(POLL_MS)
            }
            // The positive control on the phone: no decoded sound arrives any more.
            val buffers = meter.totalBuffers
            SystemClock.sleep(SILENT_CHECK_MS)
            assertEquals("no decoded sound while the relay drops it", buffers, meter.totalBuffers)
        }
        // The positive control on the wire: the camera went on sending, the relay dropped its sound
        // and passed its picture.
        assertTrue("the relay dropped the sound", relay().droppedAudioPackets.get() > dropped)
        assertTrue("the picture went on", relay().videoPackets.get() > pictures)
        Log.i(TAG, "${format.name}: sound stopped, picture went on: state ${MonitorMode.state}, alarm ${MonitorMode.alarm}")

        relay().audio = true
        waitUntil("back with the sound", RECONNECT_MS) {
            MonitorMode.state == WatchdogState.CONNECTED && meter.probeDbfs > TONE_HEARD_DBFS
        }
        waitUntil("no alarm sounds", UI_MS) { !MonitorMode.alarmSounding }
    }

    /** (a) The whole stream stops, a camera switched off: outage and alarm for every format. */
    private fun streamStops() {
        DiagnosticLog.clear()
        val cutAt = SystemClock.elapsedRealtime()
        relay().cut()
        waitUntil("the outage is seen", DETECTION_MS + TICKS_MS) { MonitorMode.state == WatchdogState.INTERRUPTED }
        waitUntil("the alarm", GRACE_MS + DETECTION_MS + TICKS_MS - (SystemClock.elapsedRealtime() - cutAt)) {
            MonitorMode.state == WatchdogState.ALARM
        }
        // A closed connection is seen at once, so the grace period may count from the cut itself.
        assertAlarmWaited(cutAt, GRACE_MS)
        waitUntil("the alarm sounds", UI_MS) { MonitorMode.alarmSounding }
        val log = DiagnosticLog.text()
        assertFalse("never connected in between: $log", "-> CONNECTED" in log)
    }

    /**
     * F22a: a format the app cannot play never connects; the start fails with [cause] after the
     * grace period, without an alarm, and nothing hangs. For an [Format.openDefect] this is today's
     * behaviour, not the wanted one.
     */
    private fun failedStart(cause: String) {
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay().route(url), ""))
        waitUntil("the app reports the failed start", GRACE_MS + FAILED_START_MARGIN_MS) { MonitorMode.notice.isNotEmpty() }
        val log = DiagnosticLog.text()
        val defect = format.openDefect?.let { ", pinned to today's behaviour, open defect issue #$it" }.orEmpty()
        writeAppLog("failed start \"${MonitorMode.notice}\"$defect")
        assertEncodings()
        assertKeyFrames()
        format.startFailsWith?.let { assertTrue("the app's log names the error \"$it\": $log", it in log) }
        assertTrue("the start failed: ${MonitorMode.notice}", MonitorMode.noticeStartFailed)
        assertEquals(context.getString(R.string.notice_start_failed_title) + ": " + cause, MonitorMode.notice)
        assertFalse("never connected: $log", "-> CONNECTED" in log)
        assertFalse("no alarm: $log", "-> ALARM" in log)
        assertEquals(WatchdogState.OFF, MonitorMode.state)
        assertFalse(MonitorMode.alarm)
    }

    /** The alarm came no earlier than [minMs] after the camera stopped, less a little slack. */
    private fun assertAlarmWaited(cutAt: Long, minMs: Long) {
        val waited = SystemClock.elapsedRealtime() - cutAt
        assertTrue("the alarm waited at least ${minMs - ALARM_SLACK_MS} ms: $waited ms", waited >= minMs - ALARM_SLACK_MS)
    }

    /** The app's log in the test output (logcat), in pieces that logcat does not cut. */
    private fun writeAppLog(what: String) {
        Log.i(TAG, "${format.name}: $what; the app's log follows")
        DiagnosticLog.text().lines().chunked(LOG_CHUNK_LINES).forEach {
            Log.i(TAG, "${format.name} app log:\n" + it.joinToString("\n"))
        }
    }

    /**
     * The camera sends the key frames this format names, counted by NAL unit type in the relay:
     * the proof of what the picture of the test camera carries, not an assumption about ffmpeg.
     */
    private fun assertKeyFrames() {
        val kind = format.keyFrames ?: return
        val counts = relay().h265NalUnits
        // Issue #280: the sound no longer waits for the picture, so the start can come before the
        // camera's first key frame (one every 2 s) has passed the relay.
        val keyFrameTypes = listOf(NAL_IDR_W_RADL, NAL_IDR_N_LP, NAL_CRA)
        waitUntil("a key frame passed the relay", KEY_FRAMES_MS) { keyFrameTypes.any { (counts[it]?.get() ?: 0) > 0 } }
        val idr = (counts[NAL_IDR_W_RADL]?.get() ?: 0) + (counts[NAL_IDR_N_LP]?.get() ?: 0)
        val cra = counts[NAL_CRA]?.get() ?: 0
        val summary = relay().h265NalSummary()
        Log.i(TAG, "${format.name}: H.265 NAL units by type: $summary (IDR $idr, CRA $cra)")
        when (kind) {
            KeyFrames.IDR -> assertTrue("IDR key frames and no CRA: $summary", idr > 0 && cra == 0)
            KeyFrames.CRA -> assertTrue("CRA key frames and no IDR: $summary", cra > 0 && idr == 0)
        }
    }

    private fun relay(): TrackRelay = checkNotNull(relay)

    /** The camera announced the encodings of this format, so that the test plays what it says. */
    private fun assertEncodings() {
        val video = if (format.picture == H264) "H264" else "H265"
        val announced = relay().encodings
        assertTrue("the camera announces ${format.encoding}: $announced", "AUDIO ${format.encoding}" in announced)
        assertTrue("the camera announces $video: $announced", "VIDEO $video" in announced)
    }

    /** T6: waits against the clock of the device, with a generous limit for slow runners. */
    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MS)
        }
        throw AssertionError(
            "${format.name}: timed out after $timeoutMs ms waiting until $what. State ${MonitorMode.state}, " +
                "watchdog \"${MonitorMode.watchdogText}\", cause \"${MonitorMode.causeText}\", notice \"${MonitorMode.notice}\"\n" +
                DiagnosticLog.text().lines().takeLast(LOG_LINES).joinToString("\n"),
        )
    }

    companion object {
        private const val H264 = "video/avc"
        private const val HEVC = "video/hevc"
        private const val NAL_IDR_W_RADL = 19
        private const val NAL_IDR_N_LP = 20
        private const val NAL_CRA = 21
        private const val DECODER_OFF = "video decoder off"

        /** Two key frame intervals of the H.265 paths (`-g 30` at 15 frames a second) and a slow runner. */
        private const val KEY_FRAMES_MS = 6_000L

        /** After a key frame passed the relay: far more than a decoder needs for its first picture. */
        private const val NO_PICTURE_CHECK_MS = 3_000L

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun formats(): List<Format> = listOf(
            Format("G.711 A-law", "cam", "PCMA", SoundFormats.G711_A_LAW),
            Format("G.711 mu-law", "format-pcmu", "PCMU", SoundFormats.G711_MU_LAW),
            Format("AAC MPEG4-GENERIC", "format-aac", "MPEG4-GENERIC", SoundFormats.AAC),
            Format("AAC MP4A-LATM", "format-aac-latm", "MP4A-LATM", SoundFormats.AAC),
            Format("AAC in a quiet room", "format-aac-quiet", "MPEG4-GENERIC", SoundFormats.AAC, quiet = true),
            Format("L16", "format-l16", "L16", "audio/raw"),
            // Media3 1.11.1 (RtpOpusReader) takes the first two RTP packets of Opus for the headers
            // of an Ogg file ("OpusHead", "OpusTags"), which RFC 7587 does not send: "ID Header
            // missing", a player error at every attempt.
            Format(
                "Opus",
                "format-opus",
                "OPUS",
                "audio/opus",
                startFails = R.string.cause_player_error,
                startFailsWith = "ID Header missing",
            ),
            // The H.265 decoder of the emulator (c2.goldfish.hevc.decoder) fails at its set-up on
            // the images of API 33, 35 and 36; it rests and is tried again, and the sound plays
            // without a picture (#180). The image of API 37.2 decodes H.265 and shows the picture.
            // So the image decides which checks run. Closed GOP: the key frames are IDR pictures,
            // which Media3 counts as key frames.
            Format(
                "H.265 closed GOP with G.711 A-law",
                "format-h265-idr",
                "PCMA",
                SoundFormats.G711_A_LAW,
                HEVC,
                pictureDecoder = PictureDecoder.BY_IMAGE,
                keyFrames = KeyFrames.IDR,
            ),
            // Open GOP (x265's default): the key frames are CRA pictures, which Media3 1.11.1
            // (RtpH265Reader) does not mark as key frames. Its sample queue drops the picture until
            // a key frame, so the picture never reaches the decoder on any image, and the player
            // counts no video as buffered. Issue #280: the sound starts all the same (a new session
            // never waits for its picture), and the home screen says that there is no picture. Until
            // #304 this start failed ("playback does not start").
            Format(
                "H.265 open GOP with G.711 A-law",
                "format-h265",
                "PCMA",
                SoundFormats.G711_A_LAW,
                HEVC,
                pictureDecoder = PictureDecoder.NEVER,
                keyFrames = KeyFrames.CRA,
            ),
        )

        private const val TAG = "StreamFormatsE2eTest"
        private const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        private const val RTSP_PORT = 554
        private const val ANDROID_17 = 37
        private const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        private const val TEST_TONE_HZ = 1000.0
        private const val TONE_HEARD_DBFS = -30.0

        /** Far below the tone; digital silence decodes to far less. */
        private const val QUIET_DBFS = -50.0
        private const val FIRST_FRAME_ON_SCREEN = "first video frame on the screen"

        /** T3: the shortest detection time and grace period the settings allow. */
        private val SHORT = AppSettings(detectionTimeSeconds = 3, gracePeriodSeconds = 10, maxReconnectDelaySeconds = 5)
        private const val DETECTION_MS = 3_000L
        private const val GRACE_MS = 10_000L

        /** A few ticks of the watchdog and the time to publish the state, for a slow runner. */
        private const val TICKS_MS = 8_000L
        private const val FAILED_START_MARGIN_MS = 20_000L
        private const val SILENT_CHECK_MS = 2_000L
        private const val CONNECT_MS = 30_000L
        private const val RECONNECT_MS = 60_000L
        private const val UI_MS = 15_000L
        /** Data already on its way when the relay stops passing it, and the poll of the test. */
        private const val ALARM_SLACK_MS = 2_000L

        /** Lines of the app's log per line of logcat, well under its limit of about 4000 characters. */
        private const val LOG_CHUNK_LINES = 20
        private const val POLL_MS = 100L
        private const val LOG_LINES = 40
    }
}
