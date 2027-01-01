package io.github.sanieldous.napreceiver.ui

import android.content.Context
import android.media.AudioManager
import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.sanieldous.napreceiver.BuildConfig
import io.github.sanieldous.napreceiver.R
import io.github.sanieldous.napreceiver.core.alarm.AlarmToneNote
import io.github.sanieldous.napreceiver.device.DeviceChecks
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.alarmToneNoteText
import kotlinx.coroutines.delay

/**
 * F23 (review of PR #281, S3; issue #326): while an alarm or the test alarm sounds and its tone is
 * not heard, the same sentence as on the alarm screen, here for the home screen and the test alarm
 * in the setup and the settings. Which sentence, [AlarmToneNote] decides for every place alike: a
 * mode such as "Do not disturb" that silences alarms is named (review of PR #284, S1), an alarm
 * volume of zero says what helps. Nothing while the tone plays. Only placed where an alarm or the
 * test alarm sounds; it reads the flag of the alarm player, the alarm volume and the mode itself,
 * four times a second, like the alarm screen.
 *
 * [onOpenSetting]: where the place has no other way to Android's page of the mode, a button
 * "Einstellung öffnen" stands below the sentence that names the mode, as on the alarm screen, in
 * the sentence's colour, tagged [tag] + "_open_dnd" (review of PR #357). It comes and goes with
 * that sentence.
 */
@Composable
internal fun AlarmToneMissingNote(
    tag: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    style: TextStyle = LocalTextStyle.current,
    textAlign: TextAlign = TextAlign.Unspecified,
    onOpenSetting: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val note by produceState(currentAlarmToneNote(context)) {
        while (true) {
            value = currentAlarmToneNote(context)
            delay(REFRESH_MS)
        }
    }
    val shown = note ?: return
    Text(
        text = stringResource(alarmToneNoteText(shown)),
        color = color,
        style = style,
        textAlign = textAlign,
        modifier = modifier
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag(tag),
    )
    if (onOpenSetting != null && shown == AlarmToneNote.SILENCED_BY_MODE) {
        val edge = if (color == Color.Unspecified) LocalContentColor.current else color
        OutlinedButton(
            onClick = onOpenSetting,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = edge),
            border = BorderStroke(1.dp, edge),
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag("${tag}_open_dnd"),
        ) {
            Text(stringResource(R.string.action_open_setting))
        }
    }
}

/**
 * F23: the sentence for an alarm that sounds now, as the alarm screen reads it: the flag of the
 * alarm player, the alarm volume (only asked while the tone is missing) and the mode. Only for an
 * alarm of the service or its test alarm: without one the flag is false, but a mode would still
 * be named, so the callers ask only while one sounds.
 */
internal fun currentAlarmToneNote(context: Context): AlarmToneNote? {
    // Only a debug build listens to the tests of the layout; a release always reads the phone.
    if (BuildConfig.DEBUG) AlarmToneNotes.fixedForTests?.let { return it }
    val missing = MonitorMode.alarmToneMissing
    return AlarmToneNote.of(
        toneMissing = missing,
        volumeZero = missing && alarmVolumeIsZero(context),
        silencedByMode = runCatching { DeviceChecks(context).alarmsSilencedByDnd() }.getOrDefault(false),
    )
}

/**
 * Tests of the layout of the screens (home, setup, settings): the sentence these screens show while
 * an alarm sounds, in place of what the phone says. Not read by the alarm screen, the notification
 * or the service, and never by a release build.
 */
object AlarmToneNotes {
    @Volatile
    @VisibleForTesting
    var fixedForTests: AlarmToneNote? = null
}

private fun alarmVolumeIsZero(context: Context): Boolean =
    runCatching { context.getSystemService(AudioManager::class.java).getStreamVolume(AudioManager.STREAM_ALARM) == 0 }.getOrDefault(false)

private const val REFRESH_MS = 250L
