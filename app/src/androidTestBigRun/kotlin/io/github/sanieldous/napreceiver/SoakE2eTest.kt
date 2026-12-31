package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.Activity
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Debug
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.system.Os
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Block 2 of the big run (e2e/big-run/README.md), spec 13.3 scenario 14: monitoring for two hours
 * in the background with the screen off, with outages on a script, and at the end no growth of
 * memory, threads, players, open files or wake locks.
 *
 * Only the big run builds this class (-PbigRun) and starts it, with the argument `soakMinutes`
 * (120 in the weekly run, 60 for the small window; the counter-proof runs it shorter).
 *
 * Every five minutes one outage of the script, in turn (detection time 3 s, grace period 30 s, the default):
 * - a held stream: the camera holds picture and sound for 0.7 s, far below the detection time;
 *   nothing may be seen as an outage;
 * - the camera goes away for 5 s, under the grace period: an outage, no alarm, back by itself;
 * - the camera goes away for 50 s: the alarm, which ends with the return (F25, default on);
 * - the sound goes, the connection stays (the camera answers but sends nothing) for 5 s and for
 *   50 s: an outage, and the alarm after the grace period in the long one;
 * - a hang without a disconnect (scenario 7) for 50 s: the alarm, then back.
 * Each one must end in the state the spec names, within its limit, and between them the state
 * must stay CONNECTED: any other state outside an outage is a false alarm or a stuck state.
 *
 * Every alarm wakes the phone, as it should; the script then switches the screen off again, as
 * somebody does who goes back to bed, and every sample checks that it is off and that no screen
 * of the app is visible. So every alarm must wake the phone and open the alarm screen from the
 * dark. Until issue #416 the screen stayed on after the first alarm, with the
 * picture in the small window over the home screen, for the rest of the two hours. That case, the
 * screen on and the video decoder running, has a run of its own ([anHourWithThePictureInTheSmallWindowLeavesNothingBehind]).
 *
 * Bounds, from the first measured runs (README of e2e/big-run, "Soak bounds"): each sample is
 * taken once a minute; the baseline is the sample after the first [WARM_UP_MS], once everything
 * that is created once exists. The test writes all samples to soak-samples.csv for the artifact.
 */
@RunWith(AndroidJUnit4::class)
class SoakE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val arguments = InstrumentationRegistry.getArguments()
    private val cameraUrl: String = arguments.getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private val minutes: Long = arguments.getString("soakMinutes")?.toLongOrNull() ?: DEFAULT_MINUTES

    /** How often an outage of the script comes; shorter for the short soak of the counter-proof. */
    private val eventEveryMs: Long = (arguments.getString("soakEventMinutes")?.toLongOrNull() ?: DEFAULT_EVENT_MINUTES) * MINUTE_MS
    private lateinit var relay: TcpRelay
    private var scenario: ActivityScenario<MainActivity>? = null

    @Suppress("DEPRECATION")
    private val folder = File(context.externalMediaDirs.first(), "bigrun-evidence").apply { mkdirs() }
    private val samples = File(folder, "soak-samples.csv")
    private val events = File(folder, "soak-events.txt")
    private val fdFile = File(folder, "soak-fds.txt")
    private val fdMinutes = File(folder, "soak-fds-by-minute.txt")

    /** Every state seen while polling, with the time; a stuck or false state shows here. */
    private val transitions = mutableListOf<Pair<Long, WatchdogState>>()
    private var lastSeen = WatchdogState.OFF
    private val startedAt = SystemClock.elapsedRealtime()

    @Before
    fun setUp() {
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        }
        Cleanup.clearStores(context)
        SettingsStore(context).save(SOAK_SETTINGS)
        SetupMarker(context).finished = true
        val camera = Uri.parse(cameraUrl)
        relay = TcpRelay(checkNotNull(camera.host), camera.port.takeIf { it > 0 } ?: RTSP_PORT, filtering = true)
        DiagnosticLog.clear()
        samples.writeText("minute,state,pss_kb,heap_kb,threads,players,fds,fds_without_graphics,app_wake_locks\n")
        events.writeText("")
        fdFile.writeText("")
        fdMinutes.writeText("")
    }

    @After
    fun tearDown() {
        try {
            shell("input keyevent KEYCODE_WAKEUP")
            Cleanup.stopMonitoring(context)
        } finally {
            relay.close()
            scenario?.close()
            Cleanup.clearStores(context)
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    /** Whether the picture stays in the small window over the home screen, with the screen on. */
    private var smallWindow = false

    @Test
    fun twoHoursOfMonitoringWithOutagesLeaveNothingBehind() = soak()

    /** Issue #416: the same script with the screen on and the picture in the small window (F8a), shorter. */
    @Test
    fun anHourWithThePictureInTheSmallWindowLeavesNothingBehind() {
        smallWindow = true
        soak()
    }

    private fun soak() {
        // Android lets the app start the service only while it is on screen.
        scenario = ActivityScenario.launch(MainActivity::class.java)
        // A first short monitoring creates what the process keeps for good (codecs, audio, thread
        // pools of the platform); the sample after it is what a monitoring that ended leaves.
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay.route(cameraUrl), ""))
        waitFor("the warm-up connects", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        // An alarm and its end belong to the warm-up: the first alarm of a process creates what stays,
        // and "after the end" is compared with the sample below. The open files are listed by kind
        // before and after (soak-fds.txt), so that files that should close with the alarm show.
        val beforeAlarm = fdKinds("warm-up connected, before the first alarm")
        play(WARM_UP_ALARM, round = -1)
        val afterAlarm = fdKinds("after the first alarm's end, still monitoring")
        fdChange("the first alarm and its end", beforeAlarm, afterAlarm)
        SystemClock.sleep(WARM_UP_SESSION_MS)
        Cleanup.stopMonitoring(context)
        // The screen keeps a player of its own while it is open (trial run 51194999996: the warm-up's
        // players stayed until the end), so it closes as at the end of the soak.
        checkNotNull(scenario).close()
        waitFor("the players of the warm-up are gone", RELEASE_MS) { players() == 0 }
        val before = sample()
        note("after a warm-up monitoring, before the soak: $before")
        fdChange("the warm-up's end (monitoring stopped, screen closed)", beforeAlarm, fdKinds("after the warm-up, before the soak"))
        DiagnosticLog.clear()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay.route(cameraUrl), ""))
        waitFor("monitoring connects", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        // Scenario 14: in the background, with the screen off.
        // Scenario 14: in the background, with the screen off.
        toBackground()
 to the background stream (F10) may take a moment; after it, only CONNECTED counts.
        val settledBy = SystemClock.elapsedRealtime() + BACKGROUND_SETTLE_MS
        while (SystemClock.elapsedRealtime() < settledBy) {
            poll()
            SystemClock.sleep(POLL_MS)
        }
        waitFor("connected in the background", RECONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }

        val endAt = startedAt + minutes * MINUTE_MS
        var nextEventAt = SystemClock.elapsedRealtime() + eventEveryMs
        var nextSampleAt = SystemClock.elapsedRealtime()
        var baseline: Sample? = null
        val taken = mutableListOf<Sample>()
        // For each sample, how many rounds of the script were over when it was taken.
        val roundsAt = mutableListOf<Int>()
        var round = 0
        while (SystemClock.elapsedRealtime() < endAt) {
            val now = SystemClock.elapsedRealtime()
            if (now >= nextSampleAt) {
                val sample = sample()
                taken += sample
                fdKinds("minute ${sample.minute}, after $round rounds", fdMinutes)
                assertBackground()
                roundsAt += round
                if (baseline == null && now - startedAt >= WARM_UP_MS) baseline = sample
                assertHeldWakeLock(sample)
                nextSampleAt += MINUTE_MS
            }
            if (now >= nextEventAt && endAt - now > LONGEST_EVENT_MS) {
                val outage = OUTAGES[round % OUTAGES.size]
                play(outage, round)
                round++
                if (outage.alarm) toBackground()
                nextEventAt = SystemClock.elapsedRealtime() + eventEveryMs
            } else {
                steady()
            }
        }
        note("rounds of the script: $round")
        val end = sample()
        taken += end
        roundsAt += round
        note("end of monitoring: $end")
        fdChange("the soak (from after the first alarm to the end of monitoring)", afterAlarm, fdKinds("end of monitoring"))
        // Even a short run (the counter-proof) is held to the bounds against its first sample. What
        // is broken here is reported together with what is broken after the end, never hidden by it.
        val counts = taken.zip(roundsAt) { sample, rounds -> SoakFiles.Count(rounds, sample.fds, sample.fdsWithoutGraphics) }
        val broken = brokenBounds(baseline ?: taken.first(), end, SoakFiles.cycles(counts, round, OUTAGES.size))
        broken.forEach { note("broken bound: $it") }
        val problems = broken + try {
            leftAfterTheEnd(before, beforeAlarm)
        } catch (e: AssertionError) {
            listOf(e.message.orEmpty())
        }
        if (problems.isNotEmpty()) throw AssertionError(problems.joinToString("; ") + "\nsamples in ${samples.name}\n${history()}")
    }

    /** After the end no player, no wake lock and no open file of the run is left; the broken bounds in words. */
    private fun leftAfterTheEnd(before: Sample, beforeAlarm: Map<String, Int>): List<String> {
        shell("input keyevent KEYCODE_WAKEUP")
        Cleanup.stopMonitoring(context)
        scenario?.close()
        scenario = null
        Cleanup.waitUntilServiceIsGone(context)
        waitFor("the players of the run are gone", RELEASE_MS) { players() == 0 }
        waitFor("no wake lock of the app is held after the end", RELEASE_MS) { appWakeLocks().isEmpty() }
        val after = sample()
        note("after monitoring: $after")
        fdChange("everything (from before the first alarm to after monitoring ended)", beforeAlarm, fdKinds("after monitoring ended"))
        return buildList {
            if (after.fds > before.fds + FDS_AFTER_END) {
                add("open files after the end: ${after.fds}, after the warm-up: ${before.fds} (bound +$FDS_AFTER_END; by kind in soak-fds.txt)")
            }
            if (after.threads > before.threads + THREADS_AFTER_END) {
                add("threads after the end: ${after.threads}, after the warm-up: ${before.threads} (bound +$THREADS_AFTER_END)")
            }
        }
    }

    /** To the home screen, at the start and after every alarm; the screen off too, unless the small window is the subject. */
    private fun toBackground() {
        shell("input keyevent KEYCODE_HOME")
        SystemClock.sleep(SETTLE_MS)
        if (smallWindow) {
            waitFor("the picture is in the small window", UI_MS) { inSmallWindow() }
            return
        }
        shell("input keyevent KEYCODE_SLEEP")
        waitFor("the screen is off and no screen of the app is visible", UI_MS) { !screenOn() && visibleActivities().isEmpty() }
    }

    /** What is measured is what the run is for: the screen off (scenario 14), or the small window. */
    private fun assertBackground() {
        val visible = visibleActivities()
        if (smallWindow) {
            if (!screenOn() || !inSmallWindow()) {
                throw AssertionError("the picture is not in the small window: screen on ${screenOn()}, visible: $visible\n${history()}")
            }
        } else if (screenOn() || visible.isNotEmpty()) {
            throw AssertionError("not in the background with the screen off: screen on ${screenOn()}, visible: $visible\n${history()}")
        }
    }

    private fun inSmallWindow(): Boolean = visibleActivities().any { it is MainActivity && it.isInPictureInPictureMode }

    private fun screenOn(): Boolean = context.getSystemService(PowerManager::class.java).isInteractive

    /** The app's activities not stopped; one in the small window (picture-in-picture) is PAUSED. */
    private fun visibleActivities(): List<Activity> {
        val found = mutableListOf<Activity>()
        instrumentation.runOnMainSync {
            val monitor = ActivityLifecycleMonitorRegistry.getInstance()
            listOf(Stage.STARTED, Stage.RESUMED, Stage.PAUSED).forEach { found += monitor.getActivitiesInStage(it) }
        }
        return found
    }

    /** Between the outages: monitoring must stay connected, nothing else. */
    private fun steady() {
        poll()
        if (MonitorMode.state != WatchdogState.CONNECTED) {
            throw AssertionError("not connected outside an outage of the script: ${MonitorMode.state}\n${history()}")
        }
        SystemClock.sleep(POLL_MS)
    }

    private fun play(outage: Outage, round: Int) {
        note("round $round: ${outage.name}")
        val alarmsBefore = alarmLines()
        val interruptionsBefore = interruptionLines()
        val fromTheDark = !screenOn()
        val begunAt = SystemClock.elapsedRealtime()
        outage.begin(relay)
        if (!outage.isOutage) {
            // A short hold ends after its time, and only then is watched for an outage: the trial
            // run 51208569991 held it for all the watching and so made it a real outage.
            SystemClock.sleep(outage.lastsMs)
            outage.end(relay)
        }
        val sawOutage = waitFor("the outage is seen (${outage.name})", outage.seenWithinMs, mustHappen = outage.isOutage) {
            MonitorMode.state == WatchdogState.INTERRUPTED || MonitorMode.state == WatchdogState.ALARM
        }
        if (!outage.isOutage && sawOutage) {
            throw AssertionError("${outage.name}: a hold far below the detection time is no outage, but the app saw one\n${history()}")
        }
        if (outage.alarm) {
            waitFor("the alarm (${outage.name})", GRACE_MS + DETECTION_MS + SLOW_MARGIN_MS) { MonitorMode.state == WatchdogState.ALARM }
            waitFor("the alarm sounds (${outage.name})", UI_MS) { MonitorMode.alarmSounding }
            // With the screen on, Android shows the alarm as a notification over what is open instead.
            if (fromTheDark) {
                waitFor("the alarm wakes the phone and opens the alarm screen (${outage.name})", UI_MS) {
                    screenOn() && visibleActivities().any { it is AlarmActivity }
                }
            }
        }
        if (outage.isOutage) {
            val remaining = outage.lastsMs - (SystemClock.elapsedRealtime() - begunAt)
            if (remaining > 0) watchUntil(begunAt + outage.lastsMs, outage)
            outage.end(relay)
        }
        waitFor("back to connected after ${outage.name}", RECONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        if (outage.alarm) {
            // F25, default: the alarm sound stops when the connection is back.
            waitFor("the alarm sound ends with the return (${outage.name})", UI_MS) { !MonitorMode.alarmSounding }
        } else {
            assertTrue("${outage.name}: no alarm\n${history()}", alarmLines() == alarmsBefore)
        }
        if (!outage.isOutage) {
            assertTrue("${outage.name}: no outage in the log\n${history()}", interruptionLines() == interruptionsBefore)
        }
        // The sound is back for real, not only the state.
        val meter = checkNotNull(MonitorMode.levelMeter) { "the service publishes its level meter" }
        val buffers = meter.totalBuffers
        waitFor("sound arrives again after ${outage.name}", SOUND_BACK_MS) { meter.totalBuffers > buffers + SOUND_BUFFERS }
        note("round $round: ${outage.name} over after ${(SystemClock.elapsedRealtime() - begunAt) / 1000} s")
    }

    /** During an outage that should not yet be over: no state may go back to OFF. */
    private fun watchUntil(until: Long, outage: Outage) {
        while (SystemClock.elapsedRealtime() < until) {
            poll()
            if (MonitorMode.state == WatchdogState.OFF) throw AssertionError("monitoring ended during ${outage.name}\n${history()}")
            SystemClock.sleep(POLL_MS)
        }
    }

    private fun poll() {
        val state = MonitorMode.state
        if (state != lastSeen) {
            transitions += SystemClock.elapsedRealtime() - startedAt to state
            lastSeen = state
        }
    }

    private fun history(): String =
        "states seen (ms since start): " + transitions.takeLast(HISTORY).joinToString { (at, state) -> "$at $state" } +
            "\n" + DiagnosticLog.text().lines().takeLast(LOG_LINES).joinToString("\n")

    private fun alarmLines(): Int = DiagnosticLog.text().lines().count { "-> ALARM" in it }

    private fun interruptionLines(): Int = DiagnosticLog.text().lines().count { "-> INTERRUPTED" in it }

    /** Waits for [condition]; returns whether it came. Throws when it must and did not. */
    private fun waitFor(what: String, timeoutMs: Long, mustHappen: Boolean = true, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            poll()
            if (condition()) return true
            SystemClock.sleep(POLL_MS)
        }
        if (mustHappen) throw AssertionError("Timed out after $timeoutMs ms waiting until $what. State ${MonitorMode.state}\n${history()}")
        return false
    }

    private data class Sample(
        val minute: Long,
        val state: WatchdogState,
        val pssKb: Long,
        val heapKb: Long,
        val threads: Int,
        val players: Int,
        val fds: Int,
        /** Without the graphics files (goldfish, dmabuf, ashmem, sync_file), which swing with what the screen shows. */
        val fdsWithoutGraphics: Int,
        val appWakeLocks: List<String>,
    )

    private fun sample(): Sample {
        // A full collection first, so that the heap says what is still reachable.
        Runtime.getRuntime().gc()
        SystemClock.sleep(GC_SETTLE_MS)
        val runtime = Runtime.getRuntime()
        val files = File("/proc/self/fd").list().orEmpty()
        val sample = Sample(
            minute = (SystemClock.elapsedRealtime() - startedAt) / MINUTE_MS,
            state = MonitorMode.state,
            pssKb = Debug.getPss(),
            heapKb = (runtime.totalMemory() - runtime.freeMemory()) / KB,
            threads = Thread.getAllStackTraces().size,
            players = players(),
            fds = files.size,
            fdsWithoutGraphics = files.count { fd -> GRAPHICS.none { it in fdTarget(fd) } },
            appWakeLocks = appWakeLocks(),
        )
        samples.appendText(
            with(sample) { "$minute,$state,$pssKb,$heapKb,$threads,$players,$fds,$fdsWithoutGraphics,${appWakeLocks.joinToString(" | ").replace(',', ';')}\n" },
        )
        Log.i(TAG, sample.toString())
        return sample
    }

    /** Each ExoPlayer has one playback thread of this name; a player not released keeps it. */
    private fun players(): Int = Thread.getAllStackTraces().keys.count { it.name == PLAYER_THREAD && it.isAlive }

    /** The wake locks `dumpsys power` lists for this app, the monitor's own and Media3's. */
    private fun appWakeLocks(): List<String> {
        val uid = context.applicationInfo.uid
        val section = shell("dumpsys power").lines()
            .dropWhile { !it.trim().startsWith("Wake Locks:") }
            .drop(1)
            .takeWhile { it.startsWith("  ") }
        return section.filter { "uid=$uid" in it || "ws=WorkSource{$uid" in it || context.packageName in it }.map(String::trim)
    }

    /** N6: while monitoring, the monitor's own partial wake lock is held. */
    private fun assertHeldWakeLock(sample: Sample) {
        if (sample.appWakeLocks.none { MONITOR_WAKE_LOCK in it }) {
            throw AssertionError("monitoring runs without its wake lock $MONITOR_WAKE_LOCK: ${sample.appWakeLocks}\n${history()}")
        }
    }

    private fun brokenBounds(baseline: Sample, end: Sample, cycles: List<List<SoakFiles.Count>>): List<String> {
        note("bounds against the sample of minute ${baseline.minute}: $baseline; open files ${SoakFiles.describe(cycles)}")
        return buildList {
            if (end.heapKb - baseline.heapKb > HEAP_GROWTH_KB) add("Java heap grew by ${end.heapKb - baseline.heapKb} KB (bound $HEAP_GROWTH_KB)")
            if (end.pssKb - baseline.pssKb > PSS_GROWTH_KB) add("PSS grew by ${end.pssKb - baseline.pssKb} KB (bound $PSS_GROWTH_KB)")
            if (end.threads - baseline.threads > THREAD_GROWTH) add("threads grew by ${end.threads - baseline.threads} (bound $THREAD_GROWTH)")
            addAll(SoakFiles.problems(cycles, if (smallWindow) SoakFiles.SMALL_WINDOW else SoakFiles.SCREEN_OFF))
            // The counter-proof's short soak: one sample against another would judge the swing, not
            // a leak. The check after the end still holds.
            if (cycles.size < 2) note("open files not judged during monitoring: ${cycles.size} full cycle(s) of the script")
            if (end.players > MAX_PLAYERS) add("${end.players} players at the end (at most $MAX_PLAYERS)")
            if (end.appWakeLocks.size > baseline.appWakeLocks.size) add("wake locks grew: ${baseline.appWakeLocks} -> ${end.appWakeLocks}")
        }
    }

    /**
     * The open files of the process by kind, written to [file] (soak-fds.txt):
     * sockets, pipes, the kinds of anon_inode (eventfd, sync_file, dmabuf, ...), memfd by name, device nodes by path, other
     * files by their first two path parts. The test runs in the app's process, so these are the
     * app's files (plus the test runner's, which do not change during the soak).
     */
    private fun fdKinds(label: String, file: File = fdFile): Map<String, Int> {
        val kinds = (File("/proc/self/fd").list() ?: emptyArray())
            .mapNotNull { fdTarget(it).ifEmpty { null } }
            .groupingBy { fdKind(it) }
            .eachCount()
            .toSortedMap()
        file.appendText(
            "open files, $label: ${kinds.values.sum()}\n" + kinds.entries.joinToString("") { "  ${it.value}\t${it.key}\n" } + "\n",
        )
        return kinds
    }

    /** The kinds whose count changed between two lists of [fdKinds], to the file and the events. */
    private fun fdChange(what: String, from: Map<String, Int>, to: Map<String, Int>) {
        val changes = (from.keys + to.keys).sorted()
            .map { it to (to[it] ?: 0) - (from[it] ?: 0) }
            .filter { it.second != 0 }
        val text = "open files changed by ${to.values.sum() - from.values.sum()} over $what: " +
            changes.joinToString { (kind, change) -> "${if (change > 0) "+" else ""}$change $kind" }
        fdFile.appendText("$text\n\n")
        note(text)
    }

    /** What an open file is; empty if it closed in the meantime. */
    private fun fdTarget(fd: String): String = runCatching { Os.readlink("/proc/self/fd/$fd") }.getOrDefault("")

    private fun fdKind(target: String): String = when {
        target.startsWith("socket:") -> "socket"
        target.startsWith("pipe:") -> "pipe"
        target.startsWith("anon_inode:") -> "anon_inode:" + target.removePrefix("anon_inode:").trim('[', ']').substringBefore(':')
        "dmabuf" in target -> "dmabuf"
        target.startsWith("/memfd:") -> "memfd:" + target.removePrefix("/memfd:").substringBefore(" (deleted)").replace(Regex("\\d+"), "#")
        target.startsWith("/dev/") -> target.replace(Regex("\\d+$"), "#")
        target.startsWith("/") -> target.split('/').take(3).joinToString("/")
        else -> target
    }

    private fun note(text: String) {
        val line = "${(SystemClock.elapsedRealtime() - startedAt) / 1000} s: $text"
        events.appendText(line + "\n")
        Log.i(TAG, line)
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use {
            it.readBytes().decodeToString()
        }

    /** One outage of the script. */
    private class Outage(
        val name: String,
        /** Whether the app must see an outage; false for a hold far below the detection time. */
        val isOutage: Boolean,
        /** Whether the alarm must come. */
        val alarm: Boolean,
        val lastsMs: Long,
        val begin: (TcpRelay) -> Unit,
        val end: (TcpRelay) -> Unit,
    ) {
        /** Seen within the detection time, with the margin of slow runners; for a short hold, watched that long. */
        val seenWithinMs: Long get() = if (isOutage) DETECTION_MS + SLOW_MARGIN_MS else lastsMs + DETECTION_MS + SETTLE_MS
    }

    private companion object {
        const val TAG = "SoakE2eTest"
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val RTSP_PORT = 554
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        const val DEFAULT_MINUTES = 120L

        /** T3: the shortest detection time, so that an outage is seen in seconds; the grace period of the defaults. */
        val SOAK_SETTINGS = AppSettings(detectionTimeSeconds = 3, gracePeriodSeconds = 30, maxReconnectDelaySeconds = 5)
        const val DETECTION_MS = 3_000L
        const val GRACE_MS = 30_000L
        const val SLOW_MARGIN_MS = 15_000L
        const val RECONNECT_MS = 60_000L
        const val CONNECT_MS = 30_000L
        const val UI_MS = 5_000L
        const val SOUND_BACK_MS = 10_000L
        const val SOUND_BUFFERS = 10
        const val SETTLE_MS = 2_000L
        const val BACKGROUND_SETTLE_MS = 30_000L
        const val POLL_MS = 200L
        const val MINUTE_MS = 60_000L
        const val DEFAULT_EVENT_MINUTES = 5L
        const val WARM_UP_SESSION_MS = 20_000L
        const val LONG_OUTAGE_MS = 50_000L
        const val SHORT_OUTAGE_MS = 5_000L

        /** A hold of the stream far below the detection time (3 s) is no outage. */
        const val HOLD_MS = 700L

        /** The longest outage with its return, so that none begins too close to the end. */
        const val LONGEST_EVENT_MS = LONG_OUTAGE_MS + RECONNECT_MS + SOUND_BACK_MS
        const val WARM_UP_MS = 10 * MINUTE_MS
        const val GC_SETTLE_MS = 500L
        const val RELEASE_MS = 20_000L
        const val KB = 1024L
        const val HISTORY = 30
        const val LOG_LINES = 60
        const val PLAYER_THREAD = "ExoPlayer:Playback"
        const val MONITOR_WAKE_LOCK = "napreceiver:monitor"

        /** The files that come and go with what the screen shows: the emulator's graphics and shared pictures. */
        val GRAPHICS = listOf("goldfish", "dmabuf", "ashmem", "sync_file")

        // Bounds, those of the open files in [SoakFiles]; how they were chosen is in e2e/big-run/README.md, "Soak bounds".
        const val HEAP_GROWTH_KB = 16L * 1024
        const val PSS_GROWTH_KB = 64L * 1024
        const val THREAD_GROWTH = 10
        const val MAX_PLAYERS = 2

        /** Three soaks ended with 141 after 140 before (52958083632, 52958102523, 52958121510). */
        const val FDS_AFTER_END = 5
        const val THREADS_AFTER_END = 10

        val OUTAGES = listOf(
            Outage("a hold of 0.7 s", isOutage = false, alarm = false, lastsMs = HOLD_MS, begin = { it.holdingMedia = true }, end = { it.holdingMedia = false }),
            Outage("the camera away for 5 s", isOutage = true, alarm = false, lastsMs = SHORT_OUTAGE_MS, begin = { it.cut() }, end = { it.pass() }),
            Outage("the camera away for 50 s", isOutage = true, alarm = true, lastsMs = LONG_OUTAGE_MS, begin = { it.cut() }, end = { it.pass() }),
            Outage("no sound for 5 s", isOutage = true, alarm = false, lastsMs = SHORT_OUTAGE_MS, begin = { it.media = false }, end = { it.media = true }),
            Outage("a hang for 50 s", isOutage = true, alarm = true, lastsMs = LONG_OUTAGE_MS, begin = { it.hang() }, end = { it.pass() }),
            Outage("no sound for 50 s", isOutage = true, alarm = true, lastsMs = LONG_OUTAGE_MS, begin = { it.media = false }, end = { it.media = true }),
        )

        /** The warm-up's alarm, so that what the first alarm of a process opens exists before the soak. */
        val WARM_UP_ALARM = OUTAGES.first { it.alarm && it.name == "the camera away for 50 s" }
    }
}
