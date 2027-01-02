package io.github.sanieldous.napreceiver

import android.Manifest
import android.content.Context
import android.content.Intent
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
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.ConnectionTestResult
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.discovery.PickedAddress
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.settings.CameraSettings
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.CameraStore
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.discovery.CameraSearch
import io.github.sanieldous.napreceiver.discovery.FoundStream
import io.github.sanieldous.napreceiver.discovery.HomeNetwork
import io.github.sanieldous.napreceiver.discovery.OnvifClient
import io.github.sanieldous.napreceiver.discovery.SearchProblem
import io.github.sanieldous.napreceiver.discovery.StreamsResult
import io.github.sanieldous.napreceiver.discovery.TemplateProbe
import io.github.sanieldous.napreceiver.playback.ConnectionTester
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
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
 * once: device tests (13.5). Beside a VPN that refuses the binding, only the search and the
 * questions for the streams are tested here, and that a camera is not looked for (F38), not the
 * check and monitoring.
 */
@RunWith(AndroidJUnit4::class)
class HotspotE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private var scenario: ActivityScenario<MainActivity>? = null
    private var relay: TcpRelay? = null
    private var onvif: OnvifCamera? = null
    private var camera: String? = null
    private var opened = false
    private var vpn = false
    private var mobileDataOff = false
    private val cameras by lazy { CameraStore(context) }

    /** The interface of the Wi-Fi and its hardware address, before the hotspot took it. */
    private var wifiCard: Pair<String, String>? = null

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
                try {
                    if (vpn) stopVpn()
                } finally {
                    // Also with a VPN that did not go: what comes after needs the phone as it was.
                    takeTheCameraAway()
                    if (mobileDataOff) Phone.shell("su 0 svc data enable")
                    try {
                        closeHotspot()
                        giveTheWifiItsHardwareAddressBack()
                    } finally {
                        Phone.shell("su 0 svc wifi enable")
                    }
                }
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

    /**
     * F34 to F36, issue #430: with no Wi-Fi, the search finds the camera in the hotspot both ways:
     * by its RTSP port, and by the question to all devices. That question goes out as multicast, and
     * the camera listens for it on the hotspot's interface alone, so it must leave through that one.
     */
    @Test
    fun theSearchFindsACameraInTheHotspot() {
        cameraInTheHotspot(port = SEARCHED_PORT)
        val address = checkNotNull(camera)
        onvif = OnvifCamera(address, interfaceOfTheHotspot())
        val startedAt = SystemClock.elapsedRealtime()
        val states = runBlocking { withContext(Dispatchers.Main) { CameraSearch(context, HomeNetwork(context)).search().toList() } }
        val took = SystemClock.elapsedRealtime() - startedAt
        val end = states.last()
        // The addresses are those of the emulator's own hotspot, no household's.
        val seen = "after $took ms: $end\n${networks()}\n${log()}"
        assertEquals("the camera is found in the hotspot, and nothing else, $seen", listOf(address), end.cameras.map { it.host })
        val found = end.cameras.single()
        assertEquals("by its RTSP port, $seen", listOf(SEARCHED_PORT), found.rtspPorts)
        assertTrue("by the question to all devices, asked ${onvif?.questions} times, $seen", found.onvif)
        assertEquals("with its name, $seen", OnvifCamera.NAME, found.name)
        assertEquals("with its id, so that it can be found again (F38), $seen", OnvifCamera.ID, found.deviceId)
        assertEquals("the search ran, $seen", null, end.problem)
        assertTrue("the search ended after ten seconds, $seen", end.finished && took < SEARCH_MS + AT_ONCE_MS)
        assertTrue("the log says where it searched, $seen", "camera search in: the phone's own hotspot" in DiagnosticLog.text())
        assertFalse("the log names no address, $seen", address in DiagnosticLog.text())
    }

    /** F37, issue #430: "read the streams" asks a typed address in the hotspot, by ONVIF and by the usual paths. */
    @Test
    fun theStreamsOfACameraInTheHotspotAreRead() {
        cameraInTheHotspot(port = SEARCHED_PORT)
        val address = checkNotNull(camera)
        onvif = OnvifCamera(address, interfaceOfTheHotspot())
        val home = HomeNetwork(context)
        val result = runBlocking { OnvifClient(home).streams(address, emptyList(), "tester", "secret") }
        val streams = (result as? StreamsResult.Found)?.streams
        assertEquals(
            "the camera is asked in the hotspot: $result\n${networks()}\n${log()}",
            listOf(FoundStream(OnvifCamera.STREAM, 640, 360, "rtsp://$address:$SEARCHED_PORT/cam", videoEncoding = "H264", announcesAudio = true)),
            streams,
        )
        // The second half goes to the RTSP port. The test camera wants the password itself, so it is
        // not asked further (F37); that it was asked shows at the relay.
        val before = checkNotNull(relay).rtsp.size
        val byPath = runBlocking { TemplateProbe(home).streams(address, SEARCHED_PORT, "tester", "secret") }
        assertEquals("the usual paths: $byPath\n${log()}", StreamsResult.NoAnswer, byPath)
        waitFor("the camera was asked for a usual path", AT_ONCE_MS) { checkNotNull(relay).rtsp.size > before }
        // An address outside is still refused, and no mobile data is tried.
        val outside = runBlocking { OnvifClient(home).streams("192.0.2.10", emptyList(), "tester", "secret") }
        assertEquals("an address outside is not asked, and the hotspot is not denied", StreamsResult.OutsideHomeNetwork, outside)
    }

    /**
     * F36, F37, issue #430: a VPN app that lets nothing pass beside it refuses the hotspot's network.
     * Then nobody in the hotspot is asked, not even the camera at a typed address: the question
     * could go into the tunnel with the sign-in. The user is told that it is the VPN app.
     */
    @Test
    fun besideAVpnNobodyInTheHotspotIsAsked() {
        cameraInTheHotspot(port = SEARCHED_PORT)
        val address = checkNotNull(camera)
        val asked = OnvifCamera(address, interfaceOfTheHotspot()).also { onvif = it }
        startVpn()
        val refused = refusalOfTheHotspot()
        assertTrue("the VPN refuses the network of the hotspot, it said: $refused\n${networks()}", refused != null)

        val end = runBlocking { withContext(Dispatchers.Main) { CameraSearch(context, HomeNetwork(context)).search().toList() } }.last()
        assertEquals("the search says that the VPN app keeps it out, $end\n${log()}", SearchProblem.HOTSPOT_BEHIND_VPN, end.problem)
        assertTrue("nothing is found, $end", end.finished && end.cameras.isEmpty())
        assertTrue("the log says why the binding counts as refused\n${log()}", VPN_REFUSED in DiagnosticLog.text())
        val home = HomeNetwork(context)
        val byOnvif = runBlocking { OnvifClient(home).streams(address, emptyList(), "tester", "secret") }
        assertEquals("the question by ONVIF says so too\n${log()}", StreamsResult.HotspotBehindVpn, byOnvif)
        val byPath = runBlocking { TemplateProbe(home).streams(address, SEARCHED_PORT, "tester", "secret") }
        assertEquals("the question for the usual paths says so too\n${log()}", StreamsResult.HotspotBehindVpn, byPath)
        assertEquals("no question to all devices reached the camera", 0, asked.questions.get())
        assertEquals("nothing was sent to the camera", 0, checkNotNull(relay).rtsp.size)
    }

    /**
     * F36, issue #183 (step H8): the same VPN app with this app excluded in it. On the owner's phone
     * the search was still refused then, for a reason not known. Here Android lets the app bind to
     * the hotspot, whether the VPN or the hotspot came first. The search runs only with the
     * hotspot first, and finds the camera.
     */
    @Test
    fun excludedFromTheVpnTheAppSearchesTheHotspot() {
        cameraInTheHotspot(port = SEARCHED_PORT)
        val address = checkNotNull(camera)
        startVpn(excluded = true)
        assertFalse("the VPN is not the default network of the excluded app\n${networks()}", overVpn())
        assertEquals("the hotspot's network can be bound to\n${networks()}", null, refusalOfTheHotspot())

        val end = runBlocking { withContext(Dispatchers.Main) { CameraSearch(context, HomeNetwork(context)).search().toList() } }.last()
        assertEquals("the search is not kept out, $end\n${networks()}\n${log()}", null, end.problem)
        assertEquals("the camera is found in the hotspot, $end\n${log()}", listOf(address), end.cameras.map { it.host })

        closeHotspot()
        openHotspot()
        assertTrue("the VPN is still there\n${networks()}", vpnNetwork() != null)
        assertEquals("a hotspot opened beside the VPN can be bound to\n${networks()}", null, refusalOfTheHotspot())
    }

    /**
     * F38, F22a, issue #436: one entry for home and hotspot. It is made by hand at home, gets its id
     * there, and is then started in the hotspot and at home again. Each time the camera has another
     * address than the stored one, in another network, and sound must come before the grace period
     * ends the start. The times are in the log of the device ("MEASURED").
     */
    @Test
    fun oneEntryPlaysAtHomeInTheHotspotAndAtHomeAgain() {
        SettingsStore(context).save(AppSettings())
        opened = true
        val home = checkNotNull(addressOf(wifi())).substringBeforeLast('.') + ".$CAMERA_LAST"
        putTheCameraAt(home, interfaceOf(wifi()))
        val entry = storedCamera(home, deviceId = null)
        scenario = ActivityScenario.launch(MainActivity::class.java)
        timeToSound(entry, "at home, at the stored address")
        waitFor("the id is learnt at home", CONNECT_MS) { cameras.get(entry)?.settings?.deviceId == OnvifCamera.ID }
        Cleanup.stopMonitoring(context)

        takeTheCameraAway()
        switchWifiOff()
        openHotspot()
        val away = hostInTheHotspot(CAMERA_LAST)
        putTheCameraAt(away, interfaceOf(hotspot()))
        val toHotspot = timeToSound(entry, "in the hotspot, with the home address stored")
        assertLookedAfterTheFirstAttempt()
        assertMoved(entry, from = home, to = away)
        assertTrue("the log says where it looked\n${log()}", "looking for the camera in: the phone's own hotspot" in DiagnosticLog.text())
        Cleanup.stopMonitoring(context)

        takeTheCameraAway()
        closeHotspot()
        giveTheWifiItsHardwareAddressBack()
        Phone.shell("su 0 svc wifi enable")
        waitFor("the Wi-Fi is back and the default network", NETWORK_MS) { wifi().let { it != null && it == connectivity.activeNetwork } }
        putTheCameraAt(home, interfaceOf(wifi()))
        val toHome = timeToSound(entry, "at home, with the hotspot address stored")
        assertLookedAfterTheFirstAttempt()
        assertMoved(entry, from = away, to = home)

        // Without the early look it took 28.2 s at home and 11.1 s in the hotspot (trial run
        // 53195375105), with it 12.1 s and 5.1 s; the grace period that ends a start is 30 s.
        assertTrue("sound well before the grace period ends the start: hotspot $toHotspot ms, home $toHome ms", toHotspot < EARLY_MS && toHome < EARLY_MS)
    }

    /** F38, issue #436: the camera gets another address in the hotspot while it is monitored. */
    @Test
    fun aCameraThatMovesWithinTheHotspotIsFoundAgain() {
        SettingsStore(context).save(AppSettings())
        openTheHotspotAlone()
        val first = hostInTheHotspot(CAMERA_LAST)
        val second = hostInTheHotspot(CAMERA_LAST + 10)
        putTheCameraAt(first, interfaceOf(hotspot()))
        val entry = storedCamera(first, deviceId = null)
        scenario = ActivityScenario.launch(MainActivity::class.java)
        timeToSound(entry, "in the hotspot, at the stored address")
        // An entry made by hand in the hotspot has no id; it gets one from its camera.
        waitFor("the id is learnt in the hotspot", CONNECT_MS) { cameras.get(entry)?.settings?.deviceId == OnvifCamera.ID }

        putTheCameraAt(second, interfaceOf(hotspot()))
        val movedAt = SystemClock.elapsedRealtime()
        waitFor("the camera is found at its new address", FOUND_MS) { storedHost(entry) == second }
        Log.i(TAG, "MEASURED found again within the hotspot ${SystemClock.elapsedRealtime() - movedAt} ms after it moved, alarm ${MonitorMode.alarm}")
        assertMoved(entry, from = first, to = second)
        // The error text of a failed connect may name the camera's address (N4); what the look says does not.
        val said = DiagnosticLog.text().lines().filter { "looking for the camera" in it || " Monitor: camera " in it }
        assertTrue("the look is in the log\n${log()}", said.any { "looking for the camera in: the phone's own hotspot" in it })
        assertEquals("it names no address", emptyList<String>(), said.filter { first in it || second in it })
    }

    /**
     * F38, issue #436: with mobile data off the hotspot is the only network, and the phone has no
     * default network at all. The look must go out all the same, and the camera be tried where it
     * answers. Sound cannot come: the relay reaches the test camera over the emulator's Wi-Fi or
     * mobile data, and both are off (trial run 53183689007).
     */
    @Test
    fun aCameraInTheHotspotIsFoundAgainWithoutMobileData() {
        SettingsStore(context).save(AppSettings())
        openTheHotspotAlone()
        mobileDataOff = true
        Phone.shell("su 0 svc data disable")
        waitFor("the phone has no default network", NETWORK_MS) { connectivity.activeNetwork == null }
        assertTrue("the hotspot is still there\n${networks()}", hotspotAddress() != null)
        val address = hostInTheHotspot(CAMERA_LAST)
        putTheCameraAt(address, interfaceOf(hotspot()))
        val entry = storedCamera(ELSEWHERE, deviceId = OnvifCamera.ID)
        scenario = ActivityScenario.launch(MainActivity::class.java)
        DiagnosticLog.clear()
        ContextCompat.startForegroundService(context, startIntentOf(entry))
        waitFor("the camera is tried at its address in the hotspot", CONNECT_MS) { checkNotNull(relay).acceptedAtMs.size > 0 }
        assertEquals("still no default network\n${networks()}", null, connectivity.activeNetwork)
        assertTrue("by the look in the hotspot\n${log()}", "looking for the camera in: the phone's own hotspot" in DiagnosticLog.text())
        assertEquals("without sound nothing is stored", ELSEWHERE, storedHost(entry))
    }

    /**
     * F21, F22, F38, issue #436: the look changes nothing about the alarm. The camera stops, and the
     * alarm comes within the same bounds without a look, with a look that finds only another device,
     * and with one that finds a device with the camera's id that plays nothing. The other device is
     * never asked for a stream, and the stored address stays.
     */
    @Test
    fun theLookNeitherDelaysNorStopsTheAlarm() {
        SettingsStore(context).save(AppSettings())
        openTheHotspotAlone()
        val address = hostInTheHotspot(CAMERA_LAST)
        val other = hostInTheHotspot(CAMERA_LAST + 10)
        putTheCameraAt(address, interfaceOf(hotspot()))
        checkNotNull(onvif).close()
        onvif = null
        val entry = storedCamera(address, deviceId = OnvifCamera.ID)
        scenario = ActivityScenario.launch(MainActivity::class.java)

        val without = alarmAfterTheCameraStops("without a look", MonitorService.startIntent(context, checkNotNull(cameras.get(entry)).mainStreamUrl, ""))
        assertFalse("nothing looked without an id\n${log()}", LOOKS in DiagnosticLog.text())

        Phone.shell("su 0 ip addr add $other/32 dev lo")
        try {
            TcpRelay(UPSTREAM_HOST, UPSTREAM_PORT, recording = true, listenPort = SEARCHED_PORT, listenAddress = other).use { stranger ->
                OnvifCamera(other, interfaceOf(hotspot()), OnvifCamera.OTHER_ID).use { device ->
                    val withAnother = alarmAfterTheCameraStops("with a look that finds another device", startIntentOf(entry))
                    assertTrue("the other device was asked who it is\n${log()}", device.questions.get() > 0)
                    assertTrue("it is not the camera\n${log()}", "camera not found at another address" in DiagnosticLog.text())
                    assertEquals("the other device was never asked for a stream", 0, stranger.rtsp.size)
                    assertSameAlarm(without, withAnother)
                }
            }
            OnvifCamera(other, interfaceOf(hotspot())).use {
                val withSilent = alarmAfterTheCameraStops("with a look that finds an address without a stream", startIntentOf(entry))
                assertTrue("the address was tried\n${log()}", "camera answers at a new address, trying it" in DiagnosticLog.text())
                assertSameAlarm(without, withSilent)
            }
        } finally {
            Phone.shell("su 0 ip addr del $other/32 dev lo")
        }
        assertEquals("the stored address stays", address, storedHost(entry))
    }

    /** F38, N4a, issue #436: beside a VPN app that refuses the hotspot's network, nobody there is asked. */
    @Test
    fun besideAVpnTheCameraIsNotLookedForInTheHotspot() {
        SettingsStore(context).save(AppSettings())
        openTheHotspotAlone()
        putTheCameraAt(hostInTheHotspot(CAMERA_LAST), interfaceOf(hotspot()))
        startVpn()
        val entry = storedCamera(ELSEWHERE, deviceId = OnvifCamera.ID)
        scenario = ActivityScenario.launch(MainActivity::class.java)
        ContextCompat.startForegroundService(context, startIntentOf(entry))
        waitFor("four attempts have failed", CONNECT_MS) { "reconnect attempt 4" in DiagnosticLog.text() }
        assertTrue("there was no network to look in\n${log()}", "no network to look for the camera in" in DiagnosticLog.text())
        assertTrue("the look says why the binding counts as refused\n${log()}", "looking for the camera in: no network; not in the phone's own hotspot, $VPN_REFUSED" in DiagnosticLog.text())
        assertEquals("no question to all devices reached the camera", 0, checkNotNull(onvif).questions.get())
        assertEquals("nothing was sent to the camera", 0, checkNotNull(relay).rtsp.size)
        assertEquals("the stored address stays", ELSEWHERE, storedHost(entry))
    }

    private fun openTheHotspotAlone() {
        opened = true
        switchWifiOff()
        openHotspot()
    }

    /** An address in the hotspot's range that is not the phone's own. */
    private fun hostInTheHotspot(last: Int): String {
        val own = checkNotNull(hotspotAddress())
        return own.substringBeforeLast('.') + "." + if (own.endsWith(".$last")) last + 1 else last
    }

    /** The camera is at [address] now, and nowhere else: its stream, and its answer to the question on [network]. */
    private fun putTheCameraAt(address: String, network: NetworkInterface) {
        takeTheCameraAway()
        camera = address
        Phone.shell("su 0 ip addr add $address/32 dev lo")
        relay = TcpRelay(UPSTREAM_HOST, UPSTREAM_PORT, recording = true, listenPort = SEARCHED_PORT, listenAddress = address)
        onvif = OnvifCamera(address, network)
    }

    private fun takeTheCameraAway() {
        relay?.close()
        relay = null
        onvif?.close()
        onvif = null
        camera?.let { Phone.shell("su 0 ip addr del $it/32 dev lo") }
        camera = null
    }

    private fun storedCamera(host: String, deviceId: String?): String {
        val id = cameras.newId()
        cameras.save(Camera(id, CameraSettings(name = "Test", mainUrl = "rtsp://$host:$SEARCHED_PORT/cam", deviceId = deviceId), Credentials("tester", "secret")))
        return id
    }

    private fun storedHost(entry: String): String? = cameras.get(entry)?.let { PickedAddress.hostOf(it.settings.mainUrl) }

    private fun startIntentOf(entry: String): Intent {
        val stored = checkNotNull(cameras.get(entry))
        return MonitorService.startIntent(context, stored.mainStreamUrl, "", cameraId = entry, deviceId = stored.settings.deviceId.orEmpty())
    }

    /** Starts monitoring with what is stored and says how long it took until sound arrived. */
    private fun timeToSound(entry: String, what: String): Long {
        DiagnosticLog.clear()
        val startedAt = SystemClock.elapsedRealtime()
        ContextCompat.startForegroundService(context, startIntentOf(entry))
        waitFor("sound $what", FOUND_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        val took = SystemClock.elapsedRealtime() - startedAt
        Log.i(TAG, "MEASURED start to sound $what: $took ms")
        return took
    }

    /** F38: the stored address is in none of the phone's networks, so the look does not wait for three attempts. */
    private fun assertLookedAfterTheFirstAttempt() {
        val text = DiagnosticLog.text()
        val look = text.indexOf(LOOKS)
        val second = text.indexOf("reconnect attempt 2 ")
        assertTrue("the look came after the first failed attempt\n$text", look >= 0 && (second < 0 || look < second))
    }

    private fun assertMoved(entry: String, from: String, to: String) {
        waitFor("the new address is stored", CONNECT_MS) { storedHost(entry) == to }
        assertTrue("the notice names both addresses: ${MonitorMode.notice}", from in MonitorMode.notice && to in MonitorMode.notice)
    }

    /** One run that connects and whose camera then refuses every connection; how long until the alarm sounds. */
    private fun alarmAfterTheCameraStops(what: String, start: Intent): Long {
        val stream = checkNotNull(relay)
        stream.pass()
        DiagnosticLog.clear()
        ContextCompat.startForegroundService(context, start)
        waitFor("monitoring is connected, $what", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        val stoppedAt = SystemClock.elapsedRealtime()
        stream.cut()
        waitFor("the alarm, $what", FOUND_MS) { MonitorMode.alarmSounding }
        val took = SystemClock.elapsedRealtime() - stoppedAt
        Log.i(TAG, "MEASURED alarm $what: $took ms after the camera stopped")
        val grace = AppSettings().gracePeriodSeconds * 1_000L
        assertTrue("the alarm after the grace period of $grace ms, $what, it came after $took ms\n${log()}", took in grace..grace + ALARM_LATEST_MS)
        Cleanup.stopMonitoring(context)
        return took
    }

    private fun assertSameAlarm(without: Long, with: Long) =
        assertTrue("the alarm comes as without a look: $without ms without, $with ms with", abs(with - without) <= ALARM_SPREAD_MS)

    private fun refusalOfTheHotspot(): Throwable? =
        runCatching { Socket().use { checkNotNull(hotspot()).bindSocket(it) } }.exceptionOrNull()

    private fun startVpn(excluded: Boolean = false) {
        vpn = true
        val tests = instrumentation.context.packageName
        Phone.shell("su 0 appops set $tests ACTIVATE_VPN allow")
        val said = startVpnApp("--es ${if (excluded) "except_app" else "for_app"} ${context.packageName}")
        waitFor("the VPN is up, the start said: $said", NETWORK_MS) { if (excluded) vpnNetwork() != null else overVpn() }
    }

    private fun stopVpn() {
        val tests = instrumentation.context.packageName
        startVpnApp("")
        Phone.shell("su 0 appops set $tests ACTIVATE_VPN default")
        waitFor("the VPN is gone", NETWORK_MS) { !overVpn() && vpnNetwork() == null }
        vpn = false
    }

    /** The test APK has nothing on the screen, and Android starts no service of such an app unless it is let. */
    private fun startVpnApp(extras: String): String {
        val tests = instrumentation.context.packageName
        return Phone.shell("su 0 cmd deviceidle tempwhitelist -d $LET_MS $tests") +
            Phone.shell("su 0 am startservice -n $tests/$VPN_APP $extras")
    }

    private fun overVpn(): Boolean =
        connectivity.getNetworkCapabilities(connectivity.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true

    /** The VPN, also where it does not apply to this app. */
    @Suppress("DEPRECATION") // allNetworks: as in [wifiNetwork].
    private fun vpnNetwork(): Network? = connectivity.allNetworks.firstOrNull {
        connectivity.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    }

    private fun interfaceOfTheHotspot(): NetworkInterface = interfaceOf(hotspot())

    private fun interfaceOf(network: Network?): NetworkInterface =
        checkNotNull(NetworkInterface.getByName(checkNotNull(network?.let { connectivity.getLinkProperties(it) }?.interfaceName)))

    private fun addressOf(network: Network?): String? = network?.let { connectivity.getLinkProperties(it) }?.linkAddresses.orEmpty()
        .firstNotNullOfOrNull { (it.address as? Inet4Address)?.hostAddress }

    /**
     * Opens the hotspot and puts the test camera at an address in it, on [port] or on a free one.
     * Returns the camera's URL there.
     */
    private fun cameraInTheHotspot(port: Int = 0): String {
        opened = true
        switchWifiOff()
        openHotspot()
        val own = checkNotNull(hotspotAddress())
        val last = own.substringAfterLast('.').toInt()
        val address = own.substringBeforeLast('.') + "." + if (last == CAMERA_LAST) CAMERA_LAST + 1 else CAMERA_LAST
        camera = address
        Phone.shell("su 0 ip addr add $address/32 dev lo")
        val taken = TcpRelay(UPSTREAM_HOST, UPSTREAM_PORT, recording = port != 0, listenPort = port, listenAddress = address)
            .also { relay = it }.port
        Log.i(TAG, "set up: ${networks()}")
        return "rtsp://tester:secret@$address:$taken/cam"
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
        wifiCard = device?.let { it to hardwareAddress(it) }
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

    /**
     * Each hotspot gives the interface a new random hardware address, and the Wi-Fi then goes on
     * with it. The emulator's router has 16 addresses to give, one for each hardware address it has
     * ever seen: the first connection and 15 returns used them up, and at the 16th return the Wi-Fi
     * got none (big runs 53164446202 and 53168162524).
     */
    private fun giveTheWifiItsHardwareAddressBack() {
        val (device, address) = wifiCard ?: return
        waitFor("the Wi-Fi's interface has its hardware address again", NETWORK_MS) {
            if (hardwareAddress(device) == address) return@waitFor true
            Phone.shell("su 0 ip link set dev $device down")
            Phone.shell("su 0 ip link set dev $device address $address")
            hardwareAddress(device) == address
        }
    }

    private fun hardwareAddress(device: String): String = Phone.shell("su 0 cat /sys/class/net/$device/address").trim()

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

        /** A port the search looks at (F35). */
        const val SEARCHED_PORT = 8554
        const val SEARCH_MS = 10_000L

        /** An address in none of the emulator's networks. */
        const val ELSEWHERE = "192.0.2.10"
        const val LOOKS = "looking for the camera"

        /** Longer than the default grace period, which ends a start without sound (F22a). */
        const val FOUND_MS = 60_000L

        /** From the start to sound where the first look comes after one attempt. */
        const val EARLY_MS = 20_000L

        /** One tick of the watchdog and the start of the sound; and how far two runs may lie apart. */
        const val ALARM_LATEST_MS = 4_000L
        const val ALARM_SPREAD_MS = 2_500L

        const val LET_MS = 20_000
        const val VPN_APP = "io.github.sanieldous.napreceiver.TunnelToNowhere"

        /** Name and password of the hotspot. */
        const val NAME = "naptest123"

        const val WAY = "way to the camera: from the phone's own hotspot, bound to its network"
        const val VPN_REFUSED = "a VPN refuses it (EPERM, SocketException, the app's default network is a VPN)"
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
