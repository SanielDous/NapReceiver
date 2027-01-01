package io.github.sanieldous.napreceiver.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.sanieldous.napreceiver.R
import io.github.sanieldous.napreceiver.core.camera.CameraProblem
import io.github.sanieldous.napreceiver.core.camera.CheckVerdict
import io.github.sanieldous.napreceiver.core.camera.ConnectionFailure
import io.github.sanieldous.napreceiver.core.camera.TrackKind
import io.github.sanieldous.napreceiver.core.discovery.FoundCamera
import io.github.sanieldous.napreceiver.core.discovery.ManualAddress
import io.github.sanieldous.napreceiver.core.discovery.PickedAddress
import io.github.sanieldous.napreceiver.core.stream.RtspUrl
import io.github.sanieldous.napreceiver.discovery.SearchProblem
import io.github.sanieldous.napreceiver.discovery.StreamsResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Issue #114, a, c, d: the search runs at once and shows what it finds as it finds it. "Enter by
 * hand" is always at the bottom, during the search, with results and without (decision of
 * 13.12.2026).
 */
@Composable
internal fun FindPage(
    state: AssistantState,
    animate: Boolean,
    onPick: (FoundCamera) -> Unit,
    onByHand: () -> Unit,
    onSearchAgain: () -> Unit,
    onAllowLocalNetwork: () -> Unit,
) {
    val search = state.search
    // Devices without a stream port cannot be picked; they stand greyed at the end (c).
    val cameras = search.cameras.sortedBy { !it.usable() }
    val usable = cameras.filter { it.usable() }
    // c: the user picks. Only a single camera, once the search has ended, is picked already: while
    // it runs a second one may still come, and a tap must never land on a camera that moved there.
    LaunchedEffect(usable.map { it.host }, search.finished) {
        if (state.selectedHost != null && usable.none { it.host == state.selectedHost }) {
            state.selectedHost = null
            state.chosen = false
        }
        if (!state.chosen) state.selectedHost = usable.singleOrNull()?.host?.takeIf { search.finished }
    }
    val running = !search.finished
    // d: with nothing found, searching again is the way most likely to help.
    val againFilled = search.finished && cameras.isEmpty() && search.problem == null
    val again: @Composable () -> Unit = {
        val againModifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .semantics { filledButton = againFilled }
            .testTag("camera_find_again")
        if (againFilled) {
            Button(onClick = onSearchAgain, modifier = againModifier) { Text(stringResource(R.string.action_search_again)) }
        } else {
            OutlinedButton(onClick = onSearchAgain, modifier = againModifier) { Text(stringResource(R.string.action_search_again)) }
        }
    }
    PageColumn(
        scroll = rememberScrollState(),
        focus = null,
        tag = "camera_find",
        // The way on, and "Enter by hand", always at the bottom (owner, 13.12.2026).
        pinned = {
            val selected = usable.firstOrNull { it.host == state.selectedHost }
            if (usable.isNotEmpty()) {
                Button(
                    onClick = { selected?.let(onPick) },
                    enabled = selected != null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .semantics { filledButton = true }
                        .testTag("camera_find_next"),
                ) {
                    Text(stringResource(R.string.action_continue))
                }
            }
            // N5a: without the permission, allowing it is the way on.
            if (search.problem == SearchProblem.PERMISSION_MISSING) {
                Button(
                    onClick = onAllowLocalNetwork,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .semantics { filledButton = true }
                        .testTag("camera_find_allow"),
                ) {
                    Text(stringResource(R.string.action_allow))
                }
            }
            if (againFilled) again()
            OutlinedButton(
                onClick = onByHand,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .semantics { filledButton = false }
                    .testTag("camera_by_hand"),
            ) {
                Text(stringResource(R.string.action_by_hand))
            }
        },
        bottom = {
            if (search.finished && !againFilled) again()
        },
    ) {
        if (cameras.isEmpty() || running) {
            Radar(running = running && animate)
        }
        when (search.problem) {
            SearchProblem.NO_WIFI -> {
                PageTitle(R.string.camera_find_no_wifi_title)
                Text(stringResource(R.string.camera_search_no_wifi), modifier = Modifier.testTag("camera_find_no_wifi"))
            }

            // N4a, issue #131: the phone reaches the camera only through a VPN app, which the search
            // does not use. Entering by hand stays possible below.
            SearchProblem.THROUGH_VPN -> {
                PageTitle(R.string.camera_find_through_vpn_title)
                Text(stringResource(R.string.camera_search_through_vpn), modifier = Modifier.testTag("camera_search_through_vpn"))
            }

            // F36, issue #430: a VPN app keeps the search out of the phone's own hotspot.
            SearchProblem.HOTSPOT_BEHIND_VPN -> {
                PageTitle(R.string.camera_find_through_vpn_title)
                HotspotBehindVpnNote()
            }

            // N5a, Android 17: the search needs the permission for the local network. The page says
            // so and offers it; entering by hand stays possible below.
            SearchProblem.PERMISSION_MISSING -> {
                PageTitle(R.string.camera_find_permission_title)
                Text(stringResource(R.string.camera_local_network_permission), modifier = Modifier.testTag("camera_find_permission"))
            }

            null -> when {
                running && cameras.isEmpty() -> {
                    PageTitle(R.string.camera_find_searching)
                    Text(stringResource(if (search.inHotspot) R.string.camera_find_where_hotspot else R.string.camera_find_where))
                }

                cameras.isEmpty() -> {
                    PageTitle(R.string.camera_find_none_title, tag = "camera_find_none")
                    val network = if (search.inHotspot) R.string.camera_find_none_wifi_hotspot else R.string.camera_find_none_wifi
                    listOf(network, R.string.camera_find_none_power, R.string.camera_find_none_rtsp)
                        .forEachIndexed { index, text -> NumberedLine(index + 1, stringResource(text)) }
                }

                else -> {
                    Text(
                        if (running) {
                            stringResource(R.string.camera_find_so_far)
                        } else {
                            pluralStringResource(R.plurals.camera_find_found, cameras.size, cameras.size)
                        },
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier
                            .semantics {
                                heading()
                                if (!running) liveRegion = LiveRegionMode.Polite
                            }
                            .testTag("camera_find_title"),
                    )
                    if (usable.size > 1 || (usable.isNotEmpty() && state.selectedHost == null)) Text(stringResource(R.string.camera_find_which))
                    Column(modifier = Modifier.selectableGroup()) {
                        cameras.forEach { camera ->
                            FoundRow(camera, selected = camera.host == state.selectedHost) {
                                state.selectedHost = camera.host
                                state.chosen = true
                            }
                        }
                    }
                    if (running) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Text(stringResource(R.string.camera_find_still), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (usable.size > 1) {
                        Text(stringResource(R.string.camera_find_unsure), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        // Beside a Wi-Fi: the search ran there and not in the hotspot.
        if (search.finished && search.hotspotBehindVpn) HotspotBehindVpnNote()
    }
}

@Composable
private fun HotspotBehindVpnNote() {
    Text(stringResource(R.string.camera_hotspot_behind_vpn), modifier = Modifier.testTag("camera_hotspot_behind_vpn"))
}

/** Only a device with a port for streams, or with ONVIF to ask for one, can be a camera to watch. */
private fun FoundCamera.usable(): Boolean = rtspPorts.isNotEmpty() || onvif

@Composable
private fun FoundRow(camera: FoundCamera, selected: Boolean, onSelect: () -> Unit) {
    val usable = camera.usable()
    val faint = if (usable) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .selectable(selected = selected, enabled = usable, role = Role.RadioButton, onClick = onSelect)
            .padding(vertical = 4.dp)
            .testTag("camera_search_result_${camera.host}"),
    ) {
        RadioButton(selected = selected, onClick = null, enabled = usable)
        Column(modifier = Modifier.padding(start = 12.dp)) {
            Text(
                listOf(camera.name, camera.model).filter { it.isNotEmpty() }.distinct().joinToString(", ")
                    .ifEmpty { stringResource(R.string.camera_search_unnamed) },
                style = MaterialTheme.typography.titleSmall,
                color = faint,
            )
            Text(camera.host, style = MaterialTheme.typography.bodyMedium, color = faint)
            if (!usable) {
                Text(stringResource(R.string.camera_search_no_port), style = MaterialTheme.typography.bodySmall, color = faint)
            }
        }
    }
}

/**
 * Issue #114, a: arcs that grow from the phone while the search runs. Drawn by Compose; it stands
 * still when animations are off on the phone, and after the search. Nothing for TalkBack to read.
 */
@Composable
private fun Radar(running: Boolean, modifier: Modifier = Modifier) {
    val color = MaterialTheme.colorScheme.primary
    val phase = if (running) {
        val transition = rememberInfiniteTransition(label = "radar")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(RADAR_MS, easing = LinearEasing), RepeatMode.Restart),
            label = "radar phase",
        ).value
    } else {
        STILL_PHASE
    }
    Box(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Canvas(
            modifier = Modifier
                .size(120.dp)
                .testTag("camera_find_radar")
                .clearAndSetSemantics { },
        ) {
            val center = Offset(size.width / 2, size.height * 0.85f)
            drawCircle(color, radius = 6.dp.toPx(), center = center)
            for (ring in 0 until RINGS) {
                val part = ((phase + ring.toFloat() / RINGS) % 1f)
                val radius = size.height * 0.8f * (0.2f + 0.8f * part)
                drawArc(
                    color = color.copy(alpha = 1f - part),
                    startAngle = 225f,
                    sweepAngle = 90f,
                    useCenter = false,
                    topLeft = Offset(center.x - radius, center.y - radius),
                    size = Size(radius * 2, radius * 2),
                    style = Stroke(width = 3.dp.toPx()),
                )
            }
        }
    }
}

/**
 * Issue #114, b1, e, f1: the sign-in of the camera picked, or the camera entered by hand. The hint
 * about the camera's own account stays in view, also when the camera refused the password.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SignInPage(
    form: CameraForm,
    state: AssistantState,
    onNext: () -> Unit,
    onOther: () -> Unit,
) {
    val scroll = rememberScrollState()
    val focus = rememberFieldFocus(scroll)
    val scope = rememberCoroutineScope()
    val byHand = state.byHand
    val urlProblem = CameraProblem.MAIN_URL_INVALID in form.problems

    // F4: a whole address in the field of the host goes into the fields of its parts, its sign-in
    // into the fields of the sign-in. Not while it is typed letter by letter: only when pasted, when
    // the field is left, or on "Continue".
    fun splitHost() {
        val typed = state.host.trim()
        if (!RtspUrl.isRtsp(typed)) return
        val parts = ManualAddress.split(typed) ?: return
        moveCredentials(form, state, typed)
        state.host = parts.host
        state.port = parts.port
        state.path = parts.path
        state.secure = parts.secure
        state.composeUrl(form)
    }

    fun takeCredentials() {
        if (state.wholeUrl) moveCredentials(form, state, form.mainUrl)
    }

    fun next() {
        if (byHand) {
            if (state.wholeUrl) takeCredentials() else splitHost()
        }
        state.composeUrl(form)
        val problems = form.edited().normalized().problems()
        form.problems = problems
        state.fieldsChecked = problems.isNotEmpty()
        val first = CameraProblem.entries.firstOrNull { it in problems }
        if (first != null) {
            scope.launch { focus.show(first) }
            return
        }
        onNext()
    }

    fun signInChanged() {
        state.refused = null
        state.signInMissing = false
    }

    PageColumn(
        scroll = scroll,
        focus = focus,
        tag = "camera_sign_in",
        pinned = {
            if (state.fieldsChecked && form.problems.isNotEmpty()) CheckFieldsLine()
            Button(
                onClick = ::next,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("camera_signin_next"),
            ) {
                Text(stringResource(if (state.refused != null) R.string.action_try_again else R.string.action_continue))
            }
        },
        bottom = {
            TextButton(
                onClick = onOther,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("camera_signin_other"),
            ) {
                Text(stringResource(if (byHand) R.string.action_search_instead else R.string.action_other_camera))
            }
        },
    ) {
        if (byHand) {
            PageTitle(R.string.camera_by_hand_title)
        } else {
            val picked = state.picked
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) { }
                    .testTag("camera_signin_found"),
            ) {
                Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(R.drawable.ic_videocam), contentDescription = null)
                    Column(modifier = Modifier.padding(start = 12.dp)) {
                        Text(
                            picked?.let { listOf(it.name, it.model).filter { part -> part.isNotEmpty() }.distinct().joinToString(", ") }
                                ?.ifEmpty { null } ?: stringResource(R.string.camera_search_unnamed),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            stringResource(R.string.camera_found_here, PickedAddress.hostOf(form.mainUrl).orEmpty()),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }

        Field(
            value = form.name,
            onChange = { form.name = it },
            label = R.string.field_camera_name,
            tag = "camera_name",
            hint = R.string.camera_name_hint,
            error = R.string.camera_problem_name.takeIf { CameraProblem.NAME_MISSING in form.problems },
            modifier = with(focus) { Modifier.target(CameraProblem.NAME_MISSING) },
        )
        NameTakenHint(form.name)

        if (byHand && !state.wholeUrl) {
            // e: the manufacturers whose paths the app knows (RtspProbe.TEMPLATES), and "Other".
            Text(stringResource(R.string.camera_makers), style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                (ManualAddress.makers + listOf<String?>(null)).forEach { maker ->
                    val selected = state.maker == maker
                    FilterChip(
                        selected = selected,
                        onClick = {
                            val before = state.maker?.let(ManualAddress::suggestedPath).orEmpty()
                            state.maker = maker
                            // A path the user typed stays; only the suggestion follows the manufacturer.
                            if (state.path.isBlank() || state.path == before) {
                                state.path = maker?.let(ManualAddress::suggestedPath).orEmpty()
                            }
                            state.composeUrl(form)
                        },
                        label = { Text(maker ?: stringResource(R.string.camera_maker_other)) },
                        modifier = Modifier.testTag("camera_maker_${maker ?: "Other"}"),
                    )
                }
            }
            Field(
                value = state.host,
                onChange = { typed ->
                    val pasted = typed.length - state.host.length >= PASTED_MIN
                    state.host = typed
                    // A whole address pasted into the first field is split into its fields.
                    if (pasted) splitHost()
                    state.composeUrl(form)
                    signInChanged()
                },
                label = R.string.field_camera_host,
                tag = "camera_host",
                placeholder = "192.0.2.10",
                keyboard = KeyboardType.Uri,
                hint = R.string.camera_host_hint,
                error = R.string.camera_problem_host.takeIf { urlProblem },
                modifier = with(focus) { Modifier.target(CameraProblem.MAIN_URL_INVALID) }
                    .onFocusChanged { if (!it.isFocused) splitHost() },
            )
            Field(
                value = state.port,
                onChange = {
                    state.port = it.filter(Char::isDigit).take(PORT_DIGITS)
                    state.composeUrl(form)
                },
                label = R.string.field_camera_port,
                tag = "camera_port",
                keyboard = KeyboardType.Number,
            )
            Field(
                value = state.path,
                onChange = {
                    state.path = it
                    state.composeUrl(form)
                },
                label = R.string.field_camera_path,
                tag = "camera_path",
                keyboard = KeyboardType.Uri,
                hint = null,
            )
            Text(
                state.maker?.let { stringResource(R.string.camera_path_hint_maker, it) } ?: stringResource(R.string.camera_path_hint_other),
                style = MaterialTheme.typography.bodySmall,
            )
            TextButton(
                onClick = {
                    state.wholeUrl = true
                    form.problems = form.problems - CameraProblem.MAIN_URL_INVALID
                },
                modifier = Modifier.testTag("camera_paste_url"),
            ) {
                Text(stringResource(R.string.action_paste_url))
            }
        } else if (byHand) {
            Field(
                value = form.mainUrl,
                onChange = { typed ->
                    val pasted = typed.length - form.mainUrl.length >= PASTED_MIN
                    form.mainUrl = typed
                    // F4: what stands before the @ goes to the fields for the sign-in, not into the
                    // address; when pasted, when the field is left, or on "Continue", never while
                    // it is typed: a password with an @ would be cut in two.
                    if (pasted) takeCredentials()
                    signInChanged()
                },
                label = R.string.field_url,
                tag = "camera_main_url",
                placeholder = "rtsp://192.0.2.10:554/stream1",
                keyboard = KeyboardType.Uri,
                error = R.string.camera_problem_main_url.takeIf { urlProblem },
                modifier = with(focus) { Modifier.target(CameraProblem.MAIN_URL_INVALID) }
                    .onFocusChanged { if (!it.isFocused) takeCredentials() },
            )
            TextButton(
                onClick = {
                    ManualAddress.split(form.mainUrl)?.let { parts ->
                        state.host = parts.host
                        state.port = parts.port
                        state.path = parts.path
                        state.secure = parts.secure
                    }
                    state.wholeUrl = false
                    state.composeUrl(form)
                },
                modifier = Modifier.testTag("camera_split_url"),
            ) {
                Text(stringResource(R.string.action_split_url))
            }
        }
        if (state.credentialsMoved) {
            Text(
                stringResource(R.string.camera_url_credentials_moved),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag("camera_credentials_moved"),
            )
        }

        Field(
            value = form.user,
            onChange = {
                form.user = it
                signInChanged()
            },
            label = R.string.field_camera_user,
            tag = "camera_user",
            keyboard = KeyboardType.Email,
            error = R.string.camera_sign_in_refused.takeIf { state.refused != null },
        )
        PasswordField(
            form = form,
            onChange = {
                form.password = it
                signInChanged()
            },
            error = R.string.camera_sign_in_refused.takeIf { state.refused != null },
            imeAction = ImeAction.Done,
            onDone = ::next,
        )
        // b1, f1: the hint stays in view, also with the password in error.
        Text(
            stringResource(R.string.camera_account_hint),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("camera_account_hint"),
        )
        Text(stringResource(R.string.camera_password_hint), style = MaterialTheme.typography.bodySmall)
        state.refused?.let { refused ->
            Text(
                stringResource(R.string.camera_sign_in_refused_stop),
                color = NapTheme.extended.warning,
                modifier = Modifier
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag("camera_sign_in_refused"),
            )
            TechnicalDetails(refused)
        }
        if (state.signInMissing) {
            Text(
                stringResource(R.string.camera_streams_sign_in_missing),
                color = NapTheme.extended.warning,
                modifier = Modifier.testTag("camera_sign_in_missing"),
            )
        }
    }
}

/**
 * F4: user name and password in an address go to their own fields ([ManualAddress.takeCredentials]:
 * the last @ before the host ends them, and an empty part never empties a field already filled).
 */
private fun moveCredentials(form: CameraForm, state: AssistantState, typed: String) {
    val taken = ManualAddress.takeCredentials(typed, form.user, form.password)
    if (!taken.moved) return
    form.user = taken.user
    form.password = taken.password
    if (state.wholeUrl) form.mainUrl = taken.url
    state.credentialsMoved = true
}

/**
 * Issue #114, b2, b3, f2, f3: the check of picture and sound. The rows tick one after the other; a
 * camera that passes shows its live picture and the level of its sound, so that a noise near the
 * camera can be seen. Without sound it cannot be saved; without a picture it can, said clearly.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CheckPage(
    form: CameraForm,
    state: AssistantState,
    preview: PreviewHolder,
    monitoring: Boolean,
    busy: Boolean,
    saveFailed: Boolean,
    onAgain: () -> Unit,
    onSave: (checked: Boolean) -> Unit,
    onSaveWithoutBackground: () -> Unit,
    onByHand: () -> Unit,
    onSignIn: () -> Unit,
    onPickStreams: () -> Unit,
    onAllowLocalNetwork: () -> Unit,
) {
    val outcome = state.outcome
    val canSave = !monitoring && !busy
    // f1, f2: after a refused sign-in or a stream without sound, saving these unchecked is not
    // offered again, also not while they are checked once more.
    val blocked = state.blockedFor == form.streamsKey()
    val uncheckedAllowed = !blocked && form.namesStream()
    val wide = Modifier
        .fillMaxWidth()
        .heightIn(min = 48.dp)
    // Saving unchecked is no way out of a check that is still under way: it is offered only once
    // the check has gone on for a while without an answer.
    val waiting = outcome == null && !state.interrupted
    // Keyed on the run, so that a new check ("Check again") starts without it in the same frame,
    // before the effect below has run.
    var slow by remember(state.checkRun) { mutableStateOf(false) }
    LaunchedEffect(state.checkRun, waiting) {
        slow = false
        if (waiting) {
            // Off the frame clock of the composition, which a UI test drives virtually and skips
            // through when idle; the real time is what someone waits.
            withContext(Dispatchers.Default) { delay(SLOW_CHECK_MS) }
            slow = true
        }
    }
    // Issue #114, as in the setup: when the check ends, its main action takes the place of
    // "Cancel"; a tap meant for "Cancel" must not save. The new button takes taps only a double
    // tap's time after it came.
    val mainAction = when {
        state.interrupted -> "again"
        outcome == null -> "cancel"
        outcome is CheckOutcome.Checked && outcome.savable -> "save"
        outcome is CheckOutcome.Checked && outcome.verdict.passed -> "save_without_background"
        outcome is CheckOutcome.NoStreams -> "by_hand"
        else -> "again"
    }
    val mainReady = rememberSwapGuard(mainAction)
    fun guarded(block: () -> Unit): () -> Unit = { if (mainReady()) block() }
    PageColumn(
        scroll = rememberScrollState(),
        focus = null,
        tag = "camera_check",
        // Issue #114: the main action of each state at the bottom, in reach above the navigation bar.
        pinned = {
            if (monitoring) Text(stringResource(R.string.camera_locked_while_monitoring), color = NapTheme.extended.warning)
            if (saveFailed) Text(stringResource(R.string.camera_save_failed), color = NapTheme.extended.warning)
            when {
                state.interrupted -> Button(onClick = guarded(onAgain), modifier = wide.testTag("camera_check_again")) {
                    Text(stringResource(R.string.action_check_again))
                }

                outcome == null -> OutlinedButton(onClick = guarded(onSignIn), modifier = wide.testTag("camera_check_cancel")) {
                    Text(stringResource(R.string.action_cancel))
                }

                outcome is CheckOutcome.Checked && outcome.savable ->
                    Button(onClick = guarded { onSave(true) }, enabled = canSave, modifier = wide.testTag("camera_save")) {
                        Text(stringResource(if (outcome.verdict == CheckVerdict.SOUND_ONLY) R.string.action_save_anyway else R.string.action_save))
                    }

                // F1: the chosen background stream did not pass; the honest way on is the main
                // stream, which did, also in the background.
                outcome is CheckOutcome.Checked && outcome.verdict.passed ->
                    Button(onClick = guarded(onSaveWithoutBackground), enabled = canSave, modifier = wide.testTag("camera_save_without_background")) {
                        Text(stringResource(R.string.action_save_without_background))
                    }

                // f2: no saving without sound.
                outcome is CheckOutcome.Checked || outcome is CheckOutcome.NotReached ->
                    Button(onClick = guarded(onAgain), modifier = wide.testTag("camera_check_again")) {
                        Text(stringResource(R.string.action_check_again))
                    }

                outcome is CheckOutcome.NoStreams -> Button(onClick = guarded(onByHand), modifier = wide.testTag("camera_check_by_hand")) {
                    Text(stringResource(R.string.action_by_hand))
                }
            }
        },
        bottom = {
            when (outcome) {
                null -> if (!state.interrupted && uncheckedAllowed && slow) UncheckedSave(canSave, onSave)

                is CheckOutcome.Checked -> if (outcome.verdict.passed) {
                    if (state.foundStreams != null) {
                        TextButton(onClick = onPickStreams, modifier = wide.testTag("camera_check_streams")) {
                            Text(stringResource(if (outcome.verdict == CheckVerdict.SOUND_ONLY) R.string.action_other_stream else R.string.action_change_streams))
                        }
                    }
                    val backgroundFailed = outcome.backgroundFailed
                    if (preview.ended || backgroundFailed != null) {
                        TextButton(onClick = onAgain, modifier = wide.testTag("camera_check_again")) {
                            Text(stringResource(R.string.action_check_again))
                        }
                    }
                    // F1: with the background stream as chosen, only where its failure allows it.
                    if (backgroundFailed != null && uncheckedAllowed && CheckVerdict.backgroundUncheckedSaveAllowed(backgroundFailed)) {
                        // F18b: the main stream is checked; only the background stream is saved unchecked.
                        UncheckedSave(canSave, onSave, note = R.string.camera_save_unchecked_background_note)
                    }
                } else if (state.foundStreams != null) {
                    OutlinedButton(onClick = onPickStreams, modifier = wide.testTag("camera_check_streams")) {
                        Text(stringResource(R.string.action_other_stream))
                    }
                } else {
                    OutlinedButton(onClick = onSignIn, modifier = wide.testTag("camera_check_sign_in")) {
                        Text(stringResource(R.string.action_back_to_sign_in))
                    }
                }

                is CheckOutcome.NotReached -> {
                    if (outcome.failure.reason == ConnectionFailure.STREAM_NOT_FOUND && state.foundStreams != null) {
                        OutlinedButton(onClick = onPickStreams, modifier = wide.testTag("camera_check_streams")) {
                            Text(stringResource(R.string.action_other_stream))
                        }
                    }
                    if (!state.byHand) {
                        OutlinedButton(onClick = onByHand, modifier = wide.testTag("camera_check_by_hand")) {
                            Text(stringResource(R.string.action_by_hand))
                        }
                    } else {
                        OutlinedButton(onClick = onSignIn, modifier = wide.testTag("camera_check_sign_in")) {
                            Text(stringResource(R.string.action_back_to_sign_in))
                        }
                    }
                    // Whoever cannot wait (the camera is off) saves without the check, as before;
                    // not after an answer that says it would not work (CheckVerdict.uncheckedSaveAllowed).
                    if (uncheckedAllowed && CheckVerdict.uncheckedSaveAllowed(outcome.failure.reason)) UncheckedSave(canSave, onSave)
                }

                is CheckOutcome.NoStreams -> OutlinedButton(onClick = onAgain, modifier = wide.testTag("camera_check_again")) {
                    Text(stringResource(R.string.action_check_again))
                }
            }
        },
    ) {
        if (state.interrupted) {
            Text(
                stringResource(R.string.camera_check_interrupted),
                modifier = Modifier
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag("camera_check_interrupted"),
            )
        } else if (state.rows.isEmpty() && outcome == null) {
            Text(
                stringResource(R.string.camera_check_connecting, PickedAddress.hostOf(form.mainUrl).orEmpty()),
                modifier = Modifier.testTag("camera_check_connecting"),
            )
        }
        if (state.rows.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                state.rows.sortedBy { it.row.ordinal }.forEach { CheckRowLine(it) }
            }
        }
        // Issue #132: which of the streams the check plays now.
        val progress = state.progress
        if (outcome == null && !state.interrupted && progress != null) {
            Text(
                stringResource(R.string.camera_check_progress, progress.number, progress.count, offerLabel(progress.offer)),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag("camera_check_progress"),
            )
        }
        val report = state.report
        // Issue #132: a stream that does not answer, of a camera that does, is that stream; the
        // camera is not said to be off.
        val streamSilent = outcome is CheckOutcome.NotReached &&
            outcome.failure.reason in STREAM_SILENT_REASONS && report?.cameraAnswered == true
        when (outcome) {
            null -> Unit
            is CheckOutcome.Checked -> CheckedResult(outcome, preview, report)
            is CheckOutcome.NotReached -> {
                PageTitle(
                    when {
                        streamSilent -> R.string.camera_check_stream_no_answer_title
                        outcome.failure.reason in NOT_REACHED_REASONS -> R.string.camera_check_not_reached_title
                        else -> R.string.camera_check_failed_title
                    },
                    tag = "camera_check_failed",
                )
                FailedStream(report)
                // The row above says that the camera did not answer; the text says what to do. A
                // stream the camera does not know points to the buttons of this page.
                val text = if (streamSilent) R.string.camera_check_stream_no_answer_text else when (outcome.failure.reason) {
                    ConnectionFailure.NO_ANSWER -> R.string.camera_check_not_reached_text
                    ConnectionFailure.STREAM_NOT_FOUND -> when {
                        state.byHand -> R.string.camera_check_not_found_by_hand
                        state.foundStreams != null -> R.string.camera_check_not_found_found
                        else -> R.string.camera_check_not_found_other
                    }
                    else -> null
                }
                TestResult(null, outcome.failure, onAllowLocalNetwork, text = text)
            }

            is CheckOutcome.NoStreams -> {
                PageTitle(R.string.camera_check_no_streams_title, tag = "camera_check_no_streams")
                val text = when (outcome.result) {
                    StreamsResult.OutsideHomeNetwork -> R.string.camera_streams_outside
                    StreamsResult.NoWifi -> R.string.camera_search_no_wifi
                    // N4a, issue #131: the questions to the camera do not go through a VPN app.
                    StreamsResult.ThroughVpn -> R.string.camera_search_through_vpn
                    StreamsResult.HotspotBehindVpn -> R.string.camera_hotspot_behind_vpn
                    StreamsResult.PermissionMissing -> R.string.camera_local_network_permission
                    else -> R.string.camera_streams_none
                }
                Text(stringResource(text))
                if (outcome.result == StreamsResult.PermissionMissing) {
                    OutlinedButton(onClick = onAllowLocalNetwork, modifier = Modifier.testTag("camera_allow_local_network")) {
                        Text(stringResource(R.string.action_allow))
                    }
                }
            }
        }
    }
}

@Composable
private fun UncheckedSave(enabled: Boolean, onSave: (checked: Boolean) -> Unit, note: Int = R.string.camera_save_unchecked_note) {
    TextButton(
        onClick = { onSave(false) },
        enabled = enabled,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .testTag("camera_save_unchecked"),
    ) {
        Text(stringResource(R.string.action_save_unchecked))
    }
    Text(stringResource(note), style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("camera_save_unchecked_note"))
}

/** One row of the check. TalkBack reads its result once, when it is there. */
@Composable
private fun CheckRowLine(row: CheckRowState) {
    val text = when (row.row) {
        CheckRow.REACHABLE -> rowText(row.status, R.string.camera_row_reachable_running, R.string.camera_row_reachable, R.string.camera_row_reachable_failed)
        CheckRow.SIGNED_IN -> rowText(row.status, R.string.camera_row_signed_in_running, R.string.camera_row_signed_in, R.string.camera_row_signed_in_failed)
        CheckRow.STREAMS -> when (row.status) {
            RowStatus.RUNNING -> stringResource(R.string.camera_row_streams_running)
            RowStatus.FAILED -> stringResource(R.string.camera_row_streams_failed)
            RowStatus.DONE -> row.count?.let { pluralStringResource(R.plurals.camera_row_streams, it, it) } ?: stringResource(R.string.camera_row_stream)
        }
        CheckRow.PICTURE -> rowText(row.status, R.string.camera_row_picture_running, R.string.camera_row_picture, R.string.camera_row_picture_failed)
        CheckRow.SOUND -> rowText(row.status, R.string.camera_row_sound_running, R.string.camera_row_sound, R.string.camera_row_sound_failed)
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 32.dp)
            .semantics(mergeDescendants = true) {
                if (row.status != RowStatus.RUNNING) liveRegion = LiveRegionMode.Polite
            }
            .testTag("camera_check_row_${row.row.name.lowercase()}"),
    ) {
        when (row.status) {
            RowStatus.RUNNING -> CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            RowStatus.DONE -> Icon(painterResource(R.drawable.ic_check), contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            RowStatus.FAILED -> Icon(painterResource(R.drawable.ic_close), contentDescription = null, tint = NapTheme.extended.warning)
        }
        Text(
            text,
            color = if (row.status == RowStatus.FAILED) NapTheme.extended.warning else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(start = 12.dp),
        )
    }
}

@Composable
private fun rowText(status: RowStatus, running: Int, done: Int, failed: Int): String = stringResource(
    when (status) {
        RowStatus.RUNNING -> running
        RowStatus.DONE -> done
        RowStatus.FAILED -> failed
    },
)

/** b3, f2, f3: what arrives of the stream, with the live picture and the level. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CheckedResult(outcome: CheckOutcome.Checked, preview: PreviewHolder, report: StreamReport?) {
    val playing = preview.current
    // f2: a stream without an audio track, and one whose track sends nothing, are told apart.
    val silentTrack = outcome.verdict == CheckVerdict.NO_SOUND && outcome.tracks.any { it.kind == TrackKind.AUDIO }
    when (outcome.verdict) {
        CheckVerdict.PICTURE_AND_SOUND -> PageTitle(R.string.camera_check_passed_title, tag = "camera_check_passed")
        CheckVerdict.SOUND_ONLY -> PageTitle(
            if (outcome.pictureUnplayable) R.string.camera_check_unplayable_picture_title else R.string.camera_check_no_picture_title,
            tag = "camera_check_no_picture",
        )
        CheckVerdict.NO_SOUND, CheckVerdict.NOT_REACHED -> PageTitle(
            if (silentTrack) R.string.camera_check_sound_silent_title else R.string.camera_check_no_audio_track_title,
            tag = "camera_check_no_sound",
        )
    }
    if (playing != null && outcome.verdict != CheckVerdict.SOUND_ONLY) {
        VideoView(playing.player, keepScreenOn = false, modifier = Modifier.testTag("camera_check_video"))
    } else if (outcome.verdict == CheckVerdict.SOUND_ONLY) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                stringResource(if (outcome.pictureUnplayable) R.string.camera_check_unplayable_picture_box else R.string.camera_check_no_picture_box),
                modifier = Modifier
                    .padding(24.dp)
                    .align(Alignment.CenterHorizontally),
            )
        }
    }
    if (playing != null && outcome.verdict != CheckVerdict.NO_SOUND) {
        LevelLine(preview)
        Text(stringResource(R.string.camera_check_noise), modifier = Modifier.testTag("camera_check_noise"))
    }
    if (preview.ended) {
        Text(
            stringResource(R.string.camera_check_preview_ended),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("camera_check_preview_ended"),
        )
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        outcome.tracks.forEach { track ->
            val kind = when (track.kind) {
                TrackKind.VIDEO -> R.string.track_video
                // A track that sent nothing is named as what it is, not as sound.
                TrackKind.AUDIO -> if (silentTrack) R.string.track_audio_silent else R.string.track_audio
                TrackKind.OTHER -> R.string.track_other
            }
            val format = listOf(track.formatName, track.detail).filter { it.isNotEmpty() }.joinToString(", ")
            Chip(stringResource(R.string.camera_test_track, stringResource(kind), format))
        }
        if (outcome.background && outcome.backgroundFailed == null) Chip(stringResource(R.string.camera_chip_background))
    }
    if (outcome.verdict.passed) ProvenStreams(outcome, report) else FailedStream(report)
    when (outcome.verdict) {
        // f3: monitoring works, and the page says what is missing.
        CheckVerdict.SOUND_ONLY -> if (outcome.pictureUnplayable) {
            Text(stringResource(R.string.camera_check_unplayable_picture))
            // Issue #356: the stream choice stays as it is; the page points to another stream only
            // where it offers one that may show a picture on this phone ("Anderen Stream wählen").
            if (outcome.otherStreamHint) {
                Text(stringResource(R.string.camera_check_other_stream_hint), modifier = Modifier.testTag("camera_check_other_stream_hint"))
            }
        } else {
            Text(stringResource(R.string.camera_check_no_picture))
        }
        // f2: the camera works, but is not saved without sound.
        CheckVerdict.NO_SOUND -> Text(
            stringResource(if (silentTrack) R.string.camera_check_sound_silent else R.string.camera_check_no_sound),
            color = NapTheme.extended.warning,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        else -> Unit
    }
    report?.skipped?.forEach { trial ->
        // Information, not a warning: the camera works with the streams named above.
        Text(
            stringResource(R.string.camera_check_stream_skipped, offerLabel(trial.offer), stringResource(skipReason(trial))),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("camera_check_skipped"),
        )
    }
    outcome.backgroundFailed?.let { trial ->
        // F1: the main stream passed (the line above); this one, named by its path, did not, and
        // the reason follows.
        Text(
            stringResource(R.string.camera_check_stream_background, offerLabel(trial.offer), stringResource(R.string.camera_check_proof_failed)),
            style = MaterialTheme.typography.titleSmall,
            color = NapTheme.extended.warning,
            modifier = Modifier
                .semantics { liveRegion = LiveRegionMode.Polite }
                .testTag("camera_check_background_failed"),
        )
        // Issue #132: the main stream played, so the camera answers; it is this stream that does not.
        // F1: one that played without decoded sound would end in an alarm in the background.
        val reason = trial.failure
        val text = when {
            reason == null -> R.string.camera_check_background_no_sound
            reason == ConnectionFailure.STREAM_NOT_FOUND -> R.string.camera_check_not_found_plain
            reason in STREAM_SILENT_REASONS -> R.string.camera_check_stream_no_answer_text
            else -> failureText(reason)
        }
        Text(stringResource(text), style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("camera_check_background_why"))
        Text(stringResource(R.string.camera_check_background_failed))
        Text(stringResource(R.string.camera_save_without_background_note), style = MaterialTheme.typography.bodySmall)
    }
}

/** Issue #132: the streams the check proved, by name and what they proved. */
@Composable
private fun ProvenStreams(outcome: CheckOutcome.Checked, report: StreamReport?) {
    if (report == null) return
    val main = report.main ?: return
    val proof = if (outcome.verdict == CheckVerdict.SOUND_ONLY) R.string.camera_check_proof_sound else R.string.camera_check_proof_picture_sound
    Column(verticalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.testTag("camera_check_streams_proven")) {
        Text(
            stringResource(R.string.camera_check_stream_main, offerLabel(main.offer), stringResource(proof)),
            modifier = Modifier.testTag("camera_check_main_stream"),
        )
        val background = report.background
        when {
            background != null && background.passed -> Text(
                stringResource(R.string.camera_check_stream_background, offerLabel(background.offer), stringResource(R.string.camera_check_proof_sound)),
                modifier = Modifier.testTag("camera_check_background_stream"),
            )
            // A background stream that failed is told below, in its own words.
            // Without one of its own the main stream runs in the background.
            background == null && !outcome.background -> Text(
                stringResource(R.string.camera_check_stream_background_none),
                modifier = Modifier.testTag("camera_check_background_stream"),
            )
        }
    }
}

/** Issue #132: the stream a failed check belongs to. */
@Composable
private fun FailedStream(report: StreamReport?) {
    val failed = report?.failed ?: return
    Text(stringResource(R.string.camera_check_failed_stream, offerLabel(failed)), modifier = Modifier.testTag("camera_check_failed_stream"))
}

@Composable
private fun Chip(text: String) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Text(text, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
    }
}

/** The level of the decoded sound, read a few times a second from the player of the check. */
@Composable
private fun LevelLine(preview: PreviewHolder) {
    var level by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(preview.current) {
        val playing = preview.current ?: return@LaunchedEffect
        while (true) {
            level = ((playing.levelDbfs - LEVEL_FLOOR_DBFS) / -LEVEL_FLOOR_DBFS).toFloat().coerceIn(0f, 1f)
            delay(LEVEL_MS)
        }
    }
    val label = stringResource(R.string.camera_check_level)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        LinearProgressIndicator(
            progress = { level },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 8.dp)
                .testTag("camera_check_level")
                .clearAndSetSemantics { contentDescription = label },
        )
    }
}

@Composable
internal fun PageTitle(text: Int, tag: String? = null) {
    Text(
        stringResource(text),
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier
            .semantics { heading() }
            .then(if (tag != null) Modifier.testTag(tag) else Modifier),
    )
}

@Composable
private fun NumberedLine(number: Int, text: String) {
    Row {
        Text("$number.", modifier = Modifier.padding(end = 8.dp), style = MaterialTheme.typography.bodyLarge)
        Text(text, style = MaterialTheme.typography.bodyLarge)
    }
}

/** How long one round of the arcs takes, and how many arcs there are. */
private const val RADAR_MS = 1_800
private const val RINGS = 3

/** Where the arcs stand when they stand still: all three in view. */
private const val STILL_PHASE = 0.15f

/** How often the level is read, and the level the bar starts at (a quiet room). */
private const val LEVEL_MS = 100L
private const val LEVEL_FLOOR_DBFS = -60.0

/** A port has at most five digits. */
private const val PORT_DIGITS = 5

/** Text that grows by this many characters at once was pasted, not typed. */
private const val PASTED_MIN = 2

/** How long a check runs without an answer before saving it unchecked is offered. */
internal const val SLOW_CHECK_MS = 8_000L

/**
 * Issue #114: true once the button for [key] has stood for a double tap's time ([SWAP_GUARD_MS]) at
 * a place where another one stood before; at once for the first. Counted in frames, as the setup
 * does, so that a tap meant for the button before does nothing on the one that took its place.
 */
@Composable
internal fun rememberSwapGuard(key: Any): () -> Boolean {
    var settled by remember { mutableStateOf(key) }
    val current by rememberUpdatedState(key)
    LaunchedEffect(key) {
        if (key == settled) return@LaunchedEffect
        val start = withFrameMillis { it }
        while (withFrameMillis { it } - start < SWAP_GUARD_MS) Unit
        settled = key
    }
    return { current == settled }
}

/** A double tap's time, as in the setup. */
internal const val SWAP_GUARD_MS = 400L

/** Issue #132: the failures that, of a camera that answered otherwise, belong to the stream. */
private val STREAM_SILENT_REASONS =
    setOf(ConnectionFailure.NO_ANSWER, ConnectionFailure.NO_ANSWER_THROUGH_VPN, ConnectionFailure.NO_ANSWER_THROUGH_VPN_OVER_MOBILE_DATA)

/** The failures after which the camera was not reached, against those where it answered. */
private val NOT_REACHED_REASONS =
    setOf(
        ConnectionFailure.NO_ANSWER,
        ConnectionFailure.NO_ANSWER_THROUGH_VPN,
        ConnectionFailure.NO_WIFI,
        ConnectionFailure.VPN_BLOCKS_HOME_NETWORK,
        ConnectionFailure.NO_ANSWER_THROUGH_VPN_OVER_MOBILE_DATA,
        ConnectionFailure.NO_WIFI_OR_VPN,
        ConnectionFailure.NOT_IN_VPN,
        ConnectionFailure.VPN_WITHOUT_NAME_SERVER,
    )
