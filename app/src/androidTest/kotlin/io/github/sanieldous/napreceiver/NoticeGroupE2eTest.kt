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
        // Each test begins at a normal rate of posts, whatever the one before posted: Android drops
        // updates above about five a second, and a post right behind the cancel of the same notice
        // counts as one (CI 52741089116: eight rounds of posts, then a dropped post 0.1 s later).
        SystemClock.sleep(RATE_FALLS_MS)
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

    /**
     * A notice cancelled and posted again at once stands, with its summary, at a normal rate of
     * posts. Above Android's limit it can be lost (see [NotificationGroups.cancel]).
     */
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

    /**
     * A notice listed without the summary gets it back at the next look, also when the app posted
     * the summary less than 2 s ago. The state is made here directly, as the race of
     * [aNoticePostedAsTheLastOneIsSwipedKeepsASummary] leaves it: a notice posted without the
     * summary, as [NotificationGroups.post] does when Android still lists one that is on its way out.
     * No watcher's claim here: the notice stands without its summary on purpose, for a moment.
     */
    @Test
    fun aNoticeWithoutItsSummaryGetsItBackAtTheNextLook() {
        val postedAt = SystemClock.elapsedRealtime()
        NotificationGroups.post(context, A, notice("A"))
        waitUntil("A and the summary are listed", UI_MS) { listed(A) && AppGroups.summary(notifications) != null }
        // As a swipe of the last notice does: both go, without the app's bookkeeping.
        notifications.cancel(A)
        notifications.cancel(NotificationGroups.SUMMARY_ID)
        waitUntil("both are gone", UI_MS) { !listed(A) && AppGroups.summary(notifications) == null }
        notifications.notify(B, notice("B"))
        waitUntil("B is listed", UI_MS) { listed(B) }

        NotificationGroups.tidyLater(context)
        val lookedAt = SystemClock.elapsedRealtime()
        android.util.Log.i(TAG, "looked ${lookedAt - postedAt} ms after the summary's post")
        waitUntil("the look brings the summary back", LOOK_MS) { AppGroups.summary(notifications) != null }
        assertTrue("B stands:\n${AppGroups.shown(notifications)}", listed(B))
    }

    /**
     * A summary lost after the look at 1 s, as when Android is that far behind with its removal,
     * comes back at the last look, before Android 16 counts the notice 3 s after its post. Nothing
     * else looks here: monitoring is off and the app is not opened. The notice then goes without
     * the app, right after that look: the summary does not stay alone.
     */
    @Test
    fun aSummaryLostAfterTheFirstLookComesBackAtTheLastOne() {
        // The loss has to lie between the two looks. A round in which a stalled emulator missed that
        // moment says nothing about the app, and is made again.
        repeat(SETUPS) { round ->
            val postedAt = SystemClock.elapsedRealtime()
            NotificationGroups.post(context, A, notice("A"))
            SystemClock.sleep(FIRST_LOOK_DONE_MS)
            assertTrue("A and the summary stand:\n${AppGroups.shown(notifications)}", listed(A) && AppGroups.summary(notifications) != null)
            // Android takes the members with the summary, so another notice stands in for A.
            notifications.cancel(A)
            notifications.cancel(NotificationGroups.SUMMARY_ID)
            waitUntil("both are gone", UI_MS) { !listed(A) && AppGroups.summary(notifications) == null }
            notifications.notify(B, notice("B"))
            waitUntil("B is listed", UI_MS) { listed(B) }
            val lostAt = SystemClock.elapsedRealtime() - postedAt
            android.util.Log.i(TAG, "round $round: without its summary $lostAt ms after the post")
            if (lostAt < NotificationGroups.LAST_LOOK_MS - BEFORE_LOOK_MS) {
                waitUntil("the last look brings the summary back", NotificationGroups.LAST_LOOK_MS) { AppGroups.summary(notifications) != null }
                android.util.Log.i(TAG, "summary back ${SystemClock.elapsedRealtime() - postedAt} ms after the post")
                assertTrue("B stands:\n${AppGroups.shown(notifications)}", listed(B))
                // As a swipe that Android handles just after the look has read its list.
                notifications.cancel(B)
                waitUntil("the summary does not stay alone", AppGroups.SUMMARY_ALONE_MS) { notifications.activeNotifications.isEmpty() }
                return
            }
            NotificationGroups.cancel(context, A, B)
            waitUntil("nothing is left", UI_MS) { notifications.activeNotifications.isEmpty() }
            SystemClock.sleep(RATE_FALLS_MS)
        }
        throw AssertionError("the emulator missed the moment between the two looks $SETUPS times")
    }

    /**
     * The user swipes the last notice, SystemUI takes the summary with it, and the app posts a new
     * notice while Android has that removal still in its queue: the new notice stands, and its
     * summary with it, at the latest after the app's second look at 1 s. Several rounds, because
     * only some meet the moment.
     */
    @Test
    fun aNoticePostedAsTheLastOneIsSwipedKeepsASummary() {
        repeat(ROUNDS) { round ->
            // Each round from a normal rate of posts, as [setUp] leaves the first. The summary posted
            // while its removal is queued counts as an update, and in rounds back to back Android
            // dropped it (big run 52759019251, API 35: 6 and 18 posts a second). That pace is the
            // test's: the app has no reason for a notice every half second.
            if (round > 0) SystemClock.sleep(RATE_FALLS_MS)
            NotificationGroups.post(context, A, notice("A"))
            waitUntil("A and the summary are listed, round $round", UI_MS) { listed(A) && AppGroups.summary(notifications) != null }

            notifications.cancel(A)
            notifications.cancel(NotificationGroups.SUMMARY_ID)
            NotificationGroups.post(context, B, notice("B"))

            // Until the removal and the post are through, the list may still show what was before.
            waitUntil("only B is left of the two, round $round", UI_MS) { !listed(A) && listed(B) }
            SystemClock.sleep(QUEUE_MS)
            waitUntil("the summary stands with B, round $round", SECOND_LOOK_WAIT_MS) { AppGroups.summary(notifications) != null }
            assertTrue("B stands, round $round:\n${AppGroups.shown(notifications)}", listed(B))

            // A as well: the app does not know yet that it went, and would keep the summary for it.
            NotificationGroups.cancel(context, A, B)
            waitUntil("nothing is left, round $round", AppGroups.SUMMARY_ALONE_MS) { notifications.activeNotifications.isEmpty() }
        }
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

        /**
         * Without a post for this long, Android's moving average (0.7 to 0.8 of the old value, the
         * rest from the gap) lets at least four posts in a row through, whatever came before: one
         * more than a test here posts at once.
         */
        const val RATE_FALLS_MS = 3_000L

        /** A look on request takes milliseconds; well below the 2 s after which it no longer trusts its own post. */
        const val LOOK_MS = 1_000L

        /** Past the app's look at 1 s, well before its last one. */
        const val FIRST_LOOK_DONE_MS = 1_300L
        const val BEFORE_LOOK_MS = 200L
        const val SETUPS = 3
        const val ROUNDS = 8
        const val QUEUE_MS = 100L

        /** The app's second look comes 1 s after a post; with room for a slow emulator. */
        const val SECOND_LOOK_WAIT_MS = 2_000L
        const val POLL_MS = 50L
    }
}
