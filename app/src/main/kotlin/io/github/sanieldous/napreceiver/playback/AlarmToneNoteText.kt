package io.github.sanieldous.napreceiver.playback

import androidx.annotation.StringRes
import io.github.sanieldous.napreceiver.R
import io.github.sanieldous.napreceiver.core.alarm.AlarmToneNote

/**
 * F23: the words of [note], the same on the alarm screen, the home screen, the alarm notification
 * and the test alarm. Here beside [MonitorMode], so that the service and the screens share it
 * without the service reaching into the screens.
 */
@StringRes
internal fun alarmToneNoteText(note: AlarmToneNote): Int = when (note) {
    AlarmToneNote.NOT_PLAYING -> R.string.alarm_tone_missing
    AlarmToneNote.VOLUME_ZERO -> R.string.alarm_tone_missing_volume_zero
    AlarmToneNote.SILENCED_BY_MODE -> R.string.alarm_tone_missing_dnd
}
