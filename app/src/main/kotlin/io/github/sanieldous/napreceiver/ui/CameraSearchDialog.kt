package io.github.sanieldous.napreceiver.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.sanieldous.napreceiver.R
import io.github.sanieldous.napreceiver.core.discovery.FoundCamera
import io.github.sanieldous.napreceiver.discovery.SearchProblem
import io.github.sanieldous.napreceiver.discovery.SearchState
import kotlinx.coroutines.flow.Flow

/**
 * 5.8: the list of cameras found in the home network. The search starts when the dialog opens,
 * shows hits at once and ends by itself (F39). It only runs while the dialog is open (F40).
 */
@Composable
fun CameraSearchDialog(
    search: () -> Flow<SearchState>,
    onPick: (FoundCamera) -> Unit,
    onAllowLocalNetwork: () -> Unit,
    onClose: () -> Unit,
) {
    var run by remember { mutableIntStateOf(0) }
    var state by remember { mutableStateOf(SearchState()) }
    LaunchedEffect(run) {
        state = SearchState()
        search().collect { state = it }
    }

    AlertDialog(
        onDismissRequest = onClose,
        modifier = Modifier.testTag("camera_search"),
        title = { Text(stringResource(R.string.camera_search_title)) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                if (!state.finished) {
                    Text(stringResource(R.string.camera_search_running))
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                when (state.problem) {
                    SearchProblem.NO_WIFI ->
                        Text(stringResource(R.string.camera_search_no_wifi), color = NapTheme.extended.warning)

                    SearchProblem.THROUGH_VPN -> Text(
                        stringResource(R.string.camera_search_through_vpn),
                        color = NapTheme.extended.warning,
                        modifier = Modifier.testTag("camera_search_through_vpn"),
                    )

                    SearchProblem.HOTSPOT_BEHIND_VPN -> Text(
                        stringResource(R.string.camera_hotspot_behind_vpn),
                        color = NapTheme.extended.warning,
                        modifier = Modifier.testTag("camera_hotspot_behind_vpn"),
                    )

                    SearchProblem.PERMISSION_MISSING -> {
                        Text(stringResource(R.string.camera_local_network_permission), color = NapTheme.extended.warning)
                        OutlinedButton(onClick = onAllowLocalNetwork) { Text(stringResource(R.string.action_allow)) }
                    }

                    null -> if (state.finished && state.cameras.isEmpty()) {
                        Text(stringResource(R.string.camera_search_nothing), modifier = Modifier.testTag("camera_search_nothing"))
                    }
                }
                // Beside a Wi-Fi: the search ran there and not in the hotspot.
                if (state.finished && state.hotspotBehindVpn) {
                    Text(
                        stringResource(R.string.camera_hotspot_behind_vpn),
                        color = NapTheme.extended.warning,
                        modifier = Modifier.testTag("camera_hotspot_behind_vpn"),
                    )
                }
                state.cameras.forEach { camera ->
                    HorizontalDivider()
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.Button) { onPick(camera) }
                            .padding(vertical = 8.dp)
                            .testTag("camera_search_result_${camera.host}"),
                    ) {
                        Text(
                            listOf(camera.name, camera.model).filter { it.isNotEmpty() }.distinct().joinToString(", ")
                                .ifEmpty { stringResource(R.string.camera_search_unnamed) },
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(camera.host, style = MaterialTheme.typography.bodyMedium)
                        if (camera.rtspPorts.isEmpty()) {
                            Text(stringResource(R.string.camera_search_no_port), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                if (state.finished && state.cameras.isNotEmpty()) {
                    HorizontalDivider()
                    Text(stringResource(R.string.camera_search_pick), style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            if (state.finished) {
                TextButton(onClick = { run++ }, modifier = Modifier.testTag("camera_search_again")) {
                    Text(stringResource(R.string.action_search_again))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onClose, modifier = Modifier.testTag("camera_search_close")) {
                Text(stringResource(R.string.action_close))
            }
        },
    )
}
