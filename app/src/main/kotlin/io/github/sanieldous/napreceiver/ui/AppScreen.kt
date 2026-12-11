package io.github.sanieldous.napreceiver.ui

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.media3.common.Player
import io.github.sanieldous.napreceiver.R
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.discovery.PickedAddress
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.settings.CameraSettings
import io.github.sanieldous.napreceiver.core.settings.SettingsFile
import io.github.sanieldous.napreceiver.core.settings.Theme
import io.github.sanieldous.napreceiver.core.start.DeviceState
import io.github.sanieldous.napreceiver.core.start.RestartOffer
import io.github.sanieldous.napreceiver.core.start.StartChecks
import io.github.sanieldous.napreceiver.core.start.StartProblem
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.CameraStore
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SettingsTransfer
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Screen { HOME, CAMERA, SETTINGS, DEBUG }

/** The camera as it was read from the store. `loaded` is false until the first read is done. */
private data class StoredCamera(
    val loaded: Boolean = false,
    val camera: Camera? = null,
    val credentialsLost: Boolean = false,
)

/**
 * The screens of the app and the way between them. Three screens need no navigation library.
 * The debug screen of the prototype stays reachable until the first public release.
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
    onVideoWanted: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var screen by rememberSaveable { mutableStateOf(Screen.HOME) }
    var stored by remember { mutableStateOf(StoredCamera()) }
    // S7: what the last saving or reading of a settings file did.
    var fileNote by rememberSaveable { mutableStateOf<FileNote?>(null) }
    var fileNoteNames by rememberSaveable { mutableStateOf("") }
    var saveFailed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var settings by remember { mutableStateOf<AppSettings?>(null) }
    val ui = rememberMonitorUi()
    // F27 to F29, N5a: the camera whose start is waiting for an answer to the checks.
    var pendingStart by remember { mutableStateOf<Camera?>(null) }

    fun startProblems(): List<StartProblem> = StartChecks.problems(deviceState(), settings ?: AppSettings())

    fun startChecked(camera: Camera) {
        if (startProblems().isEmpty()) onStart(camera) else pendingStart = camera
    }
    val tester = remember { ConnectionTester(context) }
    val homeNetwork = remember { HomeNetwork(context) }
    val cameraSearch = remember { CameraSearch(context, homeNetwork) }
    val onvifClient = remember { OnvifClient(homeNetwork) }
    val templateProbe = remember { TemplateProbe(homeNetwork) }
    val transfer = remember { SettingsTransfer(settingsStore, cameras) }
    val defaultName = stringResource(R.string.default_camera_name)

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
    LaunchedEffect(ui.storedCameraVersion, ui.running) {
        stored = withContext(Dispatchers.IO) {
            runCatching {
                val camera = cameras.selected()
                StoredCamera(true, camera, camera?.let { cameras.credentialsLost(it.id) } ?: false)
            }.getOrElse {
                DiagnosticLog.add("CameraStore", "camera not read: ${it.javaClass.simpleName}")
                StoredCamera(loaded = true)
            }
        }
    }

    // 14.3: a tap on the notification after a restart of the phone goes the way of the start
    // button, with the same checks. It waits until the camera and the settings are read.
    LaunchedEffect(startRequested, stored, settings) {
        if (!startRequested || !stored.loaded || settings == null) return@LaunchedEffect
        onStartRequestTaken()
        val camera = stored.camera
        val tap = RestartOffer.onTap(
            monitoring = MonitorMode.state != WatchdogState.OFF,
            cameraReady = camera != null && camera.problems().isEmpty(),
        )
        // Without a camera that can be started the home screen offers to set one up.
        screen = Screen.HOME
        if (tap == RestartOffer.Tap.START && camera != null) startChecked(camera)
    }

    fun save(camera: Camera, then: () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    cameras.save(camera)
                    cameras.selectedId = camera.id
                }.onFailure {
                    DiagnosticLog.add("CameraStore", "camera not saved: ${it.javaClass.simpleName}")
                }.isSuccess
            }
            saveFailed = !saved
            if (saved) {
                // Show what was saved at once: the start button must never belong to the old camera.
                stored = StoredCamera(loaded = true, camera = camera.normalized())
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

    fun delete(camera: Camera) {
        if (busy) return
        busy = true
        scope.launch {
            val next = withContext(Dispatchers.IO) {
                runCatching {
                    cameras.delete(camera.id)
                    val other = cameras.selected()
                    StoredCamera(true, other, other?.let { cameras.credentialsLost(it.id) } ?: false)
                }.getOrElse {
                    DiagnosticLog.add("CameraStore", "camera not deleted: ${it.javaClass.simpleName}")
                    null
                }
            }
            if (next != null) {
                stored = next
                screen = Screen.HOME
            }
            busy = false
        }
    }

    BackHandler(enabled = screen != Screen.HOME) { screen = Screen.HOME }

    val followSystem = settings?.theme == Theme.FOLLOW_SYSTEM
    SideEffect { ThemeChoice.followSystem = followSystem }
    NapTheme {
        pendingStart?.let { camera ->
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
            )
        }
        when (screen) {
            Screen.HOME -> HomeScreen(
                controller = controller,
                camera = stored.camera,
                cameraLoaded = stored.loaded,
                credentialsLost = stored.credentialsLost,
                ui = ui,
                keepScreenOn = settings?.keepScreenOnWithVideo ?: true,
                onStart = ::startChecked,
                onStop = onStop,
                onAcknowledge = { context.startService(MonitorService.acknowledgeIntent(context)) },
                onDismissNotice = { MonitorMode.notice = "" },
                onDismissEnded = { Interruption.seen(context) },
                onOpenCamera = {
                    saveFailed = false
                    screen = Screen.CAMERA
                },
                onOpenSettings = { screen = Screen.SETTINGS },
                onOpenDebug = { screen = Screen.DEBUG },
            )

            Screen.SETTINGS -> settings?.let { current ->
                SettingsScreen(
                    settings = current,
                    monitoring = ui.running,
                    onChange = ::change,
                    fileNote = fileNote,
                    fileNoteNames = fileNoteNames,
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
                            fileNote = when {
                                result == null -> FileNote.NOT_READ
                                result.cameraFailed -> FileNote.CAMERA_FAILED
                                result.camera == null -> FileNote.READ
                                result.passwordMissing -> FileNote.READ_CAMERA_WITHOUT_PASSWORD
                                else -> FileNote.READ_CAMERA
                            }
                        }
                    },
                    onBack = { screen = Screen.HOME },
                )
            }

            Screen.CAMERA -> if (stored.loaded) {
                key(stored.camera?.id) {
                    CameraScreen(
                        camera = stored.camera,
                        newId = cameras::newId,
                        credentialsLost = stored.credentialsLost,
                        monitoring = ui.running,
                        busy = busy,
                        saveFailed = saveFailed,
                        onTest = tester::test,
                        onTestAudioOnly = tester::testAudioOnly,
                        onAllowLocalNetwork = { onFixStartProblem(StartProblem.LOCAL_NETWORK_DENIED) },
                        onSearch = cameraSearch::search,
                        onFindStreams = { host, port, announced, user, password ->
                            DiagnosticLog.protect(user, password)
                            // F37: ONVIF first; a camera without it is asked for the usual paths.
                            val named = onvifClient.streams(host, announced, user, password)
                            if (named == StreamsResult.NoAnswer) templateProbe.streams(host, port, user, password) else named
                        },
                        onSave = { camera -> save(camera) { screen = Screen.HOME } },
                        onDelete = ::delete,
                        onBack = { screen = Screen.HOME },
                    )
                }
            }

            Screen.DEBUG -> if (stored.loaded) {
                PrototypeScreen(
                    controller = controller,
                    initialUrl = stored.camera?.settings?.mainUrl.orEmpty(),
                    initialBackgroundUrl = stored.camera?.settings?.backgroundUrl.orEmpty(),
                    initialUser = stored.camera?.credentials?.user.orEmpty(),
                    initialPassword = stored.camera?.credentials?.password.orEmpty(),
                    onStart = { url, backgroundUrl, user, password ->
                        // The debug screen starts without the checks before a start; the service still
                        // refuses without access to the local network.
                        // The debug screen edits the stored camera, like the camera screen does. F4: it
                        // starts from the stored form, so that credentials typed into an address are
                        // taken out of it, and an address that hides a password is not played as is.
                        val previous = stored.camera
                        val before = previous?.settings ?: CameraSettings(defaultName, url)
                        val sameAddresses = previous != null &&
                            before.mainUrl == url.trim() && before.backgroundUrl == backgroundUrl.trim()
                        val camera = Camera(
                            id = previous?.id ?: cameras.newId(),
                            settings = before.copy(
                                mainUrl = url.trim(),
                                backgroundUrl = backgroundUrl.trim(),
                                // F10b: the passed test belongs to the addresses it was made with.
                                audioOnlyInBackground = sameAddresses && before.audioOnlyInBackground,
                                // F38: the id belongs to the camera at the address it was read at.
                                deviceId = before.deviceId
                                    .takeIf { PickedAddress.hostOf(url) == PickedAddress.hostOf(before.mainUrl) },
                            ),
                            credentials = Credentials(user, password),
                        ).normalized()
                        // Start first: a failing keystore must not keep anyone from monitoring.
                        onStart(camera)
                        save(camera) { }
                    },
                    onStop = onStop,
                    onVideoWanted = onVideoWanted,
                    detailedLog = detailedLog ?: false,
                    onDetailedLog = { on -> change { it.copy(diagnosticLog = on) } },
                )
            }
        }
    }
}

private const val START_CHECK_REFRESH_MS = 500L
