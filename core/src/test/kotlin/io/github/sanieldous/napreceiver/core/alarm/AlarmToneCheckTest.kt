package io.github.sanieldous.napreceiver.core.alarm

import io.github.sanieldous.napreceiver.core.alarm.AlarmToneCheck.Companion.CONFIRM_MS
import io.github.sanieldous.napreceiver.core.alarm.AlarmToneCheck.Companion.INTERVAL_MS
import io.github.sanieldous.napreceiver.core.alarm.AlarmToneCheck.Companion.QUICK_ATTEMPTS
import io.github.sanieldous.napreceiver.core.alarm.AlarmToneCheck.Companion.SLOW_ATTEMPT_MS
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AlarmToneCheckTest {

    @Test
    fun `a tone that plays is checked after a moment and then every ten seconds, quietly`() {
        val check = AlarmToneCheck()
        val start = check.started(playing = true, nowMs = 0)
        assertFalse(start.missing)
        assertEquals(CONFIRM_MS, start.nextCheckMs)
        assertNull(start.log)
        var now = start.nextCheckMs
        repeat(100) {
            val verdict = check.checked(playing = true, nowMs = now)
            assertFalse(verdict.restart)
            assertFalse(verdict.missing)
            assertNull(verdict.log)
            assertEquals(INTERVAL_MS, verdict.nextCheckMs)
            now += verdict.nextCheckMs
        }
    }

    @Test
    fun `a tone that stops while the alarm sounds is started again at the next check`() {
        val check = AlarmToneCheck()
        check.started(playing = true, nowMs = 0)
        check.checked(playing = true, nowMs = 2_000)
        val stopped = check.checked(playing = false, nowMs = 12_000)
        assertTrue(stopped.restart)
        assertTrue(stopped.missing)
        assertTrue(check.missing)
        assertEquals(CONFIRM_MS, stopped.nextCheckMs, "a new start is confirmed a moment later")
        assertEquals("alarm sound is not playing (check 2), vibrating, starting it again (attempt 1)", stopped.log)
        val back = check.checked(playing = true, nowMs = 14_000)
        assertFalse(back.missing)
        assertFalse(check.missing)
        assertEquals("alarm sound plays again (after 1 new start)", back.log)
        assertEquals(INTERVAL_MS, back.nextCheckMs)
    }

    @Test
    fun `a tone that could not start is missing at once and tried again a moment later`() {
        val check = AlarmToneCheck()
        val start = check.started(playing = false, nowMs = 0)
        assertTrue(start.missing)
        assertFalse(start.restart)
        assertEquals(CONFIRM_MS, start.nextCheckMs)
        assertNotNull(start.log)
        val first = check.checked(playing = false, nowMs = CONFIRM_MS)
        assertTrue(first.restart)
        assertEquals("alarm sound still not playing, vibrating, starting it again (attempt 1)", first.log)
    }

    @Test
    fun `new starts come quickly three times, then once a minute, and never stop`() {
        val check = AlarmToneCheck()
        var verdict = check.started(playing = false, nowMs = 0)
        var now = 0L
        val restarts = mutableListOf<Long>()
        val logs = mutableListOf<String>()
        while (now < 10 * 60_000L) {
            now += verdict.nextCheckMs
            verdict = check.checked(playing = false, nowMs = now)
            assertTrue(verdict.missing, "the tone stays missing")
            if (verdict.restart) restarts += now
            verdict.log?.let { logs += it }
        }
        assertEquals(listOf(2_000L, 4_000L, 6_000L), restarts.take(QUICK_ATTEMPTS))
        val slow = restarts.drop(QUICK_ATTEMPTS)
        assertTrue(slow.size >= 8, "still trying after ten minutes: $restarts")
        (listOf(restarts[QUICK_ATTEMPTS - 1]) + slow).zipWithNext().forEach { (a, b) ->
            assertTrue(b - a in SLOW_ATTEMPT_MS until SLOW_ATTEMPT_MS + INTERVAL_MS + CONFIRM_MS, "once a minute: $restarts")
        }
        assertEquals(restarts.size, logs.size, "a line for each new start and none in between")
        assertTrue(logs[QUICK_ATTEMPTS - 1].endsWith("; from now on once a minute"))
    }

    @Test
    fun `a tone that plays again resets the quick starts`() {
        val check = AlarmToneCheck()
        check.started(playing = true, nowMs = 0)
        var now = 2_000L
        repeat(QUICK_ATTEMPTS) {
            assertTrue(check.checked(playing = false, nowMs = now).restart)
            now += CONFIRM_MS
        }
        assertFalse(check.checked(playing = false, nowMs = now).restart, "the quick ones are used up")
        now += INTERVAL_MS
        check.checked(playing = true, nowMs = now)
        now += INTERVAL_MS
        assertTrue(check.checked(playing = false, nowMs = now).restart, "a new stop is answered at once")
    }

    @Test
    fun `a new chance, such as the alarm volume leaving zero, starts the tone at once`() {
        val check = AlarmToneCheck()
        check.started(playing = false, nowMs = 0)
        var now = 0L
        repeat(QUICK_ATTEMPTS) {
            now += CONFIRM_MS
            check.checked(playing = false, nowMs = now)
        }
        now += CONFIRM_MS
        assertFalse(check.checked(playing = false, nowMs = now).restart)
        now += INTERVAL_MS
        assertTrue(check.checked(playing = false, nowMs = now, newChance = true).restart)
    }

    @Test
    fun `a new alarm begins without the history of the last one`() {
        val check = AlarmToneCheck()
        check.started(playing = false, nowMs = 0)
        repeat(5) { check.checked(playing = false, nowMs = 2_000L * (it + 1)) }
        val again = check.started(playing = true, nowMs = 100_000)
        assertFalse(again.missing)
        assertFalse(check.missing)
        assertTrue(check.checked(playing = false, nowMs = 102_000).restart)
    }

    @Test
    fun atAlarmVolumeZeroTheLogNamesTheVolumeNotTheSound() {
        val check = AlarmToneCheck()
        val start = check.started(playing = false, nowMs = 0, volumeZero = true)
        assertTrue(start.missing)
        assertEquals("alarm sound did not start: the alarm volume is 0, vibrating; trying again in 2 s", start.log)
        val first = check.checked(playing = false, nowMs = CONFIRM_MS, volumeZero = true)
        assertEquals("alarm sound still not playing: the alarm volume is 0, vibrating, starting it again (attempt 1)", first.log)
    }

    @Test
    fun `only a check that sees the tone play counts as played, and a new alarm forgets it`() {
        val check = AlarmToneCheck()
        check.started(playing = true, nowMs = 0)
        assertFalse(check.playedOnce, "a started tone is not yet known to play")
        check.checked(playing = false, nowMs = CONFIRM_MS)
        assertFalse(check.playedOnce)
        check.checked(playing = true, nowMs = 2 * CONFIRM_MS)
        assertTrue(check.playedOnce)
        check.checked(playing = false, nowMs = 2 * CONFIRM_MS + INTERVAL_MS)
        assertTrue(check.playedOnce, "a tone that stopped still played once")
        assertTrue(check.missing)
        check.started(playing = false, nowMs = 100_000)
        assertFalse(check.playedOnce)
    }
}
