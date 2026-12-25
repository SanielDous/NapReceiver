package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.playback.NotificationChannels
import io.github.sanieldous.napreceiver.playback.NotificationGroups
import io.github.sanieldous.napreceiver.playback.notice
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * F24a, issue #365, review of #366: the bookkeeping of the app's summary of the notices
 * (NotificationGroups). The summary must stand in front of every notice at every look, must not
 * take a notice posted right after a cancel with it (Android cancels every member with a summary),
 * and must not stand alone longer than the app's second look.
 *
 * The notices here are the test's own, built like the app's (channel "Hinweise", in the group of
 * the notices) and posted through the app's own [NotificationGroups.post] and
 * [NotificationGroups.cancel]; no service runs. A watcher looks every 20 ms whether a notice is
 * listed without the summary, for the whole test.
 */
@RunWith(AndroidJUnit4::class)
class NoticeGroupE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val watching = AtomicBoolean(false)
    private val seenWithoutSummary = AtomicReference<String?>(null)
    private var watcher: Thread? = null

    @Before
    fun setUp() {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        Cleanup.stopMonitoring(context)
        Cleanup.waitUntilServiceIsGone(context)
        NotificationChannels.ensure(context)
        notifications.cancelAll()
        waitUntil("nothing of the app stands", UI_MS) { notifications.activeNotifications.isEmpty() }
        watching.set(true)
        watcher = Thread {
            while (watching.get()) {
                AppGroups.noticeWithoutSummary(notifications)?.let { seenWithoutSummary.compareAndSet(null, it) }
                SystemClock.sleep(WATCH_MS)
            }
        }.apply { start() }
    }

    @After
    fun tearDown() {
        watching.set(false)
        watcher?.join(UI_MS)
        notifications.cancelAll()
    }

    /** A notice posted right after the cancel of another survives the summary's tidy. */
    @Test
    fun aNoticePostedRightAfterTheCancelOfAnotherStays() {
        NotificationGroups.post(context, A, notice("A"))
        waitUntil("A is listed", UI_MS) { listed(A) }

        NotificationGroups.cancel(context, A)
        NotificationGroups.post(context, B, notice("B"))

        // Past the app's second look and Android's 3 s.
        SystemClock.sleep(SETTLE_MS)
        assertTrue("B stands:\n${AppGroups.shown(notifications)}", listed(B))
        assertTrue("A is gone:\n${AppGroups.shown(notifications)}", !listed(A))
        AppGroups.assertSummaryStandsWithTheNotices(notifications)
        assertNeverWithoutSummary()
    }

    /** A notice cancelled and posted again at once stands, with its summary. */
    @Test
    fun aNoticeCancelledAndPostedAgainAtOnceStays() {
        NotificationGroups.post(context, A, notice("A"))
        waitUntil("A is listed", UI_MS) { listed(A) }

        NotificationGroups.cancel(context, A)
        NotificationGroups.post(context, A, notice("A again"))

        SystemClock.sleep(SETTLE_MS)
        assertTrue("A stands again:\n${AppGroups.shown(notifications)}", listed(A))
        AppGroups.assertSummaryStandsWithTheNotices(notifications)
        assertNeverWithoutSummary()
    }

    /** The summary goes after the app cancels the last notice. */
    @Test
    fun theSummaryGoesWithTheLastNotice() {
        NotificationGroups.post(context, A, notice("A"))
        NotificationGroups.post(context, B, notice("B"))
        waitUntil("both are listed", UI_MS) { listed(A) && listed(B) }
        AppGroups.assertSummaryStandsWithTheNotices(notifications)

        NotificationGroups.cancel(context, A)
        SystemClock.sleep(SETTLE_MS)
        assertTrue("the summary stays with B:\n${AppGroups.shown(notifications)}", AppGroups.summary(notifications) != null && listed(B))

        val cancelledAt = SystemClock.elapsedRealtime()
        NotificationGroups.cancel(context, B)
        waitUntil("the summary goes with the last notice", AppGroups.SUMMARY_ALONE_MS) { AppGroups.summary(notifications) == null }
        android.util.Log.i(TAG, "summary gone ${SystemClock.elapsedRealtime() - cancelledAt} ms after the last cancel")
        assertNeverWithoutSummary()
    }

    /**
     * A notice that goes without the app (SystemUI takes a tapped one away), also within the 2 s
     * in which the app counts a post as standing, leaves no summary alone beyond the app's second
     * look, which [NotificationGroups.tidyLater] starts as the app comes to the front.
     */
    @Test
    fun aNoticeGoneWithoutTheAppLeavesNoSummaryAlone() {
        NotificationGroups.post(context, A, notice("A"))
        waitUntil("A is listed", UI_MS) { listed(A) }
        // Within the 2 s of the post, as a quick tap would.
        notifications.cancel(A)
        val goneAt = SystemClock.elapsedRealtime()
        NotificationGroups.tidyLater(context)
        waitUntil("the summary does not stay alone", AppGroups.SUMMARY_ALONE_MS) { AppGroups.summary(notifications) == null }
        android.util.Log.i(TAG, "summary gone ${SystemClock.elapsedRealtime() - goneAt} ms after its notice went without the app")
        SystemClock.sleep(NotificationGroups.FRESH_MS + MARGIN_MS)
        assertTrue("no summary came back alone:\n${AppGroups.shown(notifications)}", AppGroups.summary(notifications) == null)
        assertNeverWithoutSummary()
    }

    private fun assertNeverWithoutSummary() {
        assertTrue("no notice was ever listed without the summary; seen:\n${seenWithoutSummary.get()}", seenWithoutSummary.get() == null)
    }

    private fun notice(text: String): Notification =
        Notification.Builder(context, NotificationChannels.NOTICES)
            .notice()
            .setSmallIcon(R.drawable.ic_stat_monitor)
            .setContentTitle(text)
            .build()

    private fun listed(id: Int): Boolean = notifications.activeNotifications.any { it.id == id }

    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MS)
        }
        if (!condition()) throw AssertionError("Timed out after $timeoutMs ms waiting until $what:\n${AppGroups.shown(notifications)}")
    }

    private companion object {
        const val TAG = "NoticeGroupE2eTest"

        /** Ids of the app's notices that no test here builds otherwise: back (8) and moved (5). */
        const val A = 8
        const val B = 5
        const val UI_MS = 10_000L
        const val SETTLE_MS = 5_000L
        const val MARGIN_MS = 1_000L
        const val WATCH_MS = 20L
        const val POLL_MS = 50L
    }
}
