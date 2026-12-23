package io.github.sanieldous.napreceiver

import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry

/**
 * What reaches the audio output (review of the tests, G1): the level meter of the service sits in
 * front of the player's volume and its sink, so a tone at the meter does not prove that the
 * parent hears it. Android's own list of players does: `dumpsys audio` names every player with
 * its app, its state, its usage and why it is muted ("mutedState", from Android 14). The player of
 * the camera's sound is this app's player with the usage media; the tests run in the app's
 * process, so it has the test's uid.
 *
 * Audible: such a player has started and nothing mutes it. Silenced by the app: such a player has
 * started and is muted by its own volume ("clientVolume"), as the player of the service is while
 * the parent muted it or a call holds the sound.
 */
internal object AudioOutput {

    /** Waits until the camera's sound plays at the output, unmuted. */
    fun waitUntilAudible(what: String, timeoutMs: Long = TIMEOUT_MS) =
        waitFor(what, timeoutMs) { players -> players.any { started(it) && !mutedByVolume(it) } }

    /**
     * Waits until the player of the camera's sound still runs, but at the volume 0 the app set.
     * Android 13 lists no "mutedState" (big run 51327240940, API 33): there a muted player looks
     * like an audible one, so this checks nothing and says so in the log; the test's other checks
     * (the level meter, the state) still hold. From Android 14 on it is checked.
     */
    fun waitUntilSilencedByTheApp(what: String, timeoutMs: Long = TIMEOUT_MS) {
        if (Build.VERSION.SDK_INT < MUTED_STATE_FROM) {
            Log.i(LOG_TAG, "not checked below Android 14, which lists no mutedState: $what")
            return
        }
        waitFor(what, timeoutMs) { players ->
            players.any { started(it) && mutedByVolume(it) } && players.none { started(it) && !mutedByVolume(it) }
        }
    }

    /** This app's players with the usage media, as `dumpsys audio` lists them now: one line each. */
    fun mediaPlayers(dump: String = dumpsysAudio()): List<String> =
        dump.lineSequence().map { it.trim() }.filter { "u/pid:${Process.myUid()}/" in it && MEDIA in it }.toList()

    private fun started(line: String) = STARTED in line

    private fun mutedByVolume(line: String) = CLIENT_VOLUME.containsMatchIn(line.substringAfter(MUTED_STATE, ""))

    private fun waitFor(what: String, timeoutMs: Long, condition: (List<String>) -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        var dump = ""
        do {
            dump = dumpsysAudio()
            if (condition(mediaPlayers(dump))) return
            SystemClock.sleep(POLL_MS)
        } while (SystemClock.elapsedRealtime() < deadline)
        throw AssertionError(
            "Timed out after $timeoutMs ms waiting until $what. This app's media players (uid ${Process.myUid()}): " +
                "${mediaPlayers(dump)}\nThe players Android lists:\n${playerSection(dump)}",
        )
    }

    /** The part of the dump that lists the players, for the message of a failure. */
    private fun playerSection(dump: String): String {
        val lines = dump.lines()
        val start = lines.indexOfFirst { it.contains(PLAYER_SECTION, ignoreCase = true) }
        return if (start < 0) "(no \"$PLAYER_SECTION\" in dumpsys audio)" else lines.drop(start).take(SECTION_LINES).joinToString("\n")
    }

    private fun dumpsysAudio(): String =
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("dumpsys audio").let { descriptor ->
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes().toString(Charsets.UTF_8) }
        }

    private const val LOG_TAG = "AudioOutput"
    private const val MUTED_STATE_FROM = 34
    private const val MEDIA = "usage=USAGE_MEDIA"
    private const val STARTED = "state:started"
    private const val MUTED_STATE = "mutedState:"
    private val CLIENT_VOLUME = Regex("^\\s*[^:]*client\\s*_?volume", RegexOption.IGNORE_CASE)
    private const val PLAYER_SECTION = "playback activity"
    private const val SECTION_LINES = 40
    private const val TIMEOUT_MS = 5_000L
    private const val POLL_MS = 200L
}
