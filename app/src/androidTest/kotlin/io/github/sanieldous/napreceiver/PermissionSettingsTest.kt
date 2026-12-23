package io.github.sanieldous.napreceiver

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.settings.CameraSettings
import io.github.sanieldous.napreceiver.core.start.DeviceState
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.CameraStore
import io.github.sanieldous.napreceiver.data.PermissionMemory
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.device.DeviceChecks
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * O8, N5a, issue #261 (7): when Android no longer asks for a permission, "Allow" opens the app's
 * page in Android's settings, also when the answer comes late (a slow phone), by the second sign:
 * Android would show no reason for the permission, before nor after the request.
 *
 * Android answers without a prompt for a permission it does not know. Up to Android 16 the
 * permission for the local network is such one, so it stands in for a permission after two
 * refusals: denied at once, no reason before or after, no prompt on the screen. Revoking a real
 * permission instead would end the process of the test (Android kills an app whose permission
 * it takes away). The stopwatch is switched off, so that only the rationale decides.
 *
 * The page itself is not opened: the test catches the start, so that nothing of Settings stays
 * on the screen for the next test.
 */
@RunWith(AndroidJUnit4::class)
class PermissionSettingsTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private var scenario: ActivityScenario<MainActivity>? = null

    @get:Rule
    val compose = createEmptyComposeRule()

    /** The pages of Android's settings the app asked for, caught before they open. */
    private val settingsOpened = mutableListOf<Intent>()
    private val catchSettings = object : Instrumentation.ActivityMonitor() {
        override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
            if (intent.action != Settings.ACTION_APPLICATION_DETAILS_SETTINGS) return null
            synchronized(settingsOpened) { settingsOpened += Intent(intent) }
            return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
        }
    }

    /**
     * Whether [catchSettings] was added. @After runs after a skip in @Before as well, and removing a
     * monitor that was never added fails while the instrumentation has none (big run 51327240940,
     * API 37.2: the skip of every test of this class turned into a failure in tearDown).
     */
    private var monitoring = false

    @Before
    fun setUp() {
        assumeTrue(
            "Android answers for an unknown permission without a prompt; from Android 17 it knows " +
                "the one of the local network, and the other tests have granted it",
            !knownToAndroid(PERMISSION_LOCAL_NETWORK) &&
                context.checkSelfPermission(PERMISSION_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED,
        )
        clear()
        SetupMarker(context).finished = true
        DeviceChecks.fixedForTests = READY.copy(localNetworkAllowed = false)
        MonitorMode.notice = ""
        MainActivity.ForTests.noPromptMs = 0
        instrumentation.addMonitor(catchSettings)
        monitoring = true
    }

    @After
    fun tearDown() {
        try {
            scenario?.close()
        } finally {
            if (monitoring) instrumentation.removeMonitor(catchSettings)
            MainActivity.ForTests.noPromptMs = null
            DeviceChecks.fixedForTests = null
            clear()
        }
    }

    /** Asked before, refused without a prompt: however late the answer, the settings open. */
    @Test
    fun withoutAPromptTheRationaleOpensTheSettings() {
        PermissionMemory(context).noteAsked(PERMISSION_LOCAL_NETWORK)
        openStartCheck()

        allow()
        waitUntil("the settings are opened") { opened().isNotEmpty() }
        val page = opened().single()
        assertEquals(Uri.fromParts("package", context.packageName, null), page.data)
        assertTrue(DiagnosticLog.text(), "permission ACCESS_LOCAL_NETWORK refused, Android no longer asks: true" in DiagnosticLog.text())
        assertEquals(WatchdogState.OFF, MonitorMode.state)
    }

    /**
     * The very first request is answered in a prompt, so its refusal opens nothing; Android gives
     * no reason before the first request either. The next request, without a prompt, opens them.
     */
    @Test
    fun theFirstRequestOpensNothingTheNextOneTheSettings() {
        openStartCheck()

        allow()
        waitUntil("Android has answered") { "Android no longer asks: false" in DiagnosticLog.text() }
        // The settings would be opened right with the answer; a moment more shows that they are not.
        settle(1_500)
        assertTrue("nothing opened after the first request", opened().isEmpty())

        allow()
        waitUntil("the settings are opened") { opened().isNotEmpty() }
        assertEquals(1, opened().size)
    }

    private fun openStartCheck() {
        storeCamera()
        DiagnosticLog.clear()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        waitForTag("home_start")
        compose.onNodeWithTag("home_start").performClick()
        waitForTag(FIX)
    }

    /** "Allow" of the local network in the checks before a start: the way of the setup as well. */
    private fun allow() {
        waitForTag(FIX)
        compose.onNodeWithTag(FIX).performScrollTo().performClick()
    }

    private fun opened(): List<Intent> = synchronized(settingsOpened) { settingsOpened.toList() }

    private fun knownToAndroid(permission: String): Boolean =
        runCatching { context.packageManager.getPermissionInfo(permission, 0) }.isSuccess

    private fun storeCamera() {
        val store = CameraStore(context)
        val camera = Camera(
            id = store.newId(),
            settings = CameraSettings(name = "Test camera", mainUrl = "rtsp://10.0.2.2:8554/cam"),
            credentials = Credentials("tester", "secret"),
        )
        store.save(camera)
        store.selectedId = camera.id
    }

    private fun clear() {
        context.getSharedPreferences("cameras", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("permissions_asked", Context.MODE_PRIVATE).edit().clear().commit()
        synchronized(settingsOpened) { settingsOpened.clear() }
    }

    private fun waitForTag(tag: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun settle(ms: Long) {
        runCatching { compose.waitUntil(ms) { false } }
    }

    /** T6: against the clock of the device, with a generous limit for slow runners. */
    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            settle(100)
        }
        throw AssertionError("Timed out after $TIMEOUT_MS ms waiting until $what. Log:\n${DiagnosticLog.text()}")
    }

    private companion object {
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        const val FIX = "start_check_fix_LOCAL_NETWORK_DENIED"
        const val TIMEOUT_MS = 15_000L
        val READY = DeviceState(
            mediaVolumePercent = 80,
            alarmVolumePercent = 70,
            bluetoothOutput = false,
            batteryOptimized = false,
            batteryPercent = 90,
            charging = true,
            localNetworkAllowed = true,
            notificationsAllowed = true,
        )
    }
}
