package io.github.sanieldous.napreceiver.ui

import android.content.Context
import android.media.AudioManager
import androidx.compose.material3.LocalTextStyle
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
import io.github.sanieldous.napreceiver.R
import io.github.sanieldous.napreceiver.playback.MonitorMode
import kotlinx.coroutines.delay

/**
 * F23 (review of PR #281, S3): while an alarm or the test alarm sounds and its tone does not play,
 * the same sentence as on the alarm screen, here for the home screen and the test alarm in the
 * setup and the settings. At an alarm volume of zero the sentence says what helps. Nothing while
 * the tone plays. Only placed where an alarm or the test alarm sounds; it reads the flag of the
 * alarm player and the alarm volume itself, a few times a second, like the alarm screen.
 */
@Composable
internal fun AlarmToneMissingNote(
    tag: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    style: TextStyle = LocalTextStyle.current,
    textAlign: TextAlign = TextAlign.Unspecified,
) {
    val context = LocalContext.current
    val missing by produceState(readToneMissing(context)) {
        while (true) {
            value = readToneMissing(context)
            delay(REFRESH_MS)
        }
    }
    val (toneMissing, volumeZero) = missing
    if (!toneMissing) return
    Text(
        text = stringResource(if (volumeZero) R.string.alarm_tone_missing_volume_zero else R.string.alarm_tone_missing),
        color = color,
        style = style,
        textAlign = textAlign,
        modifier = modifier
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag(tag),
    )
}

/** Whether the tone is missing, and if so, whether the alarm volume is at zero. */
private fun readToneMissing(context: Context): Pair<Boolean, Boolean> {
    val missing = MonitorMode.alarmToneMissing
    return missing to (missing && alarmVolumeIsZero(context))
}

private fun alarmVolumeIsZero(context: Context): Boolean =
    runCatching { context.getSystemService(AudioManager::class.java).getStreamVolume(AudioManager.STREAM_ALARM) == 0 }.getOrDefault(false)

private const val REFRESH_MS = 250L
