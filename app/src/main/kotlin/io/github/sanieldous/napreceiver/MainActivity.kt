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
import androidx.media3.common.C
import androidx.media3.common.Player
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import io.github.sanieldous.napreceiver.core.gate.AlwaysAllowedGate
import io.github.sanieldous.napreceiver.core.gate.GateDecision
import io.github.sanieldous.napreceiver.core.gate.MonitoringGate
import io.github.sanieldous.napreceiver.core.stream.RtspUrl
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
        val preferences = getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        setContent {
            PrototypeScreen(
                controller = controller,
                initialUrl = preferences.getString(KEY_URL, "").orEmpty(),
                initialUser = preferences.getString(KEY_USER, "").orEmpty(),
                onStart = { url, user, password ->
                    // The password is deliberately not stored in the prototype (F4 comes later).
                    preferences.edit().putString(KEY_URL, url).putString(KEY_USER, user).apply()
                    startMonitoring(url, user, password)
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
        // F10: in the background only the audio track is requested.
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

    private fun startMonitoring(url: String, user: String, password: String) {
        if (gate.mayStartMonitoring() != GateDecision.Allowed) return
        val streamUrl = RtspUrl.withCredentials(url, user, password)
        ContextCompat.startForegroundService(this, MonitorService.startIntent(this, streamUrl))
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

    private fun applyVideoSelection() {
        val player = controller ?: return
        val disabled = !(visible && videoWanted)
        val wasDisabled = player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_VIDEO)
        if (disabled == wasDisabled) return
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, disabled)
            .build()
        // Device test (issue #9): a video track that was switched off does not come back within
        // the running RTSP session, the picture stays black. Switching it on again therefore
        // rebuilds the connection. The old session is closed before the new one opens (F15).
        if (!disabled && player.playbackState != Player.STATE_IDLE) {
            DiagnosticLog.add("Monitor", "video switched on again, reconnecting")
            player.stop()
            player.prepare()
            player.play()
        }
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
        const val PREFERENCES = "prototype"
        const val KEY_URL = "url"
        const val KEY_USER = "user"
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
