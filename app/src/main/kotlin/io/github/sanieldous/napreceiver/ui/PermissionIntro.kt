package io.github.sanieldous.napreceiver.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.sanieldous.napreceiver.R

/** What the app asks Android for at its first start. */
enum class IntroPermission { LOCAL_NETWORK, NOTIFICATIONS }

/**
 * N5a: says why the app is about to ask, before Android shows its own prompts. Android asks only
 * twice; a prompt nobody understands is easily refused.
 */
@Composable
fun PermissionIntro(
    permissions: List<IntroPermission>,
    onContinue: () -> Unit,
    onLater: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        // Only the two buttons are an answer; a stray tap beside the dialog is none.
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("permission_intro"),
        title = { Text(stringResource(R.string.permission_intro_title)) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                Text(stringResource(R.string.permission_intro_text))
                permissions.forEach { permission ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            stringResource(
                                when (permission) {
                                    IntroPermission.LOCAL_NETWORK -> R.string.permission_intro_network_title
                                    IntroPermission.NOTIFICATIONS -> R.string.permission_intro_notifications_title
                                },
                            ),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            stringResource(
                                when (permission) {
                                    IntroPermission.LOCAL_NETWORK -> R.string.permission_intro_network_text
                                    IntroPermission.NOTIFICATIONS -> R.string.permission_intro_notifications_text
                                },
                            ),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onContinue, modifier = Modifier.testTag("permission_intro_continue")) {
                Text(stringResource(R.string.action_continue))
            }
        },
        dismissButton = {
            TextButton(onClick = onLater, modifier = Modifier.testTag("permission_intro_later")) {
                Text(stringResource(R.string.action_not_now))
            }
        },
    )
}
