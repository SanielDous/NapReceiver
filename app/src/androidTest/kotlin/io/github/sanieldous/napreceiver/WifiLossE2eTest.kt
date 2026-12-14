package io.github.sanieldous.napreceiver

import android.Manifest
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * N4a against the real networks of the emulator: it has Wi-Fi and mobile data, and the test camera
 * on the machine it runs on is reached through both. With the Wi-Fi off, the app must not reach it
 * through mobile data.
 */
@RunWith(AndroidJUnit4::class)
class WifiLossE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private lateinit var scenario: ActivityScenario<MainActivity>

    @Before
    fun setUp() {
        // A run of this test that was killed with the Wi-Fi off leaves it off.
        switchWifiOn()
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        }
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().commit()
        SetupMarker(context).finished = true
        scenario = ActivityScenario.launch(MainActivity::class.java)
        MonitorMode.notice = ""
    }

    @After
    fun tearDown() {
        try {
            Cleanup.stopMonitoring(context)
        } finally {
            scenario.close()
            context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().commit()
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    /**
     * The device test that found the leak, in the emulator: Wi-Fi off during monitoring, mobile
     * data on. The outage is seen no later than the missing data would show it, every attempt
     * fails at once as "no Wi-Fi" and none connects over mobile data, though the
     * camera could be reached that way. With the Wi-Fi back, monitoring comes back.
     */
    @Test
    fun withTheWifiOffTheCameraIsNotReachedOverMobileData() {
        wifiOffReachesNothing(
            cause = context.getString(R.string.cause_network_lost),
            way = "way to the camera: none, no Wi-Fi or cable",
        )
    }

    /**
     * Issue #131: the same with the way through a VPN app over mobile data allowed. The emulator
     * has no VPN, so there is still no way: nothing goes over plain mobile data, and the cause
     * names the rule with the VPN in it.
     */
    @Test
    fun withTheVpnAllowedButNoVpnTheCameraIsNotReachedOverMobileData() {
        SettingsStore(context).save(AppSettings(vpnOverMobileData = true))
        wifiOffReachesNothing(
            cause = context.getString(R.string.cause_no_wifi_or_vpn),
            way = "way to the camera: none, no Wi-Fi, cable or usable VPN",
        )
    }

    private fun wifiOffReachesNothing(cause: String, way: String) {
        assumeTrue("the emulator has mobile data beside the Wi-Fi", hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR))
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, cameraUrl, ""))
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        var failure: Throwable? = null
        try {
            DiagnosticLog.clear()
            val cutAt = SystemClock.elapsedRealtime()
            shell("cmd wifi set-wifi-enabled disabled")
            waitUntil("the outage is seen", DETECTION_MS + TICKS_MS) { MonitorMode.state == WatchdogState.INTERRUPTED }
            // Watched, not slept: a connection over mobile data would show up as connected.
            while (SystemClock.elapsedRealtime() - cutAt < WATCH_MS) {
                assertNotEquals("never back without the Wi-Fi: ${DiagnosticLog.text()}", WatchdogState.CONNECTED, MonitorMode.state)
                SystemClock.sleep(100)
            }
            val log = DiagnosticLog.text()
            assertEquals(log, cause, MonitorMode.causeText)
            assertTrue("the attempts found no way: $log", way in log)
            assertFalse("no connect went out anywhere: $log", "failed to connect to" in log)
        } catch (e: Throwable) {
            failure = e
            throw e
        } finally {
            // A failure here does not hide the one of the test.
            try {
                switchWifiOn()
            } catch (e: Throwable) {
                val first = failure ?: throw e
                first.addSuppressed(e)
            }
        }
        waitUntil("monitoring is back over the Wi-Fi", RECONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
    }

    @Suppress("DEPRECATION") // allNetworks: every network, not only the default one.
    private fun hasTransport(transport: Int): Boolean = connectivity.allNetworks.any { network ->
        connectivity.getNetworkCapabilities(network)?.let {
            it.hasTransport(transport) && it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        } == true
    }

    private fun switchWifiOn() {
        shell("cmd wifi set-wifi-enabled enabled")
        waitUntil("the Wi-Fi is on", WIFI_BACK_MS) { hasTransport(NetworkCapabilities.TRANSPORT_WIFI) }
    }

    private fun shell(command: String) {
        // Read to the end: the command has run once its output is closed.
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes() }
    }

    /** T6: waits against the clock of the device, with a generous limit for slow runners. */
    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(100)
        }
        throw AssertionError(
            "Timed out after $timeoutMs ms waiting until $what. " +
                "State ${MonitorMode.state}, watchdog \"${MonitorMode.watchdogText}\", log ${DiagnosticLog.text()}",
        )
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val DETECTION_MS = 5_000L
        const val TICKS_MS = 3_000L

        /** Several attempts, all within the grace period. */
        const val WATCH_MS = 15_000L
        const val WIFI_BACK_MS = 60_000L
        const val RECONNECT_MS = 60_000L
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
