package io.github.sanieldous.napreceiver

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.RingtoneManager
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.alarm.AlarmToneCheck
import io.github.sanieldous.napreceiver.playback.AlarmPlayer
import io.github.sanieldous.napreceiver.playback.AlarmToneCache
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Section 14.2: "always at full volume" raises the alarm volume for the alarm and puts it back.
 * Issue #261 (point 6) and review finding O3: the alarm tone really plays, a tone that stops is
 * started again, and an alarm whose tone cannot start runs on and tries again. "Plays" is read from
 * Android's list of active players with the usage of an alarm.
 */
@RunWith(AndroidJUnit4::class)
class AlarmPlayerTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val audio = context.getSystemService(AudioManager::class.java)
    private val maximum = audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)
    private var volumeBefore = 0
    private val player = AlarmPlayer(context)

    @Before
    fun setUp() {
        AlarmPlayer.failingTonesForTests = 0
        // Issue #292: the alarm plays on the app's own output once its sound is decoded, as it is
        // after an app start; AlarmOwnOutputTest covers the ringtone player as the fallback.
        AlarmToneCache.prepare(context, null)
        val phoneSound = RingtoneManager.getDefaultUri(AlarmToneCache.phoneSoundType(context) ?: RingtoneManager.TYPE_ALARM)
        waitUntil("the phone's sound is decoded", DECODE_MS) { AlarmToneCache.isReady(context, phoneSound) }
        DiagnosticLog.clear()
        volumeBefore = audio.getStreamVolume(AudioManager.STREAM_ALARM)
        assumeTrue("the alarm volume has more than one step", maximum >= 2)
        audio.setStreamVolume(AudioManager.STREAM_ALARM, QUIET, 0)
        assumeTrue("the test may set the alarm volume", audio.getStreamVolume(AudioManager.STREAM_ALARM) == QUIET)
    }

    @After
    fun tearDown() {
        AlarmPlayer.failingTonesForTests = 0
        onMain { player.stop() }
        audio.setStreamVolume(AudioManager.STREAM_ALARM, volumeBefore, 0)
    }

    @Test
    fun theAlarmVolumeIsRaisedForTheAlarmAndPutBack() {
        assertTrue("the alarm sound starts", start(rampSeconds = 5, alwaysMaximum = true))
        waitUntil("the alarm sound plays", PLAY_MS) { alarmPlays() }
        assertEquals(maximum, audio.getStreamVolume(AudioManager.STREAM_ALARM))
        onMain { player.stop() }
        assertEquals(QUIET, audio.getStreamVolume(AudioManager.STREAM_ALARM))
        waitUntil("the alarm sound has stopped", PLAY_MS) { !alarmPlays() }
    }

    @Test
    fun aVolumeSetDuringTheAlarmStays() {
        assertTrue("the alarm sound starts", start(alwaysMaximum = true))
        waitUntil("the alarm sound plays", PLAY_MS) { alarmPlays() }
        audio.setStreamVolume(AudioManager.STREAM_ALARM, maximum - 1, 0)
        onMain { player.stop() }
        assertEquals(maximum - 1, audio.getStreamVolume(AudioManager.STREAM_ALARM))
        waitUntil("the alarm sound has stopped", PLAY_MS) { !alarmPlays() }
    }

    @Test
    fun withoutTheSettingTheVolumeOfThePhoneIsLeftAlone() {
        assertTrue("the alarm sound starts", start(rampSeconds = null, alwaysMaximum = false))
        waitUntil("the alarm sound plays", PLAY_MS) { alarmPlays() }
        assertEquals(QUIET, audio.getStreamVolume(AudioManager.STREAM_ALARM))
        onMain { player.stop() }
        assertEquals(QUIET, audio.getStreamVolume(AudioManager.STREAM_ALARM))
        waitUntil("the alarm sound has stopped", PLAY_MS) { !alarmPlays() }
    }

    /** A tone that stops while the alarm runs is found by the next check and started again. */
    @Test
    fun aToneThatStopsIsStartedAgain() {
        val missing = mutableListOf<Boolean>()
        onMain { player.onToneMissing = { missing += it } }
        assertTrue("the alarm sound starts", start())
        waitUntil("the alarm sound plays", PLAY_MS) { alarmPlays() }
        // Past the first check, which confirms that the tone plays.
        SystemClock.sleep(AlarmToneCheck.CONFIRM_MS + CHECK_SLACK_MS)
        onMain { player.stopToneForTests() }
        waitUntil("the tone has stopped", PLAY_MS) { !alarmPlays() }

        waitUntil("the tone is started again", AlarmToneCheck.INTERVAL_MS + PLAY_MS) { alarmPlays() }
        assertTrue("the log says why: ${DiagnosticLog.text()}", "alarm sound is not playing" in DiagnosticLog.text())
        waitUntil("the next check confirms the tone", AlarmToneCheck.CONFIRM_MS + PLAY_MS) { onMain { !player.toneMissing } }
        assertEquals("missing, then back", listOf(true, false), onMain { missing.toList() })
        assertTrue("the alarm still runs", onMain { player.isActive })
        onMain { player.stop() }
        waitUntil("the alarm sound has stopped", PLAY_MS) { !alarmPlays() }
    }

    /**
     * An alarm whose tone cannot start says so (false, missing) and still runs: nothing plays, a
     * moment later the tone is started again, and once it plays it is no longer missing.
     */
    @Test
    fun anAlarmWhoseToneCannotStartRunsOnAndTriesAgain() {
        // The start of the tone and the first new start fail; the second new start plays.
        AlarmPlayer.failingTonesForTests = 2
        assertFalse("the start says that no tone started", start())
        assertTrue("the alarm runs all the same", onMain { player.isActive })
        assertTrue("its tone is missing", onMain { player.toneMissing })
        assertFalse("nothing plays", alarmPlays())

        waitUntil("the tone is started again and plays", 2 * AlarmToneCheck.CONFIRM_MS + PLAY_MS) { alarmPlays() }
        waitUntil("the tone is no longer missing", AlarmToneCheck.CONFIRM_MS + PLAY_MS) { onMain { !player.toneMissing } }
        assertTrue("the log says so: ${DiagnosticLog.text()}", "alarm sound could not be started" in DiagnosticLog.text())
        onMain { player.stop() }
        assertFalse(onMain { player.isActive })
        waitUntil("the alarm sound has stopped", PLAY_MS) { !alarmPlays() }
    }

    /**
     * Review of #281, S1: a tone that plays is left alone over several checks, also while it grows
     * slowly. No new start, never a second alarm player, never a gap, never reported missing.
     */
    @Test
    fun aPlayingToneIsLeftAloneOverSeveralChecks() {
        val missing = mutableListOf<Boolean>()
        onMain { player.onToneMissing = { missing += it } }
        assertTrue("the alarm sound starts", start(rampSeconds = LONG_RAMP_SECONDS))
        waitUntil("the alarm sound plays", PLAY_MS) { alarmPlays() }
        // The first check and two more: 2 s, 12 s, 22 s.
        val until = SystemClock.elapsedRealtime() + AlarmToneCheck.CONFIRM_MS + 2 * AlarmToneCheck.INTERVAL_MS + CHECK_SLACK_MS
        var most = 0
        var fewest = Int.MAX_VALUE
        while (SystemClock.elapsedRealtime() < until) {
            val players = alarmPlayers()
            most = maxOf(most, players)
            fewest = minOf(fewest, players)
            SystemClock.sleep(POLL_MS)
        }
        val log = DiagnosticLog.text()
        assertFalse("no new start: $log", "starting it again" in log)
        assertFalse("never said to be missing: $log", "not playing" in log)
        assertEquals("never reported missing", emptyList<Boolean>(), onMain { missing.toList() })
        assertEquals("never a second alarm player", 1, most)
        assertEquals("never a gap", 1, fewest)
        assertFalse(onMain { player.toneMissing })
        onMain { player.stop() }
        waitUntil("the alarm sound has stopped", PLAY_MS) { !alarmPlays() }
    }

    /** Review of #281, S2: stopped while its tone is missing, nothing starts afterwards. */
    @Test
    fun anAlarmStoppedWhileItsToneIsMissingStartsNothingAfterwards() {
        AlarmPlayer.failingTonesForTests = MANY_FAILURES
        assertFalse("no tone started", start())
        // Past the first check, which plans the next new start.
        SystemClock.sleep(AlarmToneCheck.CONFIRM_MS + CHECK_SLACK_MS)
        assertTrue(onMain { player.toneMissing })
        onMain { player.stop() }
        val triesLeft = AlarmPlayer.failingTonesForTests
        assertFalse(onMain { player.isActive })
        assertFalse(onMain { player.toneMissing })

        SystemClock.sleep(AFTER_STOP_MS)
        assertEquals("no new start was tried after the stop: ${DiagnosticLog.text()}", triesLeft, AlarmPlayer.failingTonesForTests)
        assertFalse("no alarm player", alarmPlays())
    }

    /** Review of #281, S2: stopped inside the first 2 s, before the first check. */
    @Test
    fun anAlarmStoppedBeforeItsFirstCheckLeavesNoToneBehind() {
        assertTrue("the alarm sound starts", start())
        SystemClock.sleep(EARLY_STOP_MS)
        onMain { player.stop() }
        waitUntil("the alarm sound has stopped", PLAY_MS) { !alarmPlays() }
        SystemClock.sleep(AFTER_STOP_MS)
        val log = DiagnosticLog.text()
        assertFalse("no tone came back: $log", alarmPlays())
        assertFalse("no check ran after the stop: $log", "starting it again" in log || "plays again" in log)
    }

    private fun start(rampSeconds: Int? = null, alwaysMaximum: Boolean = false): Boolean =
        onMain { player.start(vibrate = false, rampSeconds = rampSeconds, alwaysMaximum = alwaysMaximum) }

    /** The player lives on the main thread, as in the service. */
    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }

    private fun alarmPlays(): Boolean = alarmPlayers() > 0

    private fun alarmPlayers(): Int =
        audio.activePlaybackConfigurations.count { it.audioAttributes.usage == AudioAttributes.USAGE_ALARM }

    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MS)
        }
        throw AssertionError(
            "Timed out after $timeoutMs ms waiting until $what.\nplayers: " +
                audio.activePlaybackConfigurations.joinToString("\n") { it.toString() } +
                "\nlog:\n" + DiagnosticLog.text(),
        )
    }

    private companion object {
        const val QUIET = 1
        const val PLAY_MS = 3_000L
        const val DECODE_MS = 10_000L
        const val CHECK_SLACK_MS = 1_000L
        const val POLL_MS = 100L
        const val LONG_RAMP_SECONDS = 30
        const val MANY_FAILURES = 100
        const val EARLY_STOP_MS = 500L

        /** Longer than the quick new starts take (three times the confirmation time). */
        const val AFTER_STOP_MS = 3 * AlarmToneCheck.CONFIRM_MS + 2_000L
    }
}
