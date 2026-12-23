package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * F11, section 8.1 "Medienkarte": the ongoing notification follows the state without writing
 * itself more often than Android takes. Android sheds an app's updates of notifications once their
 * rate rises above five a second (`NotificationManagerService`, "Package enqueue rate is …
 * Shedding …"), and then also the updates of the alarm notification and the moves of the channel
 * migration. The service wrote the ongoing notification on every change, up to five times within
 * 12 ms (CI run 51351116915). Against the test camera of `e2e/start-camera.sh`.
 */
@RunWith(AndroidJUnit4::class)
class NotificationRateE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun setUp() {
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        }
        Cleanup.clearStores(context)
        SetupMarker(context).finished = true
        // The app must be on screen, otherwise Android does not let it start the service.
        scenario = ActivityScenario.launch(MainActivity::class.java)
        MonitorMode.notice = ""
    }

    @After
    fun tearDown() {
        try {
            Cleanup.stopMonitoring(context)
        } finally {
            scenario?.close()
            Cleanup.clearStores(context)
            MonitorMode.notice = ""
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    /**
     * Taps on the media card in quick succession, each of which changes what the notification
     * shows (the question to mute, its cancel, the question to stop). Android sheds none of the
     * app's updates, the ongoing notification is written at most five times in any second, and
     * at the end it shows the last state: the question whether to stop, with its two answers.
     */
    @Test
    fun aBurstOfChangesStaysBelowAndroidsLimitAndEndsInTheLastState() {
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, cameraUrl, ""))
        waitUntil("state is CONNECTED", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        MediaCard(instrumentation).use { card ->
            waitUntil("the card offers mute and stop", UI_MS) { card.buttons == NORMAL }
            // Android's estimate of the rate forgets slowly; what came before the burst settles.
            SystemClock.sleep(SETTLE_MS)
            val fromWallMs = System.currentTimeMillis()
            val burstStart = SystemClock.elapsedRealtime()
            repeat(ROUNDS) {
                card.tap(MonitorService.ACTION_MUTE)
                card.tap(MonitorService.ACTION_CANCEL)
            }
            card.tap(MonitorService.ACTION_STOP)
            val burstMs = SystemClock.elapsedRealtime() - burstStart
            Log.i(TAG, "${ROUNDS * 2 + 1} taps in $burstMs ms")
            assertTrue("the burst was quick enough to test anything: $burstMs ms", burstMs < BURST_LIMIT_MS)

            // The last state, well within the five seconds the question stands (F11).
            val askStop = context.getString(R.string.notification_confirm_stop)
            waitUntil("the notification asks whether to stop", FINAL_MS) { ongoingText() == askStop }
            assertEquals(
                "the notification offers cancel and confirm",
                listOf(context.getString(R.string.action_cancel), context.getString(R.string.action_confirm)),
                ongoing()?.actions.orEmpty().map { it.title.toString() },
            )
            // Room for a trailing write that comes late; it must be in the log as well.
            SystemClock.sleep(TRAIL_MS)

            val shed = systemLog(fromWallMs).lines().filter { "Shedding" in it && "|${context.packageName}|" in it }
            assertTrue("Android shed no update of the app: $shed", shed.isEmpty())
            val writes = ongoingWrites(fromWallMs)
            Log.i(TAG, "writes of the ongoing notification at ${writes.map { it - fromWallMs }} ms")
            // Not passed unseen: the question to stop must have been written, and been seen here.
            assertTrue("the log shows the writes of the ongoing notification", writes.isNotEmpty())
            val busiest = writes.maxOf { start -> writes.count { it in start until start + WINDOW_MS } }
            assertTrue(
                "at most $MAX_PER_SECOND writes of the ongoing notification in any second, " +
                    "were $busiest: ${writes.map { it - fromWallMs }} ms",
                busiest <= MAX_PER_SECOND,
            )
        }
    }

    /** The times (wall clock, ms) at which Android took a post of the ongoing notification. */
    private fun ongoingWrites(fromWallMs: Long): List<Long> =
        shell("logcat -d -b events -v epoch -T ${seconds(fromWallMs)} -s notification_enqueue").lines()
            // "1766469702.716  1234  1250 I notification_enqueue: [10216,4321,<package>,1,NULL,0,Notification(…),1]"
            .mapNotNull { line ->
                val fields = line.substringAfter("notification_enqueue: [", "").split(',')
                if (fields.size < 4 || fields[2] != context.packageName || fields[3] != ONGOING_ID.toString()) return@mapNotNull null
                line.trim().substringBefore(' ').toDoubleOrNull()?.let { (it * 1000).toLong() }
            }
            .filter { it >= fromWallMs }

    private fun systemLog(fromWallMs: Long): String = shell("logcat -d -b system -v epoch -T ${seconds(fromWallMs)}")

    private fun seconds(wallMs: Long): String = "%d.%03d".format(wallMs / 1000, wallMs % 1000)

    private fun shell(command: String): String =
        instrumentation.uiAutomation.executeShellCommand(command).let { descriptor ->
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes().toString(Charsets.UTF_8) }
        }

    private fun ongoing(): Notification? =
        context.getSystemService(NotificationManager::class.java).activeNotifications
            .firstOrNull { it.id == ONGOING_ID }?.notification

    private fun ongoingText(): String = ongoing()?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()

    /** T6: waits against the clock of the device, with a generous limit for slow runners. */
    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MS)
        }
        throw AssertionError(
            "Timed out after $timeoutMs ms waiting until $what. " +
                "State ${MonitorMode.state}, watchdog \"${MonitorMode.watchdogText}\", notice \"${MonitorMode.notice}\"",
        )
    }

    private companion object {
        const val TAG = "NotificationRateTest"
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"

        /** The id the service posts its ongoing notification with. */
        const val ONGOING_ID = 1

        /** Android's `mMaxPackageEnqueueRate`. */
        const val MAX_PER_SECOND = 5
        const val WINDOW_MS = 1_000L
        const val ROUNDS = 15

        /** The taps must come faster than Android takes them, or the test proves nothing. */
        const val BURST_LIMIT_MS = 3_000L
        const val SETTLE_MS = 3_000L

        /** Less than the five seconds the question stands (MonitorService.CARD_QUESTION_MS). */
        const val FINAL_MS = 3_000L
        const val TRAIL_MS = 1_000L
        const val CONNECT_MS = 30_000L
        const val UI_MS = 15_000L
        const val POLL_MS = 50L
        val NORMAL = listOf(MonitorService.ACTION_MUTE, MonitorService.ACTION_STOP)
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
