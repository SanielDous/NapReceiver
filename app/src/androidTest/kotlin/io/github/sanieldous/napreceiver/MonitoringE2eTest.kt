package io.github.sanieldous.napreceiver

import android.Manifest
import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.discovery.CameraLocating
import io.github.sanieldous.napreceiver.discovery.Located
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Spec section 13: the real app against the test camera of `e2e/start-camera.sh`.
 * Scenario numbers refer to section 13.3.
 */
@RunWith(AndroidJUnit4::class)
class MonitoringE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private lateinit var scenario: ActivityScenario<MainActivity>

    @Before
    fun setUp() {
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        }
        // The scenarios count on the default settings, whatever another test left behind.
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().commit()
        // The app must be on screen, otherwise Android does not let it start the service.
        scenario = ActivityScenario.launch(MainActivity::class.java)
        // Nothing of an earlier test may look like a result of this one.
        MonitorMode.notice = ""
    }

    @After
    fun tearDown() {
        try {
            if (MonitorMode.state != WatchdogState.OFF) {
                context.startService(MonitorService.stopIntent(context))
                waitUntil("monitoring is off", 10_000) { MonitorMode.state == WatchdogState.OFF }
            }
        } finally {
            scenario.close()
        }
    }

    /** Scenario 1: monitoring starts, the state is connected and the test tone is recognised. */
    @Test
    fun startConnectsAndTheTestToneArrives() {
        start(cameraUrl)

        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        val meter = checkNotNull(MonitorMode.levelMeter) { "the service publishes its level meter" }

        // T2: the tone arrives with the expected frequency and loudness ...
        meter.probeHz = TEST_TONE_HZ
        waitUntil("the 1000 Hz test tone has its expected level", 10_000) { meter.probeDbfs in TONE_LEVEL_DBFS }
        val toneDbfs = meter.probeDbfs
        // ... and it is this tone, not noise: another frequency is far quieter.
        meter.probeHz = OTHER_HZ
        waitUntil("1500 Hz is far quieter than the test tone", 10_000) {
            meter.probeDbfs < toneDbfs - OTHER_TONE_MARGIN_DB
        }
        meter.probeHz = TEST_TONE_HZ

        // It stays connected: no outage, no alarm within the detection time, and audio keeps coming.
        val buffersBefore = meter.totalBuffers
        SystemClock.sleep(8_000)
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
        assertTrue("audio was decoded during the wait", meter.totalBuffers != buffersBefore)
        assertTrue("the tone still arrives, level ${meter.probeDbfs}", meter.probeDbfs in TONE_LEVEL_DBFS)
        assertFalse(MonitorMode.alarm)
    }

    /** Scenario 2: wrong credentials give a clear message, no alarm and no endless retries. */
    @Test
    fun wrongPasswordEndsMonitoringWithoutAlarm() {
        start(cameraUrl.replace(":secret@", ":wrong@"))

        waitUntil("the app reports the failed start", 20_000) { MonitorMode.notice.isNotEmpty() }
        val expected = context.getString(R.string.cause_authentication_failed)
        assertTrue("the message names the cause: ${MonitorMode.notice}", MonitorMode.notice.contains(expected))
        assertEquals(WatchdogState.OFF, MonitorMode.state)
        assertFalse(MonitorMode.alarm)
        assertFalse(MonitorMode.alarmSounding)

        // No endless retries: it stays off.
        SystemClock.sleep(5_000)
        assertEquals(WatchdogState.OFF, MonitorMode.state)
    }

    /**
     * F38: the camera no longer answers at its address, the look finds it at another one. The app
     * connects there, the tone arrives, and it says so.
     */
    @Test
    fun aCameraAtANewAddressIsFoundAgain() {
        val asked = AtomicInteger()
        MonitorService.locatorForTests = object : CameraLocating {
            override fun locate(deviceId: String, oldHost: String, oldPort: Int): Located {
                asked.incrementAndGet()
                return if (deviceId == "urn:uuid:test-camera" && oldHost == "127.0.0.1") Located.At("10.0.2.2") else Located.NotFound
            }

            override fun idAt(host: String): String? = null
        }
        try {
            DiagnosticLog.clear()
            // Nothing listens on the phone itself: every attempt fails at once.
            val moved = cameraUrl.replace("10.0.2.2", "127.0.0.1")
            ContextCompat.startForegroundService(
                context,
                MonitorService.startIntent(context, moved, "", deviceId = "urn:uuid:test-camera"),
            )

            waitUntil("the camera is found at its new address", 60_000) { MonitorMode.state == WatchdogState.CONNECTED }
            assertEquals(1, asked.get())
            // The service confirms the move right after it has published the state.
            waitUntil("the move is confirmed", 5_000) { "camera found again at a new address" in DiagnosticLog.text() }
            assertTrue("the notice names both addresses: ${MonitorMode.notice}", "127.0.0.1" in MonitorMode.notice && "10.0.2.2" in MonitorMode.notice)
            assertFalse(MonitorMode.alarm)
            val meter = checkNotNull(MonitorMode.levelMeter)
            meter.probeHz = TEST_TONE_HZ
            waitUntil("the test tone arrives from the new address", 10_000) { meter.probeDbfs in TONE_LEVEL_DBFS }
        } finally {
            MonitorService.locatorForTests = null
        }
    }

    /**
     * F33, F33a: a call pauses the sound of the monitor, a noise from the camera makes the phone
     * vibrate, and after the call the sound is back by itself. The watchdog stays connected.
     */
    @Test
    fun aCallPausesTheSoundAndItComesBack() {
        try {
            DiagnosticLog.clear()
            start(cameraUrl)
            waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
            assertEquals(1f, MonitorMode.volume)

            MonitorService.callForTests = true
            waitUntil("the sound is paused", 5_000) { MonitorMode.volume == 0f }
            assertTrue(MonitorMode.callText.isNotEmpty())
            // The test tone is a noise as loud as a crying child.
            waitUntil("the noise is reported by a vibration", 10_000) { "noise from the camera, vibrating (call=true" in DiagnosticLog.text() }
            assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
            assertTrue("the hint names the vibration: ${MonitorMode.callText}", MonitorMode.callText.isNotEmpty())

            MonitorService.callForTests = false
            waitUntil("the sound is back", 5_000) { MonitorMode.volume == 1f }
            assertEquals("", MonitorMode.callText)
            assertFalse(MonitorMode.alarm)
        } finally {
            MonitorService.callForTests = null
        }
    }

    private fun start(url: String) {
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, url, ""))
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
                "State ${MonitorMode.state}, watchdog \"${MonitorMode.watchdogText}\", notice \"${MonitorMode.notice}\"",
        )
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val TEST_TONE_HZ = 1000.0

        const val OTHER_HZ = 1500.0

        /** ffmpeg's sine source has an amplitude of 1/8, which is -18 dBFS. */
        val TONE_LEVEL_DBFS = -24.0..-12.0
        const val OTHER_TONE_MARGIN_DB = 12.0
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
