package io.github.sanieldous.napreceiver

import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.core.content.ContextCompat
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import org.junit.After
import org.junit.Rule
import org.junit.Test

/**
 * TEMPORARY probe for pull request #299, removed before the merge: the old start of
 * CameraRestartE2eTest exactly (the activity, then at once the service by intent, no stored camera,
 * the detailed log, and no clearing of the log), run right after the classes that came before it in
 * the red CI runs 51331256965 and 51336385196. The picture must reach the screen.
 */
class CameraOldStartProbeE2eTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val flow = VarietyFlow(compose, "OLD_START")

    @After
    fun tearDown() {
        flow.finish()
    }

    @Test
    fun theOldStartShowsThePicture() = oldStart(pauseMs = 0)

    /** PROBE: the same after a pause, so that whatever the test before left has time to end. */
    @Test
    fun theOldStartAfterAPause() = oldStart(pauseMs = 3_000)

    private fun oldStart(pauseMs: Long) {
        flow.prepare(VarietyFlow.SHORT.copy(gracePeriodSeconds = 30))
        val relay = flow.openRelay()
        android.util.Log.i("SurfaceProbe", "before the pause: ${ScreenSurfaceDump.describe()}")
        android.os.SystemClock.sleep(pauseMs)
        flow.open()
        android.util.Log.i("SurfaceProbe", "opened: ${ScreenSurfaceDump.describe()}")
        val context = flow.context
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay.route(flow.cameraUrl("cam")), ""))
        flow.waitUntil("state is CONNECTED", VarietyFlow.CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        android.util.Log.i("SurfaceProbe", "connected: ${ScreenSurfaceDump.describe()}")
        flow.waitForPictureOnScreen()
        android.util.Log.i("SurfaceProbe", "picture: ${ScreenSurfaceDump.describe()}")
        flow.writeAppLog("old start showed the picture")
    }
}
