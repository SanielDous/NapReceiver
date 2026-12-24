package io.github.sanieldous.napreceiver

import android.Manifest
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.camera.ConnectionTestResult
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.playback.ConnectionTester
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #353, N4a: the home Wi-Fi counts with or without internet, also while mobile data is
 * there and is what Android uses for the internet. Android then makes mobile data its default
 * network, and a Wi-Fi that no app *asks* for (a request, not only a listen) goes into the
 * background: Android lets only system apps use it, and a socket bound to it fails with
 * ENETUNREACH (big run 51600394062, API 33 and 35, where the emulator's Wi-Fi never validated:
 * "way to the camera: bound to the Wi-Fi or cable", then "connect failed: ENETUNREACH").
 *
 * The test makes the case on purpose: it points Android's internet check at an address that never
 * answers (the test URLs Android's network stack reads from the device configuration for ten
 * minutes at most, `test_captive_portal_http(s)_url`) and asks Android to check the Wi-Fi again.
 * The Wi-Fi loses VALIDATED, mobile data becomes the default, and the Wi-Fi goes into the
 * background. Everything goes back in [tearDown], also after a failure.
 *
 * Measured on the image of the pull requests (API 36, google_apis); the big run's API levels
 * still have to show it.
 */
@RunWith(AndroidJUnit4::class)
class WifiWithoutInternetE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private var scenario: ActivityScenario<MainActivity>? = null
    private var broken = false

    @Before
    fun setUp() {
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        }
        Cleanup.clearStores(context)
        SettingsStore(context).save(SHORT)
        SetupMarker(context).finished = true
        MonitorMode.notice = ""
        DiagnosticLog.clear()
    }

    @After
    fun tearDown() {
        try {
            Cleanup.stopMonitoring(context)
        } finally {
            try {
                if (broken) internetBack()
            } finally {
                scenario?.close()
                Cleanup.clearStores(context)
                MonitorMode.notice = ""
            }
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    /** Monitoring starts while the Wi-Fi without internet is in the background, and plays. */
    @Test
    fun monitoringStartsOverAWifiWithoutInternetBesideMobileData() {
        wifiInTheBackground()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, cameraUrl, ""))
        waitFor("monitoring is connected over the Wi-Fi without internet", CONNECT_MS) {
            MonitorMode.state == WatchdogState.CONNECTED
        }
        // A request for the Wi-Fi leaves the phone's default network where it was.
        assertTrue("mobile data stays the phone's default network\n${networks()}", defaultIsMobileData())
    }

    /** F3: the connection test, which has no monitoring to hold the Wi-Fi, reaches the camera too. */
    @Test
    fun theConnectionTestReachesTheCameraOverAWifiWithoutInternet() {
        wifiInTheBackground()
        val result = runBlocking { withContext(Dispatchers.Main) { ConnectionTester(context).test(cameraUrl) } }
        assertTrue("the connection test: $result\n${networks()}\n${log()}", result is ConnectionTestResult.Reachable)
    }

    /**
     * The router loses its internet while monitoring runs. The camera stays in the Wi-Fi, so the
     * sound plays on: no outage, no alarm, also after Android's grace for a network nobody needs
     * (its linger) has run out.
     */
    @Test
    fun theWifiLosingItsInternetDuringMonitoringDoesNotCutTheCamera() {
        waitFor("the Wi-Fi is validated before the test", NETWORK_MS) { wifiValidated() }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, cameraUrl, ""))
        waitFor("monitoring is connected", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        loseInternet()
        val end = SystemClock.elapsedRealtime() + LINGER_OBSERVE_MS
        val seen = mutableSetOf<WatchdogState>()
        while (SystemClock.elapsedRealtime() < end) {
            seen += MonitorMode.state
            assertTrue("no alarm while the camera stays in the Wi-Fi\n${networks()}\n${log()}", !MonitorMode.alarmSounding)
            SystemClock.sleep(POLL_MS)
        }
        assertTrue("monitoring stayed connected, states seen: $seen\n${networks()}\n${log()}", seen == setOf(WatchdogState.CONNECTED))
    }

    /** The Wi-Fi without internet beside mobile data, in the background: no app asks for it. */
    private fun wifiInTheBackground() {
        loseInternet()
        waitFor("the Wi-Fi goes into the background", NETWORK_MS) {
            val wifi = wifi() ?: return@waitFor false
            connectivity.getNetworkCapabilities(wifi)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_FOREGROUND) == false
        }
        Log.i(TAG, "set up: ${networks()}")
    }

    /** Android's internet check fails from now on; it checks the Wi-Fi again at once. */
    private fun loseInternet() {
        val wifi = checkNotNull(wifi()) { "the emulator has a Wi-Fi\n${networks()}" }
        checkNotNull(mobileData()) { "the emulator has mobile data\n${networks()}" }
        broken = true
        val until = System.currentTimeMillis() + TEST_URL_VALID_MS
        Phone.shell("device_config put $NAMESPACE $KEY_HTTP_URL $DEAD_URL")
        Phone.shell("device_config put $NAMESPACE $KEY_HTTPS_URL $DEAD_HTTPS_URL")
        Phone.shell("device_config put $NAMESPACE $KEY_EXPIRATION $until")
        check(Phone.shell("device_config get $NAMESPACE $KEY_HTTPS_URL").trim() == DEAD_HTTPS_URL) {
            "the shell may not set the test URLs of Android's internet check"
        }
        connectivity.reportNetworkConnectivity(wifi, false)
        waitFor("mobile data is the default and the Wi-Fi is not validated", NETWORK_MS) {
            defaultIsMobileData() && wifi() != null && !wifiValidated()
        }
    }

    /** The test URLs gone and the Wi-Fi validated and the default again, as far as this emulator validates at all. */
    private fun internetBack() {
        Phone.shell("device_config delete $NAMESPACE $KEY_HTTP_URL")
        Phone.shell("device_config delete $NAMESPACE $KEY_HTTPS_URL")
        Phone.shell("device_config delete $NAMESPACE $KEY_EXPIRATION")
        broken = false
        wifi()?.let { connectivity.reportNetworkConnectivity(it, true) }
        if (waitQuietly(NETWORK_MS) { wifiValidated() && !defaultIsMobileData() }) return
        // Android checks a failed network again only after a while; a new connection checks at once.
        Phone.shell("cmd wifi set-wifi-enabled disabled")
        waitQuietly(NETWORK_MS) { wifi() == null }
        Phone.shell("cmd wifi set-wifi-enabled enabled")
        if (!waitQuietly(NETWORK_MS) { wifiValidated() }) Log.w(TAG, "the Wi-Fi did not validate again: ${networks()}")
    }

    @Suppress("DEPRECATION") // allNetworks: every network, also one in the background.
    private fun withTransport(transport: Int): Network? = connectivity.allNetworks.firstOrNull { network ->
        connectivity.getNetworkCapabilities(network)?.hasTransport(transport) == true
    }

    private fun wifi(): Network? = withTransport(NetworkCapabilities.TRANSPORT_WIFI)

    private fun mobileData(): Network? = withTransport(NetworkCapabilities.TRANSPORT_CELLULAR)

    private fun wifiValidated(): Boolean = wifi()?.let { connectivity.getNetworkCapabilities(it) }
        ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true

    private fun defaultIsMobileData(): Boolean = connectivity.activeNetwork?.let { connectivity.getNetworkCapabilities(it) }
        ?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true

    @Suppress("DEPRECATION")
    private fun networks(): String = "default ${connectivity.activeNetwork}; " +
        connectivity.allNetworks.joinToString("; ") { "$it: ${connectivity.getNetworkCapabilities(it)}" }

    private fun log(): String = DiagnosticLog.text().lines().takeLast(LOG_LINES).joinToString("\n")

    private fun waitFor(what: String, timeoutMs: Long, condition: () -> Boolean) {
        if (!waitQuietly(timeoutMs, condition)) {
            throw AssertionError("timed out after $timeoutMs ms waiting until $what\n${networks()}\n${log()}")
        }
    }

    private fun waitQuietly(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return true
            SystemClock.sleep(POLL_MS)
        }
        return false
    }

    private companion object {
        const val TAG = "WifiWithoutInternet"
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

        /** The test URLs of Android's network stack (NetworkMonitor), valid for at most ten minutes. */
        const val NAMESPACE = "connectivity"
        const val KEY_HTTP_URL = "test_captive_portal_http_url"
        const val KEY_HTTPS_URL = "test_captive_portal_https_url"
        const val KEY_EXPIRATION = "test_url_expiration_time"
        const val TEST_URL_VALID_MS = 9 * 60_000L

        /** A documentation address (RFC 5737) that never answers. */
        const val DEAD_URL = "http://192.0.2.1/generate_204"
        const val DEAD_HTTPS_URL = "https://192.0.2.1/generate_204"

        /** T3: the shortest detection time and grace period the settings allow. */
        val SHORT = AppSettings(detectionTimeSeconds = 3, gracePeriodSeconds = 10, maxReconnectDelaySeconds = 5)
        const val CONNECT_MS = 30_000L
        const val NETWORK_MS = 60_000L

        /** Longer than Android's linger of 30 s, after which a network nobody asks for goes into the background. */
        const val LINGER_OBSERVE_MS = 45_000L
        const val POLL_MS = 100L
        const val LOG_LINES = 30
    }
}
