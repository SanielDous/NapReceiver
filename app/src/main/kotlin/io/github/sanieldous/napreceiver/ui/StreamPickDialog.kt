package io.github.sanieldous.napreceiver.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.sanieldous.napreceiver.R
import io.github.sanieldous.napreceiver.discovery.FoundStream
import io.github.sanieldous.napreceiver.discovery.StreamsResult

/**
 * F37: the streams a camera offers, asked through ONVIF with the user name and password typed on
 * the camera screen. The user picks the main stream and, if wanted, the background stream.
 */
@Composable
fun StreamPickDialog(
    load: suspend () -> StreamsResult,
    onApply: (main: String, background: String) -> Unit,
    onAllowLocalNetwork: () -> Unit,
    onClose: () -> Unit,
) {
    var result by remember { mutableStateOf<StreamsResult?>(null) }
    var main by remember { mutableStateOf("") }
    var background by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        val loaded = load()
        if (loaded is StreamsResult.Found) {
            // The largest picture for watching, the smallest for listening in the background.
            val bySize = loaded.streams.sortedByDescending { it.width.toLong() * it.height }
            main = bySize.first().url
            background = bySize.last().url.takeIf { it != main }.orEmpty()
        }
        result = loaded
    }

    val found = result as? StreamsResult.Found
    AlertDialog(
        onDismissRequest = onClose,
        modifier = Modifier.testTag("camera_streams"),
        title = { Text(stringResource(R.string.camera_streams_title)) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                when (val current = result) {
                    null -> {
                        Text(stringResource(R.string.camera_streams_running))
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }

                    is StreamsResult.Found -> {
                        Text(stringResource(R.string.camera_streams_main), style = MaterialTheme.typography.titleSmall)
                        current.streams.forEach { stream ->
                            StreamRow(stream.label(), stream.url, selected = main == stream.url, tag = "camera_streams_main_${stream.url}") {
                                main = stream.url
                            }
                        }
                        Text(stringResource(R.string.camera_streams_background), style = MaterialTheme.typography.titleSmall)
                        StreamRow(
                            stringResource(R.string.camera_streams_no_background),
                            "",
                            selected = background.isEmpty(),
                            tag = "camera_streams_background_none",
                        ) { background = "" }
                        current.streams.forEach { stream ->
                            StreamRow(
                                stream.label(),
                                stream.url,
                                selected = background == stream.url,
                                tag = "camera_streams_background_${stream.url}",
                            ) { background = stream.url }
                        }
                    }

                    StreamsResult.SignInRefused -> Problem(R.string.camera_streams_refused, "camera_streams_refused")
                    StreamsResult.NoAnswer -> Problem(R.string.camera_streams_none, "camera_streams_none")
                    StreamsResult.NoWifi -> Problem(R.string.camera_search_no_wifi, "camera_streams_no_wifi")
                    StreamsResult.PermissionMissing -> {
                        Problem(R.string.cause_local_network_permission, "camera_streams_permission")
                        OutlinedButton(onClick = onAllowLocalNetwork) { Text(stringResource(R.string.action_allow)) }
                    }
                }
            }
        },
        confirmButton = {
            if (found != null) {
                TextButton(
                    onClick = { onApply(main, background) },
                    enabled = main.isNotEmpty(),
                    modifier = Modifier.testTag("camera_streams_apply"),
                ) {
                    Text(stringResource(R.string.action_use_streams))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onClose, modifier = Modifier.testTag("camera_streams_close")) {
                Text(stringResource(if (found != null) R.string.action_cancel else R.string.action_close))
            }
        },
    )
}

@Composable
private fun FoundStream.label(): String {
    val size = if (width > 0 && height > 0) stringResource(R.string.camera_streams_size, width, height) else ""
    return listOf(name, size).filter { it.isNotEmpty() }.joinToString(", ").ifEmpty { stringResource(R.string.camera_streams_unnamed) }
}

@Composable
private fun StreamRow(label: String, url: String, selected: Boolean, tag: String, onSelect: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .testTag(tag),
    ) {
        RadioButton(selected = selected, onClick = null)
        Column {
            Text(label)
            if (url.isNotEmpty()) Text(url, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun Problem(text: Int, tag: String) {
    Text(stringResource(text), color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag(tag))
}
