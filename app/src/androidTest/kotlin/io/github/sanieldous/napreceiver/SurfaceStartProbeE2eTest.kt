package io.github.sanieldous.napreceiver

import android.Manifest
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.runtime.State
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import org.junit.After
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Probe only, not for merging: the finding of PR #299. Monitoring started by the service's intent
 * right after the app opened, without a stored camera, as CameraRestartE2eTest first did. Writes
 * what the screen gave the player (the app's log is not cleared after the app opened), and what
 * the activity's controller and PlayerView hold, at each step, to logcat with the tag SurfaceProbe.
 */
@OptIn(UnstableApi::class)
@RunWith(Parameterized::class)
class SurfaceStartProbeE2eTest(private val case: Case) {

    enum class Case(val detail: Boolean, val waitMs: Long) {
        AT_ONCE_DETAIL(true, 0),
        AT_ONCE_DETAIL_AGAIN(true, 0),
        AT_ONCE_COMPACT(false, 0),
        AFTER_3S_DETAIL(true, 3_000),
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private var relay: TrackRelay? = null
    private var scenario: ActivityScenario<MainActivity>? = null

    @After
    fun tearDown() {
        try {
            Cleanup.stopMonitoring(context)
        } finally {
            relay?.close()
            scenario?.close()
            Cleanup.clearStores(context)
            MonitorMode.notice = ""
            DiagnosticLog.verbose = false
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    @Test
    fun thePictureReachesTheScreen() {
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        Cleanup.clearStores(context)
        SettingsStore(context).save(AppSettings(detectionTimeSeconds = 3, gracePeriodSeconds = 30, maxReconnectDelaySeconds = 5, diagnosticLog = case.detail))
        SetupMarker(context).finished = true
        MonitorMode.notice = ""
        DiagnosticLog.clear()
        val camera = Uri.parse(cameraUrl)
        val relay = TrackRelay(checkNotNull(camera.host), camera.port.takeIf { it > 0 } ?: RTSP_PORT).also { relay = it }
        val url = cameraUrl.substringBeforeLast('/') + "/cam"
        CameraWake.wake(url)
        scenario = ActivityScenario.launch(MainActivity::class.java)
        note("opened")
        if (case.waitMs > 0) SystemClock.sleep(case.waitMs)
        note("before start")
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay.route(url), ""))
        waitUntil(CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        note("connected")
        val seen = waitUntil(PICTURE_MS) { FIRST_FRAME_ON_SCREEN in DiagnosticLog.text() }
        note(if (seen) "picture seen" else "no picture")
        DiagnosticLog.text().lines()
            .filter { "surface" in it || "screen" in it || "media session" in it || "video" in it || "->" in it }
            .forEach { Log.i(TAG, "${case.name} app log: $it") }
        if (!seen) fail("${case.name}: no first frame on the screen; see logcat $TAG")
    }

    private fun note(step: String) {
        var text = "no activity"
        scenario?.onActivity { activity -> text = describe(activity) }
        Log.i(TAG, "${case.name} $step at ${SystemClock.elapsedRealtime()}: $text; state ${MonitorMode.state}, foreground ${MonitorMode.foreground}")
    }

    private fun describe(activity: MainActivity): String {
        val field = MainActivity::class.java.getDeclaredField("controller\$delegate").apply { isAccessible = true }
        val controller = (field.get(activity) as State<*>).value as? MediaController
        val views = mutableListOf<PlayerView>()
        collect(activity.window.decorView, views)
        val c = controller?.let {
            "connected=${it.isConnected} surfaceCommand=${it.isCommandAvailable(Player.COMMAND_SET_VIDEO_SURFACE)} " +
                "size=${it.videoSize.width}x${it.videoSize.height} state=${it.playbackState}"
        } ?: "null"
        val v = views.joinToString { view ->
            val surface = view.videoSurfaceView as? SurfaceView
            "sameController=${view.player === controller} player=${view.player?.javaClass?.simpleName} " +
                "attached=${view.isAttachedToWindow} shown=${view.isShown} size=${view.width}x${view.height} " +
                "surfaceView=${surface != null} valid=${surface?.holder?.surface?.isValid} sv=${surface?.width}x${surface?.height}"
        }
        return "controller $c; player views ${views.size}: $v"
    }

    private fun collect(view: View, into: MutableList<PlayerView>) {
        if (view is PlayerView) into += view
        if (view is ViewGroup) for (i in 0 until view.childCount) collect(view.getChildAt(i), into)
    }

    private fun waitUntil(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return true
            SystemClock.sleep(POLL_MS)
        }
        return condition()
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun cases(): List<Case> = Case.values().toList()

        private const val TAG = "SurfaceProbe"
        private const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        private const val RTSP_PORT = 554
        private const val ANDROID_17 = 37
        private const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        private const val FIRST_FRAME_ON_SCREEN = "first video frame on the screen"
        private const val CONNECT_MS = 30_000L
        private const val PICTURE_MS = 25_000L
        private const val POLL_MS = 100L
    }
}
