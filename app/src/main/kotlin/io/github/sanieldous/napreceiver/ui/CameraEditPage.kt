package io.github.sanieldous.napreceiver.ui

import android.text.format.DateFormat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.sanieldous.napreceiver.R
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.CameraProblem
import io.github.sanieldous.napreceiver.core.camera.CheckVerdict
import io.github.sanieldous.napreceiver.core.camera.ConnectionFailure
import io.github.sanieldous.napreceiver.core.camera.ConnectionTestResult
import io.github.sanieldous.napreceiver.core.camera.RememberedCertificates
import io.github.sanieldous.napreceiver.core.camera.StreamOffer
import io.github.sanieldous.napreceiver.core.camera.StreamTrial
import io.github.sanieldous.napreceiver.core.discovery.FoundCamera
import io.github.sanieldous.napreceiver.core.discovery.PickedAddress
import io.github.sanieldous.napreceiver.core.stream.RtspUrl
import io.github.sanieldous.napreceiver.data.LastCheck
import io.github.sanieldous.napreceiver.discovery.SearchState
import io.github.sanieldous.napreceiver.discovery.StreamsResult
import io.github.sanieldous.napreceiver.playback.LiveCheck
import io.github.sanieldous.napreceiver.playback.MonitorMode
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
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
    // Issue #250, F1a: on the page of the one stored camera, the way to add another.
    onAddCamera: (() -> Unit)? = null,
    // F4b: the certificates remembered or just accepted for the camera's rtsps:// addresses.
    certificates: RememberedCertificates = RememberedCertificates(),
) {
    // UI review O2: the stored camera as it is now, for what runs on a tap. The service may store
    // it anew while the page is open (F38), and a tap must compare with that, not with the camera
    // the page was first drawn with.
    val stored by rememberUpdatedState(camera)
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
    // F15: the check before saving stopped because the app went to the background or monitoring started.
    var saveInterrupted by remember { mutableStateOf(false) }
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
        saveInterrupted = false
        val settings = stored.settings
        if (form.mainUrl.trim() == settings.mainUrl && form.backgroundUrl.trim() == settings.backgroundUrl) {
            // Back at the addresses the stored test was made with (F10b): its result holds again,
            // and nothing the user cannot see stays changed.
            form.audioOnly = settings.audioOnlyInBackground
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
        saveInterrupted = false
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
        if (unchecked || sameStreams(candidate, stored.normalized())) {
            onSave(edited)
            return
        }
        // The fields stay as they are while the check runs (they are locked), so what is saved
        // at its end is what was checked.
        saveChecking = true
        saveCheck = null
        saveInterrupted = false
        saveJob[0] = scope.launch {
            try {
                val background = candidate.backgroundStreamUrl.takeIf { it.isNotEmpty() && it != candidate.mainStreamUrl }
                // One after the other: many cameras allow few connections. F1: the background stream
                // of its own counts only with decoded sound, as the main stream; its picture is not
                // shown, the player goes at once.
                val backgroundLive = background?.let { url -> liveCheck(onCheck, url).also { it.preview?.release() } }
                val backgroundResult = backgroundLive?.result
                val live = liveCheck(onCheck, candidate.mainStreamUrl)
                // The picture is not shown here; the player goes at once.
                live.preview?.release()
                val now = form.edited()
                // Belt and braces: what differs from what was checked is not saved as checked.
                if (!sameStreams(now.normalized(), candidate)) return@launch
                val verdict = CheckVerdict.of(live.result, live.soundArrived)
                val mainFailed = live.result as? ConnectionTestResult.Failed
                val backgroundTrial = backgroundLive?.let {
                    StreamTrial(StreamOffer(candidate.settings.backgroundUrl), it.result, it.soundArrived)
                }
                // Issue #132: the stream a failure belongs to is named; where the other stream of the
                // camera played, a stream that does not answer is that stream, not the camera.
                val mainStream = candidate.settings.mainUrl
                val backgroundStream = candidate.settings.backgroundUrl
                when {
                    verdict == CheckVerdict.NO_SOUND -> saveCheck = SaveCheck.NoSound(
                        silentTrack = (live.result as? ConnectionTestResult.Reachable)?.hasAudio == true,
                        stream = mainStream,
                    )
                    mainFailed != null -> saveCheck = SaveCheck.Failed(
                        mainFailed,
                        background = false,
                        stream = mainStream,
                        cameraAnswered = backgroundResult is ConnectionTestResult.Reachable,
                    )
                    backgroundTrial != null && !CheckVerdict.backgroundPassed(backgroundTrial) -> {
                        // F1: the main stream passed; saving without a background stream of its own
                        // keeps that check.
                        val mainPassed = LastCheck(System.currentTimeMillis(), candidate.settings.mainUrl, verdict == CheckVerdict.PICTURE_AND_SOUND)
                        val failed = backgroundTrial.result as? ConnectionTestResult.Failed
                        saveCheck = if (failed != null) {
                            SaveCheck.Failed(failed, background = true, stream = backgroundStream, cameraAnswered = true, mainPassed = mainPassed, checked = candidate)
                        } else {
                            SaveCheck.NoSound(
                                silentTrack = (backgroundTrial.result as? ConnectionTestResult.Reachable)?.hasAudio == true,
                                stream = backgroundStream,
                                mainPassed = mainPassed,
                                checked = candidate,
                            )
                        }
                    }
                    else -> {
                        onCheckPassed(LastCheck(System.currentTimeMillis(), candidate.settings.mainUrl, verdict == CheckVerdict.PICTURE_AND_SOUND))
                        onSave(now)
                    }
                }
            } finally {
                // A check that was stopped leaves the state of the one that may have followed alone.
                if (saveJob[0] === coroutineContext[Job]) {
                    saveChecking = false
                    saveJob[0] = null
                }
            }
        }
    }

    /**
     * F1: the chosen background stream did not pass, the main stream did. Saved without a
     * background stream of its own, the main stream runs in the background, with its check.
     */
    fun saveWithoutBackground(check: SaveCheck) {
        val mainPassed = check.mainPassed ?: return
        // Only what was checked: a field changed since then is checked anew by "Save".
        if (!sameStreams(form.edited().normalized(), check.checked ?: return)) return
        form.backgroundUrl = ""
        saveCheck = null
        onCheckPassed(mainPassed)
        onSave(form.edited())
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

    // F15, the same rule as in the assistant: a check before saving stops when the app goes to the
    // background or monitoring starts; nothing is saved, and the page says so.
    fun stopCheck() {
        if (!saveChecking) return
        cancelCheck()
        saveInterrupted = true
    }
    LaunchedEffect(monitoring) {
        if (monitoring) stopCheck()
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) stopCheck()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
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
            // Issue #132: what the checks of this page proved: the stream of the last passed check,
            // and the one the last save check failed for.
            marks = buildMap {
                lastCheck?.let { put(it.mainUrl, StreamMark(passed = true)) }
                (saveCheck as? SaveCheck.Failed)?.let {
                    put(it.stream, StreamMark(passed = false, skipReason = skipReason(StreamTrial(StreamOffer(it.stream), it.failure, soundArrived = false))))
                }
                (saveCheck as? SaveCheck.NoSound)?.let { put(it.stream, StreamMark(passed = false, skipReason = R.string.camera_check_skip_no_sound)) }
            },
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
            if (saveFailed) Text(stringResource(R.string.camera_save_failed), color = NapTheme.extended.warning)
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
            if (saveInterrupted) {
                Text(
                    stringResource(R.string.camera_save_check_interrupted),
                    modifier = Modifier
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag("camera_save_interrupted"),
                )
            }
            // F1: the main stream passed and only the chosen background stream did not; the page
            // says exactly that, not that the check failed.
            saveCheck?.let { check -> check.mainPassed?.let { BackgroundFailedLines(it, check.stream) } }
            when (val check = saveCheck) {
                is SaveCheck.NoSound -> if (check.mainPassed != null) {
                    // F1: a background stream without sound would end in an alarm once the screen is locked.
                    Text(
                        stringResource(R.string.camera_check_background_no_sound),
                        color = NapTheme.extended.warning,
                        modifier = Modifier
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag("camera_save_no_sound"),
                    )
                } else {
                    Text(
                        stringResource(
                            when {
                                check.silentTrack -> R.string.camera_check_sound_silent
                                else -> R.string.camera_check_no_sound
                            },
                        ),
                        color = NapTheme.extended.warning,
                        modifier = Modifier
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag("camera_save_no_sound"),
                    )
                    CheckedStream(check.stream)
                }

                is SaveCheck.Failed -> if (check.mainPassed != null) {
                    // The reason, below the lines above.
                    TestResult(
                        null,
                        check.failure,
                        onAllowLocalNetwork,
                        streamsButton = true,
                        text = R.string.camera_check_stream_no_answer_text.takeIf { check.streamSilent },
                    )
                } else {
                    // Saving unchecked is offered only where the rule allows it; otherwise the
                    // sentence says what to do instead.
                    val next = when {
                        CheckVerdict.uncheckedSaveAllowed(check.failure.reason) -> R.string.camera_save_check_failed_unchecked
                        check.failure.reason == ConnectionFailure.AUTHENTICATION_FAILED -> R.string.camera_save_check_failed_sign_in
                        check.failure.reason == ConnectionFailure.STREAM_NOT_FOUND -> R.string.camera_save_check_failed_address
                        check.failure.reason == ConnectionFailure.PERMISSION_MISSING -> R.string.camera_save_check_failed_permission
                        else -> null
                    }
                    Text(
                        listOfNotNull(stringResource(R.string.camera_save_check_failed), next?.let { stringResource(it) }).joinToString(" "),
                        modifier = Modifier.testTag("camera_save_check_failed"),
                    )
                    CheckedStream(check.stream)
                    // Which stream failed, when it is the one for the background.
                    TestResult(
                        R.string.camera_test_background.takeIf { check.background },
                        check.failure,
                        onAllowLocalNetwork,
                        streamsButton = true,
                        text = R.string.camera_check_stream_no_answer_text.takeIf { check.streamSilent },
                    )
                }

                null -> Unit
            }
            // Side by side while the longest word of each label fits its half of the row; else one
            // below the other, so that no word is divided (screens check, "connection" at font 2.0).
            val buttonLabels = listOf(
                stringResource(R.string.action_test_connection),
                stringResource(R.string.camera_test_running),
                stringResource(if (saveCheck?.mainPassed != null) R.string.action_check_again else R.string.action_save),
            )
            val buttonMeasurer = rememberTextMeasurer()
            val buttonStyle = MaterialTheme.typography.labelLarge
            val buttonWord = remember(buttonLabels, buttonStyle, buttonMeasurer) {
                buttonLabels.maxOf { longestWordWidth(buttonMeasurer, it, buttonStyle) }
            }
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val half = with(LocalDensity.current) {
                    (constraints.maxWidth - BUTTON_GAP_DP.dp.roundToPx()) / 2 -
                        2 * ButtonDefaults.ContentPadding.calculateLeftPadding(LayoutDirection.Ltr).roundToPx()
                }
                val buttons: @Composable (Modifier) -> Unit = { each ->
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
                        modifier = each
                            .heightIn(min = 48.dp)
                            .testTag("camera_test"),
                    ) {
                        Text(stringResource(if (testing) R.string.camera_test_running else R.string.action_test_connection))
                    }
                    if (saveCheck?.mainPassed != null) {
                        // Exactly one filled action per state, as in the assistant: here it is saving
                        // without the background stream; "Save" would only run the same check again.
                        OutlinedButton(
                            onClick = { save() },
                            enabled = idle,
                            modifier = each
                                .heightIn(min = 48.dp)
                                .testTag("camera_check_again"),
                        ) {
                            Text(stringResource(R.string.action_check_again))
                        }
                    } else {
                        Button(
                            onClick = { save() },
                            enabled = idle,
                            modifier = each
                                .heightIn(min = 48.dp)
                                .testTag("camera_save"),
                        ) {
                            Text(stringResource(R.string.action_save))
                        }
                    }
                }
                if (buttonWord > half) {
                    Column(verticalArrangement = Arrangement.spacedBy(BUTTON_GAP_DP.dp)) { buttons(Modifier.fillMaxWidth()) }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(BUTTON_GAP_DP.dp)) { buttons(Modifier.weight(1f)) }
                }
            }
            // F1: the main stream passed, the chosen background stream did not.
            saveCheck?.takeIf { it.mainPassed != null }?.let { check ->
                Button(
                    onClick = { saveWithoutBackground(check) },
                    enabled = idle,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("camera_save_without_background"),
                ) {
                    Text(stringResource(R.string.action_save_without_background))
                }
                Text(stringResource(R.string.camera_save_without_background_note), style = MaterialTheme.typography.bodySmall)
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
                // F18b: with the main stream checked, only the background stream is unchecked.
                Text(
                    stringResource(if (saveCheck?.mainPassed != null) R.string.camera_save_unchecked_background_note else R.string.camera_save_unchecked_note),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("camera_save_unchecked_note"),
                )
            }
            if (checkedAt == CheckedAt.SAVE || checkedAt == CheckedAt.TEST) CheckFieldsLine()
            testResults.forEach { (label, result) ->
                // Issue #356: another main stream is chosen above, where the app can ask the camera.
                TestResult(label, result, onAllowLocalNetwork, streamsButton = true, otherStreamHint = label == R.string.camera_test_main && knownHost)
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
            // Issue #250, F1a: with one camera there is no list; a second one is added from here.
            // Like saving, not while monitoring runs.
            if (onAddCamera != null) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable(enabled = !monitoring && !busy && !saveChecking, role = Role.Button, onClick = onAddCamera)
                        .alpha(if (!monitoring && !busy && !saveChecking) 1f else LOCKED_ALPHA)
                        .padding(vertical = 8.dp)
                        .testTag("camera_add_another"),
                ) {
                    Text(
                        stringResource(R.string.action_add_another_camera),
                        color = if (monitoring) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(stringResource(R.string.camera_add_another_text), style = MaterialTheme.typography.bodySmall)
                }
            }
            // The bin is not in the top bar: deleting is rare and stands where it is not tapped by mistake.
            Column(
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable(enabled = !monitoring && !busy && !saveChecking, role = Role.Button, onClick = onDelete)
                    // UI review O5: a row that takes no tap looks so, as Material draws a locked button.
                    .alpha(if (!monitoring && !busy && !saveChecking) 1f else LOCKED_ALPHA)
                    .padding(vertical = 8.dp)
                    .testTag("camera_delete"),
            ) {
                Text(stringResource(R.string.action_delete_camera), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.camera_delete_row_text), style = MaterialTheme.typography.bodySmall)
            }
        },
    ) {
        if (monitoring) {
            Text(stringResource(R.string.camera_locked_while_monitoring), color = NapTheme.extended.warning)
        }
        if (credentialsLost) {
            Text(stringResource(R.string.camera_credentials_lost), color = NapTheme.extended.warning)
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
        NameTakenHint(form.name)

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
        // F18b: in the monitoring that runs, the background stream of this camera failed, and the
        // main stream runs in its place. The stored streams stay as they are; the user checks them.
        if (monitoring && camera.id.isNotEmpty() && MonitorMode.backgroundFallbackCamera == camera.id) {
            Text(
                stringResource(R.string.camera_background_stream_failed),
                color = NapTheme.extended.warning,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("camera_background_stream_failed"),
            )
        }
        if (streamsNote) {
            Text(
                stringResource(R.string.camera_streams_applied),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag("camera_streams_applied"),
            )
        }
        CertificateSection(form.mainUrl, form.backgroundUrl, certificates)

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
                color = if (note.error) NapTheme.extended.warning else MaterialTheme.colorScheme.onSurface,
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
                .alpha(if (idle) 1f else LOCKED_ALPHA)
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
                color = NapTheme.extended.warning,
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
                    form.deviceId = stored.settings.takeIf { saved -> PickedAddress.hostOf(saved.mainUrl) == host }?.deviceId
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
        // F4b: a hand edit from rtsps:// to rtsp:// keeps the password; the page says where it
        // now goes. A background stream the camera did not have follows the main stream.
        val saved = camera.settings
        if (RtspUrl.losesEncryption(saved.mainUrl, form.mainUrl) ||
            RtspUrl.losesEncryption(saved.backgroundUrl.ifBlank { saved.mainUrl }, form.backgroundUrl)
        ) {
            Text(
                stringResource(R.string.camera_url_unencrypted),
                color = NapTheme.extended.warning,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag("camera_url_unencrypted"),
            )
        }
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
                // In the language of the app's texts, not of the phone's default locale.
                val time = checkTime(check.atMillis, LocalConfiguration.current.locales[0], DateFormat.is24HourFormat(context))
                Text(
                    stringResource(R.string.camera_last_checked_detail, time, PickedAddress.hostOf(stored).orEmpty()),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
internal fun Heading(text: Int) {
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
            .alpha(if (enabled) 1f else LOCKED_ALPHA)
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

/**
 * What the check before saving came to, where it stops the saving. [mainPassed]: F1, the main stream
 * passed and only the background stream of its own did not, which [checked] was saved with.
 */
private sealed interface SaveCheck {
    val mainPassed: LastCheck?
    val checked: Camera?

    /** The address of the stream the check stopped at. */
    val stream: String

    /** [silentTrack]: the stream names an audio track, but nothing of it arrived. [stream]: its address. */
    data class NoSound(
        val silentTrack: Boolean,
        override val stream: String,
        override val mainPassed: LastCheck? = null,
        override val checked: Camera? = null,
    ) : SaveCheck

    /**
     * [background]: the background stream failed, the main stream did not. [stream]: the address
     * of the stream that failed. [cameraAnswered]: another stream of the camera played (issue #132).
     */
    data class Failed(
        val failure: ConnectionTestResult.Failed,
        val background: Boolean,
        override val stream: String,
        val cameraAnswered: Boolean,
        override val mainPassed: LastCheck? = null,
        override val checked: Camera? = null,
    ) : SaveCheck {
        /** A stream that does not answer, of a camera that does. */
        val streamSilent: Boolean
            get() = cameraAnswered && failure.reason in setOf(
                ConnectionFailure.NO_ANSWER,
                ConnectionFailure.NO_ANSWER_THROUGH_VPN,
                ConnectionFailure.NO_ANSWER_THROUGH_VPN_OVER_MOBILE_DATA,
            )
    }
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

/** The day and time of a check, short, as [locale] writes them ("12. Dez., 21:40"; "Dec 12, 9:40 PM"). */
internal fun checkTime(atMillis: Long, locale: Locale, hours24: Boolean): String {
    val pattern = DateFormat.getBestDateTimePattern(locale, if (hours24) "MMMdHHmm" else "MMMdhmma")
    return SimpleDateFormat(pattern, locale).format(Date(atMillis))
}

/**
 * F1: the main stream passed the check before saving and the background stream of its own did not;
 * by the paths of their addresses (never the sign-in), as the assistant names them.
 */
@Composable
private fun BackgroundFailedLines(main: LastCheck, background: String) {
    val proof = if (main.picture) R.string.camera_check_proof_picture_sound else R.string.camera_check_proof_sound
    Text(
        stringResource(R.string.camera_check_stream_main, pathOf(main.mainUrl), stringResource(proof)),
        modifier = Modifier.testTag("camera_save_main_passed"),
    )
    Text(
        stringResource(R.string.camera_check_stream_background, pathOf(background), stringResource(R.string.camera_check_proof_failed)),
        style = MaterialTheme.typography.titleSmall,
        color = NapTheme.extended.warning,
        modifier = Modifier
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag("camera_save_background_failed"),
    )
}

/** Issue #132: the stream a save check failed for, by the path of its address (never the sign-in). */
@Composable
private fun CheckedStream(url: String) {
    val path = pathOf(url)
    if (path.isEmpty()) return
    Text(
        stringResource(R.string.camera_check_failed_stream, path),
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.testTag("camera_save_failed_stream"),
    )
}

/** UI review O5: how a row that takes no tap is drawn, the alpha of a locked Material button. */
private const val LOCKED_ALPHA = 0.38f

/** The gap between the buttons of the edit page. */
private const val BUTTON_GAP_DP = 8
