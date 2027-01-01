package io.github.sanieldous.napreceiver

import android.Manifest
import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkAddress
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
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #426, N4a (3), F17, F21: the camera in the phone's own hotspot, where Android has a
 * network for it. The emulator opens a real hotspot over its one Wi-Fi interface, so its Wi-Fi is
 * gone meanwhile and mobile data is the default network. That needs root (`su`, on the images of
 * the pipeline) and Android 17: the image of API 36 starts the access point but gives it no address
 * (trial run 53128737920).
 *
 * No other device can join that hotspot. The camera is therefore an address of the hotspot's own
 * range that the phone itself holds on its loopback interface, where a relay leads to the test
 * camera. So the test shows which way the app chooses, that Android lets it bind and connect there,
 * and what the app does when the hotspot goes and comes. It does not show packets going over the
 * air to a device in the hotspot, or a phone in a Wi-Fi and a hotspot at
 * once: device tests (13.5). A VPN that refuses the binding is tested nowhere but in unit tests.
 */
@RunWith(AndroidJUnit4::class)
class HotspotE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private var scenario: ActivityScenario<MainActivity>? = null
    private var relay: TcpRelay? = null
    private var camera: String? = null
    private var opened = false

    @Before
    fun setUp() {
        assumeTrue("Android has a network for the hotspot from Android 17 on, on the images of the pipeline", Build.VERSION.SDK_INT >= ANDROID_17)
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        Cleanup.clearStores(context)
        SettingsStore(context).save(SLOW_DETECTION)
        SetupMarker(context).finished = true
        MonitorMode.notice = ""
        DiagnosticLog.clear()
    }

    @After
    fun tearDown() {
        if (!opened) return
        try {
            Cleanup.stopMonitoring(context)
        } finally {
            try {
                relay?.close()
                camera?.let { Phone.shell("su 0 ip addr del $it/32 dev lo") }
                closeHotspot()
                Phone.shell("su 0 svc wifi enable")
                // What comes after must not run over mobile data.
                waitFor("the Wi-Fi is back and the default network", NETWORK_MS) { wifi().let { it != null && it == connectivity.activeNetwork } }
                waitFor("the test camera answers over the Wi-Fi", NETWORK_MS) { cameraAnswers() }
            } finally {
                Cleanup.closeScreens(scenario)
                Cleanup.clearStores(context)
                MonitorMode.notice = ""
            }
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    /**
     * F21, F17: monitoring connects over the hotspot at its first attempt. The hotspot going is a
     * network loss at once, not after the detection time (15 s here), and the alarm comes after the
     * grace period. The hotspot coming back starts an attempt at once.
     */
    @Test
    fun monitoringRunsOverTheHotspotAndTellsItsLossAtOnce() {
        val url = cameraInTheHotspot()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, url, ""))
        waitFor("monitoring is connected over the hotspot", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        val start = DiagnosticLog.text()
        assertTrue("the way is the hotspot, bound to its network\n$start", WAY in start)
        assertFalse("connected at the first attempt\n$start", "reconnect attempt" in start || "NoHomeNetworkException" in start)

        // Before the hotspot is closed: the outage cannot have begun earlier.
        val closedAt = SystemClock.elapsedRealtime()
        closeHotspot()
        waitFor("the loss of the hotspot is told as a network loss", AT_ONCE_MS) { lines(NETWORK_LOST) == 1 }
        waitFor("monitoring is interrupted", AT_ONCE_MS) { MonitorMode.state == WatchdogState.INTERRUPTED }
        waitFor("the cause is the lost network", AT_ONCE_MS) { MonitorMode.causeText == context.getString(R.string.cause_network_lost) }
        waitFor("the alarm after the grace period", GRACE_MS + AT_ONCE_MS) { MonitorMode.alarmSounding }
        val alarmAfter = SystemClock.elapsedRealtime() - closedAt
        Log.i(TAG, "alarm $alarmAfter ms after the hotspot was closed")
        assertTrue("the alarm waits for the grace period, it came after $alarmAfter ms\n${log()}", alarmAfter >= GRACE_MS)
        assertEquals("the loss is told once\n${log()}", 1, lines(NETWORK_LOST))

        assertEquals("no attempt for a network that came, before the hotspot is back\n${log()}", 0, lines(AVAILABLE))
        openHotspot()
        waitFor("an attempt at once when the hotspot is back", AT_ONCE_MS) { lines(AVAILABLE) >= 1 }
    }

    /**
     * F16, F21, F22: Android can name an address for the hotspot that its interface does not have
     * (big run 53160800007). Then no socket can be bound and there is no way to the camera. During
     * a running monitoring the alarm has to come, and once the address is there, the app connects
     * by itself: it goes on trying and reads the address afresh for each attempt.
     */
    @Test
    fun anAddressMissingFromTheHotspotRaisesTheAlarmAndItsReturnReconnects() {
        val url = cameraInTheHotspot()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, url, ""))
        waitFor("monitoring is connected over the hotspot", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }

        val link = checkNotNull(hotspotLink())
        val address = checkNotNull(link.address.hostAddress)
        val device = checkNotNull(hotspotDevice())
        Phone.shell("su 0 ip addr del $address/${link.prefixLength} dev $device")
        waitFor("the address is off the interface", AT_ONCE_MS) { address !in addressesOn(device) }
        waitFor("monitoring is interrupted", CONNECT_MS) { MonitorMode.state == WatchdogState.INTERRUPTED }
        waitFor("an attempt could not be bound to the address", CONNECT_MS) { "BindException" in DiagnosticLog.text() }
        waitFor("the alarm", GRACE_MS + AT_ONCE_MS) { MonitorMode.alarmSounding }
        assertEquals("Android still names the address\n${networks()}", address, hotspotAddress())
        assertEquals("the hotspot's network stayed\n${log()}", 0, lines(NETWORK_LOST))

        Phone.shell("su 0 ip addr add $address/${link.prefixLength} dev $device")
        val backAt = SystemClock.elapsedRealtime()
        waitFor("monitoring is connected again by itself", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        Log.i(TAG, "connected ${SystemClock.elapsedRealtime() - backAt} ms after the address was back")
    }

    /** F3: the connection test reaches the camera in the hotspot the first time. */
    @Test
    fun theConnectionTestReachesACameraInTheHotspot() {
        val url = cameraInTheHotspot()
        val result = runBlocking { withContext(Dispatchers.Main) { ConnectionTester(context).test(url) } }
        assertTrue("the connection test: $result\n${networks()}\n${log()}", result is ConnectionTestResult.Reachable)
        assertTrue("the way is the hotspot, bound to its network\n${log()}", WAY in DiagnosticLog.text())
    }

    /** Opens the hotspot and puts the test camera at an address in it. Returns the camera's URL there. */
    private fun cameraInTheHotspot(): String {
        opened = true
        switchWifiOff()
        openHotspot()
        val own = checkNotNull(hotspotAddress())
        val last = own.substringAfterLast('.').toInt()
        val address = own.substringBeforeLast('.') + "." + if (last == CAMERA_LAST) CAMERA_LAST + 1 else CAMERA_LAST
        camera = address
        Phone.shell("su 0 ip addr add $address/32 dev lo")
        val port = TcpRelay(UPSTREAM_HOST, UPSTREAM_PORT, listenAddress = address).also { relay = it }.port
        Log.i(TAG, "set up: ${networks()}")
        return "rtsp://tester:secret@$address:$port/cam"
    }

    /**
     * Before the hotspot opens, and until Android has finished with the Wi-Fi's interface: the
     * hotspot takes the same one. With the Wi-Fi still on, Android's clean-up after it ran beside
     * the start of the hotspot and could take the hotspot's address off the interface again, for
     * good (big run 53160800007). The network goes before that clean-up, so its end is an interface
     * that stays without an address. Off, the Wi-Fi also does not come back by itself seconds after
     * the hotspot went, and with it the camera (trial run 53130760312).
     */
    private fun switchWifiOff() {
        val device = wifi()?.let { connectivity.getLinkProperties(it) }?.interfaceName
        // The same hardware address at every return of the Wi-Fi: this open network gets a new one each
        // time, and the emulator's router has 16 addresses to give, one for each it has ever seen.
        // After 16 returns the Wi-Fi came back without an address (big run 53164446202).
        Log.i(TAG, "one hardware address for the Wi-Fi: " + Phone.shell("su 0 cmd wifi add-network $WIFI_NAME open -r persistent"))
        Phone.shell("su 0 svc wifi disable")
        waitFor("the emulator's Wi-Fi made room for the hotspot", NETWORK_MS) { wifi() == null }
        if (device == null) return
        var bareSince = SystemClock.elapsedRealtime()
        waitFor("Android is done with the Wi-Fi's interface", NETWORK_MS) {
            val now = SystemClock.elapsedRealtime()
            if (addressesOn(device).isNotEmpty()) bareSince = now
            now - bareSince >= BARE_MS
        }
    }

    private fun openHotspot() {
        Phone.shell("su 0 cmd wifi start-softap $NAME wpa2 $NAME -b 2")
        waitFor("the hotspot is open and Android has a network for it", NETWORK_MS) { hotspotAddress() != null }
        waitFor("the hotspot's interface has the address Android names", NETWORK_MS) { hotspotAddress() in addressesOn(hotspotDevice()) }
    }

    private fun closeHotspot() {
        Phone.shell("su 0 cmd wifi stop-softap")
        waitFor("the hotspot is gone", NETWORK_MS) { hotspot() == null }
    }

    private fun cameraAnswers(): Boolean = runCatching {
        Socket().use { socket ->
            checkNotNull(wifi()).bindSocket(socket)
            socket.connect(InetSocketAddress(UPSTREAM_HOST, UPSTREAM_PORT), ANSWER_MS)
            socket.soTimeout = ANSWER_MS
            socket.getOutputStream().write("OPTIONS rtsp://$UPSTREAM_HOST:$UPSTREAM_PORT/cam RTSP/1.0\r\nCSeq: 1\r\n\r\n".toByteArray())
            socket.getInputStream().bufferedReader().readLine().startsWith("RTSP/1.0")
        }
    }.getOrDefault(false)

    private fun hotspotAddress(): String? = hotspotLink()?.address?.hostAddress

    /** The hotspot's IPv4 address as Android names it, whether or not its interface has it. */
    private fun hotspotLink(): LinkAddress? = hotspot()?.let { connectivity.getLinkProperties(it) }?.linkAddresses.orEmpty()
        .firstOrNull { it.address is Inet4Address }

    private fun hotspotDevice(): String? = hotspot()?.let { connectivity.getLinkProperties(it) }?.interfaceName

    /** The IPv4 addresses the interface [device] really has. */
    private fun addressesOn(device: String?): List<String> = device?.let { NetworkInterface.getByName(it) }?.interfaceAddresses.orEmpty()
        .mapNotNull { (it.address as? Inet4Address)?.hostAddress }

    private fun hotspot(): Network? = wifiNetwork(local = true)

    private fun wifi(): Network? = wifiNetwork(local = false)

    @Suppress("DEPRECATION") // allNetworks: every network, also one in the background.
    private fun wifiNetwork(local: Boolean): Network? = connectivity.allNetworks.firstOrNull { network ->
        val capabilities = connectivity.getNetworkCapabilities(network)
        capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_LOCAL_NETWORK) == local
    }

    @Suppress("DEPRECATION")
    private fun networks(): String = "default ${connectivity.activeNetwork}; " +
        connectivity.allNetworks.joinToString("; ") { "$it: ${connectivity.getNetworkCapabilities(it)}" }

    /** How many lines of the log end with [text]. */
    private fun lines(text: String): Int = DiagnosticLog.text().lines().count { it.endsWith(text) }

    private fun log(): String = DiagnosticLog.text().lines().takeLast(LOG_LINES).joinToString("\n")

    private fun waitFor(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (!condition()) {
            if (SystemClock.elapsedRealtime() > deadline) {
                throw AssertionError("timed out after $timeoutMs ms waiting until: $what\n${networks()}\n${log()}")
            }
            SystemClock.sleep(POLL_MS)
        }
    }

    private companion object {
        const val TAG = "HotspotE2e"
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        const val UPSTREAM_HOST = "10.0.2.2"
        const val UPSTREAM_PORT = 8554
        const val CAMERA_LAST = 213

        /** The network the emulator offers. */
        const val WIFI_NAME = "AndroidWifi"

        /** Name and password of the hotspot. */
        const val NAME = "naptest123"

        const val WAY = "way to the camera: from the phone's own hotspot, bound to its network"
        const val NETWORK_LOST = " network lost"
        const val AVAILABLE = "network available, reconnecting at once"

        /** The longest detection time, so that what comes at once is told from what the missing data show. */
        val SLOW_DETECTION = AppSettings(detectionTimeSeconds = 15, gracePeriodSeconds = 10, maxReconnectDelaySeconds = 5)
        const val GRACE_MS = 10_000L
        const val ANSWER_MS = 3_000
        const val AT_ONCE_MS = 3_000L
        const val CONNECT_MS = 30_000L
        const val NETWORK_MS = 60_000L
        const val POLL_MS = 50L

        /** How long the interface stays without an address before Android counts as done with it. */
        const val BARE_MS = 1_000L
        const val LOG_LINES = 40
    }
}
