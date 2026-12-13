package io.github.sanieldous.napreceiver.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.sanieldous.napreceiver.R
import io.github.sanieldous.napreceiver.core.alarm.TestAlarm
import io.github.sanieldous.napreceiver.playback.MonitorMode

/**
 * O12 (decision of 12.12.2026, issues #92 and #93): the test alarm, the same in the settings and in
 * the last step of the setup. It sounds through the service, the way of a real alarm, and is
 * acknowledged with the same words; while it sounds no screen gives way to it. It cannot start
 * while monitoring runs, and a start of monitoring ends it.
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
    val haptics = LocalHapticFeedback.current
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (sounding) {
            Text(
                stringResource(R.string.setup_alarm_sounding),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag("${tag}_sounding"),
            )
            // The button of the home screen during a real alarm, with the same words, and felt the
            // same way (issue #114).
            Button(
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                    onAcknowledge()
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp)
                    .semantics { filledButton = true }
                    .testTag("${tag}_acknowledge"),
            ) {
                Text(stringResource(R.string.action_acknowledge))
            }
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
        }
    }
}

private fun endText(how: TestAlarm.End): Int = when (how) {
    TestAlarm.End.ACKNOWLEDGED, TestAlarm.End.STOPPED -> R.string.setup_alarm_acknowledged
    TestAlarm.End.BY_ITSELF -> R.string.setup_alarm_ended_by_itself
    TestAlarm.End.MONITORING_STARTED -> R.string.test_alarm_ended_monitoring
    TestAlarm.End.NOT_STARTED -> R.string.test_alarm_not_started
}
