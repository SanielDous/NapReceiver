package io.github.sanieldous.napreceiver.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.sanieldous.napreceiver.R
import io.github.sanieldous.napreceiver.core.camera.CameraList

/**
 * Issue #250, F1a: a stored camera as the list and the choice show it: its name, and below it the
 * host of its main address, so that two cameras of the same name can be told apart. Never the
 * sign-in, the port or the path. [credentialsLost]: its password has to be entered again (F4).
 */
@Immutable
data class CameraChoice(val id: String, val name: String, val host: String, val credentialsLost: Boolean = false)

/**
 * Issue #250, F1a: the page "Cameras", opened by the camera symbol of the home screen when two or
 * more cameras are stored. One row per camera in the order they were added, the camera in use
 * marked; a tap opens its page, where it is changed or deleted. "Add camera" opens the assistant;
 * locked while monitoring runs and once [CameraList.MAX] cameras are stored, with the reason.
 * While an alarm sounds the button to acknowledge it stands at the top, as on the camera screen:
 * the camera symbol stays within reach during an alarm (F8), and nothing stands in front of it.
 */
@Composable
fun CamerasScreen(
    cameras: List<CameraChoice>,
    inUseId: String?,
    monitoring: Boolean,
    onOpen: (String) -> Unit,
    onAdd: () -> Unit,
    onBack: () -> Unit,
    alarmSounding: Boolean = false,
    onAcknowledge: () -> Unit = {},
    leaving: Boolean = false,
) {
    // Android's back is the predictive back of AppScreen, as for the settings and the log (S7 of
    // the review of #251): a handler of its own here would take the preview away.
    val haptics = LocalHapticFeedback.current
    val full = !CameraList.canAdd(cameras.size)
    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .testTag("cameras_screen"),
        topBar = {
            Column(modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
                ScreenTopBar(title = stringResource(R.string.cameras_title), onBack = onBack, backTag = "cameras_back")
                if (alarmSounding) {
                    Button(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                            onAcknowledge()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
                        modifier = Modifier
                            .formColumn()
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .padding(bottom = 8.dp)
                            .heightIn(min = 64.dp)
                            .testTag("cameras_acknowledge"),
                    ) {
                        Text(stringResource(R.string.action_acknowledge))
                    }
                }
            }
        },
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .formColumn()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text(
                stringResource(R.string.cameras_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Column(Modifier.testTag("cameras_list")) {
                cameras.forEachIndexed { index, camera ->
                    if (index > 0) HorizontalDivider()
                    CameraRow(camera, inUse = camera.id == inUseId, monitoring = monitoring, onOpen = { onOpen(camera.id) })
                }
            }
            OutlinedButton(
                onClick = onAdd,
                enabled = !monitoring && !full && !leaving,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("cameras_add"),
            ) {
                Text(stringResource(R.string.action_add_camera))
            }
            when {
                monitoring -> Text(
                    stringResource(R.string.camera_locked_while_monitoring),
                    color = NapTheme.extended.warning,
                    modifier = Modifier.testTag("cameras_locked"),
                )
                full -> Text(
                    stringResource(R.string.cameras_limit_reached, CameraList.MAX),
                    color = NapTheme.extended.warning,
                    modifier = Modifier.testTag("cameras_limit"),
                )
            }
        }
    }
}

/**
 * One camera of the list: name, host, and what the user should know. One element for TalkBack,
 * read in that order; a tap opens the page of the camera.
 */
@Composable
private fun CameraRow(camera: CameraChoice, inUse: Boolean, monitoring: Boolean, onOpen: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.cameras_open_label), onClick = onOpen)
            .padding(vertical = 8.dp)
            .testTag("cameras_row_${camera.id}"),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(camera.name, style = MaterialTheme.typography.titleMedium)
            if (camera.host.isNotEmpty()) {
                Text(
                    camera.host,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("cameras_host"),
                )
            }
            if (inUse) {
                Text(
                    stringResource(if (monitoring) R.string.cameras_monitored else R.string.cameras_in_use),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("cameras_in_use"),
                )
            }
            if (camera.credentialsLost) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        painterResource(R.drawable.ic_warning),
                        contentDescription = null,
                        tint = NapTheme.extended.warning,
                        modifier = Modifier
                            .padding(end = 4.dp)
                            .size(16.dp),
                    )
                    Text(
                        stringResource(R.string.cameras_credentials_lost),
                        style = MaterialTheme.typography.bodySmall,
                        color = NapTheme.extended.warning,
                    )
                }
            }
        }
    }
}

/**
 * Issue #250, F1a: the choice of the camera from the state card of the home screen, with two or
 * more cameras and monitoring off. One tap chooses and closes; the start button then starts that
 * camera. The camera in use is marked; name and host on each row, as in the list.
 */
@Composable
internal fun CameraChooser(cameras: List<CameraChoice>, selectedId: String?, onChoose: (String) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("home_camera_chooser"),
        title = { Text(stringResource(R.string.home_choose_camera_title)) },
        text = {
            Column(
                modifier = Modifier
                    .selectableGroup()
                    .verticalScroll(rememberScrollState()),
            ) {
                cameras.forEach { camera ->
                    val chosen = camera.id == selectedId
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .selectable(selected = chosen, role = Role.RadioButton, onClick = { onChoose(camera.id) })
                            .testTag("home_choose_${camera.id}"),
                    ) {
                        RadioButton(selected = chosen, onClick = null)
                        Column(
                            Modifier
                                .weight(1f)
                                .padding(start = 12.dp),
                        ) {
                            Text(camera.name, style = MaterialTheme.typography.bodyLarge)
                            if (camera.host.isNotEmpty()) {
                                Text(camera.host, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (camera.credentialsLost) {
                                Text(stringResource(R.string.cameras_credentials_lost), style = MaterialTheme.typography.bodySmall, color = NapTheme.extended.warning)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("home_choose_cancel")) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}
