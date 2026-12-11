package io.github.sanieldous.napreceiver.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import io.github.sanieldous.napreceiver.R
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.CameraProblem
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.settings.CameraSettings

/**
 * F1, F2: set up or change the camera. Everything that belongs to the camera is on this screen
 * (S6). While monitoring runs the camera cannot be changed, so that what is monitored and what is
 * shown here never differ.
 */
@Composable
fun CameraScreen(
    camera: Camera?,
    newId: () -> String,
    credentialsLost: Boolean,
    monitoring: Boolean,
    busy: Boolean,
    saveFailed: Boolean,
    onSave: (Camera) -> Unit,
    onDelete: (Camera) -> Unit,
    onBack: () -> Unit,
) {
    // One id for the whole visit, so that saving twice cannot create two cameras.
    val id = rememberSaveable { camera?.id ?: newId() }
    var name by rememberSaveable { mutableStateOf(camera?.settings?.name.orEmpty()) }
    // F4: credentials do not go into the saved state of the screen, and an address can hold some.
    // The activity handles rotation and similar changes itself, so nothing typed is lost by them.
    var mainUrl by remember { mutableStateOf(camera?.settings?.mainUrl.orEmpty()) }
    var backgroundUrl by remember { mutableStateOf(camera?.settings?.backgroundUrl.orEmpty()) }
    var user by remember { mutableStateOf(camera?.credentials?.user.orEmpty()) }
    var password by remember { mutableStateOf(camera?.credentials?.password.orEmpty()) }
    var problems by remember { mutableStateOf(emptySet<CameraProblem>()) }
    var confirmDelete by remember { mutableStateOf(false) }

    fun edited(): Camera = Camera(
        id = id,
        settings = (camera?.settings ?: CameraSettings(name = "", mainUrl = "")).copy(
            name = name.trim(),
            mainUrl = mainUrl.trim(),
            backgroundUrl = backgroundUrl.trim(),
        ),
        credentials = Credentials(user, password),
    )

    Scaffold(modifier = Modifier.fillMaxSize()) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                stringResource(if (camera == null) R.string.camera_title_new else R.string.camera_title_edit),
                style = MaterialTheme.typography.titleLarge,
            )
            if (monitoring) {
                Text(stringResource(R.string.camera_locked_while_monitoring), color = MaterialTheme.colorScheme.error)
            }
            if (credentialsLost) {
                Text(stringResource(R.string.camera_credentials_lost), color = MaterialTheme.colorScheme.error)
            }

            Field(
                value = name,
                onChange = { name = it },
                label = R.string.field_camera_name,
                tag = "camera_name",
                error = R.string.camera_problem_name.takeIf { CameraProblem.NAME_MISSING in problems },
            )
            Field(
                value = mainUrl,
                onChange = { mainUrl = it },
                label = R.string.field_url,
                tag = "camera_main_url",
                placeholder = "rtsp://192.0.2.10:554/stream1",
                keyboard = KeyboardType.Uri,
                error = R.string.camera_problem_main_url.takeIf { CameraProblem.MAIN_URL_INVALID in problems },
            )
            Field(
                value = backgroundUrl,
                onChange = { backgroundUrl = it },
                label = R.string.field_background_url,
                tag = "camera_background_url",
                placeholder = "rtsp://192.0.2.10:554/stream2",
                keyboard = KeyboardType.Uri,
                hint = R.string.camera_background_hint,
                error = R.string.camera_problem_background_url
                    .takeIf { CameraProblem.BACKGROUND_URL_INVALID in problems },
            )
            Field(
                value = user,
                onChange = { user = it },
                label = R.string.field_user,
                tag = "camera_user",
                keyboard = KeyboardType.Email,
            )
            Field(
                value = password,
                onChange = { password = it },
                label = R.string.field_password,
                tag = "camera_password",
                keyboard = KeyboardType.Password,
                secret = true,
                hint = R.string.camera_password_hint,
            )

            if (saveFailed) {
                Text(stringResource(R.string.camera_save_failed), color = MaterialTheme.colorScheme.error)
            }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = {
                        val result = edited()
                        problems = result.problems()
                        if (problems.isEmpty()) onSave(result)
                    },
                    enabled = !monitoring && !busy,
                    modifier = Modifier.testTag("camera_save"),
                ) {
                    Text(stringResource(R.string.action_save))
                }
                OutlinedButton(onClick = onBack, modifier = Modifier.testTag("camera_back")) {
                    Text(stringResource(R.string.action_back))
                }
            }
            if (camera != null) {
                TextButton(
                    onClick = { confirmDelete = true },
                    enabled = !monitoring && !busy,
                    modifier = Modifier.testTag("camera_delete"),
                ) {
                    Text(stringResource(R.string.action_delete_camera), color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }

    if (confirmDelete && camera != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.camera_delete_title)) },
            text = { Text(stringResource(R.string.camera_delete_text, camera.settings.name)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        onDelete(camera)
                    },
                    modifier = Modifier.testTag("camera_delete_confirm"),
                ) {
                    Text(stringResource(R.string.action_delete_camera))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}

@Composable
private fun Field(
    value: String,
    onChange: (String) -> Unit,
    label: Int,
    tag: String,
    placeholder: String? = null,
    keyboard: KeyboardType = KeyboardType.Text,
    secret: Boolean = false,
    hint: Int? = null,
    error: Int? = null,
) {
    val support = error ?: hint
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(stringResource(label)) },
        placeholder = placeholder?.let { text -> { Text(text) } },
        supportingText = support?.let { id -> { Text(stringResource(id)) } },
        isError = error != null,
        singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        // Nothing typed here is ordinary text: no autocorrect, no capital letters.
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            keyboardType = keyboard,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(tag),
    )
}
