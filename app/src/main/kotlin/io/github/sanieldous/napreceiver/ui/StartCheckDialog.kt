package io.github.sanieldous.napreceiver.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.sanieldous.napreceiver.R
import io.github.sanieldous.napreceiver.core.start.StartProblem

/**
 * F27 to F29 and N5a: what stands in the way of a safe night, shown before monitoring starts.
 * Each problem says what follows from it and, where the app can help, offers the way out.
 */
@Composable
fun StartCheckDialog(
    problems: List<StartProblem>,
    onFix: (StartProblem) -> Unit,
    onStart: () -> Unit,
    onCancel: () -> Unit,
) {
    val blocked = problems.any { it.blocking }
    AlertDialog(
        onDismissRequest = onCancel,
        modifier = Modifier.testTag("start_check"),
        title = { Text(stringResource(if (problems.isEmpty()) R.string.start_check_title_fine else R.string.start_check_title)) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                if (problems.isEmpty()) Text(stringResource(R.string.start_check_fine))
                problems.forEach { problem ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            stringResource(title(problem)),
                            style = MaterialTheme.typography.titleSmall,
                            color = if (problem.blocking) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                        )
                        Text(stringResource(text(problem)), style = MaterialTheme.typography.bodySmall)
                        fixLabel(problem)?.let { label ->
                            OutlinedButton(
                                onClick = { onFix(problem) },
                                modifier = Modifier.testTag("start_check_fix_${problem.name}"),
                            ) {
                                Text(stringResource(label))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onStart,
                enabled = !blocked,
                modifier = Modifier.testTag("start_check_start"),
            ) {
                Text(stringResource(if (problems.isEmpty()) R.string.action_start else R.string.action_start_anyway))
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel, modifier = Modifier.testTag("start_check_cancel")) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}

private fun title(problem: StartProblem): Int = when (problem) {
    StartProblem.LOCAL_NETWORK_DENIED -> R.string.start_problem_local_network_title
    StartProblem.ALARM_VOLUME_OFF -> R.string.start_problem_alarm_volume_title
    StartProblem.ALARM_VOLUME_LOW -> R.string.start_problem_alarm_volume_low_title
    StartProblem.NOTIFICATIONS_DENIED -> R.string.start_problem_notifications_title
    StartProblem.FULL_SCREEN_DENIED -> R.string.start_problem_full_screen_title
    StartProblem.MEDIA_VOLUME_LOW -> R.string.start_problem_volume_title
    StartProblem.BLUETOOTH_OUTPUT -> R.string.start_problem_bluetooth_title
    StartProblem.BATTERY_OPTIMIZED -> R.string.start_problem_optimized_title
    StartProblem.BATTERY_LOW -> R.string.start_problem_battery_title
}

private fun text(problem: StartProblem): Int = when (problem) {
    StartProblem.LOCAL_NETWORK_DENIED -> R.string.start_problem_local_network_text
    StartProblem.ALARM_VOLUME_OFF -> R.string.start_problem_alarm_volume_text
    StartProblem.ALARM_VOLUME_LOW -> R.string.start_problem_alarm_volume_low_text
    StartProblem.NOTIFICATIONS_DENIED -> R.string.start_problem_notifications_text
    StartProblem.FULL_SCREEN_DENIED -> R.string.start_problem_full_screen_text
    StartProblem.MEDIA_VOLUME_LOW -> R.string.start_problem_volume_text
    StartProblem.BLUETOOTH_OUTPUT -> R.string.start_problem_bluetooth_text
    StartProblem.BATTERY_OPTIMIZED -> R.string.start_problem_optimized_text
    StartProblem.BATTERY_LOW -> R.string.start_problem_battery_text
}

private fun fixLabel(problem: StartProblem): Int? = when (problem) {
    StartProblem.LOCAL_NETWORK_DENIED, StartProblem.NOTIFICATIONS_DENIED -> R.string.action_allow
    StartProblem.MEDIA_VOLUME_LOW, StartProblem.ALARM_VOLUME_OFF, StartProblem.ALARM_VOLUME_LOW -> R.string.action_raise_volume
    StartProblem.BATTERY_OPTIMIZED, StartProblem.FULL_SCREEN_DENIED -> R.string.action_open_setting
    StartProblem.BLUETOOTH_OUTPUT, StartProblem.BATTERY_LOW -> null
}
