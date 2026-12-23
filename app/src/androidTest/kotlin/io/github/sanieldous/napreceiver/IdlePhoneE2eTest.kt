package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.PowerManager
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
import io.github.sanieldous.napreceiver.playback.LevelMeter
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.concurrent.thread

/**
 * N6 and section 8.1 on a phone that Android puts to sleep: screen off, on battery, and Doze
 * forced at once (`dumpsys deviceidle force-idle`), as a phone at night would reach it after a
 * while. Against the test camera of `e2e/start-camera.sh` through a [TcpRelay]. What stays a device
 * test: real deep sleep over hours and the Wi-Fi chip (13.5).
 */
@RunWith(AndroidJUnit4::class)
class IdlePhoneE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private var relay: TcpRelay? = null
    private var scenario: ActivityScenario<MainActivity>? = null

    // TEMPORARY, Doze trial 10 (see [netDiag]).
    private var whitelisted = false
    private var screenOffAtMs = 0L
    private var diagThread: Thread? = null

    @Before
    fun setUp() {
        Phone.screenOnAndUnlocked()
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        }
        Cleanup.clearStores(context)
        SettingsStore(context).save(SHORT)
        SetupMarker(context).finished = true
        val camera = Uri.parse(cameraUrl)
        // The plain relay, as in trial 8: it counts the packets on the side, after passing them on (see [Probe]).
        // TEMPORARY with the probe: the counting goes once the Doze sound gap is explained (see [Probe]).
        relay = TcpRelay(checkNotNull(camera.host), camera.port.takeIf { it > 0 } ?: RTSP_PORT, countingPackets = true)
        notifications.cancelAll()
        // No change to the background stream during the test: the sound is watched without a gap.
        MonitorService.backgroundDelayForTestsMs = NO_BACKGROUND_CHANGE_MS
        scenario = ActivityScenario.launch(MainActivity::class.java)
        MonitorMode.notice = ""
        DiagnosticLog.clear()
    }

    @After
    fun tearDown() {
        // Before anything ends: the lines of the outage or the gap, should the test have failed.
        dumpLog("at the end")
        relay?.let { Log.i(TAG, "relay: ${it.audioPackets.get()} sound packets, ${it.videoPackets.get()} picture packets passed on") }
        try {
            diagThread?.join(DIAG_JOIN_MS)
            if (screenOffAtMs > 0) {
                netDiag("at the end, still in Doze: ${power.isDeviceIdleMode}")
                relay?.let(::dumpPumpLog)
            }
        } catch (e: Exception) {
            Log.w(TAG, "diagnostics at the end failed", e)
        }
        try {
            Phone.shell("dumpsys deviceidle unforce")
            if (whitelisted) Phone.shell("dumpsys deviceidle whitelist -${context.packageName}")
            Phone.shell("dumpsys battery reset")
            Phone.screenOnAndUnlocked()
        } finally {
            try {
                Cleanup.stopMonitoring(context)
            } finally {
                try {
                    relay?.close()
                } finally {
                    MonitorService.backgroundDelayForTestsMs = null
                    Phone.finishAll(AlarmActivity::class.java)
                    scenario?.close()
                    Cleanup.clearStores(context)
                    notifications.cancelAll()
                    MonitorMode.notice = ""
                }
            }
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    /**
     * In Doze the sound of the camera keeps arriving without an outage, the service holds its wake
     * lock, and when the camera goes away the outage is seen and the alarm comes after the grace
     * period and sounds on the alarm stream.
     */
    @Test
    fun inDozeTheSoundGoesOnAndTheAlarmComesOnTime() {
        // TEMPORARY with the probe: the big run runs this test with and without "audio only in the
        // background" (argument audioOnlyInBackground), to see whether the gap needs a video track.
        val audioOnly = InstrumentationRegistry.getArguments().getString("audioOnlyInBackground") == "true"
        // TEMPORARY, Doze trial 10: the app on the Doze allow-list as the set-up's battery step
        // leaves it (argument deviceIdleWhitelist), and Doze reached step by step instead of forced
        // (argument dozeBy=step).
        whitelisted = InstrumentationRegistry.getArguments().getString("deviceIdleWhitelist") == "true"
        val stepped = InstrumentationRegistry.getArguments().getString("dozeBy") == "step"
        Log.i(TAG, "audio only in background: $audioOnly, on the Doze allow-list: $whitelisted, Doze by steps: $stepped")
        if (whitelisted) Log.i(TAG, "allow-list: " + Phone.shell("dumpsys deviceidle whitelist +${context.packageName}").trim())
        netDiag("before the start")
        ContextCompat.startForegroundService(
            context,
            MonitorService.startIntent(context, relay().route(cameraUrl), "", audioOnlyInBackground = audioOnly),
        )
        waitUntil("state is CONNECTED", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        val meter = checkNotNull(MonitorMode.levelMeter)
        meter.probeHz = TEST_TONE_HZ
        waitUntil("the test tone arrives", UI_MS) { meter.probeDbfs > TONE_HEARD_DBFS }

        // From the screen going off on: the gap of trial 8 came 1.3 s after it.
        netDiag("connected, screen on")
        val probe = Probe(meter)
        screenOffAtMs = SystemClock.elapsedRealtime()
        Log.i(TAG, "screen off at $screenOffAtMs")
        Phone.screenOff()
        Phone.shell("dumpsys battery unplug")
        val forced = if (stepped) {
            val steps = StringBuilder()
            repeat(DOZE_STEPS) {
                if (power.isDeviceIdleMode) return@repeat
                val step = Phone.shell("dumpsys deviceidle step deep").trim()
                Log.i(TAG, "step at +${SystemClock.elapsedRealtime() - screenOffAtMs} ms: $step")
                steps.append(step).append("; ")
                probe.sample()
                SystemClock.sleep(STEP_PAUSE_MS)
            }
            steps.toString()
        } else {
            Phone.shell("dumpsys deviceidle force-idle")
        }
        Log.i(TAG, "Doze asked for until +${SystemClock.elapsedRealtime() - screenOffAtMs} ms: ${forced.trim()}")
        waitUntil("the phone is in Doze ($forced)", UI_MS) {
            probe.sample()
            power.isDeviceIdleMode
        }
        Log.i(TAG, "in Doze at +${SystemClock.elapsedRealtime() - screenOffAtMs} ms")
        // On the side, so that the watch begins as before and the gap falls into it as before.
        diagThread = thread(name = "doze-diag") {
            netDiag("in Doze, at once")
            SystemClock.sleep((screenOffAtMs + LATE_DIAG_MS - SystemClock.elapsedRealtime()).coerceAtLeast(0))
            netDiag("in Doze, +${LATE_DIAG_MS} ms after screen off")
        }
        // The log is cleared so that only Doze counts; what came before goes to logcat first.
        dumpLog("before Doze")
        DiagnosticLog.clear()

        // Watched, not slept: sound must arrive within every second.
        val watchEnd = SystemClock.elapsedRealtime() + WATCH_MS
        var buffers = meter.totalBuffers
        var checkedAt = SystemClock.elapsedRealtime()
        while (SystemClock.elapsedRealtime() < watchEnd) {
            assertTrue("still in Doze", power.isDeviceIdleMode)
            assertTrue("in Doze, the wake lock is held: ${Phone.heldWakeLocks()}", Phone.monitorWakeLockHeld())
            assertFalse("no outage in Doze: ${DiagnosticLog.text()}", "-> INTERRUPTED" in DiagnosticLog.text())
            probe.sample()
            val now = SystemClock.elapsedRealtime()
            if (now - checkedAt >= SOUND_WINDOW_MS) {
                assertTrue("sound arrives in Doze, within ${now - checkedAt} ms: ${DiagnosticLog.text()}", meter.totalBuffers > buffers)
                buffers = meter.totalBuffers
                checkedAt = now
            }
            SystemClock.sleep(POLL_MS)
        }
        assertTrue("the test tone arrives in Doze", meter.probeDbfs > TONE_HEARD_DBFS)

        val cutAt = SystemClock.elapsedRealtime()
        relay().cut()
        waitUntil("the outage is seen in Doze", DETECTION_MS + TICKS_MS) { MonitorMode.state == WatchdogState.INTERRUPTED }
        assertTrue("during the outage, the wake lock is held: ${Phone.heldWakeLocks()}", Phone.monitorWakeLockHeld())
        waitUntil("the alarm comes in Doze", GRACE_MS + DETECTION_MS + TICKS_MS - (SystemClock.elapsedRealtime() - cutAt)) {
            MonitorMode.state == WatchdogState.ALARM
        }
        waitUntil("the alarm sounds on the alarm stream", UI_MS) { Phone.alarmAudibleProblem().isEmpty() }
        context.startService(MonitorService.acknowledgeIntent(context))
        waitUntil("the alarm sound ends", UI_MS) { !Phone.alarmPlays() }
    }

    private fun relay(): TcpRelay = checkNotNull(relay)

    /**
     * Writes to logcat, at every poll in Doze, what tells a gap in the sound apart: the decoded
     * buffers, the packets of the sound the relay passed on and how long ago the last one was, and,
     * once no buffer came for [STALL_SAMPLE_MS], what the playback thread is doing. It feeds the
     * audio and the video renderer alike, so a video renderer that hangs, for example on the screen's
     * surface that went with the screen, shows in its stack. Nothing here asserts.
     *
     * TEMPORARY, with the relay's packet counting and the detailed log in [SHORT]: diagnostics for
     * the sound gap in Doze of big-run trial 8 (run 51256762381), whose cause is still open. They
     * come out once that investigation has ended, with the cause found or the gap not seen again,
     * so that the test runs as the app is shipped (detailed log off). The stack sampling suspends
     * every thread once to find the playback thread, and that thread at each sample during a stall;
     * it can lengthen a gap that is there, never hide one.
     */
    private inner class Probe(private val meter: LevelMeter) {
        private val startedAt = SystemClock.elapsedRealtime()
        private var lastBuffers = meter.totalBuffers
        private var lastGrowthAt = startedAt
        private var lastStack = ""
        private val playbackThread: Thread? =
            Thread.getAllStackTraces().keys.firstOrNull { it.name == PLAYBACK_THREAD }

        fun sample() {
            val now = SystemClock.elapsedRealtime()
            val buffers = meter.totalBuffers
            if (buffers != lastBuffers) {
                lastBuffers = buffers
                lastGrowthAt = now
            }
            val relay = relay()
            val sinceAudio = if (relay.lastAudioPacketAtMs > 0) now - relay.lastAudioPacketAtMs else -1
            Log.i(
                TAG,
                "probe +${now - startedAt} ms: buffers $buffers (none for ${now - lastGrowthAt} ms), " +
                    "sound packets ${relay.audioPackets.get()} (last $sinceAudio ms ago), picture packets ${relay.videoPackets.get()}, " +
                    "state ${MonitorMode.state}",
            )
            if (now - lastGrowthAt < STALL_SAMPLE_MS) return
            val thread = playbackThread
            val stack = thread?.stackTrace?.take(STACK_FRAMES)?.joinToString("\n  at ")
                ?: "no thread named $PLAYBACK_THREAD"
            // The same stack again is said in a word, so that a long hang stays readable.
            if (stack == lastStack) {
                Log.i(TAG, "probe: playback thread (${thread?.state}) still at the same place")
            } else {
                Log.i(TAG, "probe: playback thread (${thread?.state}):\n  at $stack")
                lastStack = stack
            }
        }
    }

    /**
     * TEMPORARY, Doze trial 10: what Android says about Doze and the network of the app, to logcat.
     * Whether the app is on the Doze allow-list, the policy rules of its uid, the Doze firewall chain
     * (BPF and iptables, the latter through `su`, which the userdebug images allow) and the TCP
     * counters and sockets to the camera, so that a gap can be put on a leg and a cause.
     */
    private fun netDiag(label: String) {
        val uid = context.applicationInfo.uid
        val pkg = context.packageName
        val at = if (screenOffAtMs > 0) "+${SystemClock.elapsedRealtime() - screenOffAtMs} ms" else "-"
        Log.i(TAG, "net [$label] at $at, uid $uid, idle ${power.isDeviceIdleMode}, " +
            "ignoring optimisations ${power.isIgnoringBatteryOptimizations(pkg)}")
        fun log(command: String, keep: (String) -> Boolean = { true }, max: Int = DIAG_LINES) {
            val output = runCatching { Phone.shell(command) }.getOrElse { "failed: $it" }
            val lines = output.lines().filter { it.isNotBlank() && keep(it) }
            Log.i(TAG, "net [$label] $ $command: ${lines.size} lines")
            lines.take(max).forEach { Log.i(TAG, "net [$label] | ${it.trimEnd()}") }
        }
        val uidWord = Regex("\\b$uid\\b")
        log("dumpsys deviceidle", {
            pkg in it || uidWord.containsMatchIn(it) ||
                Regex("(?i)mState|mLightState|mForceIdle|mDeepEnabled|mScreenOn|mCharging|mNetworkConnected|temp").containsMatchIn(it)
        })
        log("dumpsys deviceidle whitelist", { pkg in it })
        log("dumpsys deviceidle tempwhitelist")
        log("dumpsys netpolicy", {
            uidWord.containsMatchIn(it) || Regex("(?i)idle|doze|firewall|chain|restrict").containsMatchIn(it)
        })
        log("dumpsys connectivity trafficcontroller", {
            uidWord.containsMatchIn(it) || Regex("(?i)config|dozable|chain|match").containsMatchIn(it)
        })
        for (chain in listOf("fw_dozable", "fw_INPUT", "fw_OUTPUT")) log("su 0 iptables -w -L $chain -v -n -x")
        log("cat /proc/net/snmp", { it.startsWith("Tcp:") })
        log("cat /proc/net/netstat", { it.startsWith("TcpExt:") })
        // The camera's port, 8554 = 0x216A, and the sockets of the relay on the loopback.
        log("su 0 cat /proc/net/tcp", { ":216A" in it || "0100007F:" in it || "local_address" in it })
    }

    /**
     * TEMPORARY, Doze trial 10: the relay's reads from the camera and writes to the app, in ms from
     * the screen going off: every one from a second before to [PUMP_WINDOW_MS] after, and of the
     * whole test the waits for the camera over [WAIT_LOG_MS] and the writes over [WRITE_LOG_MS].
     */
    private fun dumpPumpLog(relay: TcpRelay) {
        val entries = relay.pumpLog.toList()
        fun rel(ms: Long) = ms - screenOffAtMs
        val waits = entries.filter { it[1] - it[0] >= WAIT_LOG_MS }
        val writes = entries.filter { it[3] - it[1] >= WRITE_LOG_MS }
        Log.i(TAG, "pump: ${entries.size} reads; waits for the camera of $WAIT_LOG_MS ms or more: ${waits.size}; " +
            "writes to the app of $WRITE_LOG_MS ms or more: ${writes.size}")
        waits.forEach { Log.i(TAG, "pump wait: read waited ${rel(it[0])}..${rel(it[1])} (${it[1] - it[0]} ms), ${it[2]} bytes") }
        writes.forEach { Log.i(TAG, "pump write: read at ${rel(it[1])}, write took ${it[3] - it[1]} ms, ${it[2]} bytes") }
        entries.filter { rel(it[1]) in -1_000L..PUMP_WINDOW_MS }
            .map { "${rel(it[0])}>${rel(it[1])}:${it[2]}w${it[3] - it[1]}" }
            .chunked(PUMP_PER_LINE)
            .forEach { Log.i(TAG, "pump: ${it.joinToString(" ")}") }
    }

    /** The whole diagnostic log, verbose, line by line to logcat, where a later clear cannot reach it. */
    private fun dumpLog(what: String) {
        val lines = DiagnosticLog.text().lines()
        Log.i(TAG, "diagnostic log $what, ${lines.size} lines:")
        lines.forEach { Log.i(TAG, "log: $it") }
    }

    /** T6: waits against the clock of the device, with a generous limit for slow runners. */
    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MS)
        }
        throw AssertionError(
            "Timed out after $timeoutMs ms waiting until $what. State ${MonitorMode.state}, idle ${power.isDeviceIdleMode}, " +
                "players:\n${Phone.allPlayers()}\n" + DiagnosticLog.text().lines().takeLast(LOG_LINES).joinToString("\n"),
        )
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val RTSP_PORT = 554
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        const val TEST_TONE_HZ = 1000.0
        const val TONE_HEARD_DBFS = -30.0

        /** T3: the shortest detection time and grace period the settings allow. */
        val SHORT = AppSettings(detectionTimeSeconds = 3, gracePeriodSeconds = 10, maxReconnectDelaySeconds = 5)
            // The detailed log: what the player had at hand when it began to wait, and when the
            // sound output ran dry. The service takes it from the settings at the start.
            // TEMPORARY: back to the shipped default (off) after the Doze sound-gap investigation;
            // see [Probe].
            .copy(diagnosticLog = true)
        const val DETECTION_MS = 3_000L
        const val GRACE_MS = 10_000L

        /** A few ticks of the watchdog and the time to publish the state, for a slow runner. */
        const val TICKS_MS = 8_000L

        /** Well past the detection time: an outage in Doze would show. */
        const val WATCH_MS = 15_000L

        /** Sound arrives many times a second; a second without any is a gap N8 does not allow. */
        const val SOUND_WINDOW_MS = 1_000L
        const val NO_BACKGROUND_CHANGE_MS = 10 * 60_000L
        const val CONNECT_MS = 30_000L
        const val UI_MS = 15_000L
        const val POLL_MS = 100L
        const val LOG_LINES = 40
        const val TAG = "IdlePhoneE2eTest"

        /** The thread Media3 plays on; it feeds the sound and the picture. */
        const val PLAYBACK_THREAD = "ExoPlayer:Playback"

        /** No decoded buffer for this long, and the probe looks at the playback thread. */
        const val STALL_SAMPLE_MS = 200L
        const val STACK_FRAMES = 25

        // TEMPORARY, Doze trial 10.
        const val DOZE_STEPS = 12
        const val STEP_PAUSE_MS = 300L
        const val LATE_DIAG_MS = 4_000L
        const val DIAG_JOIN_MS = 30_000L
        const val DIAG_LINES = 80
        const val PUMP_WINDOW_MS = 8_000L
        const val PUMP_PER_LINE = 30
        const val WAIT_LOG_MS = 250L
        const val WRITE_LOG_MS = 50L
    }
}
