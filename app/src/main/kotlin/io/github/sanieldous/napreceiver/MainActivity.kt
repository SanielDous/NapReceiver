package io.github.sanieldous.napreceiver

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import io.github.sanieldous.napreceiver.core.gate.AlwaysAllowedGate
import io.github.sanieldous.napreceiver.core.gate.GateDecision
import io.github.sanieldous.napreceiver.core.gate.MonitoringGate
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.settings.CameraSettings
import io.github.sanieldous.napreceiver.core.start.StartProblem
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.CameraStore
import io.github.sanieldous.napreceiver.data.CrashNote
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.device.DeviceChecks
import io.github.sanieldous.napreceiver.playback.Interruption
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import io.github.sanieldous.napreceiver.playback.RestartNotice
import io.github.sanieldous.napreceiver.ui.AppScreen
import io.github.sanieldous.napreceiver.ui.IntroPermission
import io.github.sanieldous.napreceiver.ui.NapTheme
import io.github.sanieldous.napreceiver.ui.PermissionIntro

/** The single activity (spec section 4, decision 1). It shows the picture; the service plays. */
class MainActivity : ComponentActivity() {

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller by mutableStateOf<MediaController?>(null)

    /** Whether the user wants to see video while the app is visible. */
    private var videoWanted = true
    private var visible = false

    /** M9: the one place that decides whether monitoring may start. */
    private val gate: MonitoringGate = AlwaysAllowedGate

    /** The permission a start check asked for, until Android answers. */
    private var askedPermission: String? = null
    private var askedAtMs = 0L

    private val permissionRequest =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            val asked = askedPermission
            askedPermission = null
            // Android no longer asks after two refusals and answers at once, without a prompt.
            // Then only its settings can help. A refusal in a prompt that was shown is an answer.
            val answeredAtOnce = SystemClock.elapsedRealtime() - askedAtMs < NO_PROMPT_MS
            if (asked != null && result[asked] == false && answeredAtOnce) openAppSettings()
        }

    private val deviceChecks by lazy { DeviceChecks(this) }

    /** N5a: the permissions the explanation is shown for, empty when there is nothing to explain. */
    private var introPermissions by mutableStateOf(emptyList<String>())

    /** 14.3: a tap on the notification after a restart of the phone, until the app is in front. */
    private var restartTapWaiting = false

    /** 14.3: the screens are asked to start monitoring, the way the start button does. */
    private var startRequested by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // F43: a crash leaves one line behind, also one of the screens while monitoring runs.
        CrashNote.install(this)
        // A tap counts once: not again when Android builds the activity anew from what it kept.
        if (savedInstanceState == null) takeRestartTap(intent)
        val cameras = CameraStore(this)
        migratePrototypeCamera(cameras)
        setContent {
            AppScreen(
                controller = controller,
                cameras = cameras,
                settingsStore = SettingsStore(this),
                deviceState = deviceChecks::state,
                onFixStartProblem = ::fixStartProblem,
                startRequested = startRequested,
                onStartRequestTaken = { startRequested = false },
                onStart = ::startMonitoring,
                onStop = { startService(MonitorService.stopIntent(this)) },
                onVideoWanted = { wanted ->
                    videoWanted = wanted
                    applyVideoSelection()
                },
            )
            if (introPermissions.isNotEmpty()) {
                NapTheme {
                    PermissionIntro(
                        permissions = introPermissions.map {
                            if (it == PERMISSION_LOCAL_NETWORK) IntroPermission.LOCAL_NETWORK else IntroPermission.NOTIFICATIONS
                        },
                        onContinue = {
                            val asked = introPermissions
                            closeIntro()
                            permissionRequest.launch(asked.toTypedArray())
                        },
                        onLater = ::closeIntro,
                        // Not answered: it comes back at the next start.
                        onDismiss = { introPermissions = emptyList() },
                    )
                }
            }
        }
        explainPermissionsOnce()
        connectController()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeRestartTap(intent)
    }

    override fun onStart() {
        super.onStart()
        visible = true
        applyVideoSelection()
        // 14.3: whoever has the app in front of them sees that monitoring is off. The hint after a
        // restart has done its job. F42: a run of this start of the phone that nobody ended is
        // said on the home screen; a marker of an earlier start goes.
        if (MonitorMode.state == WatchdogState.OFF) {
            Interruption.checkOnOpen(this)
            RestartNotice.cancel(this)
        }
    }

    override fun onResume() {
        super.onResume()
        // Only now the app is in front, which Android wants for the start of the service.
        if (restartTapWaiting) {
            restartTapWaiting = false
            startRequested = true
        }
    }

    /** 14.3: notes a tap on the notification after a restart. It is carried out in [onResume]. */
    private fun takeRestartTap(intent: Intent) {
        if (!intent.getBooleanExtra(RestartNotice.EXTRA_START, false)) return
        intent.removeExtra(RestartNotice.EXTRA_START)
        // Opened again from the list of recent apps, Android hands over the intent of the tap once more.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        restartTapWaiting = true
    }

    override fun onStop() {
        // F10: in the background the service changes to the background stream.
        visible = false
        applyVideoSelection()
        super.onStop()
    }

    override fun onDestroy() {
        controllerFuture?.let(MediaController::releaseFuture)
        controllerFuture = null
        controller = null
        super.onDestroy()
    }

    /** F27, F29, N5a: opens the way out of a problem that the checks before a start found. */
    private fun fixStartProblem(problem: StartProblem) {
        when (problem) {
            StartProblem.LOCAL_NETWORK_DENIED -> askFor(PERMISSION_LOCAL_NETWORK)
            StartProblem.NOTIFICATIONS_DENIED -> askFor(Manifest.permission.POST_NOTIFICATIONS)
            StartProblem.ALARM_VOLUME_OFF -> deviceChecks.raiseAlarmVolume()
            StartProblem.MEDIA_VOLUME_LOW ->
                SettingsStore(this).load().lowMediaVolumePercent?.let(deviceChecks::raiseMediaVolumeTo)
            // G4: the list of Android, without the permission that asks directly.
            StartProblem.BATTERY_OPTIMIZED ->
                open(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            StartProblem.BLUETOOTH_OUTPUT, StartProblem.BATTERY_LOW -> Unit
        }
    }

    private fun askFor(permission: String) {
        askedPermission = permission
        askedAtMs = SystemClock.elapsedRealtime()
        permissionRequest.launch(arrayOf(permission))
    }

    private fun openAppSettings() {
        open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    }

    private fun open(intent: Intent) {
        // Not every phone has every settings page.
        runCatching { startActivity(intent) }
            .onFailure { runCatching { startActivity(Intent(Settings.ACTION_SETTINGS)) } }
    }

    private fun startMonitoring(camera: Camera) {
        if (gate.mayStartMonitoring() != GateDecision.Allowed) return
        ContextCompat.startForegroundService(
            this,
            MonitorService.startIntent(
                this,
                camera.mainStreamUrl,
                camera.backgroundStreamUrl,
                camera.settings.audioOnlyInBackground,
                cameraId = camera.id,
                deviceId = camera.settings.deviceId.orEmpty(),
            ),
        )
    }

    /** Takes over the addresses and user name that the prototype kept, once. It never kept a password. */
    private fun migratePrototypeCamera(cameras: CameraStore) {
        val old = getSharedPreferences(PROTOTYPE_PREFERENCES, Context.MODE_PRIVATE)
        val url = old.getString(KEY_URL, null) ?: return
        if (cameras.isEmpty() && url.isNotBlank()) {
            val camera = Camera(
                id = cameras.newId(),
                settings = CameraSettings(
                    name = getString(R.string.default_camera_name),
                    mainUrl = url,
                    backgroundUrl = old.getString(KEY_BACKGROUND_URL, "").orEmpty(),
                ),
                credentials = Credentials(old.getString(KEY_USER, "").orEmpty(), ""),
            )
            // A keystore that fails may work next time; an address the store refuses never will.
            val failure = runCatching { cameras.save(camera) }.exceptionOrNull()
            if (failure != null && failure !is IllegalArgumentException) return
        }
        deleteSharedPreferences(PROTOTYPE_PREFERENCES)
    }

    private fun connectController() {
        val token = SessionToken(this, ComponentName(this, MonitorService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        controllerFuture = future
        future.addListener(
            {
                controller = runCatching { future.get() }.getOrNull()
                applyVideoSelection()
            },
            ContextCompat.getMainExecutor(this),
        )
    }

    /** The picture is wanted while the app is visible and the user has not switched it off. */
    private fun applyVideoSelection() {
        MonitorMode.set(visible && videoWanted)
    }

    /**
     * N5a: at the first start the app says why it asks, then Android asks. This happens once.
     * Whatever is still missing later shows up in the checks before a start, with the way out.
     */
    private fun explainPermissionsOnce() {
        if (getSharedPreferences(APP_PREFERENCES, Context.MODE_PRIVATE).getBoolean(KEY_INTRO_DONE, false)) return
        val permissions = buildList {
            // N5a: from Android 17 the local network needs a runtime permission.
            if (Build.VERSION.SDK_INT >= ANDROID_17) add(PERMISSION_LOCAL_NETWORK)
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
        introPermissions = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) != android.content.pm.PackageManager.PERMISSION_GRANTED
        }
    }

    private fun closeIntro() {
        introPermissions = emptyList()
        getSharedPreferences(APP_PREFERENCES, Context.MODE_PRIVATE).edit().putBoolean(KEY_INTRO_DONE, true).apply()
    }

    private companion object {
        const val PROTOTYPE_PREFERENCES = "prototype"
        const val APP_PREFERENCES = "app"
        const val KEY_INTRO_DONE = "permissionIntroDone"
        const val KEY_URL = "url"
        const val KEY_USER = "user"
        const val KEY_BACKGROUND_URL = "backgroundUrl"
        const val ANDROID_17 = 37
        const val NO_PROMPT_MS = 400L
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
