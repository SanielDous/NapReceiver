package io.github.sanieldous.napreceiver

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.Bundle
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
import io.github.sanieldous.napreceiver.data.CameraStore
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import io.github.sanieldous.napreceiver.ui.PrototypeScreen

/** The single activity (spec section 4, decision 1). It shows the picture; the service plays. */
class MainActivity : ComponentActivity() {

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller by mutableStateOf<MediaController?>(null)

    /** Whether the user wants to see video while the app is visible. */
    private var videoWanted = true
    private var visible = false

    /** M9: the one place that decides whether monitoring may start. */
    private val gate: MonitoringGate = AlwaysAllowedGate

    private val permissionRequest =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val cameras = CameraStore(this)
        migratePrototypeCamera(cameras)
        val stored = cameras.selected()
        setContent {
            PrototypeScreen(
                controller = controller,
                initialUrl = stored?.settings?.mainUrl.orEmpty(),
                initialBackgroundUrl = stored?.settings?.backgroundUrl.orEmpty(),
                initialUser = stored?.credentials?.user.orEmpty(),
                initialPassword = stored?.credentials?.password.orEmpty(),
                onStart = { url, backgroundUrl, user, password ->
                    // The debug screen edits the one stored camera; the real camera screen follows.
                    val previous = cameras.selected()
                    val camera = Camera(
                        id = previous?.id ?: cameras.newId(),
                        settings = (previous?.settings ?: CameraSettings(getString(R.string.default_camera_name), url))
                            .copy(mainUrl = url.trim(), backgroundUrl = backgroundUrl.trim()),
                        credentials = Credentials(user, password),
                    )
                    // Never let a failing keystore keep the user from monitoring.
                    runCatching {
                        cameras.save(camera)
                        cameras.selectedId = camera.id
                    }.onFailure { DiagnosticLog.add("CameraStore", "camera not saved: ${it.javaClass.simpleName}") }
                    startMonitoring(camera)
                },
                onStop = { startService(MonitorService.stopIntent(this)) },
                onVideoWanted = { wanted ->
                    videoWanted = wanted
                    applyVideoSelection()
                },
            )
        }
        requestRuntimePermissions()
        connectController()
    }

    override fun onStart() {
        super.onStart()
        visible = true
        applyVideoSelection()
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

    private fun startMonitoring(camera: Camera) {
        if (gate.mayStartMonitoring() != GateDecision.Allowed) return
        ContextCompat.startForegroundService(
            this,
            MonitorService.startIntent(this, camera.mainStreamUrl, camera.backgroundStreamUrl),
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
            if (runCatching { cameras.save(camera) }.isFailure) return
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

    private fun requestRuntimePermissions() {
        val permissions = buildList {
            add(Manifest.permission.POST_NOTIFICATIONS)
            // N5a: from Android 17 the local network needs a runtime permission.
            if (Build.VERSION.SDK_INT >= ANDROID_17) add(PERMISSION_LOCAL_NETWORK)
        }
        val missing = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) != android.content.pm.PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) permissionRequest.launch(missing.toTypedArray())
    }

    private companion object {
        const val PROTOTYPE_PREFERENCES = "prototype"
        const val KEY_URL = "url"
        const val KEY_USER = "user"
        const val KEY_BACKGROUND_URL = "backgroundUrl"
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
