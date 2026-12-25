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
 * network; the camera must still be reached over the Wi-Fi.
 *
 * The test makes the case on purpose: it points Android's internet check at a port of the phone
 * itself where nothing listens (the test URLs Android's network stack reads from the device
 * configuration for ten minutes at most, `test_captive_portal_http(s)_url`; it takes them only on
 * localhost, NetworkMonitor.isValidTestUrl, and an address of the documentation was skipped in CI
 * 51634001152) and connects the Wi-Fi anew, since Android reads those URLs when it starts to check
 * a network (a check asked for again with `reportNetworkConnectivity` still used the real ones,
 * CI 51629151922). The Wi-Fi comes back
 * without VALIDATED and mobile data stays the default. The test waits past Android's linger for a
 * network that is not the default, so that the app meets the Wi-Fi as it would after a while.
 * Everything goes back in [tearDown], also after a failure.
 *
 * Green on API 33, 35, 36 and 37.2 (trial 51654545783). It runs in block 4 of the big run only:
 * about 130 s and two Wi-Fi toggles are too much for every pull request (PR #355, closed).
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

    /** Monitoring starts over the Wi-Fi without internet, and stays connected. */
    @Test
    fun monitoringStartsOverAWifiWithoutInternetBesideMobileData() {
        wifiWithoutInternet()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, cameraUrl, ""))
        waitFor("monitoring is connected over the Wi-Fi without internet", CONNECT_MS) {
            MonitorMode.state == WatchdogState.CONNECTED
        }
        val end = SystemClock.elapsedRealtime() + STAY_MS
        val seen = mutableSetOf<WatchdogState>()
        while (SystemClock.elapsedRealtime() < end) {
            seen += MonitorMode.state
            SystemClock.sleep(POLL_MS)
        }
        assertTrue("monitoring stayed connected, states seen: $seen\n${networks()}\n${log()}", seen == setOf(WatchdogState.CONNECTED))
        assertTrue("mobile data stays the phone's default network\n${networks()}", defaultIsMobileData())
    }

    /** F3: the connection test reaches the camera over the Wi-Fi without internet too. */
    @Test
    fun theConnectionTestReachesTheCameraOverAWifiWithoutInternet() {
        wifiWithoutInternet()
        val result = runBlocking { withContext(Dispatchers.Main) { ConnectionTester(context).test(cameraUrl) } }
        assertTrue("the connection test: $result\n${networks()}\n${log()}", result is ConnectionTestResult.Reachable)
    }

    /**
     * The Wi-Fi without internet beside mobile data, past Android's linger. Whether Android keeps
     * it in the foreground for apps is logged, not demanded: the app must reach the camera either way.
     */
    private fun wifiWithoutInternet() {
        checkNotNull(wifi()) { "the emulator has a Wi-Fi\n${networks()}" }
        checkNotNull(mobileData()) { "the emulator has mobile data\n${networks()}" }
        broken = true
        // The shell gets the words of the command without a shell around them: no space in the format.
        since = Phone.shell("date +%m-%d_%H:%M:%S.000").trim().replace('_', ' ')
        val until = System.currentTimeMillis() + TEST_URL_VALID_MS
        Phone.shell("device_config put $NAMESPACE $KEY_HTTP_URL $DEAD_URL")
        Phone.shell("device_config put $NAMESPACE $KEY_HTTPS_URL $DEAD_HTTPS_URL")
        Phone.shell("device_config put $NAMESPACE $KEY_EXPIRATION $until")
        check(Phone.shell("device_config get $NAMESPACE $KEY_HTTPS_URL").trim() == DEAD_HTTPS_URL) {
            "the shell may not set the test URLs of Android's internet check"
        }
        Phone.shell("cmd wifi set-wifi-enabled disabled")
        waitFor("the Wi-Fi is off", NETWORK_MS) { wifi() == null }
        Phone.shell("cmd wifi set-wifi-enabled enabled")
        waitFor("mobile data is the default and the Wi-Fi is back without validation", NETWORK_MS) {
            defaultIsMobileData() && wifi() != null && !wifiValidated() && validationFailed()
        }
        SystemClock.sleep(LINGER_MS)
        check(!wifiValidated() && defaultIsMobileData()) { "the Wi-Fi validated after all\n${networks()}" }
        Log.i(TAG, "set up: ${networks()}")
    }

    /** Whether Android's check of the Wi-Fi has failed at least once since the Wi-Fi came back. */
    private fun validationFailed(): Boolean =
        Phone.shell("logcat -d -s ConnectivityService").lines().any { "WIFI] validation failed" in it && it > since }

    /** The logcat time stamp of the moment the test set the URLs, for [validationFailed]. */
    private var since = ""

    /** The test URLs gone and the Wi-Fi validated and the default again, as far as this emulator validates at all. */
    private fun internetBack() {
        Phone.shell("device_config delete $NAMESPACE $KEY_HTTP_URL")
        Phone.shell("device_config delete $NAMESPACE $KEY_HTTPS_URL")
        Phone.shell("device_config delete $NAMESPACE $KEY_EXPIRATION")
        broken = false
        // Android reads the URLs when it starts to check a network: connect the Wi-Fi anew.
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

        /** Android takes test URLs only on localhost; nothing listens on the discard port there. */
        const val DEAD_URL = "http://localhost:9/generate_204"
        const val DEAD_HTTPS_URL = "https://localhost:9/generate_204"

        /** T3: the shortest detection time and grace period the settings allow. */
        val SHORT = AppSettings(detectionTimeSeconds = 3, gracePeriodSeconds = 10, maxReconnectDelaySeconds = 5)
        const val CONNECT_MS = 30_000L
        const val NETWORK_MS = 60_000L

        /** Longer than Android's linger of 30 s for a network that is not the default. */
        const val LINGER_MS = 35_000L

        /** How long monitoring must stay connected. */
        const val STAY_MS = 30_000L
        const val POLL_MS = 100L
        const val LOG_LINES = 30
    }
}
