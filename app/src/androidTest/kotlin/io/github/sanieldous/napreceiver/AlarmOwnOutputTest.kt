package io.github.sanieldous.napreceiver

import android.content.Context
import android.media.AudioManager
import android.media.RingtoneManager
import android.net.Uri
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.alarm.AlarmToneCheck
import io.github.sanieldous.napreceiver.core.alarm.DecodedTone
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
 * Issue #292: the alarm plays on the app's own output, from a sound decoded before the alarm, and
 * loops it without a pause; the check of the tone reads the growth of its playback head. Android's
 * ringtone player stays the fallback: for a sound that could not be decoded, and for an alarm that
 * comes before the decoder is done, which never waits for it. "Plays" is read from Android's list
 * of active players with the usage of an alarm, beside the app's own seams.
 */
@RunWith(AndroidJUnit4::class)
class AlarmOwnOutputTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val audio = context.getSystemService(AudioManager::class.java)
    private var volumeBefore = 0
    private val player = AlarmPlayer(context)

    /** The phone's own sound, as the alarm plays it without a sound chosen in the app. */
    private val phoneSound: Uri =
        RingtoneManager.getDefaultUri(AlarmToneCache.phoneSoundType(context) ?: RingtoneManager.TYPE_ALARM)

    @Before
    fun setUp() {
        assumeTrue("the emulator has an alarm sound", AlarmToneCache.phoneSoundType(context) != null)
        AlarmPlayer.failingTonesForTests = 0
        AlarmToneCache.failingDecodesForTests = 0
        AlarmToneCache.holdDecodingForTests = false
        DiagnosticLog.clear()
        volumeBefore = audio.getStreamVolume(AudioManager.STREAM_ALARM)
        audio.setStreamVolume(AudioManager.STREAM_ALARM, audio.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
    }

    @After
    fun tearDown() {
        AlarmToneCache.holdDecodingForTests = false
        AlarmToneCache.failingDecodesForTests = 0
        AlarmPlayer.failingTonesForTests = 0
        onMain { player.stop() }
        audio.setStreamVolume(AudioManager.STREAM_ALARM, volumeBefore, 0)
        // The next test class finds the sound decoded again, as after an app start.
        AlarmToneCache.forgetForTests(context)
        AlarmToneCache.prepare(context, null)
    }

    /**
     * The own output plays: Android lists one alarm player, its head grows at
     * the pace of real time over 10 s (a pause at each loop would hold it back), and the checks
     * never find it missing.
     */
    @Test
    fun theHeadOfTheOwnOutputGrowsAtThePaceOfTheClock() {
        val rate = decoded().sampleRate
        val missing = mutableListOf<Boolean>()
        onMain { player.onToneMissing = { missing += it } }
        assertTrue("the alarm sound starts", start())
        assertEquals("the own output plays: ${DiagnosticLog.text()}", "own", onMain { player.tonePathForTests() })
        waitUntil("the alarm sound plays", PLAY_MS) { Phone.alarmPlays() }
        // Past the first check, so that its head runs steadily.
        SystemClock.sleep(AlarmToneCheck.CONFIRM_MS)
        val fromMs = SystemClock.elapsedRealtime()
        val fromFrames = checkNotNull(onMain { player.ownFramesForTests() })
        SystemClock.sleep(PACE_MS)
        val toFrames = checkNotNull(onMain { player.ownFramesForTests() })
        val seconds = (SystemClock.elapsedRealtime() - fromMs) / 1000.0
        val played = (toFrames - fromFrames).toDouble() / rate
        assertTrue(
            "in $seconds s the head grew by $played s of sound, without pauses: ${DiagnosticLog.text()}",
            played >= seconds * PACE_LOW && played <= seconds * PACE_HIGH,
        )
        assertEquals("never a second alarm player, never none: ${Phone.allPlayers()}", 1, Phone.alarmPlayers().size)
        assertEquals("never reported missing", emptyList<Boolean>(), onMain { missing.toList() })
        assertFalse("no new start: ${DiagnosticLog.text()}", "starting it again" in DiagnosticLog.text())
        onMain { player.stop() }
        waitUntil("the alarm sound has stopped", PLAY_MS) { !Phone.alarmPlays() }
    }

    /**
     * A stuck own output (its track still counts as playing for Android, but its head stands still)
     * is found by the next check and replaced through the handover: a new track starts beside it,
     * and only once that one grows does the stuck one go. Android never lists no alarm player.
     */
    @Test
    fun aStuckOwnOutputIsReplacedWithoutAGap() {
        decoded()
        val missing = mutableListOf<Boolean>()
        onMain { player.onToneMissing = { missing += it } }
        assertTrue("the alarm sound starts", start())
        waitUntil("the alarm sound plays", PLAY_MS) { Phone.alarmPlays() }
        SystemClock.sleep(AlarmToneCheck.CONFIRM_MS + CHECK_SLACK_MS)
        assertTrue("the own output plays and can be stalled", onMain { player.stallToneForTests() })

        var fewest = Int.MAX_VALUE
        var most = 0
        val deadline = SystemClock.elapsedRealtime() + AlarmToneCheck.INTERVAL_MS + AlarmToneCheck.CONFIRM_MS + REPLACE_SLACK_MS
        var replaced = false
        while (SystemClock.elapsedRealtime() < deadline && !replaced) {
            val players = Phone.alarmPlayers().size
            fewest = minOf(fewest, players)
            most = maxOf(most, players)
            replaced = onMain { !player.toneMissing } && "plays again" in DiagnosticLog.text()
            SystemClock.sleep(POLL_MS)
        }
        val log = DiagnosticLog.text()
        assertTrue("the stuck output was replaced by a new one: $log", replaced)
        assertTrue("the log says why: $log", "alarm sound is not playing" in log && "starting it again" in log)
        assertEquals("the new start was on the own output: $log", "own", onMain { player.tonePathForTests() })
        assertTrue("never no alarm player while it was replaced (fewest $fewest)", fewest >= 1)
        assertEquals("the new track started beside the stuck one", 2, most)
        waitUntil("only the new track is left", PLAY_MS) { Phone.alarmPlayers().size == 1 }
        val before = checkNotNull(onMain { player.ownFramesForTests() })
        SystemClock.sleep(CHECK_SLACK_MS)
        assertTrue("the head of the new track grows", checkNotNull(onMain { player.ownFramesForTests() }) > before)
        assertEquals("missing, then back", listOf(true, false), onMain { missing.toList() })
        onMain { player.stop() }
        waitUntil("the alarm sound has stopped", PLAY_MS) { !Phone.alarmPlays() }
    }

    /** A sound that cannot be decoded (as a protected file) plays on Android's ringtone player. */
    @Test
    fun aSoundThatCannotBeDecodedPlaysOnTheRingtonePlayer() {
        AlarmToneCache.forgetForTests(context)
        AlarmToneCache.failingDecodesForTests = 1
        AlarmToneCache.prepare(context, null)
        waitUntil("decoding has failed", DECODE_MS) { reason() == DecodedTone.Fallback.TEST }
        assertTrue("the alarm sound starts", start())
        assertEquals("the ringtone player plays: ${DiagnosticLog.text()}", "ringtone", onMain { player.tonePathForTests() })
        waitUntil("the alarm sound plays", PLAY_MS) { Phone.alarmPlays() }
        assertTrue(
            "the log names the way and the reason: ${DiagnosticLog.text()}",
            "alarm sound plays on Android's ringtone player: ${DecodedTone.Fallback.TEST.log}" in DiagnosticLog.text(),
        )
        SystemClock.sleep(AlarmToneCheck.CONFIRM_MS + CHECK_SLACK_MS)
        assertFalse("the tone counts as playing", onMain { player.toneMissing })
        onMain { player.stop() }
        waitUntil("the alarm sound has stopped", PLAY_MS) { !Phone.alarmPlays() }
    }

    /**
     * An alarm that comes before its sound is decoded does not wait: it starts at once on Android's
     * ringtone player, and the sound is decoded for the next alarm, which plays on the own output.
     */
    @Test
    fun anAlarmBeforeTheSoundIsDecodedStartsAtOnceOnTheRingtonePlayer() {
        AlarmToneCache.forgetForTests(context)
        AlarmToneCache.holdDecodingForTests = true
        val beforeMs = SystemClock.elapsedRealtime()
        assertTrue("the alarm sound starts", start())
        val tookMs = SystemClock.elapsedRealtime() - beforeMs
        assertTrue("the start did not wait for a decoder: $tookMs ms", tookMs < AT_ONCE_MS)
        assertEquals("the ringtone player plays: ${DiagnosticLog.text()}", "ringtone", onMain { player.tonePathForTests() })
        waitUntil("the alarm sound plays", PLAY_MS) { Phone.alarmPlays() }
        assertTrue(
            "the log says why: ${DiagnosticLog.text()}",
            "alarm sound plays on Android's ringtone player: ${DecodedTone.Fallback.NOT_READY.log}" in DiagnosticLog.text(),
        )
        onMain { player.stop() }
        waitUntil("the alarm sound has stopped", PLAY_MS) { !Phone.alarmPlays() }

        AlarmToneCache.holdDecodingForTests = false
        waitUntil("the sound is decoded for the next alarm", DECODE_MS) { AlarmToneCache.isReady(context, phoneSound) }
        assertTrue("the next alarm starts", start())
        assertEquals("the next alarm plays on the own output", "own", onMain { player.tonePathForTests() })
        waitUntil("the alarm sound plays", PLAY_MS) { Phone.alarmPlays() }
    }

    private fun decoded(): AlarmToneCache.Pcm {
        AlarmToneCache.prepare(context, null)
        waitUntil("the phone's sound is decoded", DECODE_MS) { AlarmToneCache.isReady(context, phoneSound) }
        val found = AlarmToneCache.lookup(context, phoneSound)
        check(found is AlarmToneCache.Lookup.Ready) { "decoded: $found" }
        return found.pcm
    }

    private fun reason(): DecodedTone.Fallback? = (AlarmToneCache.lookup(context, phoneSound) as? AlarmToneCache.Lookup.Missing)?.reason

    private fun start(): Boolean = onMain { player.start(vibrate = false) }

    /** The player lives on the main thread, as in the service. */
    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }

    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MS)
        }
        throw AssertionError("Timed out after $timeoutMs ms waiting until $what.\nplayers: ${Phone.allPlayers()}\nlog:\n${DiagnosticLog.text()}")
    }

    private companion object {
        const val PLAY_MS = 3_000L
        const val DECODE_MS = 10_000L
        const val CHECK_SLACK_MS = 1_000L
        const val REPLACE_SLACK_MS = 5_000L
        const val POLL_MS = 100L
        const val PACE_MS = 10_000L

        /**
         * The head keeps pace with the clock, with room for a slow runner; pauses of 0.7 s per loop
         * of the emulator's 1.9 s alarm sound (issue #292) would leave it near 0.7.
         */
        const val PACE_LOW = 0.8
        const val PACE_HIGH = 1.1

        /** Starting a tone takes a few milliseconds; a decoder would take far longer. */
        const val AT_ONCE_MS = 1_000L
    }
}
