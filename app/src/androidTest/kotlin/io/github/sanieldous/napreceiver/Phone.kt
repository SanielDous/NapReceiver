package io.github.sanieldous.napreceiver

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage

/**
 * What the phone itself says about the app, beyond the app's own state: the alarm on the audio
 * output (N3, F23), the wake lock of the service (N6), the screen and its lock (F24). The tests of
 * the alarm, the outages and the dark phone share it; everything is read from Android, not from a
 * flag of the app, so that a test fails when the flag and the phone disagree.
 */
internal object Phone {

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext

    /** The tag of the service's own wake lock (`MonitorService`, N6). */
    const val MONITOR_WAKE_LOCK = "napreceiver:monitor"

    /** Runs a shell command as the shell user and returns its output, read to the end. */
    fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use {
            it.readBytes().toString(Charsets.UTF_8)
        }

    /**
     * The players with the usage of an alarm, from Android's list of playbacks, in any state:
     * the list also holds players that exist but do not play (idle, paused, stopped).
     */
    fun alarmPlayers(): List<AudioPlaybackConfiguration> =
        context.getSystemService(AudioManager::class.java).activePlaybackConfigurations
            .filter { it.audioAttributes.usage == AudioAttributes.USAGE_ALARM }

    /**
     * Some player of the alarm exists, playing or not. Only for "the tone is gone": that no player
     * of the alarm is left at all. Whether the alarm sound plays is [alarmSoundPlays].
     */
    fun anyAlarmPlayer(): Boolean = alarmPlayers().isNotEmpty()

    /**
     * The alarm sound plays: a player with the usage of an alarm has started. Android writes the
     * state of a player into its description ("state:started"; the getter is not public). A
     * player of the alarm that exists but was never started makes no sound and does not count.
     */
    fun alarmSoundPlays(): Boolean = alarmPlayers().any { started(it) }

    /** Whether Android says that [player] has started to play. */
    fun started(player: AudioPlaybackConfiguration): Boolean = STARTED.containsMatchIn(player.toString())

    /**
     * F23, N3: the alarm sounds as far as the emulator can tell, its output is not recorded. A
     * started player with the usage of an alarm, on the alarm stream, whose volume is above zero
     * and not muted. Empty when it holds, else what is wrong, for the message of an assertion.
     */
    fun alarmAudibleProblem(): String {
        val audio = context.getSystemService(AudioManager::class.java)
        val players = alarmPlayers()
        val problems = buildList {
            if (players.isEmpty()) {
                add("no player with the usage of an alarm")
            } else if (players.none { started(it) }) {
                add("no player of the alarm has started, the alarm sound does not play")
            }
            players.filter { it.audioAttributes.volumeControlStream != AudioManager.STREAM_ALARM }
                .forEach { add("a player is not on the alarm stream: $it") }
            if (audio.getStreamVolume(AudioManager.STREAM_ALARM) <= 0) add("the alarm stream is at volume 0")
            if (audio.isStreamMute(AudioManager.STREAM_ALARM)) add("the alarm stream is muted")
            // Android writes why a player is muted into its description (mutedState since
            // Android 14); a player of the alarm muted by Do not disturb or an app op shows there.
            players.map { it.toString() }.filter { MUTED.containsMatchIn(it) }.forEach { add("a player is muted: $it") }
        }
        return if (problems.isEmpty()) "" else problems.joinToString("; ") + "\nplayers: " + allPlayers()
    }

    /** Every active playback, as Android describes it, for messages. */
    fun allPlayers(): String =
        context.getSystemService(AudioManager::class.java).activePlaybackConfigurations.joinToString("\n") { it.toString() }

    /**
     * N6: whether the service holds its wake lock. Read from the list of wake locks held now in
     * `dumpsys power` ("Wake Locks: size=N" and its lines), not from its history of acquired and
     * released locks further down.
     */
    fun monitorWakeLockHeld(): Boolean = heldWakeLocks().any { "'$MONITOR_WAKE_LOCK'" in it }

    /** The lines of the wake locks held now, from `dumpsys power`. */
    fun heldWakeLocks(): List<String> {
        val lines = shell("dumpsys power").lines()
        val start = lines.indexOfFirst { it.trim().startsWith("Wake Locks: size=") }
        if (start < 0) throw AssertionError("dumpsys power has no list of wake locks:\n${lines.take(40).joinToString("\n")}")
        return lines.drop(start + 1).takeWhile { it.isNotBlank() }
    }

    /**
     * Whether an alarm vibration runs now, from the part of `dumpsys vibrator_manager` about the
     * current vibration ("mCurrentVibration:" until Android 14, "CurrentVibration:" since 15), not
     * from its history further down. The emulator has no motor; this is what Android would play.
     */
    fun alarmVibrates(): Boolean = "ALARM" in currentVibration()

    /** The current vibration as Android describes it, "null" while there is none. */
    fun currentVibration(): String {
        val lines = shell("dumpsys vibrator_manager").lines()
        val start = lines.indexOfFirst { CURRENT_VIBRATION.matches(it) }
        if (start < 0) throw AssertionError("dumpsys vibrator_manager names no current vibration:\n${lines.take(60).joinToString("\n")}")
        return lines.drop(start + 1).takeWhile { it.isNotBlank() }.joinToString("\n") { it.trim() }
    }

    fun interactive(): Boolean = context.getSystemService(PowerManager::class.java).isInteractive

    fun keyguardLocked(): Boolean = context.getSystemService(KeyguardManager::class.java).isKeyguardLocked

    /** Turns the screen off, as the power key does, and waits until Android says it is off. */
    fun screenOff() {
        shell("input keyevent KEYCODE_SLEEP")
        waitFor("the screen is off", SCREEN_MS) { !interactive() }
    }

    /**
     * Turns the screen on and takes away a lock screen without a PIN, so that the next test finds
     * the phone as the pipeline left it. Fails if that does not work: every later test would run
     * behind a lock.
     *
     * SystemUI can lose the request: one that came while it still took the lock screen back from an
     * alarm screen that had just closed ended in "Timeout while waiting for activity drawn!" 3 s
     * later, and the lock stayed (big run 52875686195). So it is made again, as a finger would.
     */
    fun screenOnAndUnlocked() {
        if (!interactive()) shell("input keyevent KEYCODE_WAKEUP")
        waitFor("the screen is on", SCREEN_MS) { interactive() }
        var askedAt = 0L
        waitFor("the lock screen is gone", SCREEN_MS) {
            val locked = keyguardLocked()
            if (locked && SystemClock.elapsedRealtime() - askedAt >= UNLOCK_AGAIN_MS) {
                if (askedAt != 0L) Log.w("Phone", "the lock screen stayed, asking again for it to go")
                shell("wm dismiss-keyguard")
                askedAt = SystemClock.elapsedRealtime()
            }
            !locked
        }
    }

    /** The activities of the app in [stage], read on the main thread. */
    fun activitiesIn(stage: Stage): List<Activity> {
        var found = emptyList<Activity>()
        instrumentation.runOnMainSync { found = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(stage).toList() }
        return found
    }

    inline fun <reified T : Activity> resumed(): T? = activitiesIn(Stage.RESUMED).filterIsInstance<T>().firstOrNull()

    /** Every activity of the app that still lives is finished, so that the next test begins without them. */
    fun finishAll(type: Class<out Activity>) {
        instrumentation.runOnMainSync {
            val monitor = ActivityLifecycleMonitorRegistry.getInstance()
            Stage.values().filter { it != Stage.DESTROYED }
                .flatMap { monitor.getActivitiesInStage(it) }
                .filter { type.isInstance(it) && !it.isFinishing }
                .forEach { it.finish() }
        }
    }

    fun waitFor(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MS)
        }
        throw AssertionError("Timed out after $timeoutMs ms waiting until $what.")
    }

    /** "mutedState:" or "muted:" followed by anything but nothing, none or 0. */
    private val MUTED = Regex("""muted(State)?[:=]\s*(?!\[?\s*\]|none|0\b|false\b|unmuted)\S""", RegexOption.IGNORE_CASE)
    /** "state:started" in the description of an `AudioPlaybackConfiguration`. */
    private val STARTED = Regex("""\bstate:started\b""")
    private val CURRENT_VIBRATION = Regex("""\s*m?CurrentVibration:\s*""")
    private const val SCREEN_MS = 10_000L

    /** Longer than SystemUI waits before it gives a request up (3 s). */
    private const val UNLOCK_AGAIN_MS = 3_500L
    private const val POLL_MS = 100L
}
