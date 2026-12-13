package io.github.sanieldous.napreceiver.ui

import android.text.format.DateUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.sanieldous.napreceiver.R
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.CameraProblem
import io.github.sanieldous.napreceiver.core.camera.CheckVerdict
import io.github.sanieldous.napreceiver.core.camera.ConnectionFailure
import io.github.sanieldous.napreceiver.core.camera.ConnectionTestResult
import io.github.sanieldous.napreceiver.core.discovery.FoundCamera
import io.github.sanieldous.napreceiver.core.discovery.PickedAddress
import io.github.sanieldous.napreceiver.core.stream.RtspUrl
import io.github.sanieldous.napreceiver.data.LastCheck
import io.github.sanieldous.napreceiver.discovery.SearchState
import io.github.sanieldous.napreceiver.discovery.StreamsResult
import io.github.sanieldous.napreceiver.playback.LiveCheck
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * Issue #114, variant A, g: a stored camera is changed on one page. At the top when it was checked
 * last; then name, sign-in and streams; what is rarely needed (the search, the addresses by hand)
 * and "Delete camera" at the bottom. If the address or the sign-in changed, saving checks picture
 * and sound first; who cannot wait can save without the check, with a clear notice.
 */
@Composable
internal fun CameraEditPage(
    camera: Camera,
    form: CameraForm,
    credentialsLost: Boolean,
    monitoring: Boolean,
    busy: Boolean,
    saveFailed: Boolean,
    alarmSounding: Boolean,
    lastCheck: LastCheck?,
    onTest: suspend (String) -> ConnectionTestResult,
    onTestAudioOnly: suspend (String) -> ConnectionTestResult,
    onCheck: suspend (String) -> LiveCheck,
    onAllowLocalNetwork: () -> Unit,
    onSearch: () -> Flow<SearchState>,
    onFindStreams: suspend (host: String, port: Int, announced: List<String>, user: String, password: String) -> StreamsResult,
    onSave: (Camera) -> Unit,
    onCheckPassed: (LastCheck) -> Unit,
    onDelete: () -> Unit,
    // Issue #114: the question about leaving is open; a check before saving stops for it.
    discardAsked: Boolean = false,
    modifier: Modifier = Modifier,
) {
    var searching by remember { mutableStateOf(false) }
    // F37: what the search knows about the camera that was picked, for the question about its streams.
    var picked by remember { mutableStateOf<FoundCamera?>(null) }
    var pickedNote by remember { mutableStateOf(false) }
    var backgroundNote by remember { mutableStateOf(false) }
    var pickingStreams by remember { mutableStateOf(false) }
    var streamsNote by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var testResults by remember { mutableStateOf(emptyList<Pair<Int, ConnectionTestResult>>()) }
    var audioOnlyTesting by remember { mutableStateOf(false) }
    var audioOnlyNote by remember { mutableStateOf<AudioOnlyNote?>(null) }
    var saveChecking by remember { mutableStateOf(false) }
    var saveCheck by remember { mutableStateOf<SaveCheck?>(null) }
    val saveJob = remember { arrayOfNulls<Job>(1) }
    // Where a check of the fields found problems last, so that the line stands next to that button.
    var checkedAt by remember { mutableStateOf<CheckedAt?>(null) }
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    val focus = rememberFieldFocus(scroll)

    /**
     * Shows the [shown] problems after a check at [at]. If some of them [block] what was tapped, the
     * first field in error gets the focus and comes into view, and a line next to the button points
     * there (true: nothing blocks).
     */
    fun checked(shown: Set<CameraProblem>, block: Set<CameraProblem>, at: CheckedAt): Boolean {
        form.problems = shown
        if (block.isEmpty()) {
            // Nothing blocks any more: a field that is still red is not in the way of this button.
            checkedAt = null
            return true
        }
        checkedAt = at
        val first = CameraProblem.entries.first { it in block }
        scope.launch { focus.show(first) }
        return false
    }

    // F10b: the test result belongs to the addresses it was made with.
    fun addressChanged() {
        testResults = emptyList()
        saveCheck = null
        val stored = camera.settings
        if (form.mainUrl.trim() == stored.mainUrl && form.backgroundUrl.trim() == stored.backgroundUrl) {
            // Back at the addresses the stored test was made with (F10b): its result holds again,
            // and nothing the user cannot see stays changed.
            form.audioOnly = stored.audioOnlyInBackground
            audioOnlyNote = null
            return
        }
        audioOnlyNote = if (form.audioOnly) AudioOnlyNote(R.string.camera_audio_only_address_changed, error = false) else null
        form.audioOnly = false
    }

    fun signInChanged() {
        testResults = emptyList()
        audioOnlyNote = null
        saveCheck = null
    }

    /**
     * Issue #114, g: saving checks picture and sound first when the streams or the sign-in changed.
     * Sound must arrive (f2); a stream without a picture can be saved (f3); a check that does not
     * get through can be passed by, with the notice.
     */
    fun save(unchecked: Boolean = false) {
        val edited = form.edited()
        val found = edited.problems()
        if (!checked(found, found, CheckedAt.SAVE)) return
        val candidate = edited.normalized()
        if (unchecked || sameStreams(candidate, camera.normalized())) {
            onSave(edited)
            return
        }
        // The fields stay as they are while the check runs (they are locked), so what is saved
        // at its end is what was checked.
        saveChecking = true
        saveCheck = null
        saveJob[0] = scope.launch {
            try {
                val background = candidate.backgroundStreamUrl.takeIf { it.isNotEmpty() && it != candidate.mainStreamUrl }
                // One after the other: many cameras allow few connections.
                val backgroundResult = background?.let { connectionTest(onTest, it) }
                val live = liveCheck(onCheck, candidate.mainStreamUrl)
                // The picture is not shown here; the player goes at once.
                live.preview?.release()
                val now = form.edited()
                // Belt and braces: what differs from what was checked is not saved as checked.
                if (!sameStreams(now.normalized(), candidate)) return@launch
                val verdict = CheckVerdict.of(live.result, live.soundArrived)
                val mainFailed = live.result as? ConnectionTestResult.Failed
                val backgroundFailed = backgroundResult as? ConnectionTestResult.Failed
                when {
                    verdict == CheckVerdict.NO_SOUND -> saveCheck = SaveCheck.NoSound(
                        silentTrack = (live.result as? ConnectionTestResult.Reachable)?.hasAudio == true,
                    )
                    mainFailed != null -> saveCheck = SaveCheck.Failed(mainFailed, background = false)
                    backgroundFailed != null -> saveCheck = SaveCheck.Failed(backgroundFailed, background = true)
                    else -> {
                        onCheckPassed(LastCheck(System.currentTimeMillis(), candidate.settings.mainUrl, verdict == CheckVerdict.PICTURE_AND_SOUND))
                        onSave(now)
                    }
                }
            } finally {
                saveChecking = false
                saveJob[0] = null
            }
        }
    }

    // Issue #114: "Cancel", or the question about leaving: the check stops, and nothing is saved.
    fun cancelCheck() {
        saveJob[0]?.cancel()
        saveJob[0] = null
        saveChecking = false
    }
    LaunchedEffect(discardAsked) {
        if (discardAsked) cancelCheck()
    }

    LaunchedEffect(alarmSounding, searching, pickingStreams) {
        if (alarmSounding) {
            searching = false
            pickingStreams = false
        }
    }

    val defaultName = stringResource(R.string.default_camera_name)
    if (searching && !alarmSounding) {
        CameraSearchDialog(
            search = onSearch,
            onPick = { found ->
                searching = false
                picked = found
                form.deviceId = found.deviceId.ifEmpty { null }
                if (form.name.isBlank()) form.name = found.name.ifBlank { found.model }.ifBlank { defaultName }
                // The search knows where the camera is, not which stream it offers there:
                // a path that is already typed stays.
                val oldHost = PickedAddress.hostOf(form.mainUrl)
                form.mainUrl = PickedAddress.moved(form.mainUrl, found.host, found.rtspPorts)
                pickedNote = true
                streamsNote = false
                if (form.backgroundUrl.isNotBlank()) {
                    if (oldHost != null && PickedAddress.hostOf(form.backgroundUrl) == oldHost) {
                        // Both streams of one camera move together.
                        form.backgroundUrl = PickedAddress.moved(form.backgroundUrl, found.host, found.rtspPorts)
                    } else {
                        // It may belong to another camera; the user has to look.
                        backgroundNote = PickedAddress.hostOf(form.backgroundUrl) != found.host
                    }
                }
                addressChanged()
            },
            onAllowLocalNetwork = onAllowLocalNetwork,
            onClose = { searching = false },
        )
    }

    if (pickingStreams && !alarmSounding) {
        val host = PickedAddress.hostOf(form.mainUrl).orEmpty()
        StreamPickDialog(
            load = {
                onFindStreams(
                    host,
                    PickedAddress.portOf(form.mainUrl),
                    picked?.takeIf { it.host == host }?.onvifAddresses.orEmpty(),
                    form.user.trim(),
                    form.password,
                )
            },
            currentMain = form.mainUrl.trim(),
            currentBackground = form.backgroundUrl.trim(),
            onApply = { main, background ->
                pickingStreams = false
                form.mainUrl = main
                form.backgroundUrl = background
                pickedNote = false
                streamsNote = true
                backgroundNote = false
                addressChanged()
            },
            onAllowLocalNetwork = onAllowLocalNetwork,
            onClose = { pickingStreams = false },
        )
    }

    val idle = !monitoring && !busy && !testing && !audioOnlyTesting && !saveChecking
    val knownHost = PickedAddress.hostOf(form.mainUrl) != null

    PageColumn(
        scroll = scroll,
        focus = focus,
        tag = "camera_edit",
        modifier = modifier,
        bottom = {
            if (saveFailed) Text(stringResource(R.string.camera_save_failed), color = MaterialTheme.colorScheme.error)
            if (saveChecking) {
                // The fields are locked meanwhile; the check can be stopped.
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(
                    stringResource(R.string.camera_save_checking),
                    modifier = Modifier
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag("camera_save_checking"),
                )
                OutlinedButton(
                    onClick = ::cancelCheck,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("camera_save_check_cancel"),
                ) {
                    Text(stringResource(R.string.camera_save_check_cancel))
                }
            }
            when (val check = saveCheck) {
                is SaveCheck.NoSound -> {
                    // colour: warning
                    Text(
                        stringResource(if (check.silentTrack) R.string.camera_check_sound_silent else R.string.camera_check_no_sound),
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag("camera_save_no_sound"),
                    )
                }

                is SaveCheck.Failed -> {
                    Text(
                        stringResource(R.string.camera_save_check_failed),
                        modifier = Modifier.testTag("camera_save_check_failed"),
                    )
                    // Which stream failed, when it is the one for the background.
                    TestResult(R.string.camera_test_background.takeIf { check.background }, check.failure, onAllowLocalNetwork, streamsButton = true)
                }

                null -> Unit
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                // F3: tests what is typed here, saved or not. F15: never beside a running monitoring.
                OutlinedButton(
                    onClick = {
                        // The same form of the camera that saving and monitoring use.
                        val candidate = form.edited().normalized()
                        val addressProblems = candidate.problems() - CameraProblem.NAME_MISSING
                        // A name is not needed for a test, but a name error that is shown stays shown.
                        val shown = addressProblems + form.problems.intersect(setOf(CameraProblem.NAME_MISSING))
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
                                    if (sameStreams(form.edited().normalized(), candidate)) testResults = results
                                } finally {
                                    testing = false
                                }
                            }
                        }
                    },
                    enabled = idle,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("camera_test"),
                ) {
                    Text(stringResource(if (testing) R.string.camera_test_running else R.string.action_test_connection))
                }
                Button(
                    onClick = { save() },
                    enabled = idle,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("camera_save"),
                ) {
                    Text(stringResource(R.string.action_save))
                }
            }
            // The same rule as in the assistant: only a camera that did not answer can be saved unchecked.
            if ((saveCheck as? SaveCheck.Failed)?.let { CheckVerdict.uncheckedSaveAllowed(it.failure.reason) } == true) {
                OutlinedButton(
                    onClick = { save(unchecked = true) },
                    enabled = idle,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("camera_save_unchecked"),
                ) {
                    Text(stringResource(R.string.action_save_unchecked))
                }
                Text(stringResource(R.string.camera_save_unchecked_note), style = MaterialTheme.typography.bodySmall)
            }
            if (checkedAt == CheckedAt.SAVE || checkedAt == CheckedAt.TEST) CheckFieldsLine()
            testResults.forEach { (label, result) -> TestResult(label, result, onAllowLocalNetwork, streamsButton = true) }

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
            // The bin is not in the top bar: deleting is rare and stands where it is not tapped by mistake.
            Column(
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable(enabled = !monitoring && !busy && !saveChecking, role = Role.Button, onClick = onDelete)
                    .padding(vertical = 8.dp)
                    .testTag("camera_delete"),
            ) {
                Text(stringResource(R.string.action_delete_camera), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.camera_delete_row_text), style = MaterialTheme.typography.bodySmall)
            }
        },
    ) {
        if (monitoring) {
            Text(stringResource(R.string.camera_locked_while_monitoring), color = MaterialTheme.colorScheme.error)
        }
        if (credentialsLost) {
            Text(stringResource(R.string.camera_credentials_lost), color = MaterialTheme.colorScheme.error)
        }
        LastCheckCard(camera, lastCheck)

        Heading(R.string.camera_edit_section_camera)
        Field(
            value = form.name,
            onChange = { form.name = it },
            label = R.string.field_camera_name,
            tag = "camera_name",
            enabled = !saveChecking,
            error = R.string.camera_problem_name.takeIf { CameraProblem.NAME_MISSING in form.problems },
            modifier = with(focus) { Modifier.target(CameraProblem.NAME_MISSING) },
        )

        Heading(R.string.camera_edit_section_sign_in)
        Field(
            value = form.user,
            onChange = {
                form.user = it
                signInChanged()
            },
            label = R.string.field_user,
            tag = "camera_user",
            keyboard = KeyboardType.Email,
            enabled = !saveChecking,
        )
        PasswordField(
            form = form,
            // A result only stands as long as what was tested is still what is typed.
            onChange = {
                form.password = it
                signInChanged()
            },
            hint = R.string.camera_password_hint,
            enabled = !saveChecking,
        )

        Heading(R.string.camera_edit_section_streams)
        // F37: asks the camera at its address which streams it offers.
        StreamRow(
            title = R.string.camera_stream_main,
            value = streamName(form.mainUrl),
            enabled = idle && knownHost,
            tag = "camera_streams_start",
            onClick = { pickingStreams = true },
        )
        StreamRow(
            title = R.string.camera_stream_background,
            value = if (form.backgroundUrl.isBlank()) stringResource(R.string.camera_stream_none) else streamName(form.backgroundUrl),
            enabled = idle && knownHost,
            tag = "camera_streams_background",
            onClick = { pickingStreams = true },
        )
        if (streamsNote) {
            Text(
                stringResource(R.string.camera_streams_applied),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag("camera_streams_applied"),
            )
        }

        // S6: what holds for this camera stands with the camera.
        Heading(R.string.camera_section_behaviour)
        val audioOnlyEnabled = idle
        // O11: one element for TalkBack, with the name, the role and the state of the switch.
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .toggleable(
                    value = form.audioOnly,
                    enabled = audioOnlyEnabled,
                    role = Role.Switch,
                    onValueChange = { on ->
                        if (!on) {
                            form.audioOnly = false
                            audioOnlyNote = null
                        } else {
                            // F10b: it is only switched on after a test showed that the camera plays along.
                            val candidate = form.edited().normalized()
                            val addressProblems = candidate.problems() - CameraProblem.NAME_MISSING
                            val shown = addressProblems + form.problems.intersect(setOf(CameraProblem.NAME_MISSING))
                            if (checked(shown, addressProblems, CheckedAt.AUDIO_ONLY)) {
                                audioOnlyTesting = true
                                audioOnlyNote = null
                                scope.launch {
                                    try {
                                        val url = candidate.backgroundStreamUrl.ifEmpty { candidate.mainStreamUrl }
                                        val result = connectionTest(onTestAudioOnly, url)
                                        // What was typed during the test was not tested.
                                        if (sameStreams(form.edited().normalized(), candidate)) {
                                            form.audioOnly = result is ConnectionTestResult.Reachable && result.hasAudio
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
            Switch(checked = form.audioOnly, onCheckedChange = null, enabled = audioOnlyEnabled)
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

        // Rarely needed: a camera with a new address, or addresses typed by hand.
        Heading(R.string.camera_edit_section_address)
        Column(
            verticalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(enabled = idle, role = Role.Button) { searching = true }
                .padding(vertical = 8.dp)
                .testTag("camera_search_start"),
        ) {
            Text(stringResource(R.string.camera_research_title), style = MaterialTheme.typography.titleSmall)
            Text(stringResource(R.string.camera_research_text), style = MaterialTheme.typography.bodySmall)
        }
        if (pickedNote) {
            Text(
                stringResource(R.string.camera_search_picked_edit),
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
        Text(
            stringResource(R.string.camera_addresses_title),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.testTag("camera_addresses"),
        )
        Field(
            value = form.mainUrl,
            onChange = {
                // Another address may be another camera; the service asks the new one for its id.
                // Back at the stored host, the stored id holds again.
                val host = PickedAddress.hostOf(it)
                if (host != PickedAddress.hostOf(form.mainUrl)) {
                    form.deviceId = camera.settings.takeIf { stored -> PickedAddress.hostOf(stored.mainUrl) == host }?.deviceId
                }
                form.mainUrl = it
                pickedNote = false
                streamsNote = false
                addressChanged()
            },
            label = R.string.field_url,
            tag = "camera_main_url",
            placeholder = "rtsp://192.0.2.10:554/stream1",
            keyboard = KeyboardType.Uri,
            enabled = !saveChecking,
            error = R.string.camera_problem_main_url.takeIf { CameraProblem.MAIN_URL_INVALID in form.problems },
            modifier = with(focus) { Modifier.target(CameraProblem.MAIN_URL_INVALID) },
        )
        Field(
            value = form.backgroundUrl,
            onChange = {
                form.backgroundUrl = it
                backgroundNote = false
                addressChanged()
            },
            label = R.string.field_background_url,
            tag = "camera_background_url",
            placeholder = "rtsp://192.0.2.10:554/stream2",
            keyboard = KeyboardType.Uri,
            hint = R.string.camera_background_hint,
            enabled = !saveChecking,
            error = R.string.camera_problem_background_url.takeIf { CameraProblem.BACKGROUND_URL_INVALID in form.problems },
            imeAction = ImeAction.Done,
            modifier = with(focus) { Modifier.target(CameraProblem.BACKGROUND_URL_INVALID) },
        )
    }
}

/** Issue #114, g: when the camera was checked last, if that check was made at the address it has now. */
@Composable
private fun LastCheckCard(camera: Camera, lastCheck: LastCheck?) {
    val stored = RtspUrl.withoutCredentials(camera.normalized().settings.mainUrl)
    val check = lastCheck?.takeIf { it.mainUrl == stored }
    val context = LocalContext.current
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { }
            .testTag("camera_last_check"),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (check == null) {
                Text(stringResource(R.string.camera_last_checked_never), style = MaterialTheme.typography.titleSmall)
            } else {
                Text(
                    stringResource(if (check.picture) R.string.camera_last_checked_both else R.string.camera_last_checked_sound),
                    style = MaterialTheme.typography.titleSmall,
                )
                val time = DateUtils.formatDateTime(
                    context,
                    check.atMillis,
                    DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH,
                )
                Text(
                    stringResource(R.string.camera_last_checked_detail, time, PickedAddress.hostOf(stored).orEmpty()),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun Heading(text: Int) {
    Text(
        stringResource(text),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier
            .padding(top = 8.dp)
            .semantics { heading() },
    )
}

/** One stream of the camera: a tap asks the camera which streams it offers (F37). */
@Composable
private fun StreamRow(title: Int, value: String, enabled: Boolean, tag: String, onClick: () -> Unit) {
    Column(
        verticalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(vertical = 8.dp)
            .testTag(tag),
    ) {
        Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
        Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The part of a stream address that tells the streams of one camera apart; never its credentials (F4). */
private fun streamName(url: String): String {
    val bare = RtspUrl.withoutCredentials(url.trim())
    val host = PickedAddress.hostOf(bare) ?: return bare
    val rest = bare.substringAfter(host).substringAfter('/', "")
    return "/$rest".takeIf { rest.isNotEmpty() } ?: bare
}

/** What the check before saving came to, where it stops the saving. */
private sealed interface SaveCheck {
    /** [silentTrack]: the stream names an audio track, but nothing of it arrived. */
    data class NoSound(val silentTrack: Boolean) : SaveCheck

    /** [background]: the background stream failed, the main stream did not. */
    data class Failed(val failure: ConnectionTestResult.Failed, val background: Boolean) : SaveCheck
}

private data class AudioOnlyNote(val text: Int, val error: Boolean)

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
        if (result.reason == ConnectionFailure.STREAM_UNREADABLE) R.string.camera_audio_only_failed else failureText(result.reason),
        error = true,
    )
}

/** Which check of the fields found problems last: the line that points to them stands there. */
private enum class CheckedAt { TEST, AUDIO_ONLY, SAVE }
