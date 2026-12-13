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
}
