package io.github.sanieldous.napreceiver.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import io.github.sanieldous.napreceiver.R
import io.github.sanieldous.napreceiver.core.discovery.PickedAddress
import io.github.sanieldous.napreceiver.core.discovery.FoundCamera
import io.github.sanieldous.napreceiver.discovery.SearchState
import io.github.sanieldous.napreceiver.discovery.StreamsResult
import kotlinx.coroutines.flow.Flow
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.CameraProblem
import io.github.sanieldous.napreceiver.core.camera.ConnectionFailure
import io.github.sanieldous.napreceiver.core.camera.ConnectionTestResult
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.camera.TrackKind
import io.github.sanieldous.napreceiver.core.settings.CameraSettings
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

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
    onTest: suspend (String) -> ConnectionTestResult,
    onTestAudioOnly: suspend (String) -> ConnectionTestResult,
    onAllowLocalNetwork: () -> Unit,
    onSearch: () -> Flow<SearchState>,
    onFindStreams: suspend (host: String, port: Int, announced: List<String>, user: String, password: String) -> StreamsResult,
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
    // A stored camera that cannot be used says why at once, e.g. an address refused since it was saved.
    var problems by remember { mutableStateOf(camera?.problems().orEmpty()) }
    var confirmDelete by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    // F37: what the search knows about the camera that was picked, for the question about its streams.
    var picked by remember { mutableStateOf<FoundCamera?>(null) }
    // F38: the id the camera can be found again by. It belongs to the address it was read at.
    var deviceId by remember { mutableStateOf(camera?.settings?.deviceId) }
    var pickingStreams by remember { mutableStateOf(false) }
    var pickedNote by remember { mutableStateOf<Int?>(null) }
    var backgroundNote by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var testResults by remember { mutableStateOf(emptyList<Pair<Int, ConnectionTestResult>>()) }
    // Kept like the addresses it belongs to: restored state must never pair it with other addresses.
    var audioOnly by remember { mutableStateOf(camera?.settings?.audioOnlyInBackground ?: false) }
    var audioOnlyTesting by remember { mutableStateOf(false) }
    var audioOnlyNote by remember { mutableStateOf<AudioOnlyNote?>(null) }
    // Where a check of the fields found problems last, so that the line stands next to that button.
    var checkedAt by remember { mutableStateOf<CheckedAt?>(null) }
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    // Where each field stands in the scrolling column, to bring the first one with an error into view.
    // Only read in click handlers, so a plain map: writing it during layout recomposes nothing.
    val fieldTops = remember { HashMap<CameraProblem, Int>() }
    val fieldMargin = with(LocalDensity.current) { 16.dp.roundToPx() }

    /**
     * Shows the [shown] problems after a check at [at]. If some of them [block] what was tapped, the
     * screen scrolls to the first field in error and a line next to the button points there (true:
     * nothing blocks).
     */
    fun checked(shown: Set<CameraProblem>, block: Set<CameraProblem>, at: CheckedAt): Boolean {
        problems = shown
        if (block.isEmpty()) {
            // Nothing blocks any more: a field that is still red is not in the way of this button.
            checkedAt = null
            return true
        }
        checkedAt = at
        val first = CameraProblem.entries.first { it in block }
        fieldTops[first]?.let { top -> scope.launch { scroll.animateScrollTo((top - fieldMargin).coerceAtLeast(0)) } }
        return false
    }

    // F10b: the test result belongs to the addresses it was made with.
    fun addressChanged() {
        testResults = emptyList()
        audioOnlyNote = if (audioOnly) {
            AudioOnlyNote(R.string.camera_audio_only_address_changed, error = false)
        } else {
            null
        }
        audioOnly = false
    }

    fun edited(): Camera = Camera(
        id = id,
        settings = (camera?.settings ?: CameraSettings(name = "", mainUrl = "")).copy(
            name = name.trim(),
            mainUrl = mainUrl.trim(),
            backgroundUrl = backgroundUrl.trim(),
            audioOnlyInBackground = audioOnly,
            deviceId = deviceId,
        ),
        credentials = Credentials(user, password),
    )

    if (searching) {
        CameraSearchDialog(
            search = onSearch,
            onPick = { found ->
                searching = false
                picked = found
                deviceId = found.deviceId.ifEmpty { null }
                if (name.isBlank()) name = found.name
                // The search knows where the camera is, not which stream it offers there:
                // a path that is already typed stays.
                val oldHost = PickedAddress.hostOf(mainUrl)
                mainUrl = PickedAddress.moved(mainUrl, found.host, found.rtspPorts)
                pickedNote = if (PickedAddress.hasPath(mainUrl)) R.string.camera_search_moved else R.string.camera_search_picked
                if (backgroundUrl.isNotBlank()) {
                    if (oldHost != null && PickedAddress.hostOf(backgroundUrl) == oldHost) {
                        // Both streams of one camera move together.
                        backgroundUrl = PickedAddress.moved(backgroundUrl, found.host, found.rtspPorts)
                    } else {
                        // It may belong to another camera; the user has to look.
                        backgroundNote = PickedAddress.hostOf(backgroundUrl) != found.host
                    }
                }
                addressChanged()
            },
            onAllowLocalNetwork = onAllowLocalNetwork,
            onClose = { searching = false },
        )
    }

    if (pickingStreams) {
        val host = PickedAddress.hostOf(mainUrl).orEmpty()
        StreamPickDialog(
            load = { onFindStreams(host, PickedAddress.portOf(mainUrl), picked?.takeIf { it.host == host }?.onvifAddresses.orEmpty(), user.trim(), password) },
            currentMain = mainUrl.trim(),
            currentBackground = backgroundUrl.trim(),
            onApply = { main, background ->
                pickingStreams = false
                mainUrl = main
                backgroundUrl = background
                pickedNote = null
                backgroundNote = false
                addressChanged()
            },
            onAllowLocalNetwork = onAllowLocalNetwork,
            onClose = { pickingStreams = false },
        )
    }

    Scaffold(modifier = Modifier.fillMaxSize()) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .padding(16.dp)
                .verticalScroll(scroll),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                stringResource(if (camera == null) R.string.camera_title_new else R.string.camera_title_edit),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
            if (monitoring) {
                Text(stringResource(R.string.camera_locked_while_monitoring), color = MaterialTheme.colorScheme.error)
            }
            if (credentialsLost) {
                Text(stringResource(R.string.camera_credentials_lost), color = MaterialTheme.colorScheme.error)
            }

            // 5.8: finds the address; the search runs only on this tap (F40).
            OutlinedButton(
                onClick = { searching = true },
                enabled = !monitoring && !testing && !audioOnlyTesting && !busy,
                modifier = Modifier.testTag("camera_search_start"),
            ) {
                Text(stringResource(R.string.action_search_cameras))
            }
            pickedNote?.let { note ->
                Text(
                    stringResource(note),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("camera_search_picked"),
                )
            }
            if (backgroundNote) {
                Text(
                    stringResource(R.string.camera_search_background_check),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("camera_search_background_check"),
                )
            }

            Field(
                value = name,
                onChange = { name = it },
                label = R.string.field_camera_name,
                tag = "camera_name",
                error = R.string.camera_problem_name.takeIf { CameraProblem.NAME_MISSING in problems },
                modifier = Modifier.onGloballyPositioned { fieldTops[CameraProblem.NAME_MISSING] = it.positionInParent().y.roundToInt() },
            )
            Field(
                value = mainUrl,
                onChange = {
                    // Another address may be another camera; the service asks the new one for its id.
                    if (PickedAddress.hostOf(it) != PickedAddress.hostOf(mainUrl)) deviceId = null
                    mainUrl = it
                    pickedNote = null
                    addressChanged()
                },
                label = R.string.field_url,
                tag = "camera_main_url",
                placeholder = "rtsp://192.0.2.10:554/stream1",
                keyboard = KeyboardType.Uri,
                error = R.string.camera_problem_main_url.takeIf { CameraProblem.MAIN_URL_INVALID in problems },
                modifier = Modifier.onGloballyPositioned { fieldTops[CameraProblem.MAIN_URL_INVALID] = it.positionInParent().y.roundToInt() },
            )
            Field(
                value = backgroundUrl,
                onChange = {
                    backgroundUrl = it
                    backgroundNote = false
                    addressChanged()
                },
                label = R.string.field_background_url,
                tag = "camera_background_url",
                placeholder = "rtsp://192.0.2.10:554/stream2",
                keyboard = KeyboardType.Uri,
                hint = R.string.camera_background_hint,
                error = R.string.camera_problem_background_url
                    .takeIf { CameraProblem.BACKGROUND_URL_INVALID in problems },
                modifier = Modifier.onGloballyPositioned {
                    fieldTops[CameraProblem.BACKGROUND_URL_INVALID] = it.positionInParent().y.roundToInt()
                },
            )
            Field(
                value = user,
                onChange = {
                    user = it
                    testResults = emptyList()
                    audioOnlyNote = null
                },
                label = R.string.field_user,
                tag = "camera_user",
                keyboard = KeyboardType.Email,
            )
            Field(
                value = password,
                // A result only stands as long as what was tested is still what is typed.
                onChange = {
                    password = it
                    testResults = emptyList()
                    audioOnlyNote = null
                },
                label = R.string.field_password,
                tag = "camera_password",
                keyboard = KeyboardType.Password,
                secret = true,
                hint = R.string.camera_password_hint,
            )

            // F37: asks the camera at the typed address which streams it offers.
            if (PickedAddress.hostOf(mainUrl) != null) {
                OutlinedButton(
                    onClick = { pickingStreams = true },
                    enabled = !monitoring && !testing && !audioOnlyTesting && !busy,
                    modifier = Modifier.testTag("camera_streams_start"),
                ) {
                    Text(stringResource(R.string.action_find_streams))
                }
                Text(stringResource(R.string.camera_streams_hint), style = MaterialTheme.typography.bodySmall)
            }

            // F3: tests what is typed here, saved or not. F15: never beside a running monitoring.
            OutlinedButton(
                onClick = {
                    // The same form of the camera that saving and monitoring use.
                    val candidate = edited().normalized()
                    val addressProblems = candidate.problems() - CameraProblem.NAME_MISSING
                    // A name is not needed for a test, but a name error that is shown stays shown.
                    val shown = addressProblems + problems.intersect(setOf(CameraProblem.NAME_MISSING))
                    if (checked(shown, addressProblems, CheckedAt.TEST)) {
                        testing = true
                        testResults = emptyList()
                        scope.launch {
                            try {
                                val results = mutableListOf(R.string.camera_test_main to connectionTest(onTest, candidate.mainStreamUrl))
                                val background = candidate.backgroundStreamUrl
                                if (background.isNotEmpty() && background != candidate.mainStreamUrl) {
                                    // One after the other: many cameras allow few connections.
                                    results += R.string.camera_test_background to connectionTest(onTest, background)
                                }
                                // What was typed during the test was not tested.
                                if (sameStreams(edited().normalized(), candidate)) testResults = results
                            } finally {
                                testing = false
                            }
                        }
                    }
                },
                enabled = !monitoring && !testing && !audioOnlyTesting && !busy,
                modifier = Modifier.testTag("camera_test"),
            ) {
                Text(stringResource(if (testing) R.string.camera_test_running else R.string.action_test_connection))
            }
            if (checkedAt == CheckedAt.TEST) CheckFieldsLine()
            testResults.forEach { (label, result) -> TestResult(label, result, onAllowLocalNetwork, streamsButton = true) }

            // S6: what holds for this camera stands with the camera.
            Text(
                stringResource(R.string.camera_section_behaviour),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            val audioOnlyEnabled = !monitoring && !testing && !audioOnlyTesting && !busy
            // O11: one element for TalkBack, with the name, the role and the state of the switch.
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .toggleable(
                        value = audioOnly,
                        enabled = audioOnlyEnabled,
                        role = Role.Switch,
                        onValueChange = { on ->
                            if (!on) {
                                audioOnly = false
                                audioOnlyNote = null
                            } else {
                                // F10b: it is only switched on after a test showed that the camera plays along.
                                val candidate = edited().normalized()
                                val addressProblems = candidate.problems() - CameraProblem.NAME_MISSING
                                val shown = addressProblems + problems.intersect(setOf(CameraProblem.NAME_MISSING))
                                if (checked(shown, addressProblems, CheckedAt.AUDIO_ONLY)) {
                                    audioOnlyTesting = true
                                    audioOnlyNote = null
                                    scope.launch {
                                        try {
                                            val url = candidate.backgroundStreamUrl.ifEmpty { candidate.mainStreamUrl }
                                            val result = connectionTest(onTestAudioOnly, url)
                                            // What was typed during the test was not tested.
                                            if (sameStreams(edited().normalized(), candidate)) {
                                                audioOnly = result is ConnectionTestResult.Reachable && result.hasAudio
                                                audioOnlyNote = audioOnlyNote(result)
                                            }
                                        } finally {
                                            audioOnlyTesting = false
                                        }
                                    }
                                }
                            }
                        },
                    )
                    .testTag("camera_audio_only"),
            ) {
                Text(stringResource(R.string.camera_audio_only_title), modifier = Modifier.weight(1f))
                Switch(checked = audioOnly, onCheckedChange = null, enabled = audioOnlyEnabled)
            }
            if (checkedAt == CheckedAt.AUDIO_ONLY) CheckFieldsLine()
            Text(stringResource(R.string.camera_audio_only_text), style = MaterialTheme.typography.bodySmall)
            if (audioOnlyTesting) {
                Text(stringResource(R.string.camera_audio_only_testing), style = MaterialTheme.typography.bodySmall)
            }
            audioOnlyNote?.let { note ->
                Text(
                    stringResource(note.text),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (note.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.testTag("camera_audio_only_note"),
                )
            }

            if (saveFailed) {
                Text(stringResource(R.string.camera_save_failed), color = MaterialTheme.colorScheme.error)
            }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = {
                        val result = edited()
                        val found = result.problems()
                        if (checked(found, found, CheckedAt.SAVE)) onSave(result)
                    },
                    enabled = !monitoring && !busy && !testing && !audioOnlyTesting,
                    modifier = Modifier.testTag("camera_save"),
                ) {
                    Text(stringResource(R.string.action_save))
                }
                OutlinedButton(onClick = onBack, modifier = Modifier.testTag("camera_back")) {
                    Text(stringResource(R.string.action_back))
                }
            }
            if (checkedAt == CheckedAt.SAVE) CheckFieldsLine()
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

/** Runs a connection test; a test that breaks down is a stream that cannot be read. */
internal suspend fun connectionTest(onTest: suspend (String) -> ConnectionTestResult, url: String): ConnectionTestResult =
    try {
        onTest(url)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        ConnectionTestResult.Failed(ConnectionFailure.STREAM_UNREADABLE, failure.javaClass.simpleName)
    }

private data class AudioOnlyNote(val text: Int, val error: Boolean)

/** Whether two forms of the camera lead to the same streams, credentials included. */
private fun sameStreams(a: Camera, b: Camera): Boolean =
    a.mainStreamUrl == b.mainStreamUrl && a.backgroundStreamUrl == b.backgroundStreamUrl

/** F10b: why the switch is on now, or why it stays off. */
private fun audioOnlyNote(result: ConnectionTestResult): AudioOnlyNote = when (result) {
    is ConnectionTestResult.Reachable ->
        if (result.hasAudio) {
            AudioOnlyNote(R.string.camera_audio_only_passed, error = false)
        } else {
            AudioOnlyNote(R.string.camera_test_no_audio, error = true)
        }

    is ConnectionTestResult.Failed -> AudioOnlyNote(
        // The camera answered and then sent no sound: the very case this test is for.
        if (result.reason == ConnectionFailure.STREAM_UNREADABLE) {
            R.string.camera_audio_only_failed
        } else {
            failureText(result.reason)
        },
        error = true,
    )
}

/**
 * F3: what went wrong and what to do about it. The short causes of the card and the alarm screen
 * stay short; here there is room to say where to look.
 */
private fun failureText(reason: ConnectionFailure, streamsButton: Boolean = false): Int = when (reason) {
    ConnectionFailure.AUTHENTICATION_FAILED -> R.string.camera_test_auth_failed
    ConnectionFailure.NO_ANSWER -> R.string.camera_test_no_answer
    ConnectionFailure.NO_WIFI -> R.string.camera_test_no_wifi
    ConnectionFailure.PERMISSION_MISSING -> R.string.cause_local_network_permission
    // Only where the button stands that the text names.
    ConnectionFailure.STREAM_NOT_FOUND -> if (streamsButton) R.string.camera_test_not_found else R.string.camera_test_not_found_setup
    ConnectionFailure.STREAM_UNREADABLE -> R.string.camera_test_unreadable
    ConnectionFailure.MONITORING_RUNNING -> R.string.camera_locked_while_monitoring
}

/** Which check of the fields found problems last: the line that points to them stands there. */
private enum class CheckedAt { TEST, AUDIO_ONLY, SAVE }

/** Points from a button to the fields in error above it, which may be out of view. */
@Composable
private fun CheckFieldsLine() {
    Text(
        stringResource(R.string.camera_check_fields),
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag("camera_check_fields"),
    )
}

/**
 * F3: whether the connection works and which tracks and formats the stream offers. [streamsButton]:
 * the screen offers "Ask the camera for its streams", so a text may point to it.
 */
@Composable
internal fun TestResult(
    label: Int,
    result: ConnectionTestResult,
    onAllowLocalNetwork: () -> Unit,
    streamsButton: Boolean = false,
) {
    // TalkBack reads the outcome when it appears; nothing else on the screen changes then.
    val announced = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    Column(
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.testTag("camera_test_result"),
    ) {
        Text(stringResource(label), style = MaterialTheme.typography.titleSmall)
        when (result) {
            is ConnectionTestResult.Reachable -> {
                Text(stringResource(R.string.camera_test_ok), modifier = announced)
                result.tracks.forEach { track ->
                    val kind = when (track.kind) {
                        TrackKind.VIDEO -> R.string.track_video
                        TrackKind.AUDIO -> R.string.track_audio
                        TrackKind.OTHER -> R.string.track_other
                    }
                    val format = listOf(track.formatName, track.detail).filter { it.isNotEmpty() }.joinToString(", ")
                    Text(stringResource(R.string.camera_test_track, stringResource(kind), format))
                }
                if (!result.hasAudio) {
                    Text(
                        stringResource(R.string.camera_test_no_audio),
                        color = MaterialTheme.colorScheme.error,
                        modifier = announced.testTag("camera_test_no_audio"),
                    )
                }
            }

            is ConnectionTestResult.Failed -> {
                Text(
                    stringResource(failureText(result.reason, streamsButton)),
                    color = MaterialTheme.colorScheme.error,
                    modifier = announced.testTag("camera_test_failure"),
                )
                if (result.reason == ConnectionFailure.PERMISSION_MISSING) {
                    // N5a: the message comes with the way to the permission.
                    OutlinedButton(
                        onClick = onAllowLocalNetwork,
                        modifier = Modifier.testTag("camera_allow_local_network"),
                    ) {
                        Text(stringResource(R.string.action_allow))
                    }
                }
                if (result.technical.isNotEmpty()) {
                    // For a bug report, not for the night: folded away, and in the log as well.
                    // It never holds credentials (F4).
                    var details by remember(result) { mutableStateOf(false) }
                    TextButton(
                        onClick = { details = !details },
                        modifier = Modifier.testTag("camera_test_details"),
                    ) {
                        Text(stringResource(R.string.action_details))
                    }
                    if (details) {
                        Text(
                            result.technical,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.testTag("camera_test_technical"),
                        )
                    }
                }
            }
        }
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
    modifier: Modifier = Modifier,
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
        modifier = modifier
            .fillMaxWidth()
            .testTag(tag),
    )
}
