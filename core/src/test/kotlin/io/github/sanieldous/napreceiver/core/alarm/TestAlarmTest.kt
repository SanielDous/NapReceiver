package io.github.sanieldous.napreceiver.core.alarm

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

class TestAlarmTest {

    @Test
    fun `a test alarm starts only while monitoring is off and nothing sounds`() {
        assertNull(TestAlarm.refusal(monitoring = false, alarmSounding = false, testSounding = false))
    }

    @Test
    fun `monitoring comes first, then a real alarm, then a test that sounds already`() {
        assertEquals(TestAlarm.Refusal.MONITORING, TestAlarm.refusal(monitoring = true, alarmSounding = true, testSounding = true))
        assertEquals(TestAlarm.Refusal.ALARM, TestAlarm.refusal(monitoring = false, alarmSounding = true, testSounding = true))
        assertEquals(TestAlarm.Refusal.ALREADY_SOUNDING, TestAlarm.refusal(monitoring = false, alarmSounding = false, testSounding = true))
    }

    @Test
    fun `a test alarm has an end`() {
        assertEquals(60.seconds, TestAlarm.LIMIT)
    }

    @Test
    fun `a tone that plays when the test ends needs no word, whatever happened before`() {
        assertEquals(TestAlarm.ToneAtEnd.PLAYING, TestAlarm.toneAtEnd(missing = false, playedOnce = true, volumeZero = false))
        assertEquals(TestAlarm.ToneAtEnd.PLAYING, TestAlarm.toneAtEnd(missing = false, playedOnce = false, volumeZero = false))
        // The volume alone says nothing while no check found the tone missing.
        assertEquals(TestAlarm.ToneAtEnd.PLAYING, TestAlarm.toneAtEnd(missing = false, playedOnce = false, volumeZero = true))
    }

    @Test
    fun `a tone that no check ever saw play means the test only vibrated`() {
        assertEquals(TestAlarm.ToneAtEnd.NEVER_PLAYED, TestAlarm.toneAtEnd(missing = true, playedOnce = false, volumeZero = false))
    }

    @Test
    fun `a tone that played and then stopped is not said to have never played`() {
        assertEquals(TestAlarm.ToneAtEnd.STOPPED_PLAYING, TestAlarm.toneAtEnd(missing = true, playedOnce = true, volumeZero = false))
    }

    @Test
    fun `a mode that silences alarms is named before the volume it sets to zero, and also while the check saw the tone play`() {
        assertEquals(
            TestAlarm.ToneAtEnd.SILENCED_BY_MODE,
            TestAlarm.toneAtEnd(missing = true, playedOnce = false, volumeZero = true, silencedByMode = true),
        )
        assertEquals(
            TestAlarm.ToneAtEnd.SILENCED_BY_MODE,
            TestAlarm.toneAtEnd(missing = false, playedOnce = true, volumeZero = false, silencedByMode = true),
        )
    }

    @Test
    fun `at an alarm volume of zero the volume is named, played before or not`() {
        assertEquals(TestAlarm.ToneAtEnd.VOLUME_OFF, TestAlarm.toneAtEnd(missing = true, playedOnce = false, volumeZero = true))
        assertEquals(TestAlarm.ToneAtEnd.VOLUME_OFF, TestAlarm.toneAtEnd(missing = true, playedOnce = true, volumeZero = true))
    }
}
