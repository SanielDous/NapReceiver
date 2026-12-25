package io.github.sanieldous.napreceiver

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Block 4 of the big run (issue #264), "network faults", and scenario 11 of spec 13.3: faults of
 * the network on the camera→phone leg, while monitoring runs with the shortest detection time (T3),
 * judged by the rules of the watchdog. One test per fault ([Case]):
 *
 * - **A poor link** ([Kind.QUALITY], [LinkFaultRelay]): packet loss of 1, 5 and 20 % as TCP shows
 *   it (stalls for retransmissions) and as RTP shows it (packets gone), a delay of 0.3 and 1.5 s, a
 *   jitter of up to 0.5 s, reordered RTP, and a cap on the bandwidth at 80 and 50 % of what the
 *   camera sends, each for a while and then lifted.
 * - **A link that stalls and comes back** ([Kind.STALL]): 0.5, 2, 5 and 30 s, nothing passing in
 *   either direction, and from 5 s on no answer to a connect either; then what was held passes. The
 *   short holds of the media alone, six in a row in several sessions, are `ShortHoldE2eTest` and
 *   `ShortHoldAllSessionsE2eTest` (issue #290); this class does not repeat them.
 * - **The camera's TCP reset** ([Kind.RESET]), **a half-open connection** ([Kind.HALF_OPEN]: the
 *   connection dies without FIN or RST, the camera answers new ones), **the Wi-Fi off for two
 *   seconds** ([Kind.WIFI_BLIP]) and **airplane mode** ([Kind.AIRPLANE]). The Wi-Fi off for good is
 *   `WifiLossE2eTest` (scenario 9). A new address of the phone cannot be played: the emulator's
 *   DHCP gives the same address again, and changing it needs root.
 *
 * Every test watches the sound and the state with [FaultWatch]: no outage before the sound or the
 * data was missing for the detection time (F19, issue #301), none missed, the alarm no sooner than
 * the grace period and not later than it allows (F22). Besides, per case:
 * - an outage, and an alarm, where the fault is longer than the detection time, and the grace
 *   period ([Expect.REQUIRED]); none where it is shorter ([Expect.NONE]);
 * - N8: where the fault caused no outage, the app adds less than [N8_MS] to the longest gap in the
 *   sound the link left ([LinkFaultRelay.longestAudioGapMs] against [FaultWatch.longestGapMs]);
 * - the sound back: within [SOUND_BACK_MS] after a stall shorter than the detection time, within
 *   [RETURN_MS] once the link is back after an outage, with the test tone;
 * - F16: every wait before an attempt is 1, 2, 4 s and then the longest of the settings, and there
 *   are no more attempts than one a second.
 * - N3: where the link stops, the sound runs on for at most [MAX_BUFFERED_MS] (#309); the lag
 *   under and after a poor link is written to the log.
 *
 * Without arguments a sample of [SAMPLE] runs, in every pull request (shard 4), in about 65 s (41 s
 * measured before `stall-5s` joined it, about 25 s estimated for that case).
 * With the instrumentation argument `networkFaults=all` every case runs (block 4 of the big run),
 * with a comma-separated list of [Case.id]s those.
 */
@RunWith(Parameterized::class)
class NetworkFaultsE2eTest(private val case: Case) {

    enum class Kind { QUALITY, STALL, RESET, HALF_OPEN, WIFI_BLIP, AIRPLANE }

    enum class Expect { NONE, REQUIRED, ANY }

    class Case(
        val id: String,
        val kind: Kind,
        val faultMs: Long,
        val graceSeconds: Int = SHORT_GRACE_S,
        val quality: LinkFaultRelay.Quality = LinkFaultRelay.Quality(),
        /** For a cap: the share of what the camera sends that the link carries. */
        val capShare: Double = 0.0,
        val outage: Expect = Expect.NONE,
        val alarm: Expect = Expect.NONE,
    ) {
        override fun toString(): String = id
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private var relay: LinkFaultRelay? = null
    private var scenario: ActivityScenario<MainActivity>? = null
    private var controller: MediaController? = null
    private val measured = mutableListOf<String>()

    @Before
    fun setUp() {
        if (case.kind == Kind.WIFI_BLIP || case.kind == Kind.AIRPLANE) networkBack()
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        }
        Cleanup.clearStores(context)
        SettingsStore(context).save(
            AppSettings(detectionTimeSeconds = DETECTION_S, gracePeriodSeconds = case.graceSeconds, maxReconnectDelaySeconds = MAX_WAIT_S),
        )
        SetupMarker(context).finished = true
        val camera = Uri.parse(cameraUrl)
        relay = LinkFaultRelay(checkNotNull(camera.host), camera.port.takeIf { it > 0 } ?: RTSP_PORT)
        // The app must be on screen, otherwise Android does not let it start the service.
        scenario = ActivityScenario.launch(MainActivity::class.java)
        MonitorMode.notice = ""
        DiagnosticLog.clear()
    }

    @After
    fun tearDown() {
        try {
            Log.i(TAG, "${case.id}: measured: ${measured.joinToString("; ")}")
            DiagnosticLog.text().lines().forEach { Log.i(TAG, "log: $it") }
            controller?.let { held -> instrumentation.runOnMainSync { held.release() } }
            try {
                if (case.kind == Kind.WIFI_BLIP || case.kind == Kind.AIRPLANE) networkBack()
            } finally {
                Cleanup.stopMonitoring(context)
            }
        } finally {
            try {
                relay?.close()
            } finally {
                scenario?.close()
                Cleanup.clearStores(context)
                MonitorMode.notice = ""
            }
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    @Test
    fun theWatchdogJudgesTheFaultRight() {
        when (case.kind) {
            Kind.QUALITY -> poorLink()
            Kind.STALL -> stall()
            Kind.RESET -> reset()
            Kind.HALF_OPEN -> halfOpen()
            Kind.WIFI_BLIP -> wifiBlip()
            Kind.AIRPLANE -> airplane()
        }
    }

    /** A poor link for [Case.faultMs], then a good one again. */
    private fun poorLink() {
        startConnected(relay().route(cameraUrl))
        watch(sessionEndsAllowed = false) { watch ->
            var quality = case.quality
            if (case.capShare > 0) {
                val rate = relay().measureBytesPerSecond(RATE_MS)
                quality = quality.copy(bytesPerSecond = (rate * case.capShare).toLong())
                measured += "camera sends $rate B/s, cap ${quality.bytesPerSecond} B/s"
            }
            val begin = SystemClock.elapsedRealtime()
            relay().quality = quality
            SystemClock.sleep(case.faultMs)
            measured += "lag of the player under the fault ${lagMs()} ms, longest wait in the relay ${relay().longestDelayMs(begin, SystemClock.elapsedRealtime())} ms"
            relay().quality = LinkFaultRelay.Quality()
            val end = SystemClock.elapsedRealtime()
            val back = backWithTone(end, RETURN_MS)
            SystemClock.sleep(OBSERVE_MS)
            measured += "lag of the player ${OBSERVE_MS} ms after the fault ${lagMs()} ms"
            measured += "dropped ${relay().droppedPackets.get()}, retransmitted ${relay().retransmissions.get()}, " +
                "reordered ${relay().reorderedPackets.get()}"
            judge(watch, begin, end, back)
        }
    }

    /** The link stalls for [Case.faultMs] and comes back with what it held. */
    private fun stall() {
        startConnected(relay().route(cameraUrl))
        watch(sessionEndsAllowed = false) { watch ->
            val begin = SystemClock.elapsedRealtime()
            // A stall that may cause an attempt also swallows its connect, as a dead link does.
            assertTrue("the kernel drops connects to a full queue", relay().freeze(blockConnects = case.faultMs >= DETECTION_MS))
            SystemClock.sleep(maxOf(0, begin + case.faultMs - SystemClock.elapsedRealtime()))
            relay().thaw()
            val end = SystemClock.elapsedRealtime()
            val back = if (case.outage == Expect.NONE) {
                // Shorter than the detection time: the sound plays on from where it stopped.
                val soundAt = watch.soundAfter(end, SOUND_BACK_MS)
                if (soundAt >= 0) soundAt - end else -1
            } else {
                backWithTone(end, RETURN_MS)
            }
            SystemClock.sleep(OBSERVE_MS)
            judge(watch, begin, end, back, soundBackMs = if (case.outage == Expect.NONE) SOUND_BACK_MS else RETURN_MS)
        }
    }

    /** The camera ends the connection with a TCP reset; it serves the next one at once. */
    private fun reset() {
        startConnected(relay().route(cameraUrl))
        watch(sessionEndsAllowed = true) { watch ->
            val opened = relay().openedConnections.get()
            val begin = SystemClock.elapsedRealtime()
            relay().reset()
            waitUntil("the reset is seen", DETECTION_TOLERANCE_MS) { MonitorMode.state != WatchdogState.CONNECTED }
            waitUntil("the next attempt connects", FIRST_WAIT_MS + DETECTION_TOLERANCE_MS) { relay().openedConnections.get() > opened }
            val attemptAfterMs = relay().openedAtMs[opened] - begin
            measured += "next connection $attemptAfterMs ms after the reset"
            val back = backWithTone(begin, RESET_RETURN_MS)
            SystemClock.sleep(OBSERVE_MS)
            val problems = mutableListOf<String>()
            // F16: the first attempt waits its second, not longer; F19: the end is seen at once.
            if (attemptAfterMs < FIRST_WAIT_MS - CLOCK_TOLERANCE_MS) problems += "F16: the first attempt came $attemptAfterMs ms after the reset, before its wait of 1 s"
            if ("reconnect attempt 1 in 1 s" !in DiagnosticLog.text()) problems += "F16: no first attempt after 1 s in the log"
            judge(watch, begin, begin, back, soundBackMs = RESET_RETURN_MS, outageWithinMs = DETECTION_TOLERANCE_MS, more = problems)
        }
    }

    /** The connection dies without a word; the camera answers the next one. */
    private fun halfOpen() {
        startConnected(relay().route(cameraUrl))
        watch(sessionEndsAllowed = false) { watch ->
            val opened = relay().openedConnections.get()
            val begin = SystemClock.elapsedRealtime()
            relay().halfOpen()
            waitUntil("the next attempt connects", RETURN_MS) { relay().openedConnections.get() > opened }
            val attemptAt = relay().openedAtMs[opened]
            measured += "next connection ${attemptAt - begin} ms after the connection died"
            val back = backWithTone(attemptAt, RETURN_MS)
            SystemClock.sleep(OBSERVE_MS)
            // F16, issue #116, issue #301: a session whose data stopped gets its attempt 5 s after
            // its last packet (no longer after the sound the player still held), after the first
            // wait of 1 s; it does not hang on the dead connection.
            val latest = ATTEMPT_LIMIT_MS + FIRST_WAIT_MS + DETECTION_TOLERANCE_MS
            val late = if (attemptAt - begin > latest) listOf("F16: the next connection came ${attemptAt - begin} ms after the connection died, later than $latest ms") else emptyList()
            judge(watch, begin, begin, back, soundBackMs = RETURN_MS, more = late)
        }
    }

    /** The Wi-Fi goes off for [Case.faultMs] and comes back. */
    private fun wifiBlip() {
        startConnected(cameraUrl)
        watch(sessionEndsAllowed = true, throughRelay = false) { watch ->
            val begin = SystemClock.elapsedRealtime()
            try {
                Phone.shell("cmd wifi set-wifi-enabled disabled")
                waitUntil("the Wi-Fi is off", WIFI_MS) { !hasTransport(NetworkCapabilities.TRANSPORT_WIFI) }
                SystemClock.sleep(maxOf(0, begin + case.faultMs - SystemClock.elapsedRealtime()))
            } finally {
                networkBack()
            }
            val end = SystemClock.elapsedRealtime()
            measured += "Wi-Fi back ${end - begin} ms after it went off"
            val back = backWithTone(end, AT_ONCE_MS)
            SystemClock.sleep(OBSERVE_MS)
            val problems = mutableListOf<String>()
            // F17: with the Wi-Fi back, the app tries at once.
            if ("network available, reconnecting at once" !in DiagnosticLog.text()) problems += "F17: no attempt at once when the Wi-Fi came back"
            judge(watch, begin, end, back, soundBackMs = AT_ONCE_MS, more = problems)
        }
    }

    /** Airplane mode, longer than detection time and grace period; then off again. */
    private fun airplane() {
        startConnected(cameraUrl)
        watch(sessionEndsAllowed = true, throughRelay = false) { watch ->
            val begin = SystemClock.elapsedRealtime()
            val problems = mutableListOf<String>()
            try {
                // A Wi-Fi turned on during airplane mode in an earlier run would stay on now.
                forgetWifiInAirplaneMode()
                Phone.shell("cmd connectivity airplane-mode enable")
                waitUntil("the alarm", DETECTION_MS + case.graceSeconds * 1_000L + DETECTION_TOLERANCE_MS + ALARM_TOLERANCE_MS + UI_MS) {
                    MonitorMode.state == WatchdogState.ALARM
                }
                // F21: the cause names the missing network; F23: the alarm sounds on the alarm stream.
                if (MonitorMode.causeText != context.getString(R.string.cause_network_lost)) {
                    problems += "F21: the cause is \"${MonitorMode.causeText}\", not the lost network"
                }
                waitUntil("the alarm sounds on the alarm stream", UI_MS) { Phone.alarmAudibleProblem().isEmpty() }
                SystemClock.sleep(maxOf(0, begin + case.faultMs - SystemClock.elapsedRealtime()))
            } finally {
                networkBack()
            }
            val end = SystemClock.elapsedRealtime()
            measured += "Wi-Fi back ${end - begin} ms after airplane mode went on"
            val back = backWithTone(end, AT_ONCE_MS)
            waitUntil("the alarm tone stops", UI_MS) { !Phone.anyAlarmPlayer() }
            SystemClock.sleep(OBSERVE_MS)
            if ("network available, reconnecting at once" !in DiagnosticLog.text()) problems += "F17: no attempt at once when the Wi-Fi came back"
            judge(watch, begin, end, back, soundBackMs = AT_ONCE_MS, more = problems)
        }
    }

    /**
     * The verdict of a case: what [FaultWatch] found, the outage and the alarm as [Case] expects
     * them, the sound back after [soundBackMs] at most ([backMs], -1 for never), N8 and F16.
     * [outageWithinMs]: how soon after [begin] the outage must be seen where it is required.
     */
    private fun judge(
        watch: FaultWatch,
        begin: Long,
        end: Long,
        backMs: Long,
        soundBackMs: Long = RETURN_MS,
        outageWithinMs: Long = DETECTION_MS + DETECTION_TOLERANCE_MS,
        more: List<String> = emptyList(),
    ) {
        val problems = watch.problems().toMutableList()
        val outage = watch.firstOutageSince(begin)
        val alarm = watch.firstAlarmSince(begin)
        val graceMs = case.graceSeconds * 1_000L
        outage?.let { measured += "outage ${it.atMs - begin} ms after the fault began (${it.to}, sound missing ${it.silentForMs} ms)" }
        alarm?.let { measured += "alarm ${it.atMs - begin} ms after the fault began" }
        measured += if (backMs >= 0) "sound back $backMs ms after the link" else "sound not back"
        // F19, decision of 23.12.2026 (issue #301): the outage "no data" counts from the last packet,
        // that is from the fault, where the link stops (a stall, a half-open connection), not from
        // the last sound heard: the player still plays what it holds (0.5 to 1.5 s on the emulator,
        // more after a shortage), and that is no sign of life. So the outage comes the detection
        // time after the fault, at most a tick to see the data and a tick to decide later (the
        // tolerance), and no sooner (FaultWatch: no outage before the data or the sound was missing
        // for the detection time). A connection that ends (reset, network gone) is an outage at once
        // (F19, end of the session; F21). How long the sound ran on is logged and bounded (N3).
        outage?.let { measured += "sound ran out ${maxOf(0, it.atMs - it.silentForMs - begin)} ms after the fault began" }
        // N3 (#309): where the link stops, what the player still plays is what it was behind, at
        // most [MAX_BUFFERED_MS]; the app catches up from 1.5 s held. Sound still playing when the
        // outage is seen counts as running out then (the outage comes the detection time after the
        // fault, so that is past the bound anyway).
        if (outage != null && (case.kind == Kind.STALL || case.kind == Kind.HALF_OPEN)) {
            val ranOutMs = outage.atMs - outage.silentForMs - begin
            if (ranOutMs > MAX_BUFFERED_MS) problems += "N3: the sound ran on for $ranOutMs ms after the link stopped, more than $MAX_BUFFERED_MS ms"
        }
        when (case.outage) {
            Expect.NONE -> if (outage != null) problems += "F19: an outage (${outage.to}) ${outage.atMs - begin} ms into a fault the watchdog must ride out"
            Expect.REQUIRED -> when {
                outage == null -> problems += "F19: no outage after the fault"
                outage.atMs - begin > outageWithinMs ->
                    problems += "F19: no outage within $outageWithinMs ms of the fault, only after ${outage.atMs - begin} ms"
            }
            Expect.ANY -> Unit
        }
        when (case.alarm) {
            Expect.NONE -> if (alarm != null) problems += "F22: an alarm ${alarm.atMs - begin} ms into a fault shorter than the grace period of $graceMs ms"
            Expect.REQUIRED -> {
                // F22: the grace period after the outage; FaultWatch bounds the alarm after the
                // outage itself, the hold of a running recovery included (F22b).
                val latest = outageWithinMs + graceMs + ALARM_TOLERANCE_MS
                if (alarm == null || alarm.atMs - begin > latest) {
                    problems += "F22: no alarm within $latest ms of the fault" + (alarm?.let { ", only after ${it.atMs - begin} ms" } ?: "")
                }
            }
            Expect.ANY -> Unit
        }
        if (backMs !in 0..soundBackMs) problems += "the sound was not back with the tone within $soundBackMs ms after the link"
        // N8: the app adds no gap of a second or more to what the link left, where it rode the fault out.
        if ((outage == null && case.kind == Kind.QUALITY) || (case.kind == Kind.STALL && case.outage == Expect.NONE)) {
            val until = end + N8_MS
            val linkGap = relay().longestAudioGapMs(begin, until)
            val appGap = watch.longestGapMs(begin, until)
            measured += "longest gap in the sound: $appGap ms in the app, $linkGap ms on the link"
            if (appGap >= linkGap + N8_MS) problems += "N8: the app's longest gap in the sound was $appGap ms, the link's $linkGap ms"
        }
        problems += attemptProblems(begin)
        problems += more
        measured += watch.summary()
        assertTrue(
            "${case.id}: ${problems.joinToString("; ")}\nmeasured: ${measured.joinToString("; ")}\n" +
                DiagnosticLog.text().lines().takeLast(LOG_LINES).joinToString("\n"),
            problems.isEmpty(),
        )
    }

    /** F16: the waits before the attempts, and their number. */
    private fun attemptProblems(begin: Long): List<String> {
        val attempts = ATTEMPT.findAll(DiagnosticLog.text()).map { it.groupValues[1].toInt() to it.groupValues[2].toInt() }.toList()
        measured += "attempts ${attempts.joinToString { "${it.first} in ${it.second} s" }}"
        val problems = attempts.filter { (n, s) -> s != minOf(1 shl minOf(n - 1, MAX_DOUBLINGS), MAX_WAIT_S) }
            .map { (n, s) -> "F16: attempt $n waits $s s, not ${minOf(1 shl minOf(n - 1, MAX_DOUBLINGS), MAX_WAIT_S)} s" }
        val seconds = (SystemClock.elapsedRealtime() - begin) / 1_000 + 1
        return if (attempts.size > seconds) problems + "F16: ${attempts.size} attempts in $seconds s" else problems
    }

    /**
     * Watches the case. [throughRelay]: the camera is reached through the relay, so the watch knows
     * when data last reached the app (issue #301); not so with the Wi-Fi off or airplane mode.
     */
    private fun <T> watch(sessionEndsAllowed: Boolean, throughRelay: Boolean = true, body: (FaultWatch) -> T): T {
        SystemClock.sleep(SETTLE_MS)
        val link = relay().takeIf { throughRelay }
        return FaultWatch(
            DETECTION_MS,
            case.graceSeconds * 1_000L,
            sessionEndsAllowed,
            dataSilentForMs = link?.let { it::dataSilentForMs },
            dataGapsOver = link?.let { it::dataGapsOver },
        ).use(body)
    }

    private fun startConnected(url: String) {
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, url, ""))
        waitUntil("state is CONNECTED", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        checkNotNull(MonitorMode.levelMeter) { "the service publishes its level meter" }.probeHz = TEST_TONE_HZ
        controller = onMain {
            MediaController.Builder(context, SessionToken(context, ComponentName(context, MonitorService::class.java))).buildAsync()
        }
    }

    /** Waits until connected with the test tone; how long after [since] that was, or -1. */
    private fun backWithTone(since: Long, timeoutMs: Long): Long {
        val deadline = since + timeoutMs + UI_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            val meter = MonitorMode.levelMeter
            if (MonitorMode.state == WatchdogState.CONNECTED && meter != null && meter.probeDbfs > TONE_HEARD_DBFS) {
                return SystemClock.elapsedRealtime() - since
            }
            SystemClock.sleep(POLL_MS)
        }
        return -1
    }

    /** N3: how far the player's buffer runs ahead of what it plays, the lag behind what arrived. */
    private fun lagMs(): Long {
        val held = controller ?: return -1
        val value = AtomicReference<Long>()
        instrumentation.runOnMainSync { value.set(held.totalBufferedDuration) }
        return value.get()
    }

    private fun relay(): LinkFaultRelay = checkNotNull(relay)

    /** Airplane mode off, the Wi-Fi on and validated, also after a failed test. */
    private fun networkBack() {
        Phone.shell("cmd connectivity airplane-mode disable")
        Phone.shell("cmd wifi set-wifi-enabled enabled")
        forgetWifiInAirplaneMode()
        waitUntil("the Wi-Fi is back", WIFI_BACK_MS) { hasTransport(NetworkCapabilities.TRANSPORT_WIFI) }
    }

    /**
     * From Android 13 on, the Wi-Fi turned on while airplane mode is on is remembered: the next
     * airplane mode leaves the Wi-Fi on, a choice of the user. [networkBack] can do that without
     * meaning to, since airplane mode goes off asynchronously and the Wi-Fi may still see it on
     * when it is told to turn on (big run 51600394062, API 36: "setWifiEnabled ... enable=true" at
     * 15:50:20.601, "Settings changed for uri: content://settings/secure/wifi_apm_state" 15 ms
     * later, and in the next run "Airplane mode toggled" without "Wifi disabled on APM", the alarm
     * never came). Android keeps the choice in this setting; 0 is the state of a new phone.
     */
    private fun forgetWifiInAirplaneMode() {
        Phone.shell("settings put secure wifi_apm_state 0")
    }

    @Suppress("DEPRECATION") // allNetworks: every network, not only the default one.
    private fun hasTransport(transport: Int): Boolean = connectivity.allNetworks.any { network ->
        connectivity.getNetworkCapabilities(network)?.let {
            it.hasTransport(transport) && it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        } == true
    }

    private fun <T> onMain(ask: () -> Future<T>): T {
        val future = AtomicReference<Future<T>>()
        instrumentation.runOnMainSync { future.set(ask()) }
        return future.get().get(CONTROLLER_S, TimeUnit.SECONDS)
    }

    /** T6: waits against the clock of the device. */
    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MS)
        }
        if (condition()) return
        throw AssertionError(
            "${case.id}: timed out after $timeoutMs ms waiting until $what. State ${MonitorMode.state}, " +
                "watchdog \"${MonitorMode.watchdogText}\"\nmeasured: ${measured.joinToString("; ")}\n" +
                DiagnosticLog.text().lines().takeLast(LOG_LINES).joinToString("\n"),
        )
    }

    companion object {
        private const val TAG = "NetworkFaultsE2eTest"
        private const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        private const val RTSP_PORT = 554
        private const val ANDROID_17 = 37
        private const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        private const val TEST_TONE_HZ = 1000.0
        private const val TONE_HEARD_DBFS = -30.0

        /** T3: the shortest detection time; the grace period per case; the shortest longest wait. */
        private const val DETECTION_S = 3
        const val DETECTION_MS = DETECTION_S * 1_000L
        const val SHORT_GRACE_S = 10
        private const val LONG_GRACE_S = 30
        private const val WIFI_GRACE_S = 60
        private const val MAX_WAIT_S = 5
        private const val MAX_DOUBLINGS = 30
        private const val FIRST_WAIT_MS = 1_000L

        /**
         * F22a, issue #116, issue #301: an attempt whose session played and went silent ends 5 s
         * after its last sign of life: its last packet once its data stopped for the detection
         * time, else its last sound.
         */
        private const val ATTEMPT_LIMIT_MS = 5_000L

        /**
         * N3: what the player still plays after the link stopped is at most 2 s behind reality, and
         * a second more for the tick of the meter. Measured on the emulator: 0.5 to 1.5 s (0.8 s in
         * `stall-5s` of run 51469078904).
         */
        private const val MAX_BUFFERED_MS = 3_000L
        private const val DETECTION_TOLERANCE_MS = FaultWatch.DETECTION_TOLERANCE_MS
        private const val ALARM_TOLERANCE_MS = FaultWatch.ALARM_TOLERANCE_MS


        private const val CLOCK_TOLERANCE_MS = 100L

        /**
         * N8: an interruption of a second or more is a defect where no stream starts or changes;
         * here, what the app adds to the gap the link itself left.
         */
        const val N8_MS = 1_000L

        /** After a stall shorter than the detection time the sound plays again within this (ShortHold: at most 161 ms measured). */
        const val SOUND_BACK_MS = 1_000L

        /**
         * After an outage, once the link is back: the longest wait (5 s), an attempt up to its first
         * sound (at most 5 s without an answer), the 3 s a return must stay healthy (F22b) and two
         * ticks of the watchdog.
         */
        const val RETURN_MS = MAX_WAIT_S * 1_000L + ATTEMPT_LIMIT_MS + 3_000L + 2_000L

        /** After a reset: the first wait (1 s), the attempt up to its sound, 3 s healthy, two ticks. */
        const val RESET_RETURN_MS = FIRST_WAIT_MS + ATTEMPT_LIMIT_MS + 3_000L + 2_000L

        /** F17, as `WifiLossE2eTest`: from the Wi-Fi validated to connected, for a slow runner. */
        const val AT_ONCE_MS = 20_000L

        private const val SETTLE_MS = 2_000L
        private const val OBSERVE_MS = 3_000L
        private const val RATE_MS = 3_000L
        private const val CONNECT_MS = 30_000L
        private const val WIFI_MS = 15_000L
        private const val WIFI_BACK_MS = 60_000L
        private const val UI_MS = 15_000L
        private const val POLL_MS = 100L
        private const val CONTROLLER_S = 10L
        private const val LOG_LINES = 60
        private val ATTEMPT = Regex("""reconnect attempt (\d+) in (\d+) s""")

        private fun loss(id: String, tcp: Double = 0.0, drop: Double = 0.0, outage: Expect = Expect.NONE) =
            Case(id, Kind.QUALITY, LOSS_MS, quality = LinkFaultRelay.Quality(tcpLossPercent = tcp, dropRtpPercent = drop), outage = outage, alarm = outage)

        private const val LOSS_MS = 20_000L
        private const val SAMPLE_LOSS_MS = 10_000L

        /** Every case, by id. */
        val ALL: List<Case> = listOf(
            // Losses below a few per cent are what TCP repairs quickly; the watchdog rides them out.
            loss("tcp-loss-1", tcp = 1.0),
            loss("tcp-loss-5", tcp = 5.0),
            // At 20 %, with every loss a timeout, the link cannot keep up: whatever the sound does is judged.
            loss("tcp-loss-20", tcp = 20.0, outage = Expect.ANY),
            loss("rtp-drop-1", drop = 1.0),
            Case("rtp-drop-5", Kind.QUALITY, SAMPLE_LOSS_MS, quality = LinkFaultRelay.Quality(dropRtpPercent = 5.0)),
            loss("rtp-drop-20", drop = 20.0),
            Case("delay-300ms", Kind.QUALITY, LOSS_MS, quality = LinkFaultRelay.Quality(delayMs = 300)),
            Case("delay-1500ms", Kind.QUALITY, LOSS_MS, quality = LinkFaultRelay.Quality(delayMs = 1_500)),
            Case("jitter-500ms", Kind.QUALITY, LOSS_MS, quality = LinkFaultRelay.Quality(jitterMs = 500)),
            Case("reorder-5", Kind.QUALITY, LOSS_MS, quality = LinkFaultRelay.Quality(reorderPercent = 5.0)),
            Case("cap-80", Kind.QUALITY, LOSS_MS, capShare = 0.8, outage = Expect.ANY, alarm = Expect.ANY),
            Case("cap-50", Kind.QUALITY, LOSS_MS, capShare = 0.5, outage = Expect.ANY, alarm = Expect.ANY),
            Case("stall-0.5s", Kind.STALL, 500),
            Case("stall-2s", Kind.STALL, 2_000),
            Case("stall-5s", Kind.STALL, 5_000, graceSeconds = LONG_GRACE_S, outage = Expect.REQUIRED),
            Case("stall-30s", Kind.STALL, 30_000, outage = Expect.REQUIRED, alarm = Expect.REQUIRED),
            Case("reset", Kind.RESET, 0, graceSeconds = LONG_GRACE_S, outage = Expect.REQUIRED),
            Case("half-open", Kind.HALF_OPEN, 0, graceSeconds = LONG_GRACE_S, outage = Expect.REQUIRED),
            Case("wifi-off-2s", Kind.WIFI_BLIP, 2_000, graceSeconds = WIFI_GRACE_S, outage = Expect.REQUIRED),
            Case("airplane-mode", Kind.AIRPLANE, 0, outage = Expect.REQUIRED, alarm = Expect.REQUIRED),
        )

        /**
         * The pull requests' sample: one of each family that costs little, 41 s in all (measured: 13,
         * 9.5 and 18 s), and since PR #302 `stall-5s`, the shortest stall that is an outage (about
         * 25 s): it is the case that shows when the outage is counted from (issue #301).
         */
        val SAMPLE = listOf("reset", "stall-2s", "stall-5s", "rtp-drop-5")

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun cases(): List<Array<Any>> = plan(InstrumentationRegistry.getArguments()).map { arrayOf<Any>(it) }

        /** The cases the argument `networkFaults` asks for; see the class. An unknown id fails the class at once. */
        fun plan(arguments: Bundle): List<Case> {
            val wanted = arguments.getString("networkFaults")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
            if (wanted == null || wanted.isEmpty()) return ALL.filter { it.id in SAMPLE }
            if (wanted == listOf("all")) return ALL
            return wanted.map { id -> ALL.firstOrNull { it.id == id } ?: throw IllegalArgumentException("networkFaults: unknown $id; known: ${ALL.map { it.id }}") }
        }
    }
}
