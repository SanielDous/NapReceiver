package io.github.sanieldous.napreceiver.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.sanieldous.napreceiver.R
import io.github.sanieldous.napreceiver.core.alarm.TestAlarm
import io.github.sanieldous.napreceiver.playback.MonitorMode

/**
 * O12 (decision of 12.12.2026, issues #92 and #93): the test alarm in the settings. It sounds
 * through the service, the way of a real alarm, and is acknowledged with the same words; while it
 * sounds no screen gives way to it. It cannot start while monitoring runs, and a start of
 * monitoring ends it. The last page of the setup lays the same parts out as a page of its own
 * (issue #114): its button to acknowledge is [AcknowledgeTestAlarmButton] and its note on the end
 * [endText], the same as here.
 *
 * [primary]: the start button is the one filled button of the screen. [tag] begins the test tags.
 */
@Composable
internal fun TestAlarmControls(
    sounding: Boolean,
    ended: MonitorMode.TestAlarmEnded?,
    monitoring: Boolean,
    repeatMinutes: Int,
    primary: Boolean,
    tag: String,
    onStart: () -> Unit,
    onAcknowledge: () -> Unit,
) {
    // Only an end after this screen opened is said here; an old one belongs to another visit.
    val endsBefore = remember { ended?.number ?: 0 }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (sounding) {
            Text(
                stringResource(R.string.setup_alarm_sounding),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag("${tag}_sounding"),
            )
            // F23: the same sentence as on the alarm screen while the tone of the test does not play.
            AlarmToneMissingNote(tag = "${tag}_tone_missing", color = NapTheme.extended.warning)
            AcknowledgeTestAlarmButton(
                tag = "${tag}_acknowledge",
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { filledButton = true },
                onAcknowledge = onAcknowledge,
            )
            Text(stringResource(R.string.setup_alarm_how_to_stop, repeatMinutes))
            return@Column
        }
        val modifier = Modifier
            .heightIn(min = 48.dp)
            .semantics { filledButton = primary }
            .testTag("${tag}_start")
        if (primary) {
            Button(onClick = onStart, enabled = !monitoring, modifier = modifier) {
                Text(stringResource(R.string.action_start_test_alarm))
            }
        } else {
            OutlinedButton(onClick = onStart, enabled = !monitoring, modifier = modifier) {
                Text(stringResource(R.string.action_start_test_alarm))
            }
        }
        if (monitoring) {
            Text(stringResource(R.string.setup_alarm_not_while_monitoring), modifier = Modifier.testTag("${tag}_locked"))
        }
        ended?.takeIf { it.number > endsBefore }?.let { end ->
            Text(
                stringResource(endText(end.how)),
                modifier = Modifier
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag("${tag}_note"),
            )
            // F23: a test whose tone did not play when it ended says so; that is what it is for.
            toneEndText(end.tone)?.let { text ->
                Text(
                    stringResource(text),
                    color = NapTheme.extended.warning,
                    modifier = Modifier
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag("${tag}_tone_note"),
                )
            }
        }
    }
}

/**
 * "Acknowledge alarm" for the test alarm, wherever it stands: the button of the home screen during
 * a real alarm, with the same words, in the error colour, and felt the same way (issue #114).
 * [compact] for a bar, otherwise as tall as a thumb finds it at once. A tap while [ready] says no
 * does nothing, not even vibrate; the button looks the same.
 */
@Composable
internal fun AcknowledgeTestAlarmButton(
    tag: String,
    onAcknowledge: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    ready: () -> Boolean = { true },
) {
    val haptics = LocalHapticFeedback.current
    Button(
        onClick = {
            if (ready()) {
                haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                onAcknowledge()
            }
        },
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.error,
            contentColor = MaterialTheme.colorScheme.onError,
        ),
        modifier = modifier
            .heightIn(min = if (compact) 48.dp else 64.dp)
            .testTag(tag),
    ) {
        Icon(painterResource(R.drawable.ic_alarm), contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.action_acknowledge), textAlign = TextAlign.Center)
    }
}

/** How a test alarm ended, in the words of the screen it was started from. */
internal fun endText(how: TestAlarm.End): Int = when (how) {
    TestAlarm.End.ACKNOWLEDGED, TestAlarm.End.STOPPED -> R.string.setup_alarm_acknowledged
    TestAlarm.End.BY_ITSELF -> R.string.setup_alarm_ended_by_itself
    TestAlarm.End.MONITORING_STARTED -> R.string.test_alarm_ended_monitoring
    TestAlarm.End.NOT_STARTED -> R.string.test_alarm_not_started
}

/** F23: what the tone of a test alarm did when it ended, in words; null when it played. */
internal fun toneEndText(tone: TestAlarm.ToneAtEnd): Int? = when (tone) {
    TestAlarm.ToneAtEnd.PLAYING -> null
    TestAlarm.ToneAtEnd.NEVER_PLAYED -> R.string.test_alarm_tone_never_played
    TestAlarm.ToneAtEnd.STOPPED_PLAYING -> R.string.test_alarm_tone_stopped
    TestAlarm.ToneAtEnd.VOLUME_OFF -> R.string.test_alarm_tone_volume_zero
    TestAlarm.ToneAtEnd.SILENCED_BY_MODE -> R.string.test_alarm_tone_silenced_by_mode
}
