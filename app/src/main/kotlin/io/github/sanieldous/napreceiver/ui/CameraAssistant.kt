package io.github.sanieldous.napreceiver.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.sanieldous.napreceiver.R
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.CheckVerdict
import io.github.sanieldous.napreceiver.core.camera.ConnectionFailure
import io.github.sanieldous.napreceiver.core.camera.ConnectionTestResult
import io.github.sanieldous.napreceiver.core.camera.StreamChoice
import io.github.sanieldous.napreceiver.core.camera.StreamOffer
import io.github.sanieldous.napreceiver.core.camera.StreamSelection
import io.github.sanieldous.napreceiver.core.camera.StreamTrack
import io.github.sanieldous.napreceiver.core.camera.StreamTrial
import io.github.sanieldous.napreceiver.core.discovery.FoundCamera
import io.github.sanieldous.napreceiver.core.discovery.ManualAddress
import io.github.sanieldous.napreceiver.core.discovery.PickedAddress
import io.github.sanieldous.napreceiver.core.stream.RtspUrl
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.LastCheck
import io.github.sanieldous.napreceiver.discovery.FoundStream
import io.github.sanieldous.napreceiver.discovery.SearchState
import io.github.sanieldous.napreceiver.discovery.StreamsResult
import io.github.sanieldous.napreceiver.playback.LiveCheck
import io.github.sanieldous.napreceiver.playback.LivePreview
import io.github.sanieldous.napreceiver.playback.MonitorMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.isActive

/**
 * Issue #114, camera variant A: a new camera is set up in three pages. Find: the search runs at
 * once, in the own Wi-Fi only, and "Enter by hand" is always offered at the bottom (decision of the
 * owner, 13.12.2026). Sign in: name, user name and password of the camera, or the address by hand.
 * Check: the camera is asked for its streams, and picture and sound are tested; rows tick one after
 * the other, and a camera that passes shows its live picture and level before it is saved.
 *
 * Back leads one page back with everything typed kept. A camera without sound cannot be saved, one
 * without a picture can; who cannot wait for the check can save without it, with a clear notice.
 */
@Composable
internal fun CameraAssistant(
    form: CameraForm,
    page: CameraPage,
    onPage: (CameraPage) -> Unit,
    monitoring: Boolean,
    busy: Boolean,
    saveFailed: Boolean,
    alarmSounding: Boolean,
    onSearch: () -> Flow<SearchState>,
    onFindStreams: suspend (host: String, port: Int, announced: List<String>, user: String, password: String) -> StreamsResult,
    onCheck: suspend (String) -> LiveCheck,
    onAllowLocalNetwork: () -> Unit,
    onSave: (Camera) -> Unit,
    onCheckPassed: (LastCheck) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state = remember { AssistantState() }
    val preview = remember { PreviewHolder() }
    val context = LocalContext.current
    val animate = remember { animationsOn(context) }
    val defaultName = stringResource(R.string.default_camera_name)

    // The player of the check goes with the screen, on every way out.
    DisposableEffect(Unit) {
        onDispose { preview.release() }
    }

    // F15: a check that is still running stops when the app goes to the background or monitoring
    // starts; the page says so and offers to check again.
    fun stopCheck() {
        if (!state.checkRunning) return
        state.checkJob?.cancel()
        state.rows = emptyList()
        state.outcome = null
        state.interrupted = true
    }

    // F15: never beside a running monitoring, and not while the app is in the background.
    LaunchedEffect(monitoring) {
        if (monitoring) {
            stopCheck()
            preview.release(ended = true)
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val currentMonitoring by rememberUpdatedState(monitoring)
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                stopCheck()
                preview.release(ended = true)
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    // The live picture is for a look and a noise, not for watching: it ends by itself, to spare the camera.
    LaunchedEffect(preview.current) {
        if (preview.current != null) {
            delay(PREVIEW_MS)
            preview.release(ended = true)
        }
    }

    // 5.8, F39, F40: the search runs while the page "find" shows it and the user wants it, at once
    // for a new camera. Left before it ends, it stops and keeps what it found.
    val searching = state.searchWanted && page == CameraPage.FIND
    LaunchedEffect(searching, state.searchRun) {
        if (!searching) return@LaunchedEffect
        state.search = SearchState()
        try {
            onSearch().collect { state.search = it }
        } finally {
            state.searchWanted = false
            if (!state.search.finished) state.search = state.search.copy(finished = true)
        }
    }

    // The check runs while its page shows it; a new run, or leaving the page, ends the one before.
    val checking = page == CameraPage.CHECK
    LaunchedEffect(state.checkRun, checking) {
        preview.release()
        if (!checking || state.checkRun == 0 || state.interrupted) return@LaunchedEffect
        state.checkJob = coroutineContext[Job]
        state.checkRunning = true
        try {
            runCheck(
                form,
                state,
                preview,
                onFindStreams,
                onCheck,
                onPage,
                tickMs = if (animate) TICK_MS else 0L,
                // The player is kept only in the foreground and without monitoring (F15).
                mayKeep = {
                    lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) && !currentMonitoring && MonitorMode.state == WatchdogState.OFF
                },
            )
        } finally {
            // A check that was replaced meanwhile leaves the state of the new one alone.
            if (state.checkJob === coroutineContext[Job]) {
                state.checkRunning = false
                state.checkJob = null
            }
        }
    }

    LaunchedEffect(alarmSounding, state.pickingStreams) {
        if (alarmSounding) state.pickingStreams = false
    }

    /**
     * [withoutBackground]: F1, a chosen background stream did not pass; the camera is saved without
     * one of its own, so that the main stream, which passed, runs in the background as well.
     */
    fun save(checked: Boolean, withoutBackground: Boolean = false) {
        if (withoutBackground) form.backgroundUrl = ""
        val camera = form.edited()
        val problems = camera.problems()
        if (problems.isNotEmpty()) {
            form.problems = problems
            onPage(CameraPage.SIGN_IN)
            return
        }
        val outcome = state.outcome
        val passed = outcome is CheckOutcome.Checked && (outcome.savable || (withoutBackground && outcome.verdict.passed))
        if (checked && passed && outcome is CheckOutcome.Checked) {
            onCheckPassed(LastCheck(System.currentTimeMillis(), camera.normalized().settings.mainUrl, outcome.verdict == CheckVerdict.PICTURE_AND_SOUND))
        }
        onSave(camera)
    }

    fun pick(found: FoundCamera) {
        state.picked = found
        form.fillByApp {
            form.deviceId = found.deviceId.ifEmpty { null }
            // The guided way passes the name field without a need to type: a camera without a name
            // of its own gets its model or a plain word, which the user can change.
            if (form.name.isBlank() || form.name == state.autoName) {
                form.name = found.name.ifBlank { found.model }.ifBlank { defaultName }
                state.autoName = form.name
            }
            if (state.byHand || PickedAddress.hostOf(form.mainUrl) != found.host) {
                form.mainUrl = PickedAddress.moved("", found.host, found.rtspPorts)
                form.backgroundUrl = ""
                state.foundStreams = null
                state.provenStreams = null
                state.streamMarks = emptyMap()
            }
        }
        state.byHand = false
        state.clearResults()
        onPage(CameraPage.SIGN_IN)
    }

    fun byHand() {
        if (!state.byHand) {
            state.byHand = true
            form.fillByApp {
                // What the user chose is the start: the address of a camera picked, or the camera
                // tapped in the list. Never a camera the app selected by itself.
                val parts = ManualAddress.split(form.mainUrl)
                val selected = state.search.cameras.firstOrNull { it.host == state.selectedHost }?.takeIf { state.chosen }
                when {
                    parts != null -> {
                        state.host = parts.host
                        state.port = parts.port
                        state.secure = parts.secure
                        if (parts.path.trimStart('/').isNotEmpty()) state.path = parts.path
                    }

                    selected != null && state.host.isBlank() -> {
                        state.host = selected.host
                        state.port = (selected.rtspPorts.firstOrNull() ?: PickedAddress.DEFAULT_PORT).toString()
                        // The search finds plain RTSP only.
                        state.secure = false
                    }
                }
                state.composeUrl(form)
            }
            forgetFoundCamera(form, state)
            state.clearResults()
        }
        onPage(CameraPage.SIGN_IN)
    }

    AnimatedContent(
        targetState = page,
        transitionSpec = {
            // Issue #114: the next page comes from the side, the way the screens open; back goes the
            // other way. During an alarm nothing moves: the button to acknowledge stands above all.
            when {
                alarmSounding || !animate -> EnterTransition.None togetherWith ExitTransition.None
                targetState > initialState ->
                    (fadeIn(tween(PAGE_MS)) + slideInHorizontally(tween(PAGE_MS)) { it / SLIDE_PART }) togetherWith fadeOut(tween(PAGE_MS / 2))
                else ->
                    fadeIn(tween(PAGE_MS)) togetherWith (fadeOut(tween(PAGE_MS)) + slideOutHorizontally(tween(PAGE_MS)) { it / SLIDE_PART })
            }
        },
        label = "camera page",
        modifier = modifier,
    ) { shown ->
        when (shown) {
            CameraPage.FIND -> FindPage(
                state = state,
                animate = animate,
                onPick = ::pick,
                onByHand = ::byHand,
                onSearchAgain = {
                    state.searchWanted = true
                    state.searchRun++
                },
                onAllowLocalNetwork = onAllowLocalNetwork,
            )

            CameraPage.SIGN_IN -> SignInPage(
                form = form,
                state = state,
                onNext = {
                    state.clearResults()
                    state.checkRun++
                    onPage(CameraPage.CHECK)
                },
                onOther = {
                    if (state.byHand) {
                        state.searchWanted = true
                        state.searchRun++
                    }
                    onPage(CameraPage.FIND)
                },
            )

            CameraPage.CHECK -> CheckPage(
                form = form,
                state = state,
                preview = preview,
                monitoring = monitoring,
                busy = busy,
                saveFailed = saveFailed,
                onAgain = {
                    state.clearResults()
                    state.checkRun++
                },
                onSave = { checked -> save(checked) },
                onSaveWithoutBackground = { save(checked = true, withoutBackground = true) },
                onByHand = ::byHand,
                onSignIn = { onPage(CameraPage.SIGN_IN) },
                onPickStreams = { state.pickingStreams = true },
                onAllowLocalNetwork = onAllowLocalNetwork,
            )
        }
    }

    val streams = state.foundStreams
    if (state.pickingStreams && streams != null && !alarmSounding) {
        StreamPickDialog(
            load = { StreamsResult.Found(streams) },
            currentMain = form.mainUrl.trim(),
            currentBackground = form.backgroundUrl.trim(),
            onApply = { main, background ->
                state.pickingStreams = false
                // Only streams of the camera being set up (they come from its own list).
                form.mainUrl = main
                form.backgroundUrl = background
                state.clearResults()
                state.checkRun++
                onPage(CameraPage.CHECK)
            },
            onAllowLocalNetwork = onAllowLocalNetwork,
            onClose = { state.pickingStreams = false },
            marks = state.streamMarks,
        )
    }
}

/** What the assistant knows beside the form: the search, the way of the sign-in and the check. */
@Stable
internal class AssistantState {
    var search by mutableStateOf(SearchState())
    var searchWanted by mutableStateOf(true)
    var searchRun by mutableIntStateOf(0)
    var selectedHost by mutableStateOf<String?>(null)

    // Issue #114: the user tapped the camera in the list; one the app selected is no choice.
    var chosen by mutableStateOf(false)

    // F37: what the search knows about the camera that was picked, for the question about its streams.
    var picked by mutableStateOf<FoundCamera?>(null)

    // The name the app filled in, which a later pick may replace; a name typed by the user stays.
    var autoName by mutableStateOf<String?>(null)

    var byHand by mutableStateOf(false)
    var wholeUrl by mutableStateOf(false)
    var maker by mutableStateOf<String?>(ManualAddress.makers.firstOrNull())
    var host by mutableStateOf("")
    var port by mutableStateOf(PickedAddress.DEFAULT_PORT.toString())
    var path by mutableStateOf(maker?.let(ManualAddress::suggestedPath).orEmpty())
    var credentialsMoved by mutableStateOf(false)

    // F4b: the address by hand began with rtsps://; the fields keep it, so that splitting never
    // turns an encrypted address into a plain one.
    var secure by mutableStateOf(false)

    // f1: the camera refused the sign-in; the page "sign in" says so at the password.
    var refused by mutableStateOf<ConnectionTestResult.Failed?>(null)
    var signInMissing by mutableStateOf(false)
    var fieldsChecked by mutableStateOf(false)

    var checkRun by mutableIntStateOf(0)
    var rows by mutableStateOf(emptyList<CheckRowState>())
    var outcome by mutableStateOf<CheckOutcome?>(null)
    var foundStreams by mutableStateOf<List<FoundStream>?>(null)
    var pickingStreams by mutableStateOf(false)

    // Issue #132: the streams the last proof wrote into the form ([streamAddresses]). While the form
    // holds them, "Check again" repeats the whole proof instead of playing the one stream written.
    var provenStreams by mutableStateOf<String?>(null)

    // Issue #132: which stream the check plays now, what it proved of the streams, and what the
    // list of streams marks of the last check.
    var progress by mutableStateOf<StreamProgress?>(null)
    var report by mutableStateOf<StreamReport?>(null)
    var streamMarks by mutableStateOf(emptyMap<String, StreamMark>())

    // F15: the running check, so that it can be stopped from outside; [interrupted]: it was stopped
    // by the background or by monitoring, and the page says so.
    var checkRunning by mutableStateOf(false)
    var checkJob: Job? = null
    var interrupted by mutableStateOf(false)

    // f1, f2: the streams and sign-in (as one text, in memory only) for which the camera refused
    // the sign-in or sent no sound. Saving them unchecked is not offered, also during a new check.
    var blockedFor by mutableStateOf<String?>(null)

    /** By hand, the address is made of its parts as they are typed. */
    fun composeUrl(form: CameraForm) {
        if (byHand && !wholeUrl) form.mainUrl = ManualAddress.compose(host, port, path, secure)
    }

    fun clearResults() {
        refused = null
        signInMissing = false
        rows = emptyList()
        outcome = null
        interrupted = false
        progress = null
        report = null
    }
}

/**
 * Issue #114: by hand, the camera is the one typed. What the app knew of a camera picked before
 * (its background stream, its id, its list of streams) belongs to that camera and goes: it must
 * never be checked with, or saved for, the camera typed (F4: the sign-in goes to no other host).
 */
private fun forgetFoundCamera(form: CameraForm, state: AssistantState) {
    form.fillByApp {
        form.backgroundUrl = ""
        form.deviceId = null
    }
    state.foundStreams = null
    state.provenStreams = null
    state.streamMarks = emptyMap()
    state.picked = null
}

/** The addresses of the streams of the form, without the sign-in, as one text. */
internal fun CameraForm.streamAddresses(): String = edited().normalized().settings.let { "${it.mainUrl}\n${it.backgroundUrl}" }

/** The streams and the sign-in of the form as one text, to tell whether a check was made with them. */
internal fun CameraForm.streamsKey(): String = edited().normalized().let { "${it.mainStreamUrl}\n${it.backgroundStreamUrl}" }

/** Issue #114: the rows of the check, in their order. */
internal enum class CheckRow { REACHABLE, SIGNED_IN, STREAMS, PICTURE, SOUND }

internal enum class RowStatus { RUNNING, DONE, FAILED }

/** One row of the check; [count]: the streams the camera named, null for a stream typed by hand. */
internal data class CheckRowState(val row: CheckRow, val status: RowStatus, val count: Int? = null)

/** What the check came to. */
internal sealed interface CheckOutcome {
    /**
     * The main stream plays; [verdict] says what of it arrives. [backgroundFailed]: the background
     * stream of its own that was chosen and did not play with decoded sound (F1).
     */
    data class Checked(
        val verdict: CheckVerdict,
        val tracks: List<StreamTrack>,
        val background: Boolean,
        val backgroundFailed: StreamTrial? = null,
        /** Issue #356: a picture track is described, but no decoder of this phone takes it. */
        val pictureUnplayable: Boolean = false,
        /**
         * Issue #356: with [pictureUnplayable], the camera named another stream that may show a
         * picture on this phone, and the page offers to choose it.
         */
        val otherStreamHint: Boolean = false,
    ) : CheckOutcome {
        /** The camera can be saved as checked, with its streams as they are. */
        val savable: Boolean get() = CheckVerdict.savedAsChecked(verdict, backgroundFailed)
    }

    /** The stream was not reached. */
    data class NotReached(val failure: ConnectionTestResult.Failed) : CheckOutcome

    /** The question for the streams found none, or could not be asked. */
    data class NoStreams(val result: StreamsResult) : CheckOutcome
}

/** Issue #132: the check plays the [number]th of [count] streams, [offer]. */
internal data class StreamProgress(val number: Int, val count: Int, val offer: StreamOffer)

/**
 * Issue #132: what the check proved of the streams, for the page to name them. [main] and
 * [background] were proven; [failed] is the stream the failure of the check belongs to; [skipped]
 * were played and are used for nothing. [cameraAnswered]: the camera itself answered (its streams
 * were listed, or another stream played), so a stream that does not answer is that stream.
 */
internal data class StreamReport(
    val main: StreamTrial? = null,
    val background: StreamTrial? = null,
    val skipped: List<StreamTrial> = emptyList(),
    val failed: StreamOffer? = null,
    val cameraAnswered: Boolean = false,
    /** The background stream that failed or had no sound while the main stream played (a choice by hand). */
    val backgroundFailed: StreamOffer? = null,
)

/** Issue #132: what the last check proved of a stream, for the list of streams. */
data class StreamMark(val passed: Boolean, val skipReason: Int? = null)

/** Issue #132: why a stream was skipped, in a few words. */
internal fun skipReason(trial: StreamTrial): Int = when (trial.failure) {
    null -> R.string.camera_check_skip_no_sound
    ConnectionFailure.NO_ANSWER, ConnectionFailure.NO_ANSWER_THROUGH_VPN, ConnectionFailure.NO_ANSWER_THROUGH_VPN_OVER_MOBILE_DATA,
    -> R.string.camera_check_skip_no_answer
    ConnectionFailure.STREAM_NOT_FOUND -> R.string.camera_check_skip_not_found
    else -> R.string.camera_check_skip_unreadable
}

/**
 * The player of a check that passed. [ended]: it was released before the page was left (time,
 * background, monitoring), and the page says how to see it again.
 */
@Stable
internal class PreviewHolder {
    var current by mutableStateOf<LivePreview?>(null)
        private set
    var ended by mutableStateOf(false)
        private set

    fun keep(preview: LivePreview?) {
        release()
        current = preview
        ended = false
    }

    fun release(ended: Boolean = false) {
        val playing = current ?: return
        current = null
        playing.release()
        this.ended = ended
    }
}

/**
 * F37, F3: the check. For a camera picked from the search the camera is first asked for its
 * streams (ONVIF, else the usual paths); then the background stream is tested, and the main stream
 * is played and kept playing for the page. Each row ticks [tickMs] after the one before.
 */
private suspend fun runCheck(
    form: CameraForm,
    state: AssistantState,
    preview: PreviewHolder,
    onFindStreams: suspend (host: String, port: Int, announced: List<String>, user: String, password: String) -> StreamsResult,
    onCheck: suspend (String) -> LiveCheck,
    onPage: (CameraPage) -> Unit,
    tickMs: Long,
    mayKeep: () -> Boolean,
) {
    suspend fun set(row: CheckRow, status: RowStatus, count: Int? = null) {
        state.rows = state.rows.filter { it.row != row } + CheckRowState(row, status, count)
        if (status != RowStatus.RUNNING && tickMs > 0) delay(tickMs)
    }

    fun refused(failure: ConnectionTestResult.Failed) {
        state.blockedFor = form.streamsKey()
        state.refused = failure
        onPage(CameraPage.SIGN_IN)
    }

    /**
     * What the check came to, from the stream that decides it ([live]); [report] names the streams.
     * The rows tick, and the player of a stream that plays stays for the page.
     */
    suspend fun conclude(live: LiveCheck, report: StreamReport, background: Boolean, backgroundTrial: StreamTrial?) {
        // F15: gone to the background or monitoring started meanwhile: the player goes at once, and a
        // check that was stopped for it ends here.
        if (!currentCoroutineContext().isActive) {
            live.preview?.release()
            currentCoroutineContext().ensureActive()
        }
        preview.keep(live.preview)
        // Through the holder, so that the page says that the live picture has ended.
        if (!mayKeep()) preview.release(ended = true)
        state.progress = null
        state.report = report
        when (val result = live.result) {
            is ConnectionTestResult.Reachable -> {
                set(CheckRow.REACHABLE, RowStatus.DONE)
                set(CheckRow.SIGNED_IN, RowStatus.DONE)
                if (state.rows.none { it.row == CheckRow.STREAMS }) set(CheckRow.STREAMS, RowStatus.DONE)
                val verdict = CheckVerdict.of(result, live.soundArrived)
                if (verdict == CheckVerdict.NO_SOUND) state.blockedFor = form.streamsKey()
                // Issue #323: a picture track no decoder of the phone takes is no picture.
                set(CheckRow.PICTURE, if (result.hasPicture) RowStatus.DONE else RowStatus.FAILED)
                set(CheckRow.SOUND, if (verdict == CheckVerdict.NO_SOUND) RowStatus.FAILED else RowStatus.DONE)
                state.outcome = CheckOutcome.Checked(
                    verdict = verdict,
                    tracks = result.shownTracks,
                    pictureUnplayable = result.pictureUnplayable,
                    otherStreamHint = result.pictureUnplayable && otherStreamMayShowPicture(state, report, backgroundTrial, result),
                    background = background,
                    backgroundFailed = backgroundTrial?.takeIf { !CheckVerdict.backgroundPassed(it) },
                )
            }

            is ConnectionTestResult.Failed -> when (result.reason) {
                ConnectionFailure.AUTHENTICATION_FAILED -> {
                    set(CheckRow.REACHABLE, RowStatus.DONE)
                    set(CheckRow.SIGNED_IN, RowStatus.FAILED)
                    refused(result)
                }

                // Through a VPN app too the camera was asked; only the text adds the VPN. Issue #132:
                // where the camera itself answered, it is this stream that does not.
                ConnectionFailure.NO_ANSWER, ConnectionFailure.NO_ANSWER_THROUGH_VPN, ConnectionFailure.NO_ANSWER_THROUGH_VPN_OVER_MOBILE_DATA,
                -> {
                    // The title names the stream; no row says "no picture" for a stream that did not answer.
                    if (report.cameraAnswered) {
                        set(CheckRow.REACHABLE, RowStatus.DONE)
                    } else {
                        set(CheckRow.REACHABLE, RowStatus.FAILED)
                    }
                    state.outcome = CheckOutcome.NotReached(result)
                }

                // N4a: the phone had no way to the camera, so the camera was not asked; no row of the
                // camera failed, the text says what to do with the phone. Issue #131: so too with the
                // way through a VPN app allowed, when there is none, it let a connection past it, or it
                // names no DNS server for a camera stored by name.
                ConnectionFailure.NO_WIFI, ConnectionFailure.VPN_BLOCKS_HOME_NETWORK, ConnectionFailure.NO_WIFI_OR_VPN,
                ConnectionFailure.NOT_IN_VPN, ConnectionFailure.VPN_WITHOUT_NAME_SERVER,
                -> {
                    state.rows = emptyList()
                    state.outcome = CheckOutcome.NotReached(result)
                }

                ConnectionFailure.STREAM_NOT_FOUND -> {
                    set(CheckRow.REACHABLE, RowStatus.DONE)
                    set(CheckRow.SIGNED_IN, RowStatus.DONE)
                    set(CheckRow.STREAMS, RowStatus.FAILED)
                    state.outcome = CheckOutcome.NotReached(result)
                }

                ConnectionFailure.STREAM_UNREADABLE -> {
                    set(CheckRow.REACHABLE, RowStatus.DONE)
                    set(CheckRow.PICTURE, RowStatus.FAILED)
                    state.outcome = CheckOutcome.NotReached(result)
                }

                ConnectionFailure.PERMISSION_MISSING, ConnectionFailure.MONITORING_RUNNING -> {
                    state.rows = emptyList()
                    state.outcome = CheckOutcome.NotReached(result)
                }

                // F4b: the camera answered with TLS (or without, at an rtsps:// address); its
                // certificate or its TLS stopped the check before the sign-in was sent.
                ConnectionFailure.CERTIFICATE_NOT_CONFIRMED, ConnectionFailure.CERTIFICATE_CHANGED,
                ConnectionFailure.NO_TLS, ConnectionFailure.TLS_FAILED,
                -> {
                    set(CheckRow.REACHABLE, RowStatus.DONE)
                    state.outcome = CheckOutcome.NotReached(result)
                }
            }
        }
        // What did not come to a result does not spin on.
        state.rows = state.rows.filter { it.status != RowStatus.RUNNING }
    }

    // Issue #132: streams the camera named are proven anew, also once a proof wrote one into the
    // form; a stream typed or chosen is checked as it is.
    val proofAgain = state.provenStreams != null && state.provenStreams == form.streamAddresses()
    // F4b: an rtsps:// address is checked as it is; the streams the camera names are rtsp://.
    if (!state.byHand && !RtspUrl.isSecure(form.mainUrl) && (!PickedAddress.hasPath(form.mainUrl) || proofAgain)) {
        set(CheckRow.REACHABLE, RowStatus.RUNNING)
        val host = PickedAddress.hostOf(form.mainUrl).orEmpty()
        val announced = state.picked?.takeIf { it.host == host }?.onvifAddresses.orEmpty()
        when (val result = onFindStreams(host, PickedAddress.portOf(form.mainUrl), announced, form.user.trim(), form.password)) {
            is StreamsResult.Found -> {
                if (result.streams.isEmpty()) {
                    state.rows = emptyList()
                    set(CheckRow.STREAMS, RowStatus.FAILED)
                    state.outcome = CheckOutcome.NoStreams(StreamsResult.NoAnswer)
                    return
                }
                // F4: only streams at the host that was asked; the sign-in goes nowhere else.
                val own = result.streams.filter { PickedAddress.hostOf(it.url) == host }
                if (own.isEmpty()) {
                    state.rows = emptyList()
                    set(CheckRow.STREAMS, RowStatus.FAILED)
                    state.outcome = CheckOutcome.NoStreams(StreamsResult.NoAnswer)
                    return
                }
                set(CheckRow.REACHABLE, RowStatus.DONE)
                set(CheckRow.SIGNED_IN, RowStatus.DONE)
                set(CheckRow.STREAMS, RowStatus.DONE, own.size)
                state.foundStreams = own
                set(CheckRow.PICTURE, RowStatus.RUNNING)
                val proved = proveStreams(form, state, own, onCheck)
                conclude(proved.live, proved.report, background = proved.report.background != null, backgroundTrial = null)
                return
            }

            StreamsResult.SignInRefused -> {
                set(CheckRow.REACHABLE, RowStatus.DONE)
                set(CheckRow.SIGNED_IN, RowStatus.FAILED)
                refused(ConnectionTestResult.Failed(ConnectionFailure.AUTHENTICATION_FAILED))
                return
            }

            StreamsResult.SignInMissing -> {
                state.rows = emptyList()
                state.signInMissing = true
                onPage(CameraPage.SIGN_IN)
                return
            }

            StreamsResult.NoAnswer -> {
                set(CheckRow.STREAMS, RowStatus.FAILED)
                state.rows = state.rows.filter { it.row != CheckRow.REACHABLE }
                state.outcome = CheckOutcome.NoStreams(result)
                return
            }

            else -> {
                set(CheckRow.REACHABLE, RowStatus.FAILED)
                state.outcome = CheckOutcome.NoStreams(result)
                return
            }
        }
    }

    if (state.rows.none { it.row == CheckRow.REACHABLE }) set(CheckRow.REACHABLE, RowStatus.RUNNING)
    val camera = form.edited().normalized()
    val main = camera.mainStreamUrl
    // F4: a background stream at another host than the main stream is no stream of this camera;
    // it is neither checked (that would send the sign-in there) nor kept.
    if (camera.backgroundStreamUrl.isNotEmpty() && PickedAddress.hostOf(camera.settings.backgroundUrl) != PickedAddress.hostOf(camera.settings.mainUrl)) {
        form.backgroundUrl = ""
    }
    val checked = form.edited().normalized()
    val background = checked.backgroundStreamUrl.takeIf { it.isNotEmpty() && it != main }
    // One stream at a time: many cameras allow few connections. The background stream first, so
    // that the main stream can keep playing for the page.
    set(CheckRow.PICTURE, RowStatus.RUNNING)
    val backgroundLive = background?.let { url ->
        val tested = liveCheck(onCheck, url)
        tested.preview?.release()
        tested
    }
    val live = liveCheck(onCheck, main)
    // Issue #132: by hand or as chosen, the streams are the ones typed; the page names them.
    val known = state.foundStreams.orEmpty()
    fun offerOf(url: String): StreamOffer = known.firstOrNull { it.url == url }?.offer() ?: StreamOffer(url)
    val mainTrial = StreamTrial(offerOf(checked.settings.mainUrl), live.result, live.soundArrived)
    val backgroundTrial = backgroundLive?.let { StreamTrial(offerOf(checked.settings.backgroundUrl), it.result, it.soundArrived) }
    val report = StreamReport(
        main = mainTrial.takeIf { it.passed },
        // F1: a background stream of its own counts only with decoded sound, as the main stream.
        background = backgroundTrial?.takeIf { it.passed },
        failed = mainTrial.offer.takeIf { live.result is ConnectionTestResult.Failed },
        backgroundFailed = backgroundTrial?.offer?.takeIf { !backgroundTrial.passed },
        // Another stream of the camera played: then a main stream that does not answer is that stream.
        cameraAnswered = backgroundLive?.result is ConnectionTestResult.Reachable,
    )
    conclude(live, report, background = background != null, backgroundTrial = backgroundTrial)
}

/**
 * Issue #356: the main stream's picture is one no decoder of this phone takes. The page points to
 * another stream only where it offers to choose one (the camera named its streams) and where the
 * app does not know that none of them shows a picture on this phone ([StreamChoice.otherMayShowPicture]).
 */
private fun otherStreamMayShowPicture(
    state: AssistantState,
    report: StreamReport,
    backgroundTrial: StreamTrial?,
    result: ConnectionTestResult.Reachable,
): Boolean {
    val found = state.foundStreams ?: return false
    val main = report.main ?: return false
    val trials = listOfNotNull(report.main, report.background, backgroundTrial) + report.skipped
    return StreamChoice.otherMayShowPicture(found.map { it.offer() }, main.offer.url, result.unplayablePictureFormats, trials)
}

/** What [proveStreams] came to: the stream that decides the check, and what was proved of all. */
private class Proved(val live: LiveCheck, val report: StreamReport)

/**
 * Issue #132, "use what is proven, not what is announced": the streams the camera named are played
 * one after the other in the order of [StreamSelection] (one connection at a time: cameras often
 * allow few). The form gets the streams that passed; the player of the main stream stays for the page.
 */
private suspend fun proveStreams(
    form: CameraForm,
    state: AssistantState,
    own: List<FoundStream>,
    onCheck: suspend (String) -> LiveCheck,
): Proved {
    val selection = StreamSelection(own.map { it.offer() })
    val signedIn = form.edited().normalized()
    // The address of a stream with the sign-in of the form, as monitoring will use it.
    fun withSignIn(url: String): String = signedIn.copy(settings = signedIn.settings.copy(mainUrl = url)).mainStreamUrl
    val played = mutableListOf<String>()
    var last: LiveCheck? = null
    try {
        while (true) {
            val offer = selection.next() ?: break
            if (offer.url !in played) played += offer.url
            state.progress = StreamProgress(played.indexOf(offer.url) + 1, own.size, offer)
            last?.preview?.release()
            last = null
            val live = liveCheck(onCheck, withSignIn(offer.url))
            last = live
            selection.record(offer, live.result, live.soundArrived)
        }
    } catch (stopped: CancellationException) {
        last?.preview?.release()
        throw stopped
    }
    val main = selection.main
    val decisive = main ?: selection.failure
    // The player of the stream that decides the check stays for the page if it was the last one
    // played; any other goes.
    val kept = last?.takeIf { decisive != null && selection.trials.lastOrNull() == decisive }
    if (kept == null) last?.preview?.release()
    val background = selection.background
    // The streams proven, or the one the failure belongs to. After a failure of the camera or the
    // phone (a refused sign-in, no way to it) the form stays as it was, so that the next check
    // asks the camera for its streams again.
    if (selection.stopped == null && decisive != null) {
        form.fillByApp {
            form.mainUrl = decisive.offer.url
            form.backgroundUrl = background?.offer?.url.orEmpty()
        }
        state.provenStreams = form.streamAddresses()
    }
    state.streamMarks = selection.trials.associate { trial ->
        trial.offer.url to StreamMark(passed = trial.passed, skipReason = if (trial.passed) null else skipReason(trial))
    }
    val report = StreamReport(
        main = main,
        background = background,
        skipped = selection.skipped,
        failed = decisive?.offer?.takeIf { main == null },
        // The camera listed its streams: it answered, whatever one of them does.
        cameraAnswered = true,
    )
    val live = kept ?: decisive?.let { LiveCheck(it.result, it.soundArrived, preview = null) }
        ?: LiveCheck(ConnectionTestResult.Failed(ConnectionFailure.STREAM_UNREADABLE), soundArrived = false, preview = null)
    return Proved(live, report)
}

/** Whether an address of the form can be saved without the check: it names a stream. */
internal fun CameraForm.namesStream(): Boolean = RtspUrl.isRtsp(mainUrl) && PickedAddress.hasPath(mainUrl)

/** Issue #114: how long a page takes to come, and how far of its width it slides (as the screens). */
private const val PAGE_MS = 300
private const val SLIDE_PART = 8

/** Issue #114: the rows of the check tick one after the other. */
private const val TICK_MS = 300L

/** How long the live picture of a check plays at most. */
private const val PREVIEW_MS = 120_000L
