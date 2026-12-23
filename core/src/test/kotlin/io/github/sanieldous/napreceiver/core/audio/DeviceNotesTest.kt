package io.github.sanieldous.napreceiver.core.audio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DeviceNotesTest {

    @Test
    fun `total silence always silences the alarm`() {
        assertTrue(DoNotDisturb.silencesAlarms(InterruptionFilter.NONE, priorityAllowsAlarms = true, alarmStreamMuted = false))
        assertTrue(DoNotDisturb.silencesAlarms(InterruptionFilter.NONE, priorityAllowsAlarms = false, alarmStreamMuted = true))
    }

    @Test
    fun `a media volume at zero under total silence is the work of do not disturb`() {
        assertTrue(DoNotDisturb.silencesTheCamera(InterruptionFilter.NONE, mediaVolumeZero = true))
        // Nothing to explain without a volume at zero.
        assertFalse(DoNotDisturb.silencesTheCamera(InterruptionFilter.NONE, mediaVolumeZero = false))
        // Other modes leave media alone: a volume at zero beside them is the user's own.
        for (filter in listOf(InterruptionFilter.ALL, InterruptionFilter.PRIORITY, InterruptionFilter.ALARMS, InterruptionFilter.UNKNOWN)) {
            assertFalse(DoNotDisturb.silencesTheCamera(filter, mediaVolumeZero = true), filter.name)
        }
    }

    @Test
    fun `alarms only lets the alarm through`() {
        assertFalse(DoNotDisturb.silencesAlarms(InterruptionFilter.ALARMS, priorityAllowsAlarms = false, alarmStreamMuted = false))
    }

    @Test
    fun `priority mode silences the alarm only when its policy leaves alarms out`() {
        assertFalse(DoNotDisturb.silencesAlarms(InterruptionFilter.PRIORITY, priorityAllowsAlarms = true, alarmStreamMuted = false))
        assertTrue(DoNotDisturb.silencesAlarms(InterruptionFilter.PRIORITY, priorityAllowsAlarms = false, alarmStreamMuted = false))
    }

    @Test
    fun `a muted alarm stream beside do not disturb is the effect itself and counts`() {
        // A phone whose policy says "alarms allowed", while Android has muted the alarm stream.
        assertTrue(DoNotDisturb.silencesAlarms(InterruptionFilter.PRIORITY, priorityAllowsAlarms = true, alarmStreamMuted = true))
        assertTrue(DoNotDisturb.silencesAlarms(InterruptionFilter.ALARMS, priorityAllowsAlarms = true, alarmStreamMuted = true))
    }

    @Test
    fun `without do not disturb nothing is said, also with a muted alarm stream`() {
        assertFalse(DoNotDisturb.silencesAlarms(InterruptionFilter.ALL, priorityAllowsAlarms = false, alarmStreamMuted = false))
        assertFalse(DoNotDisturb.silencesAlarms(InterruptionFilter.ALL, priorityAllowsAlarms = false, alarmStreamMuted = true))
        assertFalse(DoNotDisturb.silencesAlarms(InterruptionFilter.UNKNOWN, priorityAllowsAlarms = false, alarmStreamMuted = true))
    }

    @Test
    fun `nothing to say gives no notes`() {
        assertEquals(emptyList(), DeviceNotes.of(alarmSilencedByDnd = false, soundOnBluetooth = false, warnOnBluetoothOutput = true))
    }

    @Test
    fun `the note about the alarm comes first`() {
        assertEquals(
            listOf(DeviceNote.ALARM_SILENCED_BY_DND, DeviceNote.SOUND_ON_BLUETOOTH),
            DeviceNotes.of(alarmSilencedByDnd = true, soundOnBluetooth = true, warnOnBluetoothOutput = true),
        )
    }

    @Test
    fun `the note about bluetooth follows the setting of its warning, the one about the alarm does not`() {
        assertEquals(
            listOf(DeviceNote.SOUND_ON_BLUETOOTH),
            DeviceNotes.of(alarmSilencedByDnd = false, soundOnBluetooth = true, warnOnBluetoothOutput = true),
        )
        assertEquals(emptyList(), DeviceNotes.of(alarmSilencedByDnd = false, soundOnBluetooth = true, warnOnBluetoothOutput = false))
        assertEquals(
            listOf(DeviceNote.ALARM_SILENCED_BY_DND),
            DeviceNotes.of(alarmSilencedByDnd = true, soundOnBluetooth = true, warnOnBluetoothOutput = false),
        )
    }
}
