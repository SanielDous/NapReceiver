package io.github.sanieldous.napreceiver.ui

import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.provider.Settings
import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import io.github.sanieldous.napreceiver.core.alarm.TestAlarm
import io.github.sanieldous.napreceiver.core.camera.AcceptedCertificate
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.CameraList
import io.github.sanieldous.napreceiver.core.camera.RememberedCertificates
import io.github.sanieldous.napreceiver.core.settings.AlarmVolume
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.settings.SettingsFile
import io.github.sanieldous.napreceiver.core.settings.Theme
import io.github.sanieldous.napreceiver.core.start.DeviceState
import io.github.sanieldous.napreceiver.core.start.FirstStart
import io.github.sanieldous.napreceiver.core.start.RestartOffer
import io.github.sanieldous.napreceiver.core.start.SetupSituation
import io.github.sanieldous.napreceiver.core.start.SetupStep
import io.github.sanieldous.napreceiver.core.start.StartChecks
import io.github.sanieldous.napreceiver.core.start.StartProblem
import io.github.sanieldous.napreceiver.core.view.PictureInPictureSupport
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.CameraStore
import io.github.sanieldous.napreceiver.data.LastCheck
import io.github.sanieldous.napreceiver.data.PictureZoomStore
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SettingsTransfer
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.discovery.CameraSearch
import io.github.sanieldous.napreceiver.discovery.HomeNetwork
import io.github.sanieldous.napreceiver.discovery.OnvifClient
import io.github.sanieldous.napreceiver.discovery.StreamsResult
import io.github.sanieldous.napreceiver.discovery.TemplateProbe
import io.github.sanieldous.napreceiver.playback.ConnectionTester
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.Interruption
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import io.github.sanieldous.napreceiver.playback.WedgedProcess
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Screen { HOME, CAMERA, SETTINGS, LOG, SETUP, CAMERAS, LICENCES }

/**
 * Kept by name: a screen an older version saved and this one no longer has (the debug screen,
 * issue #142) opens the home screen instead of failing.
 */
private val ScreenSaver: Saver<Screen, String> = Saver(
    save = { it.name },
    restore = { name -> Screen.entries.firstOrNull { it.name == name } ?: Screen.HOME },
)

/**
 * F8a, issue #242: what the screens know about the small window of picture-in-picture: whether it
 * is switched on, whether the home screen is shown, and whether monitoring runs. The activity adds
 * what only it knows ([PictureInPictureSupport], whether it opened something itself).
 */
data class PictureInPictureWish(val setting: Boolean = false, val homeScreen: Boolean = false, val monitoring: Boolean = false)

/** The camera as it was read from the store. `loaded` is false until the first read is done. */
private data class StoredCamera(
    val loaded: Boolean = false,
    val camera: Camera? = null,
    val credentialsLost: Boolean = false,
)

/** Issue #250: a stored camera with what the list shows of it. */
private data class CameraEntry(val camera: Camera, val credentialsLost: Boolean)

/** Issue #250: what the camera screen shows: the camera in use, another stored one, or a new one. */
private const val EDIT_NEW = "<new>"

/**
 * The screens of the app and the way between them. A few screens need no navigation library.
 * Issue #114, navigation B: the home screen is the one main screen; the camera screen and the
 * settings open above it, the log above the settings (issue #142). Back leads one screen back, with the preview of
 * Android's back gesture (predictive back) and a short transition.
 * O8: the guided first start opens by itself at the first start of a new install.
 */
@Composable
fun AppScreen(
    controller: Player?,
    cameras: CameraStore,
    settingsStore: SettingsStore,
    deviceState: () -> DeviceState,
    onFixStartProblem: (StartProblem) -> Unit,
    startRequested: Boolean,
    onStartRequestTaken: () -> Unit,
    onStart: (Camera) -> Unit,
    onStop: () -> Unit,
    // F8a, issue #242: the activity is in the small window; what it may offer; what the screens wish.
    inPictureInPicture: Boolean = false,
    pictureInPictureSupport: PictureInPictureSupport = PictureInPictureSupport.AVAILABLE,
    onPictureInPictureWish: (PictureInPictureWish) -> Unit = {},
    onPictureBounds: (Rect?) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var screen by rememberSaveable(stateSaver = ScreenSaver) { mutableStateOf(Screen.HOME) }
    // Issue #316: what is typed on the other pages (a camera's address and password) would be lost
    // with the process, so it does not end itself while one of them is open.
    DisposableEffect(screen) {
        WedgedProcess.inputPageOpen = screen != Screen.HOME
        onDispose { WedgedProcess.inputPageOpen = false }
    }
    var stored by remember { mutableStateOf(StoredCamera()) }
    // Issue #250, F1a: all stored cameras in the order they were added; read with the camera in use.
    var allCameras by remember { mutableStateOf<List<CameraEntry>>(emptyList()) }
    var camerasVersion by remember { mutableIntStateOf(0) }
    // Issue #250: the camera the camera screen shows. Null: the camera in use (the setup, "set up
    // camera"); EDIT_NEW: the assistant for a new camera; else the id of a stored camera. Where a
    // new camera was asked for from the page of the one camera, back leads to that page again.
    var editId by rememberSaveable { mutableStateOf<String?>(null) }
    var addReturnId by rememberSaveable { mutableStateOf<String?>(null) }
    // F6, issue #241: the zoom of the home screen's picture, kept while another screen is open (the
    // settings, the camera, the log). Issue #250: one per camera, so that a camera chosen again
    // shows the section it showed last; the store keeps it beyond the closing of the app.
    val homeZooms = remember { mutableMapOf<String, PictureZoom>() }
    // S7: what the last saving or reading of a settings file did.
    var fileNote by rememberSaveable { mutableStateOf<FileNote?>(null) }
    var fileNoteNames by rememberSaveable { mutableStateOf("") }
    // Issue #250: what reading several cameras did besides.
    var fileNoteRead by rememberSaveable { mutableStateOf("") }
    var fileNoteWithoutPassword by rememberSaveable { mutableStateOf("") }
    var fileNoteOverLimit by rememberSaveable { mutableStateOf("") }
    var fileNoteSomeFailed by rememberSaveable { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var settings by remember { mutableStateOf<AppSettings?>(null) }
    // Issue #114, settings A: the page of the settings, kept while they are open.
    val settingsNav = rememberSettingsNav()
    val ui = rememberMonitorUi()
    // F27 to F29, N5a: the camera whose start is waiting for an answer to the checks.
    var pendingStart by remember { mutableStateOf<Camera?>(null) }
    // O8: where the guided first start stands, and where its first step and the camera screen lead back to.
    val setupMarker = remember { SetupMarker(context) }
    var setupChecked by rememberSaveable { mutableStateOf(false) }
    val setupFinishedAtStart = remember { setupMarker.finished }
    var setupStepName by rememberSaveable { mutableStateOf(FirstStart.first.name) }
    var setupFromSettings by rememberSaveable { mutableStateOf(false) }
    var cameraReturn by rememberSaveable(stateSaver = ScreenSaver) { mutableStateOf(Screen.HOME) }
    // 14.3, issue #93: a start from the reminder after a restart waits until the camera screen is
    // left. It lasts for this visit of the screen only; nothing of it is stored.
    var startWaitsForCamera by remember { mutableStateOf(false) }
    val setupSituation = SetupSituation(localNetworkPermission = Build.VERSION.SDK_INT >= ANDROID_17)
    val setupStep = FirstStart.resume(SetupStep.valueOf(setupStepName), setupSituation)

    fun startProblems(): List<StartProblem> = StartChecks.problems(deviceState(), settings ?: AppSettings())

    fun startChecked(camera: Camera) {
        if (startProblems().isEmpty()) {
            onStart(camera)
        } else if (!MonitorMode.alarmSounding) {
            // The checks would stand in front of the button to acknowledge the alarm.
            pendingStart = camera
        }
    }
    val tester = remember { ConnectionTester(context) }
    val homeNetwork = remember { HomeNetwork(context) }
    val cameraSearch = remember { CameraSearch(context, homeNetwork) }
    val onvifClient = remember { OnvifClient(homeNetwork) }
    val templateProbe = remember { TemplateProbe(homeNetwork) }
    val transfer = remember { SettingsTransfer(settingsStore, cameras) }

    // The keystore is slow enough to stay off the main thread.
    LaunchedEffect(Unit) {
        settings = withContext(Dispatchers.IO) { settingsStore.load() }
    }
    // Section 14.3, "Diagnose-Log": the detailed log follows the stored setting at once, however
    // it changed (switch, reset, settings file), so that a connection test is covered as well.
    val detailedLog = settings?.diagnosticLog
    LaunchedEffect(detailedLog) {
        if (detailedLog != null) DiagnosticLog.verbose = detailedLog
    }
    // F38: the service may have stored a new address or the id of the camera. Read again then, and
    // when monitoring ends, so that the next start and the camera screen use what is stored.
    // Issue #250, F1a: while monitoring runs, the screens show the camera of the run, which may not
    // be the one chosen (a choice in the gap before Android resumed a run).
    LaunchedEffect(ui.storedCameraVersion, ui.running, camerasVersion, ui.runCameraId) {
        val runId = ui.runCameraId.takeIf { ui.running && it.isNotEmpty() }
        val (read, list) = withContext(Dispatchers.IO) {
            runCatching {
                val camera = runId?.let { cameras.get(it) } ?: cameras.selected()
                val all = cameras.all().map { CameraEntry(it, cameras.credentialsLost(it.id)) }
                StoredCamera(true, camera, camera?.let { cameras.credentialsLost(it.id) } ?: false) to all
            }.getOrElse {
                DiagnosticLog.add("CameraStore", "camera not read: ${it.javaClass.simpleName}")
                StoredCamera(loaded = true) to emptyList()
            }
        }
        allCameras = list
        stored = read
    }

    // O8: once per start of the app, as soon as it is known whether a camera is stored. A camera
    // that cannot be read (F4) is still a camera: such an install is not sent through the setup.
    LaunchedEffect(stored.loaded) {
        if (!stored.loaded || setupChecked) return@LaunchedEffect
        val hasCamera = stored.camera != null ||
            withContext(Dispatchers.IO) { runCatching { !cameras.isEmpty() }.getOrDefault(true) }
        if (FirstStart.opensByItself(finished = setupMarker.finished, hasCamera = hasCamera)) {
            setupStepName = FirstStart.first.name
            setupFromSettings = false
            screen = Screen.SETUP
        }
        setupChecked = true
    }

    // 14.3: a tap on the notification after a restart of the phone goes the way of the start
    // button, with the same checks. It waits until the camera and the settings are read, and until
    // the camera screen is left (issue #93): that screen is left the usual way, with the question
    // about unsaved edits, and the start follows once it is left by saving or discarding.
    // Whether a tap starts anything depends on whether monitoring runs, so it is asked again when
    // that changes: a start that waits for the camera screen is dropped once monitoring runs anyway.
    LaunchedEffect(startRequested, stored, settings, setupChecked, screen, ui.alarmSounding, ui.running) {
        if (!startRequested || !stored.loaded || settings == null || !setupChecked) return@LaunchedEffect
        // Issue #93: while an alarm sounds, a tap opens no question and starts nothing: a start
        // would end the alarm of an ended monitoring (F41) before anybody acknowledged it. The tap
        // is dropped, also one that waited for the camera screen; the start button is there after.
        if (ui.alarmSounding) {
            onStartRequestTaken()
            startWaitsForCamera = false
            return@LaunchedEffect
        }
        // O13: nothing leads past the safety note of a first start that is not finished.
        val inFirstStart = !setupFromSettings &&
            (screen == Screen.SETUP || (screen == Screen.CAMERA && cameraReturn == Screen.SETUP))
        if (inFirstStart) {
            onStartRequestTaken()
            startWaitsForCamera = false
            return@LaunchedEffect
        }
        val camera = stored.camera
        val tap = RestartOffer.onTap(
            monitoring = MonitorMode.state != WatchdogState.OFF,
            cameraReady = camera != null && camera.problems().isEmpty(),
        )
        if (screen == Screen.CAMERA) {
            // Nothing to start: the camera screen shows what is, and keeps what was typed there.
            if (tap == RestartOffer.Tap.START) {
                startWaitsForCamera = true
            } else {
                onStartRequestTaken()
                startWaitsForCamera = false
            }
            return@LaunchedEffect
        }
        onStartRequestTaken()
        startWaitsForCamera = false
        // Without a camera that can be started the home screen offers to set one up.
        screen = Screen.HOME
        if (tap == RestartOffer.Tap.START && camera != null) startChecked(camera)
    }

    fun save(camera: Camera, check: LastCheck? = null, certificates: RememberedCertificates = RememberedCertificates(), then: () -> Unit) {
        // Issue #250, F1a: the live state at the moment of saving, not the one the screen last read.
        if (busy || MonitorMode.state != WatchdogState.OFF) return
        busy = true
        scope.launch {
            // Issue #250, F1a: a new camera becomes the camera in use; a change of another camera
            // leaves the choice as it is.
            var added = false
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    added = camera.id !in cameras
                    // Issue #114: with the check that passed, or without one.
                    cameras.save(camera, check)
                    // F4b: the certificates accepted on the screen, each only if an address of the
                    // camera is at its place; saving at another place took the earlier one away.
                    certificates.pins.forEach { (place, pin) -> cameras.rememberCertificate(camera.id, AcceptedCertificate(place, pin)) }
                    if (added || stored.camera == null) cameras.selectedId = camera.id
                }.onFailure {
                    DiagnosticLog.add("CameraStore", "camera not saved: ${it.javaClass.simpleName}")
                }.isSuccess
            }
            saveFailed = !saved
            if (saved) {
                // Show what was saved at once: the start button must never belong to the old camera.
                if (added || stored.camera == null || stored.camera?.id == camera.id) {
                    stored = StoredCamera(loaded = true, camera = camera.normalized())
                }
                camerasVersion++
                then()
            }
            busy = false
        }
    }

    /**
     * Saved at once and in order: what the screen shows is what the next start of monitoring uses.
     * The store updates its values in memory immediately and writes the file in the background.
     */
    fun change(transform: (AppSettings) -> AppSettings) {
        val current = settings ?: return
        val changed = transform(current).coerced()
        settings = changed
        settingsStore.save(changed)
    }

    /**
     * Issue #250, F1a: makes [id] the camera in use, the one the start button starts. Only while
     * monitoring is off; the home screen offers the choice only then.
     */
    fun choose(id: String) {
        if (ui.running || MonitorMode.state != WatchdogState.OFF || busy) return
        val entry = allCameras.firstOrNull { it.camera.id == id } ?: return
        stored = StoredCamera(true, entry.camera, entry.credentialsLost)
        scope.launch {
            withContext(Dispatchers.IO) {
                runCatching { cameras.selectedId = id }
                    .onFailure { DiagnosticLog.add("CameraStore", "camera not chosen: ${it.javaClass.simpleName}") }
            }
            camerasVersion++
        }
    }

    /** Issue #250: the page of a stored camera ([id]), a new camera ([EDIT_NEW]) or the camera in use (null). */
    fun openCamera(id: String?, from: Screen) {
        saveFailed = false
        editId = id
        addReturnId = null
        cameraReturn = from
        screen = Screen.CAMERA
    }

    /** Issue #250, F1a: the camera symbol: the assistant, the page of the one camera, or the list. */
    fun openCameraSymbol() {
        // Not read yet: the camera in use, which the screen shows once it is read; never the
        // assistant for a new camera while one may be stored.
        if (!stored.loaded) {
            openCamera(null, Screen.HOME)
            return
        }
        val count = if (stored.loaded && allCameras.isEmpty() && stored.camera != null) 1 else allCameras.size
        when (CameraList.opening(count)) {
            CameraList.Opening.NEW -> openCamera(EDIT_NEW, Screen.HOME)
            CameraList.Opening.THE_ONE -> openCamera(allCameras.singleOrNull()?.camera?.id, Screen.HOME)
            CameraList.Opening.LIST -> screen = Screen.CAMERAS
        }
    }

    /** Leaves the camera screen: back to the page a new camera was asked for from, else whence it came. */
    fun leaveCamera() {
        val back = addReturnId
        if (editId == EDIT_NEW && back != null) {
            addReturnId = null
            editId = back
        } else {
            screen = cameraReturn
        }
    }

    /** [onDeleted] runs only once the camera is really gone, not when the delete failed or waited. */
    fun delete(camera: Camera, onDeleted: () -> Unit = {}) {
        // Issue #250, F1a: never a camera while monitoring runs, also from a question left open.
        if (busy || MonitorMode.state != WatchdogState.OFF) return
        busy = true
        scope.launch {
            val next = withContext(Dispatchers.IO) {
                runCatching {
                    cameras.delete(camera.id)
                    // Issue #250, F6: the zoom of the camera goes with it.
                    PictureZoomStore(context).delete(camera.id)
                    val other = cameras.selected()
                    StoredCamera(true, other, other?.let { cameras.credentialsLost(it.id) } ?: false)
                }.getOrElse {
                    DiagnosticLog.add("CameraStore", "camera not deleted: ${it.javaClass.simpleName}")
                    null
                }
            }
            if (next != null) {
                // Before the screen changes, so that nothing waiting for that change sees it first.
                onDeleted()
                stored = next
                homeZooms.remove(camera.id)
                allCameras = allCameras.filterNot { it.camera.id == camera.id }
                camerasVersion++
                // Issue #250: the list only while two or more are left; else the home screen.
                screen = if (cameraReturn == Screen.CAMERAS && allCameras.size < 2) Screen.HOME else cameraReturn
                addReturnId = null
            }
            busy = false
        }
    }

    // A real alarm is answered on the home screen; the setup, the settings and the log
    // must not stand in front of it (issue #93). This is a condition, not a moment: while an alarm
    // sounds, none of them is shown, however it was reached (the camera screen leads back to the
    // setup, for example). A question they had open goes with them, and a file or sound picker of
    // the settings that answers late never changes the screen: none of their answers sets it.
    // There is no way back by itself afterwards. The camera screen stays, with its own button to
    // acknowledge, so that nothing typed there is lost. The checks before a start close as well.
    val alarmSounding = ui.alarmSounding
    LaunchedEffect(alarmSounding, screen, pendingStart) {
        if (!alarmSounding) return@LaunchedEffect
        if (screen in ALARM_LEAVES) screen = Screen.HOME
        pendingStart = null
    }
    // F8a: the small window shows the home screen only, even should Android open it from another.
    val shown = if (inPictureInPicture || alarmSounding && screen in ALARM_LEAVES) Screen.HOME else screen

    // F8a, issue #242: the small window opens only from the home screen while monitoring runs, and
    // not while the checks before a start ask something.
    val pictureInPictureWish = PictureInPictureWish(
        setting = settings?.pictureInPicture == true,
        homeScreen = shown == Screen.HOME && pendingStart == null,
        monitoring = ui.running,
    )
    SideEffect { onPictureInPictureWish(pictureInPictureWish) }

    // Issue #250: a camera page whose camera is no longer stored (deleted, or read anew from a
    // settings file) has nothing to show; it goes the way of the arrow.
    LaunchedEffect(screen, editId, stored, allCameras) {
        val id = editId
        if (screen == Screen.CAMERA && stored.loaded && id != null && id != EDIT_NEW &&
            allCameras.none { it.camera.id == id } && stored.camera?.id != id
        ) {
            leaveCamera()
        }
    }

    // F42: that monitoring ended is said on the home screen. The camera screen stays, so that no
    // edit is lost; the notice stays as well until the home screen is shown.
    LaunchedEffect(ui.endedUnexpectedly, ui.running) {
        if (ui.endedUnexpectedly && !ui.running && screen != Screen.HOME && screen != Screen.CAMERA) screen = Screen.HOME
    }

    /** Acknowledges an alarm of the service. */
    fun acknowledge() {
        context.startService(MonitorService.acknowledgeIntent(context))
    }

    /**
     * O12: acknowledges the test alarm only. A tap that comes after the test ended must not count
     * as a command that Android hands over again after a death, which would resume monitoring.
     */
    fun acknowledgeTestAlarm() {
        context.startService(MonitorService.acknowledgeTestIntent(context))
    }

    /**
     * O12: the test alarm sounds through the service, the way of a real alarm. The service refuses
     * it while monitoring runs. Started from the app in front, so a plain start is enough.
     */
    fun startTestAlarm() {
        runCatching { context.startService(MonitorService.testAlarmIntent(context)) }
            .onFailure {
                DiagnosticLog.add("Alarm", "test alarm not started: ${it.javaClass.simpleName}")
                MonitorMode.testAlarmEndedNow(TestAlarm.End.NOT_STARTED)
            }
    }

    fun openSetup() {
        setupStepName = FirstStart.first.name
        setupFromSettings = true
        screen = Screen.SETUP
    }

    // Back goes one step back. At the first start nothing leads past the safety note (O13):
    // there Android's back leaves the app.
    val setupBack: (() -> Unit)? = FirstStart.previous(setupStep, setupSituation)?.let { previous -> { setupStepName = previous.name } }
        ?: if (setupFromSettings) ({ screen = Screen.SETTINGS }) else null

    fun goBack() {
        when (screen) {
            Screen.SETUP -> setupBack?.invoke()
            Screen.CAMERA -> leaveCamera()
            Screen.CAMERAS -> screen = Screen.HOME
            Screen.LOG -> screen = Screen.SETTINGS
            Screen.LICENCES -> screen = Screen.SETTINGS
            // Within the settings back leads one page back, from the list home.
            Screen.SETTINGS -> if (!settingsNav.back()) screen = Screen.HOME
            else -> screen = Screen.HOME
        }
    }

    // Issue #114, predictive back: while the back gesture is drawn, the screen it leaves shrinks a
    // little toward the side it is drawn from; let go, it goes the way of the arrow at the top.
    // The screen keeps that size while it leaves, and only then the next one stands alone.
    // Without animations (Android's "remove animations") nothing moves.
    var backFrom by remember { mutableStateOf<Screen?>(null) }
    var backFromPage by remember { mutableStateOf<SettingsPage?>(null) }
    val backProgress = remember { mutableFloatStateOf(0f) }
    var backFromLeft by remember { mutableStateOf(true) }
    var backGesture by remember { mutableStateOf(false) }
    // The camera screen takes Android's back itself once it is shown, so that it can ask before
    // edits are lost (issue #93); which of two handlers runs must not depend on their order.
    val cameraShown = screen == Screen.CAMERA && stored.loaded
    // A gesture that has begun keeps its handler to the end, also when an alarm brings the home
    // screen meanwhile: taking it away would hand the end of the gesture to Android, which would
    // send the app to the background during the alarm. Let go on the home screen, it changes nothing.
    PredictiveBackHandler(
        enabled = backGesture || (screen != Screen.HOME && !cameraShown && (screen != Screen.SETUP || setupBack != null)),
    ) { events ->
        val from = screen
        val fromPage = settingsPageOf(from, settingsNav)
        val moves = animationsOn(context)
        backFrom = from
        backFromPage = fromPage
        backGesture = true
        try {
            events.collect { event ->
                if (moves) {
                    backProgress.floatValue = event.progress
                    backFromLeft = event.swipeEdge == BackEventCompat.EDGE_LEFT
                }
            }
            backGesture = false
            goBack()
            // A step back within the setup stays on its screen: it is whole again at once. A page of
            // the settings goes like a screen.
            if (screen == from && settingsPageOf(screen, settingsNav) == fromPage) {
                backFrom = null
                backProgress.floatValue = 0f
            }
        } catch (cancelled: CancellationException) {
            backGesture = false
            backFrom = null
            backProgress.floatValue = 0f
            throw cancelled
        }
    }

    val followSystem = settings?.theme == Theme.FOLLOW_SYSTEM
    SideEffect { ThemeChoice.followSystem = followSystem }
    // Issue #114: an alarm that begins in the middle of a transition to or from another screen
    // brings the home screen as new content, at once, fully drawn and on top: a transition keeps the
    // spec it started with, which would fade the home screen in with the button to acknowledge.
    // Only then: at rest the home screen is whole and on top already, and new content would lose
    // what it holds (an open question, the scroll position, the picture, TalkBack's place).
    // Kept with the content keys (below) through the death of the process.
    val entry = rememberSaveable(saver = AlarmEntry.Saver) { AlarmEntry() }
    val moving = entry.transition?.let { it.currentState != it.targetState } ?: false
    if (alarmSounding && !entry.sounding && shown == Screen.HOME && moving) entry.generation++
    entry.sounding = alarmSounding
    val transition = updateTransition(Shown(shown, entry.generation, settingsPageOf(shown, settingsNav)), label = "screen")
    entry.transition = transition
    // Issue #114: closed, the settings begin on their list again the next time, at the top.
    LaunchedEffect(transition.currentState.screen, transition.targetState.screen) {
        if (transition.currentState.screen == Screen.HOME && transition.targetState.screen == Screen.HOME) settingsNav.reset()
    }
    // The screen that was left by the back gesture is whole again once the next one has come.
    LaunchedEffect(transition.currentState, transition.targetState, backGesture) {
        if (!backGesture && transition.currentState == transition.targetState) {
            backFrom = null
            backProgress.floatValue = 0f
        }
    }
    val backShift = with(LocalDensity.current) { BACK_SHIFT_DP.dp.toPx() }

    NapTheme {
        pendingStart?.takeIf { !alarmSounding }?.let { camera ->
            var problems by remember { mutableStateOf(startProblems()) }
            // The way out of a problem leads through Android; coming back, the list is current again.
            LaunchedEffect(camera) {
                while (true) {
                    delay(START_CHECK_REFRESH_MS)
                    problems = startProblems()
                }
            }
            StartCheckDialog(
                problems = problems,
                onFix = onFixStartProblem,
                onStart = {
                    // Checked again at the last moment: what blocks must never be started over.
                    val now = startProblems()
                    if (now.none { it.blocking }) {
                        pendingStart = null
                        onStart(camera)
                    } else {
                        problems = now
                    }
                },
                onCancel = { pendingStart = null },
                alarmAlwaysMaximum = settings?.alarmVolume == AlarmVolume.ALWAYS_MAXIMUM,
            )
        }
        // Issue #250, F6: a camera shown for the first time since the app opened begins with the
        // section stored for it, also after the app was closed.
        val homeZoom = stored.camera?.id.orEmpty().let { id ->
            homeZooms.getOrPut(id) { PictureZoom(if (id.isEmpty()) null else PictureZoomStore(context).load(id)?.section) }
        }
        // Issue #114: a screen that opens above another slides in a little from the side, and back
        // the other way. An alarm brings the home screen without any transition: nothing of the
        // screen it leaves may stand in front of the button to acknowledge it, not even for a moment.
        transition.AnimatedContent(
            transitionSpec = {
                val before = initialState.screen
                val after = targetState.screen
                // The camera screen fades in by itself (below), so that an alarm can draw it whole.
                // Issue #250: so does the list of the cameras, which has its own button as well.
                val fade = if (after in OWN_ACKNOWLEDGE) EnterTransition.None else fadeIn(tween(SCREEN_MS))
                when {
                    alarmSounding -> EnterTransition.None togetherWith ExitTransition.None
                    (before to after) in OPENS_ABOVE || opensAbove(initialState, targetState) -> (
                        fade + slideInHorizontally(tween(SCREEN_MS)) { it / SLIDE_PART }
                        ) togetherWith fadeOut(tween(SCREEN_MS / 2))
                    (after to before) in OPENS_ABOVE || opensAbove(targetState, initialState) ->
                        fade togetherWith (
                            fadeOut(tween(SCREEN_MS)) + slideOutHorizontally(tween(SCREEN_MS)) { it / SLIDE_PART }
                            )
                    else -> EnterTransition.None togetherWith ExitTransition.None
                }
            },
            modifier = Modifier.fillMaxSize(),
            // A key that is the same in a new process, so that what a screen keeps with
            // rememberSaveable (typed fields, the request of a file or sound picker) comes back.
            contentKey = { it.key },
        ) { target ->
            // The screen that is left stays for its transition, as it was, and does nothing more.
            val leaving = target != transition.targetState
            // While an alarm sounds nothing of a screen that is left is drawn, not even for a
            // moment, and a question it had open goes with it at once.
            if (leaving && alarmSounding) return@AnimatedContent
            // Only the screen the back gesture leaves, while it is drawn and while it goes: a screen
            // opened again at once comes in whole.
            val scaled = backFrom == target.screen && backFromPage == target.page && (backGesture || leaving)
            // The camera screen keeps its own button to acknowledge during an alarm: an alarm that
            // begins while it fades in draws it whole at once. Only its way in; it leaves as the others.
            val enterAlpha = if (target.screen in OWN_ACKNOWLEDGE) {
                // It fades only where it opens above the screen before, as the others do.
                val fades = (transition.segment.initialState.screen to target.screen) in OPENS_ABOVE
                this.transition.animateFloat(
                    transitionSpec = { if (fades) tween(SCREEN_MS) else snap() },
                    label = "camera alpha",
                ) { state ->
                    if (state == EnterExitState.PreEnter) 0f else 1f
                }
            } else {
                null
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        if (enterAlpha != null) alpha = if (alarmSounding) 1f else enterAlpha.value
                        if (scaled) {
                            val progress = backProgress.floatValue
                            val scale = 1f - BACK_SCALE * progress
                            scaleX = scale
                            scaleY = scale
                            translationX = (if (backFromLeft) 1f else -1f) * backShift * progress
                        }
                    }
                    // After the layer, so that the tests see the size it draws.
                    .testTag("screen_area"),
            ) {
                when (target.screen) {
                    // O8: not before it is known whether the setup opens instead, so that it does not flash past.
                    // At once where it cannot: the button to acknowledge an alarm must never wait.
                    Screen.HOME -> if (setupChecked || setupFinishedAtStart || ui.running || ui.alarmSounding) HomeScreen(
                        controller = controller,
                        camera = stored.camera,
                        cameraLoaded = stored.loaded,
                        credentialsLost = stored.credentialsLost,
                        ui = ui,
                        keepScreenOn = settings?.keepScreenOnWithVideo ?: true,
                        pictureInPicture = inPictureInPicture,
                        onPictureBounds = onPictureBounds,
                        onStart = ::startChecked,
                        onStop = onStop,
                        // The home screen shows the same button for the test alarm (O12); a real alarm comes first.
                        onAcknowledge = { if (!ui.alarmSounding && ui.testAlarmSounding) acknowledgeTestAlarm() else acknowledge() },
                        onDismissNotice = { MonitorMode.notice = "" },
                        onDismissEnded = { Interruption.seen(context) },
                        onEndedHintShown = { Interruption.hintShown(context) },
                        onOpenCamera = ::openCameraSymbol,
                        // A camera that cannot be started is set up on its own page.
                        onSetUpCamera = { openCamera(if (stored.camera == null) EDIT_NEW else null, Screen.HOME) },
                        cameraChoices = allCameras.map { it.choice() },
                        onChooseCamera = ::choose,
                        onOpenSettings = { screen = Screen.SETTINGS },
                        onRaiseVolume = { onFixStartProblem(StartProblem.MEDIA_VOLUME_LOW) },
                        onOpenDoNotDisturb = { onFixStartProblem(StartProblem.ALARMS_SILENCED_BY_DND) },
                        lowBatteryPercent = (settings ?: AppSettings()).lowBatteryPercent,
                        pictureZoom = homeZoom,
                    )

                    Screen.SETTINGS -> settings?.let { current ->
                        SettingsScreen(
                            settings = current,
                            monitoring = ui.running,
                            pictureInPictureSupport = pictureInPictureSupport,
                            onChange = ::change,
                            fileNote = fileNote,
                            fileNoteNames = fileNoteNames,
                            fileNoteDetail = FileNoteDetail(fileNoteRead, fileNoteWithoutPassword, fileNoteOverLimit, fileNoteSomeFailed),
                            onExport = { uri ->
                                scope.launch {
                                    val result = withContext(Dispatchers.IO) {
                                        runCatching {
                                            val exported = transfer.export()
                                            checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use {
                                                it.write(exported.text.toByteArray(Charsets.UTF_8))
                                            }
                                            exported
                                        }.onFailure {
                                            DiagnosticLog.add("Settings", "file not written: ${it.javaClass.simpleName}")
                                        }.getOrNull()
                                    }
                                    fileNoteNames = result?.leftOut.orEmpty().joinToString(", ")
                                    fileNoteRead = ""
                                    fileNoteWithoutPassword = ""
                                    fileNoteOverLimit = ""
                                    fileNoteSomeFailed = false
                                    fileNote = when {
                                        result == null -> FileNote.NOT_SAVED
                                        result.leftOut.isEmpty() -> FileNote.SAVED
                                        else -> FileNote.SAVED_SOME_LEFT_OUT
                                    }
                                }
                            },
                            onImport = { uri ->
                                // In the scope of the app: leaving the screen must not cut the reading in two.
                                scope.launch {
                                    // The service works with the stored camera while it runs; the file picker
                                    // may have been open for a long time.
                                    if (MonitorMode.state != WatchdogState.OFF) {
                                        fileNote = FileNote.NOT_WHILE_MONITORING
                                        return@launch
                                    }
                                    val result = withContext(Dispatchers.IO) {
                                        runCatching {
                                            val bytes = checkNotNull(context.contentResolver.openInputStream(uri)).use {
                                                it.readNBytes(SettingsFile.MAX_CHARS * 4 + 1)
                                            }
                                            transfer.import(String(bytes, Charsets.UTF_8))
                                        }.onFailure {
                                            DiagnosticLog.add("Settings", "file not read: ${it.javaClass.simpleName}")
                                        }.getOrNull()
                                    }
                                    // Whatever happened, the screens show what is stored now.
                                    settings = withContext(Dispatchers.IO) { settingsStore.load() }
                                    MonitorMode.storedCameraVersion++
                                    fileNoteNames = result?.camera.orEmpty()
                                    // Issue #250: with one camera read the note stays as before; with
                                    // more it names them, and whose password is to be entered.
                                    val read = result?.read.orEmpty()
                                    // One camera read that is not the one in use is named as well.
                                    val alone = read.size == 0 || (read.size == 1 && result?.camera != null)
                                    fileNoteRead = if (alone) "" else read.joinToString(", ")
                                    fileNoteWithoutPassword = if (alone && result?.passwordMissing == true) "" else result?.withoutPassword.orEmpty().joinToString(", ")
                                    fileNoteOverLimit = result?.overLimit.orEmpty().joinToString(", ")
                                    fileNoteSomeFailed = result != null && result.cameraFailed && read.isNotEmpty()
                                    fileNote = when {
                                        result == null -> FileNote.NOT_READ
                                        result.cameraFailed && read.isEmpty() -> FileNote.CAMERA_FAILED
                                        result.camera == null -> FileNote.READ
                                        result.passwordMissing && alone -> FileNote.READ_CAMERA_WITHOUT_PASSWORD
                                        else -> FileNote.READ_CAMERA
                                    }
                                }
                            },
                            onShowSetup = ::openSetup,
                            onOpenLog = { screen = Screen.LOG },
                            onOpenLicences = { screen = Screen.LICENCES },
                            onBack = { screen = Screen.HOME },
                            testAlarmSounding = ui.testAlarmSounding,
                            testAlarmEnded = ui.testAlarmEnded,
                            onTestAlarm = ::startTestAlarm,
                            onAcknowledgeTestAlarm = ::acknowledgeTestAlarm,
                            nav = settingsNav,
                            page = target.page ?: settingsNav.page,
                            leaving = leaving,
                        )
                    }

                    Screen.SETUP -> settings?.let { current ->
                        if (stored.loaded) {
                            SetupScreen(
                                step = setupStep,
                                situation = setupSituation,
                                camera = stored.camera,
                                settings = current,
                                monitoring = ui.running,
                                deviceState = deviceState,
                                // F4b: the test of the saved camera, with its remembered certificate.
                                onTest = { url -> tester.test(url, stored.camera?.let { runCatching { cameras.certificates(it.id) }.getOrNull() }?.pinFor(url).orEmpty()) },
                                onFixStartProblem = onFixStartProblem,
                                onOpenCamera = { openCamera(null, Screen.SETUP) },
                                onNext = {
                                    val next = FirstStart.next(setupStep, setupSituation)
                                    if (next != null) {
                                        setupStepName = next.name
                                    } else {
                                        setupMarker.finished = true
                                        screen = Screen.HOME
                                    }
                                },
                                onBack = setupBack,
                                testAlarmSounding = ui.testAlarmSounding,
                                testAlarmEnded = ui.testAlarmEnded,
                                pictureInPictureSupport = pictureInPictureSupport,
                                onTestAlarm = ::startTestAlarm,
                                onAcknowledgeTestAlarm = ::acknowledgeTestAlarm,
                            )
                        }
                    }

                    // Issue #250, F1a: the list of the cameras, with two or more.
                    Screen.CAMERAS -> CamerasScreen(
                        cameras = allCameras.map { it.choice() },
                        inUseId = stored.camera?.id,
                        monitoring = ui.running,
                        onOpen = { id -> openCamera(id, Screen.CAMERAS) },
                        onAdd = { if (CameraList.canAdd(allCameras.size) && !ui.running) openCamera(EDIT_NEW, Screen.CAMERAS) },
                        onBack = { screen = Screen.HOME },
                        alarmSounding = ui.alarmSounding,
                        onAcknowledge = ::acknowledge,
                        leaving = leaving,
                    )

                    Screen.CAMERA -> {
                        // Issue #250: the camera in use, another stored one, or a new one. A stored
                        // camera that is not (yet) in the list waits for it.
                        val wanted = when (val id = editId) {
                            null -> stored
                            EDIT_NEW -> StoredCamera(loaded = stored.loaded)
                            else -> allCameras.firstOrNull { it.camera.id == id }?.let { StoredCamera(true, it.camera, it.credentialsLost) }
                                ?: if (stored.camera?.id == id) stored else StoredCamera(loaded = false)
                        }
                        // While it leaves, the screen keeps the camera it showed: after a delete it
                        // must not turn into the next camera or an empty form on its way out.
                        val kept = remember { Kept(wanted) }
                        if (!leaving) kept.value = wanted
                        val showing = kept.value
                        if (showing.loaded) key(showing.camera?.id) {
                            // Issue #114: when the camera was checked last, and the check that passed now.
                            val lastCheck = remember { showing.camera?.id?.let { id -> runCatching { cameras.lastCheck(id) }.getOrNull() } }
                            var passedCheck by remember { mutableStateOf<LastCheck?>(null) }
                            // F4b: the certificates remembered for the camera, one for each place (host
                            // and port), with those accepted on this visit in place of them. Read again
                            // when the service stores the camera at another address (F38, review of
                            // PR 282): it remembers the certificate there, and the page, whose fields
                            // follow the camera, must not ask for it again.
                            val savedSettings = showing.camera?.settings
                            val remembered = remember(showing.camera?.id, savedSettings?.mainUrl, savedSettings?.backgroundUrl) {
                                showing.camera?.let { saved -> runCatching { cameras.certificates(saved.id) }.getOrNull() }
                                    ?: RememberedCertificates()
                            }
                            var acceptedHere by remember(showing.camera?.id) { mutableStateOf(RememberedCertificates()) }
                            // Read at the moment of a test or a save, not when a closure was made.
                            val certificates by rememberUpdatedState(RememberedCertificates(remembered.pins + acceptedHere.pins))
                            // F4b: a test of an rtsps:// address takes the certificate of its place.
                            fun pinFor(url: String): String = certificates.pinFor(url)
                            CameraScreen(
                                camera = showing.camera,
                                newId = cameras::newId,
                                credentialsLost = showing.credentialsLost,
                                monitoring = ui.running,
                                busy = busy,
                                saveFailed = saveFailed,
                                onTest = { url -> tester.test(url, pinFor(url)) },
                                onTestAudioOnly = { url -> tester.testAudioOnly(url, pinFor(url)) },
                                onAllowLocalNetwork = { onFixStartProblem(StartProblem.LOCAL_NETWORK_DENIED) },
                                onSearch = cameraSearch::search,
                                onFindStreams = { host, port, announced, user, password ->
                                    DiagnosticLog.protect(user, password)
                                    // F37: ONVIF first; a camera without it is asked for the usual paths.
                                    val named = onvifClient.streams(host, announced, user, password)
                                    if (named == StreamsResult.NoAnswer) templateProbe.streams(host, port, user, password) else named
                                },
                                onSave = { camera ->
                                    // Issue #114: a passed check counts for the one save that follows
                                    // it; any other save, and one that fails, records none.
                                    val check = passedCheck
                                    passedCheck = null
                                    save(camera, check, certificates) {
                                        // O8: on to the test of the camera just saved.
                                        if (cameraReturn == Screen.SETUP) setupStepName = SetupStep.CONNECTION_TEST.name
                                        addReturnId = null
                                        screen = cameraReturn
                                    }
                                },
                                onDelete = { camera ->
                                    // The camera the reminder meant is gone: nothing starts after it. Only
                                    // once it is gone; a delete that failed leaves the start waiting.
                                    delete(camera) {
                                        if (startWaitsForCamera) {
                                            startWaitsForCamera = false
                                            onStartRequestTaken()
                                        }
                                    }
                                },
                                onBack = ::leaveCamera,
                                alarmSounding = ui.alarmSounding,
                                onAcknowledge = ::acknowledge,
                                testAlarmSounding = ui.testAlarmSounding,
                                onAcknowledgeTestAlarm = ::acknowledgeTestAlarm,
                                startWaiting = startWaitsForCamera && !leaving,
                                leaving = leaving,
                                onCheck = { url -> tester.checkLive(url, pinFor(url)) },
                                lastCheck = lastCheck,
                                onCheckPassed = { passedCheck = it },
                                takenNames = allCameras.filter { it.camera.id != showing.camera?.id }.map { it.camera.settings.name },
                                certificates = certificates,
                                onAcceptCertificate = accept@{ accepted ->
                                    // F4b: never while monitoring runs, whatever the screen shows.
                                    if (MonitorMode.state != WatchdogState.OFF) return@accept
                                    acceptedHere = acceptedHere.with(accepted)
                                    // F4b: for a stored camera with an address at that place it holds at
                                    // once; for a new camera, or a new address, with the next save.
                                    val saved = showing.camera
                                    if (saved != null && (accepted.holdsFor(saved.settings.mainUrl) || accepted.holdsFor(saved.settings.backgroundUrl))) {
                                        scope.launch(Dispatchers.IO) {
                                            runCatching { cameras.rememberCertificate(saved.id, accepted) }
                                                .onFailure { DiagnosticLog.add("CameraStore", "certificate not remembered: ${it.javaClass.simpleName}") }
                                        }
                                    }
                                },
                                // Issue #250, F1a: the page of the one camera, opened from the home
                                // screen, adds a second one; back from there leads to this page.
                                onAddCamera = showing.camera?.takeIf { cameraReturn == Screen.HOME && allCameras.size == 1 && editId != EDIT_NEW }?.let { shown ->
                                    {
                                        if (!ui.running && CameraList.canAdd(allCameras.size)) {
                                            saveFailed = false
                                            addReturnId = shown.id
                                            editId = EDIT_NEW
                                        }
                                    }
                                },
                            )
                        }
                    }

                    // Issue #142: the log, above the page "Diagnostics" of the settings.
                    Screen.LOG -> LogScreen(onBack = { screen = Screen.SETTINGS })

                    // O2b, issue #262: the licences, above the list of the settings.
                    Screen.LICENCES -> LicencesScreen(
                        onBack = { screen = Screen.SETTINGS },
                        testAlarmSounding = ui.testAlarmSounding,
                        onAcknowledgeTestAlarm = ::acknowledgeTestAlarm,
                    )
                }
            }
        }
    }
}

private const val START_CHECK_REFRESH_MS = 500L

/**
 * Issue #114: what the screen area shows. [generation] grows when an alarm begins in the middle of
 * a transition, so that the home screen comes in as new content then (see [AlarmEntry]).
 */
private data class Shown(val screen: Screen, val generation: Int, val page: SettingsPage? = null) {
    /** One string for one value: the hash of an enum differs from process to process, that of a string does not. */
    val key: String get() = listOf(screen.name, generation, page?.category?.name, page?.search).joinToString("/")
}

/** Issue #114, settings A: the page of the settings that [screen] shows; null on the other screens. */
private fun settingsPageOf(screen: Screen, nav: SettingsNav): SettingsPage? = nav.page.takeIf { screen == Screen.SETTINGS }

/** Issue #114: a deeper page of the settings opens above the one before, like a screen. */
private fun opensAbove(before: Shown, after: Shown): Boolean =
    before.screen == Screen.SETTINGS && after.screen == Screen.SETTINGS &&
        (after.page?.depth ?: 0) > (before.page?.depth ?: 0)

/**
 * Issue #114: whether an alarm sounded at the last composition, and the transition of the screens,
 * to see an alarm begin while a transition runs. Not a state: read and written in composition only.
 */
private class AlarmEntry {
    var sounding = false
    var generation = 0
    var transition: Transition<Shown>? = null

    companion object {
        /** The generation is part of the content keys, so it outlives the process with them. */
        val Saver: Saver<AlarmEntry, Int> = Saver(save = { it.generation }, restore = { AlarmEntry().apply { generation = it } })
    }
}

private fun CameraEntry.choice(): CameraChoice =
    CameraChoice(camera.id, camera.settings.name, CameraList.hostLine(camera.settings.mainUrl), credentialsLost)

/** A value the screen that leaves keeps, written while it is shown. Not a state: nothing reads it then. */
private class Kept<T>(var value: T)

/** The screens that give way to the home screen when an alarm sounds. */
private val ALARM_LEAVES = setOf(Screen.SETUP, Screen.SETTINGS, Screen.LOG, Screen.LICENCES)

/** Issue #114: the ways that open a screen above another; back goes them the other way. */
/**
 * The screens with a button of their own to acknowledge an alarm, which stay during one and come
 * in whole when one begins on their way in (issue #93; issue #250 for the list of the cameras).
 */
private val OWN_ACKNOWLEDGE = setOf(Screen.CAMERA, Screen.CAMERAS)

private val OPENS_ABOVE = setOf(
    Screen.HOME to Screen.CAMERA,
    Screen.HOME to Screen.CAMERAS,
    Screen.CAMERAS to Screen.CAMERA,
    Screen.HOME to Screen.SETTINGS,
    Screen.SETTINGS to Screen.LOG,
    Screen.SETTINGS to Screen.LICENCES,
    Screen.SETTINGS to Screen.SETUP,
    Screen.SETUP to Screen.CAMERA,
)

/** Issue #114: how long a screen takes to come or go, and how far of its width it slides. */
private const val SCREEN_MS = 300
private const val SLIDE_PART = 8

/** Issue #114: how much the screen shrinks and moves during the back gesture (Material's predictive back). */
private const val BACK_SCALE = 0.1f
private const val BACK_SHIFT_DP = 8

/**
 * False while Android's "remove animations" is on: then the back gesture moves nothing, and the
 * graphics of the setup stand still.
 */
internal fun animationsOn(context: Context): Boolean =
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f
private const val ANDROID_17 = 37
