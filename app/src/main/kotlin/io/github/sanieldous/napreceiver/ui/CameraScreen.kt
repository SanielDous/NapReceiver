package io.github.sanieldous.napreceiver.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.hintText
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.unit.dp
import io.github.sanieldous.napreceiver.R
import io.github.sanieldous.napreceiver.core.camera.AcceptedCertificate
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.CameraList
import io.github.sanieldous.napreceiver.core.camera.ConnectionFailure
import io.github.sanieldous.napreceiver.core.camera.ConnectionTestResult
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.camera.RememberedCertificates
import io.github.sanieldous.napreceiver.core.camera.TrackKind
import io.github.sanieldous.napreceiver.core.discovery.PickedAddress
import io.github.sanieldous.napreceiver.core.settings.CameraSettings
import io.github.sanieldous.napreceiver.data.LastCheck
import io.github.sanieldous.napreceiver.discovery.SearchState
import io.github.sanieldous.napreceiver.discovery.StreamsResult
import io.github.sanieldous.napreceiver.playback.LiveCheck
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow

/**
 * F1, F2: set up or change the camera. Everything that belongs to the camera is on this screen
 * (S6). While monitoring runs the camera cannot be saved, so that what is monitored and what is
 * shown here never differ.
 *
 * Issue #114, variant A: a new camera is set up by a short assistant with three pages, find, sign
 * in and check ([CameraAssistant]); a stored camera is changed on one page ([CameraEditPage]).
 * Both keep what is typed in one form here, so that it survives the pages, an alarm and a
 * rotation. Leaving with changes that are not saved asks first.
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
    alarmSounding: Boolean = false,
    onAcknowledge: () -> Unit = { },
    testAlarmSounding: Boolean = false,
    onAcknowledgeTestAlarm: () -> Unit = { },
    // Issue #93: a start of monitoring waits until the screen is left (a tap on the reminder after
    // a restart of the phone). The screen is left the usual way, with the question about edits.
    startWaiting: Boolean = false,
    // Issue #114: the screen is on its way out (a transition); Android's back is no longer its own.
    leaving: Boolean = false,
    // Issue #114: the check of picture and sound, with the stream kept playing for the page. Without
    // it the connection test stands in, without a live picture.
    onCheck: suspend (String) -> LiveCheck = { url -> testedOnly(onTest, url) },
    // Issue #114: the last check of the stored camera that passed, and the way to keep a new one.
    lastCheck: LastCheck? = null,
    onCheckPassed: (LastCheck) -> Unit = { },
    // Issue #250, F1a: the names of the other cameras, for the hint on a name that is taken.
    takenNames: List<String> = emptyList(),
    // Issue #250, F1a: the page of the one stored camera offers to add another; null elsewhere.
    onAddCamera: (() -> Unit)? = null,
    // F4b: the certificates remembered for the camera, or accepted during this visit, one for each
    // place; the tests that are passed in use them. One the user accepts goes to [onAcceptCertificate].
    certificates: RememberedCertificates = RememberedCertificates(),
    onAcceptCertificate: (AcceptedCertificate) -> Unit = { },
) {
    // F4b: every test and check of this screen may meet a certificate to decide on; the question
    // is asked here, above the pages, whichever page ran it.
    var question by remember { mutableStateOf<CertificateQuestion?>(null) }
    fun heard(url: String, result: ConnectionTestResult) {
        CertificateQuestion.of(url, result)?.let { question = it }
    }
    val testing: suspend (String) -> ConnectionTestResult = { url -> onTest(url).also { heard(url, it) } }
    val testingAudioOnly: suspend (String) -> ConnectionTestResult = { url -> onTestAudioOnly(url).also { heard(url, it) } }
    val checking: suspend (String) -> LiveCheck = { url -> onCheck(url).also { heard(url, it.result) } }
    // A question left open when monitoring starts is stale once it ends.
    LaunchedEffect(monitoring) {
        if (monitoring) question = null
    }
    CompositionLocalProvider(LocalTakenNames provides takenNames) {
        CameraScreenContent(
            camera, newId, credentialsLost, monitoring, busy, saveFailed, testing, testingAudioOnly, onAllowLocalNetwork, onSearch,
            onFindStreams, onSave, onDelete, onBack, alarmSounding, onAcknowledge, testAlarmSounding, onAcknowledgeTestAlarm,
            startWaiting, leaving, checking, lastCheck, onCheckPassed, onAddCamera, certificates,
        )
    }
    // Nothing stands in front of the button to acknowledge an alarm; the question waits.
    question?.takeIf { !alarmSounding && !monitoring }?.let { open ->
        CertificateQuestionDialog(
            question = open,
            onAccept = {
                question = null
                onAcceptCertificate(open.shown)
            },
            onDismiss = { question = null },
        )
    }
}

/** Issue #250, F1a: the names of the other stored cameras, for [NameTakenHint]. */
internal val LocalTakenNames = staticCompositionLocalOf { emptyList<String>() }

/**
 * Issue #250, F1a: a small hint below the name field where another camera has the same name. Two
 * cameras may have the same name (the list tells them apart by their address); it never blocks
 * saving. TalkBack reads it as it appears.
 */
@Composable
internal fun NameTakenHint(name: String) {
    if (!CameraList.nameTaken(name, LocalTakenNames.current)) return
    Text(
        stringResource(R.string.camera_name_taken),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .padding(start = 16.dp)
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag("camera_name_taken"),
    )
}

@Composable
private fun CameraScreenContent(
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
    alarmSounding: Boolean,
    onAcknowledge: () -> Unit,
    testAlarmSounding: Boolean,
    onAcknowledgeTestAlarm: () -> Unit,
    startWaiting: Boolean,
    leaving: Boolean,
    onCheck: suspend (String) -> LiveCheck,
    lastCheck: LastCheck?,
    onCheckPassed: (LastCheck) -> Unit,
    onAddCamera: (() -> Unit)?,
    certificates: RememberedCertificates,
) {
    val form = rememberCameraForm(camera, newId)
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    // Issue #250: "add camera" from this page leaves it like the arrow: with edits, it asks first.
    var confirmDiscardForAdd by remember { mutableStateOf(false) }
    // Issue #114: the page of the assistant. Kept like the fields (F4): restored state must never
    // bring the check of a password that is no longer there.
    var page by remember { mutableStateOf(CameraPage.FIND) }

    /**
     * Issue #93: leaving asks first when something typed here would be lost, also while monitoring
     * runs: what was typed can be saved once it has ended.
     */
    fun leave() {
        if (form.changed()) confirmDiscard = true else onBack()
    }

    // Issue #114: back goes one page of the assistant back, with everything typed kept; from its
    // first page, and on the page of a stored camera, it leaves the screen.
    fun back() {
        if (camera == null && page != CameraPage.FIND) page = CameraPage.entries[page.ordinal - 1] else leave()
    }

    // Android's back goes the same way as the arrow at the top. The screen takes it itself; the
    // way back of the app leaves it to the screen (AppScreen).
    BackHandler(enabled = !leaving) { back() }

    // Once per start that waits: "keep editing" keeps the screen, and the start follows whenever
    // the screen is left later, by saving or by leaving it.
    LaunchedEffect(startWaiting) {
        if (startWaiting) leave()
    }

    // An open keyboard can push the top of the screen out of view (Android pans the window to the
    // field). When an alarm starts, it closes, so that the button to acknowledge it is in view.
    val focusManager = LocalFocusManager.current
    LaunchedEffect(alarmSounding) {
        if (alarmSounding) focusManager.clearFocus()
    }
    // Issue #93: while an alarm sounds, nothing stands in front of the button to acknowledge it.
    // The questions about leaving and deleting close (the pages close their own), and none of them
    // opens again until the alarm is acknowledged. Nothing is lost by that; the edits stay, and the
    // question comes again on the next way out.
    LaunchedEffect(alarmSounding, confirmDiscard, confirmDelete, confirmDiscardForAdd) {
        if (alarmSounding) {
            confirmDiscard = false
            confirmDelete = false
            confirmDiscardForAdd = false
        }
    }
    // Issue #250, F1a: deleting is locked while monitoring runs; a question left open goes with it.
    LaunchedEffect(monitoring) {
        if (monitoring) confirmDelete = false
    }
    if (confirmDiscardForAdd && !alarmSounding && onAddCamera != null) {
        AlertDialog(
            onDismissRequest = { confirmDiscardForAdd = false },
            modifier = Modifier.testTag("camera_discard_for_add"),
            title = { Text(stringResource(R.string.camera_discard_title)) },
            text = { Text(stringResource(R.string.camera_discard_text)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDiscardForAdd = false
                        onAddCamera()
                    },
                    modifier = Modifier.testTag("camera_discard_for_add_confirm"),
                ) { Text(stringResource(R.string.action_discard)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDiscardForAdd = false }) { Text(stringResource(R.string.action_keep_editing)) }
            },
        )
    }

    val haptics = LocalHapticFeedback.current
    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .testTag("camera_screen"),
        topBar = {
            // Edge to edge: in landscape the button to acknowledge keeps clear of a cutout as well.
            Column(modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
                ScreenTopBar(
                    title = if (camera == null) {
                        stringResource(R.string.camera_title_new)
                    } else {
                        camera.settings.name.ifBlank { stringResource(R.string.camera_title_edit) }
                    },
                    onBack = ::back,
                    backTag = "camera_back",
                )
                // Issue #93: an alarm is acknowledged right here, above whatever is scrolled into
                // view, so that no edit has to be left behind for it. The button of the home screen.
                // It stands outside the pages, so a page that slides in never fades it.
                if (alarmSounding) {
                    Button(
                        onClick = {
                            // Issue #114: felt in the dark, unless touch feedback is off on the phone.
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
                            .testTag("camera_acknowledge"),
                    ) {
                        Text(stringResource(R.string.action_acknowledge))
                    }
                }
                // O8: opened from the setup, a test alarm may still sound; it is ended here too.
                // Beside the button of a real alarm, never in its place.
                if (testAlarmSounding) TestAlarmBar(onAcknowledge = onAcknowledgeTestAlarm, tag = "camera_test_alarm_bar")
                if (camera == null) SectionsHeader(page)
            }
        },
        // Edge to edge: clear of the system bars and a cutout, and of the keyboard, so that the
        // field with the focus can be scrolled into view above it.
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        val content = Modifier
            .padding(padding)
            .fillMaxSize()
        if (camera == null) {
            CameraAssistant(
                form = form,
                page = page,
                onPage = { page = it },
                monitoring = monitoring,
                busy = busy,
                saveFailed = saveFailed,
                alarmSounding = alarmSounding,
                onSearch = onSearch,
                onFindStreams = onFindStreams,
                onCheck = onCheck,
                onAllowLocalNetwork = onAllowLocalNetwork,
                onSave = onSave,
                onCheckPassed = onCheckPassed,
                modifier = content,
            )
        } else {
            CameraEditPage(
                camera = camera,
                form = form,
                credentialsLost = credentialsLost,
                monitoring = monitoring,
                busy = busy,
                saveFailed = saveFailed,
                alarmSounding = alarmSounding,
                lastCheck = lastCheck,
                onTest = onTest,
                onTestAudioOnly = onTestAudioOnly,
                onCheck = onCheck,
                onAllowLocalNetwork = onAllowLocalNetwork,
                onSearch = onSearch,
                onFindStreams = onFindStreams,
                onSave = onSave,
                onCheckPassed = onCheckPassed,
                onDelete = { confirmDelete = true },
                discardAsked = confirmDiscard,
                modifier = content,
                onAddCamera = onAddCamera?.let { add -> { if (form.changed()) confirmDiscardForAdd = true else add() } },
                certificates = certificates,
            )
        }
    }

    if (confirmDelete && camera != null && !alarmSounding) {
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
                    // Cannot be undone: red, like "Reset all settings".
                    Text(stringResource(R.string.action_delete_camera), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }

    if (confirmDiscard && !alarmSounding) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            modifier = Modifier.testTag("camera_discard"),
            title = { Text(stringResource(R.string.camera_discard_title)) },
            // While monitoring runs nothing can be saved; the question says so instead of
            // offering to keep editing towards a save that cannot come.
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(if (monitoring) R.string.camera_discard_text_monitoring else R.string.camera_discard_text),
                        modifier = Modifier.testTag("camera_discard_text"),
                    )
                    // Only without monitoring: a start is waiting only while nothing runs.
                    if (startWaiting && !monitoring) {
                        Text(
                            stringResource(R.string.camera_discard_text_restart),
                            modifier = Modifier.testTag("camera_discard_restart"),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDiscard = false
                        onBack()
                    },
                    modifier = Modifier.testTag("camera_discard_confirm"),
                ) {
                    Text(stringResource(R.string.action_discard))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmDiscard = false },
                    modifier = Modifier.testTag("camera_discard_keep"),
                ) {
                    Text(stringResource(R.string.action_keep_editing))
                }
            },
        )
    }
}

/** Issue #114: the pages of the assistant for a new camera, in their order. */
internal enum class CameraPage { FIND, SIGN_IN, CHECK }

/**
 * What is typed for the camera, shared by the pages. F4: credentials and addresses (which can hold
 * credentials) are kept only in memory, never in the saved state of the screen; the activity
 * handles rotation itself, so nothing typed is lost by it. Only the name and the id are saved.
 */
@Stable
internal class CameraForm(stored: Camera?, val id: String, savedName: MutableState<String>) {
    // The stored camera the form shows; the service may store a newer one meanwhile (see [takeOver]).
    var stored: Camera? = stored
        private set

    var name by savedName
    var mainUrl by mutableStateOf(stored?.settings?.mainUrl.orEmpty())
    var backgroundUrl by mutableStateOf(stored?.settings?.backgroundUrl.orEmpty())
    var user by mutableStateOf(stored?.credentials?.user.orEmpty())
    var password by mutableStateOf(stored?.credentials?.password.orEmpty())

    // F38: the id the camera can be found again by. It belongs to the address it was read at.
    var deviceId by mutableStateOf(stored?.settings?.deviceId)

    // Kept like the addresses it belongs to: restored state must never pair it with other addresses.
    var audioOnly by mutableStateOf(stored?.settings?.audioOnlyInBackground ?: false)

    // A stored camera that cannot be used says why at once, e.g. an address refused since it was saved.
    var problems by mutableStateOf(stored?.problems().orEmpty())

    // Only how the password is drawn. Hidden again whenever the screen is built anew.
    var passwordShown by mutableStateOf(false)

    fun edited(): Camera = Camera(
        id = id,
        settings = (stored?.settings ?: CameraSettings(name = "", mainUrl = "")).copy(
            name = name.trim(),
            mainUrl = mainUrl.trim(),
            backgroundUrl = backgroundUrl.trim(),
            audioOnlyInBackground = audioOnly,
            deviceId = deviceId,
        ),
        credentials = Credentials(user, password),
    )

    // What the screen showed when it opened, in the form that saving compares: whatever differs
    // from it would be lost by leaving.
    private var opened = edited()

    fun changed(): Boolean = edited() != opened

    /**
     * UI review O2, F38: the service stored [fresh] while the page was open: the camera found again
     * at another address, or its device id learnt. What the user did not change follows it, so that
     * saving a new name does not write the old address or an empty device id back over the newer
     * ones; what the user typed stays. The device id goes with the address it was read at.
     */
    fun takeOver(fresh: Camera) {
        val before = stored ?: return
        if (fresh.id != id || fresh == before) return
        val opening = opened
        stored = fresh
        // As saving compares: a text by its trimmed words, the sign-in exactly as it is stored (a
        // space typed into a password is a change; review of PR 282).
        fun follow(now: String, was: String, newer: String): String = if (now.trim() == was) newer else now
        fun followExactly(now: String, was: String, newer: String): String = if (now == was) newer else now
        name = follow(name, opening.settings.name, fresh.settings.name)
        mainUrl = follow(mainUrl, opening.settings.mainUrl, fresh.settings.mainUrl)
        backgroundUrl = follow(backgroundUrl, opening.settings.backgroundUrl, fresh.settings.backgroundUrl)
        user = followExactly(user, opening.credentials.user, fresh.credentials.user)
        password = followExactly(password, opening.credentials.password, fresh.credentials.password)
        if (audioOnly == opening.settings.audioOnlyInBackground) audioOnly = fresh.settings.audioOnlyInBackground
        if (PickedAddress.hostOf(mainUrl) == PickedAddress.hostOf(fresh.settings.mainUrl)) deviceId = fresh.settings.deviceId
        // What leaving compares with: the newer camera as the page would have shown it.
        opened = Camera(
            id = id,
            settings = fresh.settings.copy(
                name = fresh.settings.name.trim(),
                mainUrl = fresh.settings.mainUrl.trim(),
                backgroundUrl = fresh.settings.backgroundUrl.trim(),
            ),
            credentials = Credentials(fresh.credentials.user, fresh.credentials.password),
        )
    }

    /**
     * Issue #114: what the app fills in by itself (a camera picked, the streams it names, an address
     * to start from by hand) is no change of the user's: as long as nothing was typed, leaving does
     * not ask. On top of something typed it changes nothing about that.
     */
    fun fillByApp(fill: () -> Unit) {
        val untouched = !changed()
        fill()
        if (untouched) opened = edited()
    }
}

@Composable
private fun rememberCameraForm(camera: Camera?, newId: () -> String): CameraForm {
    // One id for the whole visit, so that saving twice cannot create two cameras.
    val id = rememberSaveable { camera?.id ?: newId() }
    val name = rememberSaveable { mutableStateOf(camera?.settings?.name.orEmpty()) }
    val form = remember { CameraForm(camera, id, name) }
    // UI review O2: a camera the service stored anew while the page is open (F38).
    LaunchedEffect(camera) { camera?.let(form::takeOver) }
    return form
}

/**
 * Issue #114: the three parts of the assistant at the top, the way the setup shows its place. Not
 * "step X of Y": the way branches with what the search finds. TalkBack hears one sentence.
 */
@Composable
private fun SectionsHeader(page: CameraPage) {
    val names = listOf(
        stringResource(R.string.camera_section_find),
        stringResource(R.string.camera_section_sign_in),
        stringResource(R.string.camera_section_check),
    )
    val description = stringResource(R.string.camera_sections_now, names[page.ordinal])
    BoxWithConstraints(
        modifier = Modifier
            // Issue #161: on a tablet in the column of the page below it.
            .formColumn()
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 8.dp)
            .testTag("camera_sections")
            .clearAndSetSemantics { contentDescription = description },
    ) {
        // Where the three names do not fit side by side, each whole in its third (measured, in
        // bold, the weight of the current one), only the name of the part one is in stands below
        // the bars. A fixed width per name cut Polish "Wyszukiwanie" at font 1.3 (review of #320).
        val measurer = rememberTextMeasurer()
        val labelStyle = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
        val widest = remember(names, labelStyle, measurer) {
            names.maxOf { measurer.measure(it, labelStyle, softWrap = false, maxLines = 1).size.width }
        }
        val gap = with(LocalDensity.current) { SECTION_GAP_DP.dp.roundToPx() }
        // In a low window (landscape) the header takes one line: the bars, and the name of the part.
        if (LocalConfiguration.current.screenHeightDp < LOW_WINDOW_DP) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                    names.indices.forEach { index -> SectionBar(index <= page.ordinal, Modifier.weight(1f)) }
                }
                SectionLabel(names[page.ordinal], current = true)
            }
            return@BoxWithConstraints
        }
        val compact = widest > (constraints.maxWidth - gap * (names.size - 1)) / names.size
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(SECTION_GAP_DP.dp)) {
                names.forEachIndexed { index, label ->
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        SectionBar(index <= page.ordinal, Modifier.fillMaxWidth())
                        if (!compact) SectionLabel(label, current = index == page.ordinal)
                    }
                }
            }
            if (compact) SectionLabel(names[page.ordinal], current = true)
        }
    }
}

@Composable
private fun SectionBar(reached: Boolean, modifier: Modifier) {
    Spacer(
        modifier
            .height(4.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(if (reached) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant),
    )
}

@Composable
private fun SectionLabel(label: String, current: Boolean) {
    Text(
        label,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = if (current) FontWeight.Bold else FontWeight.Normal,
        color = if (current) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** The gap between the three parts of the header of the assistant. */
private const val SECTION_GAP_DP = 8

/** Below this height of the window the header of the assistant takes one line. */
private const val LOW_WINDOW_DP = 480

/**
 * Brings the first field in error into view and gives it the focus (the fix of #110): otherwise
 * the field typed into last keeps it, and with the keyboard open Android keeps that field in view,
 * moving the page back to it, so that the field in error and its message stood out of view.
 */
@Stable
internal class FieldFocus(private val scroll: ScrollState, private val margin: Int) {
    private val requesters = HashMap<Any, FocusRequester>()
    private val places = HashMap<Any, LayoutCoordinates>()
    private var viewport: LayoutCoordinates? = null

    /** The scrolling column, so that a field knows where it stands in it. */
    fun Modifier.viewport(): Modifier = onGloballyPositioned { viewport = it }

    /** A field that can be brought into view by [key]. */
    fun Modifier.target(key: Any): Modifier =
        focusRequester(requesters.getOrPut(key) { FocusRequester() }).onGloballyPositioned { places[key] = it }

    /** Focus first, then scroll, so that the keyboard does not pull the page back. */
    suspend fun show(key: Any) {
        runCatching { requesters[key]?.requestFocus() }
        val field = places[key]?.takeIf { it.isAttached } ?: return
        val outer = viewport?.takeIf { it.isAttached } ?: return
        val top = outer.localPositionOf(field, Offset.Zero).y.roundToInt() + scroll.value
        scroll.animateScrollTo((top - margin).coerceAtLeast(0))
    }
}

@Composable
internal fun rememberFieldFocus(scroll: ScrollState): FieldFocus {
    val margin = with(LocalDensity.current) { 16.dp.roundToPx() }
    return remember(scroll) { FieldFocus(scroll, margin) }
}

/** The connection test standing in for the live check, where no player of its own is given. */
internal suspend fun testedOnly(onTest: suspend (String) -> ConnectionTestResult, url: String): LiveCheck {
    val result = connectionTest(onTest, url)
    return LiveCheck(result, soundArrived = result is ConnectionTestResult.Reachable && result.hasAudio, preview = null)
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

/** Runs a live check; a check that breaks down is a stream that cannot be read. */
internal suspend fun liveCheck(onCheck: suspend (String) -> LiveCheck, url: String): LiveCheck =
    try {
        onCheck(url)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        LiveCheck(ConnectionTestResult.Failed(ConnectionFailure.STREAM_UNREADABLE, failure.javaClass.simpleName), false, null)
    }

/** Whether two forms of the camera lead to the same streams, credentials included. */
internal fun sameStreams(a: Camera, b: Camera): Boolean =
    a.mainStreamUrl == b.mainStreamUrl && a.backgroundStreamUrl == b.backgroundStreamUrl

/**
 * F3: what went wrong and what to do about it. The short causes of the card and the alarm screen
 * stay short; here there is room to say where to look.
 */
internal fun failureText(reason: ConnectionFailure, streamsButton: Boolean = false): Int = when (reason) {
    ConnectionFailure.AUTHENTICATION_FAILED -> R.string.camera_test_auth_failed
    ConnectionFailure.NO_ANSWER -> R.string.camera_test_no_answer
    ConnectionFailure.NO_ANSWER_THROUGH_VPN -> R.string.camera_test_no_answer_vpn
    ConnectionFailure.NO_WIFI -> R.string.camera_test_no_wifi
    ConnectionFailure.VPN_BLOCKS_HOME_NETWORK -> R.string.camera_test_vpn_blocks
    ConnectionFailure.NO_ANSWER_THROUGH_VPN_OVER_MOBILE_DATA -> R.string.camera_test_no_answer_vpn_mobile
    ConnectionFailure.NO_WIFI_OR_VPN -> R.string.camera_test_no_wifi_or_vpn
    ConnectionFailure.NOT_IN_VPN -> R.string.camera_test_not_in_vpn
    ConnectionFailure.VPN_WITHOUT_NAME_SERVER -> R.string.camera_test_vpn_without_name_server
    ConnectionFailure.PERMISSION_MISSING -> R.string.camera_local_network_permission
    // Only where the button stands that the text names.
    ConnectionFailure.STREAM_NOT_FOUND -> if (streamsButton) R.string.camera_test_not_found else R.string.camera_test_not_found_setup
    ConnectionFailure.STREAM_UNREADABLE -> R.string.camera_test_unreadable
    ConnectionFailure.MONITORING_RUNNING -> R.string.camera_locked_while_monitoring
    ConnectionFailure.CERTIFICATE_NOT_CONFIRMED -> R.string.camera_test_certificate_not_confirmed
    ConnectionFailure.CERTIFICATE_CHANGED -> R.string.camera_test_certificate_changed
    ConnectionFailure.NO_TLS -> R.string.camera_test_no_tls
    ConnectionFailure.TLS_FAILED -> R.string.camera_test_tls_failed
}

/** Points from a button to the fields in error above it, which may be out of view. */
@Composable
internal fun CheckFieldsLine() {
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
 * the screen offers to ask the camera for its streams, so a text may point to it.
 */
@Composable
internal fun TestResult(
    label: Int?,
    result: ConnectionTestResult,
    onAllowLocalNetwork: () -> Unit,
    streamsButton: Boolean = false,
    // The text of a failure where the page has its own words for it.
    text: Int? = null,
    // Issue #356: the page lets the user choose another main stream ("Haupt-Stream" above).
    otherStreamHint: Boolean = false,
) {
    // TalkBack reads the outcome when it appears; nothing else on the screen changes then.
    val announced = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    Column(
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.testTag("camera_test_result"),
    ) {
        if (label != null) Text(stringResource(label), style = MaterialTheme.typography.titleSmall)
        when (result) {
            is ConnectionTestResult.Reachable -> {
                Text(stringResource(R.string.camera_test_ok), modifier = announced)
                // Issue #323: a picture track no decoder of the phone takes is not named as a picture.
                result.shownTracks.forEach { track ->
                    val kind = when (track.kind) {
                        TrackKind.VIDEO -> R.string.track_video
                        TrackKind.AUDIO -> R.string.track_audio
                        TrackKind.OTHER -> R.string.track_other
                    }
                    val format = listOf(track.formatName, track.detail).filter { it.isNotEmpty() }.joinToString(", ")
                    Text(stringResource(R.string.camera_test_track, stringResource(kind), format))
                }
                // Issue #356: a picture no decoder of this phone takes; whether the camera has another
                // stream is not known here, so the hint says "if".
                if (result.pictureUnplayable) {
                    Text(
                        listOfNotNull(
                            stringResource(R.string.camera_test_unplayable_picture),
                            stringResource(R.string.camera_test_other_stream_hint).takeIf { otherStreamHint },
                        ).joinToString(" "),
                        modifier = Modifier.testTag("camera_test_unplayable_picture"),
                    )
                }
                if (!result.hasAudio) {
                    Text(
                        stringResource(R.string.camera_test_no_audio),
                        color = NapTheme.extended.warning,
                        modifier = announced.testTag("camera_test_no_audio"),
                    )
                }
            }

            is ConnectionTestResult.Failed -> {
                Text(
                    stringResource(text ?: failureText(result.reason, streamsButton)),
                    color = NapTheme.extended.warning,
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
                TechnicalDetails(result)
            }
        }
    }
}

/** For a bug report, not for the night: folded away, and in the log as well. It never holds credentials (F4). */
@Composable
internal fun TechnicalDetails(result: ConnectionTestResult.Failed) {
    if (result.technical.isEmpty()) return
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

/** The password with its eye: only what is drawn changes; the password stays where it was (F4). */
@Composable
internal fun PasswordField(
    form: CameraForm,
    onChange: (String) -> Unit,
    hint: Int? = null,
    error: Int? = null,
    imeAction: ImeAction = ImeAction.Done,
    enabled: Boolean = true,
    onDone: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Field(
        value = form.password,
        onChange = onChange,
        label = R.string.field_password,
        tag = "camera_password",
        keyboard = KeyboardType.Password,
        secret = !form.passwordShown,
        hint = hint,
        error = error,
        imeAction = imeAction,
        enabled = enabled,
        onDone = onDone,
        trailing = {
            IconButton(
                onClick = { form.passwordShown = !form.passwordShown },
                modifier = Modifier.testTag("camera_password_show"),
            ) {
                Icon(
                    painterResource(if (form.passwordShown) R.drawable.ic_visibility_off else R.drawable.ic_visibility),
                    contentDescription = stringResource(
                        if (form.passwordShown) R.string.action_hide_password else R.string.action_show_password,
                    ),
                )
            }
        },
        modifier = modifier,
    )
}

@Composable
internal fun Field(
    value: String,
    onChange: (String) -> Unit,
    label: Int,
    tag: String,
    placeholder: String? = null,
    keyboard: KeyboardType = KeyboardType.Text,
    secret: Boolean = false,
    hint: Int? = null,
    error: Int? = null,
    imeAction: ImeAction = ImeAction.Next,
    trailing: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    onDone: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val support = error ?: hint
    val name = stringResource(label)
    // Material keeps room above the field for a label of one line, in the border. A longer one,
    // with a large font or on a narrow phone, stood above that room and was cut off (screens check:
    // "Background stream address (optional)" at font 1.3 on a 320 dp phone). Such a label stands
    // above the field instead, whole. Material 3 1.5 has a label above the field only for fields
    // with a TextFieldState, not for this one.
    // [modifier] (the focus and the place of FieldFocus) goes on the whole: a request for the focus
    // goes on to the field, the first that can take it, and a field in error is brought into view
    // with the label above it.
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val requester = remember { FocusRequester() }
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val measurer = rememberTextMeasurer()
        val labelStyle = MaterialTheme.typography.bodySmall
        val labelWidth = remember(name, labelStyle, measurer) {
            measurer.measure(name, labelStyle, softWrap = false, maxLines = 1).size.width
        }
        // Material takes the padding of each side off the width, each rounded on its own.
        val direction = LocalLayoutDirection.current
        val padding = OutlinedTextFieldDefaults.contentPaddingWithoutLabel()
        val inset = with(LocalDensity.current) {
            padding.calculateLeftPadding(direction).roundToPx() + padding.calculateRightPadding(direction).roundToPx()
        }
        val inBorder = labelWidth <= constraints.maxWidth - inset
        Column {
            if (!inBorder) {
                // The colours of Material's own label: the error colour, the colour of the focus,
                // dimmed while the field is off.
                val colors = OutlinedTextFieldDefaults.colors()
                Text(
                    name,
                    style = labelStyle.copy(
                        hyphens = Hyphens.Auto,
                        localeList = LocaleList(LocalConfiguration.current.locales.toLanguageTags()),
                    ),
                    color = when {
                        !enabled -> colors.disabledLabelColor
                        error != null -> colors.errorLabelColor
                        focused -> colors.focusedLabelColor
                        else -> colors.unfocusedLabelColor
                    },
                    modifier = Modifier
                        .padding(start = FIELD_LABEL_START_DP.dp, bottom = 4.dp)
                        // A tap on it goes to the field, as one on Material's label does.
                        .pointerInput(enabled) {
                            if (enabled) detectTapGestures { runCatching { requester.requestFocus() } }
                        }
                        // TalkBack hears the name with the field (hint text there), not on its own.
                        .semantics { hideFromAccessibility() }
                        .testTag(tag + "_label"),
                )
            }
            FieldBox(
                value, onChange, name.takeIf { inBorder }, name, tag, placeholder, keyboard, secret, support, error,
                imeAction, trailing, enabled, onDone, interaction, Modifier.focusRequester(requester),
            )
        }
    }
}

@Composable
private fun FieldBox(
    value: String,
    onChange: (String) -> Unit,
    label: String?,
    name: String,
    tag: String,
    placeholder: String?,
    keyboard: KeyboardType,
    secret: Boolean,
    support: Int?,
    error: Int?,
    imeAction: ImeAction,
    trailing: (@Composable () -> Unit)?,
    enabled: Boolean,
    onDone: (() -> Unit)?,
    interaction: MutableInteractionSource,
    modifier: Modifier,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        enabled = enabled,
        label = label?.let { text -> { Text(text) } },
        placeholder = placeholder?.let { text -> { Text(text) } },
        trailingIcon = trailing,
        supportingText = support?.let { id -> { Text(stringResource(id)) } },
        // Issue #114, decision of 13.12.2026: errors of input fields stay in the error colour of Material.
        isError = error != null,
        singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        // Nothing typed here is ordinary text: no autocorrect, no capital letters. "Next" on the
        // keyboard goes on to the next field.
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            keyboardType = keyboard,
            imeAction = imeAction,
        ),
        // Issue #114: "Done" on the last field does what the button of the page does.
        keyboardActions = if (onDone != null) KeyboardActions(onDone = { onDone() }) else KeyboardActions.Default,
        interactionSource = interaction,
        modifier = modifier
            .fillMaxWidth()
            // The name of a field with its label above it, for TalkBack. A label in the border is a
            // text inside the field, which TalkBack reads with it. Not as the field's text: Android
            // takes the typed value as the text of a field and no other, and a field with a text of
            // its own is told as plain text, not as a field (AccessibilityNodeInfo of Compose UI
            // 1.13). The hint text is the field's own name, with a value and without one, as the
            // hint of Material's text fields for views is; that TalkBack says it is on the device
            // test list (spec 13.5).
            .then(if (label == null) Modifier.semantics { hintText = name } else Modifier)
            .testTag(tag),
    )
}

/** Where a label above a field starts, below where one in the border would. */
private const val FIELD_LABEL_START_DP = 4

/**
 * Issue #114: the column of a page. It scrolls; [pinned] (the main action of the page, with what
 * belongs right next to it) stands at the bottom, above the keyboard and the navigation bar, as in
 * the setup. A line above it shows while there is more of the page below. [bottom] (the other
 * buttons) ends the page and, when the content is shorter than the window, stands at its bottom,
 * where the thumb is. In a very low window (landscape with the keyboard, a large font on a small
 * phone) nothing is pinned: everything scrolls together, so that the content keeps some room.
 */
@Composable
internal fun PageColumn(
    scroll: ScrollState,
    focus: FieldFocus?,
    tag: String,
    modifier: Modifier = Modifier,
    pinned: (@Composable () -> Unit)? = null,
    bottom: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    BoxWithConstraints(modifier = modifier.testTag(tag)) {
        val fontScale = LocalDensity.current.fontScale
        val pin = pinned != null && maxHeight >= (PIN_MIN_HEIGHT_DP + PIN_PER_FONT_DP * fontScale).dp
        // One structure for both ways: the content stays where it is in the composition when the
        // main action moves between the bottom and the end of the page (a keyboard opening in a
        // low window), so that a field keeps its focus and the keyboard stays open. Only the
        // buttons move.
        Column(modifier = Modifier.fillMaxSize()) {
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                val viewportHeight = maxHeight
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .then(focus?.run { Modifier.viewport() } ?: Modifier)
                        .verticalScroll(scroll),
                ) {
                    Column(
                        modifier = Modifier
                            // Issue #161: on a tablet a centred column; the page scrolls in its whole width.
                            .formColumn()
                            .heightIn(min = viewportHeight)
                            .padding(horizontal = 16.dp)
                            .padding(top = 8.dp, bottom = 16.dp),
                        verticalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            bottom()
                            if (!pin) pinned?.invoke()
                        }
                    }
                }
            }
            if (pin) {
                // Always there while pinned, so that the room of the page does not change when it shows.
                HorizontalDivider(
                    modifier = Modifier.formColumn().testTag("camera_pinned_divider"),
                    color = if (scroll.canScrollForward) MaterialTheme.colorScheme.outlineVariant else Color.Transparent,
                )
                Column(
                    modifier = Modifier
                        .formColumn()
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                        .testTag("camera_pinned"),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) { pinned?.invoke() }
            }
        }
    }
}

/** How high the room of a page must be for its main action to be pinned: a part fixed, a part growing with the font. */
private const val PIN_MIN_HEIGHT_DP = 160
private const val PIN_PER_FONT_DP = 60
