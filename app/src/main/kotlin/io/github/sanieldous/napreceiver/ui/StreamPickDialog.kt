package io.github.sanieldous.napreceiver.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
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
import io.github.sanieldous.napreceiver.core.camera.StreamOffer
import io.github.sanieldous.napreceiver.core.discovery.PickedAddress
import io.github.sanieldous.napreceiver.discovery.FoundStream
import io.github.sanieldous.napreceiver.discovery.StreamKind
import io.github.sanieldous.napreceiver.discovery.StreamsResult

/**
 * F37: the streams a camera offers, asked through ONVIF or the usual paths with the user name and password typed on
 * the camera screen. The user picks the main stream and, if wanted, the background stream.
 */
@Composable
fun StreamPickDialog(
    load: suspend () -> StreamsResult,
    currentMain: String,
    currentBackground: String,
    onApply: (main: String, background: String) -> Unit,
    onAllowLocalNetwork: () -> Unit,
    onClose: () -> Unit,
    // Issue #132: what the last check proved of these streams, by address. The choice stays free.
    marks: Map<String, StreamMark> = emptyMap(),
) {
    var result by remember { mutableStateOf<StreamsResult?>(null) }
    var main by remember { mutableStateOf("") }
    var background by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        // F4b, review of PR #276 (S2): the camera names its streams as rtsp://; for a camera entered
        // with rtsps:// the encrypted address of the same stream is kept.
        val current = listOf(currentMain, currentBackground)
        val loaded = load().let { answer ->
            if (answer is StreamsResult.Found) answer.copy(streams = answer.streams.map { it.copy(url = PickedAddress.keepingEncryption(it.url, current)) }) else answer
        }
        if (loaded is StreamsResult.Found) {
            val urls = loaded.streams.map { it.url }
            // The largest picture for watching, the smallest for listening in the background.
            // A stream that does not tell its size is not chosen for the user.
            val bySize = loaded.streams.filter { it.width > 0 && it.height > 0 }.sortedByDescending { it.width.toLong() * it.height }
            // What is already typed stays chosen, also "no background stream" beside a main stream.
            main = currentMain.takeIf { it in urls } ?: bySize.firstOrNull()?.url ?: urls.first()
            background = when {
                currentBackground in urls -> currentBackground
                currentMain in urls -> ""
                else -> (bySize.lastOrNull() ?: loaded.streams.firstOrNull { it.kind == StreamKind.SMALL })?.url?.takeIf { it != main }.orEmpty()
            }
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
                        // F4b: never a silent step from rtsps:// to rtsp://.
                        if (PickedAddress.plainBeside(current.streams.map { it.url }, listOf(currentMain, currentBackground))) {
                            Text(
                                stringResource(R.string.camera_streams_unencrypted),
                                color = NapTheme.extended.warning,
                                modifier = Modifier.testTag("camera_streams_unencrypted"),
                            )
                        }
                        Text(stringResource(R.string.camera_streams_main), style = MaterialTheme.typography.titleSmall)
                        current.streams.forEach { stream ->
                            StreamRow(stream.label(), stream.url, marks[stream.url], selected = main == stream.url, tag = "camera_streams_main_${stream.url}") {
                                main = stream.url
                            }
                        }
                        Text(stringResource(R.string.camera_streams_background), style = MaterialTheme.typography.titleSmall)
                        StreamRow(
                            stringResource(R.string.camera_streams_no_background),
                            "",
                            null,
                            selected = background.isEmpty(),
                            tag = "camera_streams_background_none",
                        ) { background = "" }
                        current.streams.forEach { stream ->
                            StreamRow(
                                stream.label(),
                                stream.url,
                                marks[stream.url],
                                selected = background == stream.url,
                                tag = "camera_streams_background_${stream.url}",
                            ) { background = stream.url }
                        }
                    }

                    StreamsResult.SignInRefused -> Problem(R.string.camera_streams_refused, "camera_streams_refused")
                    StreamsResult.NoAnswer -> Problem(R.string.camera_streams_none, "camera_streams_none")
                    StreamsResult.OutsideHomeNetwork -> Problem(R.string.camera_streams_outside, "camera_streams_outside")
                    StreamsResult.SignInMissing -> Problem(R.string.camera_streams_sign_in_missing, "camera_streams_sign_in_missing")
                    StreamsResult.NoWifi -> Problem(R.string.camera_search_no_wifi, "camera_streams_no_wifi")
                    StreamsResult.ThroughVpn -> Problem(R.string.camera_search_through_vpn, "camera_streams_through_vpn")
                    StreamsResult.HotspotBehindVpn -> Problem(R.string.camera_hotspot_behind_vpn, "camera_streams_hotspot_behind_vpn")
                    StreamsResult.PermissionMissing -> {
                        Problem(R.string.camera_local_network_permission, "camera_streams_permission")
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
    val kind = when (kind) {
        StreamKind.LARGE -> stringResource(R.string.camera_streams_kind_large)
        StreamKind.SMALL -> stringResource(R.string.camera_streams_kind_small)
        null -> ""
    }
    return listOf(name, size, kind).filter { it.isNotEmpty() }.joinToString(", ").ifEmpty { stringResource(R.string.camera_streams_unnamed) }
}

@Composable
private fun StreamRow(label: String, url: String, mark: StreamMark?, selected: Boolean, tag: String, onSelect: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            // UI review O3: 48 dp to tap also for a row of one line, as the rows stand close.
            .heightIn(min = 48.dp)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .testTag(tag),
    ) {
        RadioButton(selected = selected, onClick = null)
        Column {
            Text(label)
            if (url.isNotEmpty()) Text(url, style = MaterialTheme.typography.bodySmall)
            // Information, not a warning: the user may still choose it.
            if (mark != null) {
                Text(
                    if (mark.passed) {
                        stringResource(R.string.camera_streams_proven)
                    } else {
                        stringResource(R.string.camera_streams_skipped, stringResource(mark.skipReason ?: R.string.camera_check_skip_unreadable))
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("camera_streams_mark"),
                )
            }
        }
    }
}

@Composable
private fun Problem(text: Int, tag: String) {
    Text(stringResource(text), color = NapTheme.extended.warning, modifier = Modifier.testTag(tag))
}

/**
 * Issue #132: a stream as the check names it: its name and picture size, else the path of its
 * address (never the sign-in, which is not part of the path).
 */
@Composable
internal fun offerLabel(offer: StreamOffer): String {
    val size = if (offer.width > 0 && offer.height > 0) stringResource(R.string.camera_streams_size, offer.width, offer.height) else ""
    val unnamed = stringResource(R.string.camera_streams_unnamed)
    val named = listOf(offer.name, size).filter { it.isNotEmpty() }.joinToString(" ")
    return named.ifEmpty { pathOf(offer.url).ifEmpty { unnamed } }
}

/** The path of an RTSP address, without host, sign-in or query. */
internal fun pathOf(url: String): String {
    val rest = url.substringAfter("://", "").substringAfter('/', "")
    return rest.substringBefore('?').substringBefore('#').takeIf { it.isNotEmpty() }?.let { "/$it" }.orEmpty()
}
