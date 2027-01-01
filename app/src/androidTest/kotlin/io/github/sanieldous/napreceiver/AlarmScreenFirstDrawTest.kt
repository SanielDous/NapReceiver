package io.github.sanieldous.napreceiver

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.playback.Interruption
import io.github.sanieldous.napreceiver.playback.MonitorMode
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * F24, issue #425: the alarm screen never closes itself before its first draw. [AlarmScreenCloseE2eTest]
 * leaves the order of the two to Android; here it is certain: the test cancels the draws of the screen's
 * window, as Android does while the surface is not ready, until everything the first composition
 * started has had its turn on the main thread. Without the wait of the app the screen is finishing by
 * then, every time (the fault `alarm-screen-closes-at-once` of the big run).
 *
 * The screen is opened directly on the unlocked phone, without monitoring or a camera. No compose
 * rule: the screen's loop runs on the real clock.
 */
@RunWith(AndroidJUnit4::class)
class AlarmScreenFirstDrawTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val main = Handler(Looper.getMainLooper())
    private var callback: ActivityLifecycleCallback? = null

    @Before
    fun setUp() {
        Phone.screenOnAndUnlocked()
        assertEquals("no monitoring runs", WatchdogState.OFF, MonitorMode.state)
        instrumentation.runOnMainSync {
            MonitorMode.alarmSounding = false
            MonitorMode.testAlarmSounding = false
        }
        assertFalse("no notice that monitoring ended is shown", Interruption.endedShown(context))
    }

    @After
    fun tearDown() {
        callback?.let { cb -> instrumentation.runOnMainSync { ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(cb) } }
        main.removeCallbacksAndMessages(null)
        Phone.finishAll(AlarmActivity::class.java)
    }

    /** What happened to the one alarm screen of a test. Written on the main thread; times of `elapsedRealtime`, 0 = not seen. */
    private class Seen {
        @Volatile var activity: Activity? = null
        @Volatile var firstPassAt = 0L
        @Volatile var passes = 0
        @Volatile var firstDrawAt = 0L
        @Volatile var finishingAtFirstDraw = false
        @Volatile var finishingAt = 0L
        @Volatile var destroyedAt = 0L

        private fun rel(at: Long) = if (at == 0L) "-" else "+${at - firstPassAt}"

        override fun toString() = "ms after the first pass: first draw ${rel(firstDrawAt)}, finishing seen ${rel(finishingAt)}, " +
            "destroyed ${rel(destroyedAt)}; passes without a draw $passes"
    }

    @Test
    fun anAlarmThatIsOverClosesTheScreenOnlyAfterItsFirstDraw() =
        closesOnlyAfterTheFirstDraw(Intent(context, AlarmActivity::class.java))

    /** F41: the other branch of the screen's loop; the notice it shows is gone already. */
    @Test
    fun anEndedNoticeThatIsGoneClosesTheScreenOnlyAfterItsFirstDraw() = closesOnlyAfterTheFirstDraw(endedScreen())

    private fun closesOnlyAfterTheFirstDraw(intent: Intent) {
        val seen = open(intent) { heldMs -> passes >= HOLD_PASSES && heldMs >= HOLD_MS }
        Phone.waitFor("the screen closes by itself ($seen)", CLOSE_MS) { seen.finishingAt != 0L }
        // A screen that finished early may still draw: the order decides, not that it drew.
        Phone.waitFor("the screen is gone", CLOSE_MS) { seen.destroyedAt != 0L }
        Log.i(TAG, seen.toString())
        // The order first: a screen that finished early may be gone before the last of the passes.
        assertTrue("finished before its first draw ($seen)", seen.firstDrawAt != 0L && !seen.finishingAtFirstDraw)
        assertTrue("the draw was held back ($seen)", seen.passes >= HOLD_PASSES)
    }

    /** The display is off again, for example: the screen must not wait for a draw that never comes. */
    @Test
    fun aScreenThatNeverDrawsClosesByTheLimit() {
        val seen = open(Intent(context, AlarmActivity::class.java)) { false }
        Phone.waitFor("a screen that never draws closes", CLOSE_MS) { seen.finishingAt != 0L }
        Phone.waitFor("the screen is gone", GONE_MS) { seen.destroyedAt != 0L }
        Log.i(TAG, seen.toString())
        assertEquals("it never drew ($seen)", 0L, seen.firstDrawAt)
        val waited = seen.finishingAt - seen.firstPassAt
        assertTrue("closed about ${FirstDraw.LIMIT_MS} ms after it was composed ($seen)", waited <= FirstDraw.LIMIT_MS + SLOW_MS)
    }

    /** The button finishes the screen itself: it does not wait for the draw. */
    @Test
    fun acknowledgingClosesTheScreenDuringTheWait() {
        val tapped = AtomicReference<Pair<Boolean, Boolean>?>(null)
        // From the second pass on the main thread, so a frame after the wait began, however slow the
        // test's own thread is: the limit of the wait is far away then.
        val seen = open(endedScreen()) {
            if (passes == TAP_PASS) {
                main.post {
                    val activity = checkNotNull(activity)
                    acknowledgeButton(activity.window.decorView)?.let { click ->
                        val before = activity.isFinishing
                        click()
                        tapped.set(before to activity.isFinishing)
                    }
                }
            }
            false
        }
        Phone.waitFor("the button is there and tapped", CLOSE_MS) { tapped.get() != null }
        val (before, after) = checkNotNull(tapped.get())
        Log.i(TAG, seen.toString())
        assertFalse("the screen still waited for its first draw ($seen)", before)
        assertTrue("acknowledging closed the screen at once ($seen)", after)
        Phone.waitFor("the screen is gone", GONE_MS) { seen.destroyedAt != 0L }
    }

    private fun endedScreen() = AlarmActivity.endedIntent(context, "Title", "Text")

    /**
     * Opens the alarm screen with [intent] and cancels every draw of its window until [mayDraw] says
     * so, asked on each pass, on the main thread, with the ms since the first.
     */
    private fun open(intent: Intent, mayDraw: Seen.(heldMs: Long) -> Boolean): Seen {
        val seen = Seen()
        val cb = ActivityLifecycleCallback { activity, stage ->
            if (activity !is AlarmActivity) return@ActivityLifecycleCallback
            if (stage == Stage.CREATED && seen.activity == null) {
                seen.activity = activity
                watch(seen, activity, mayDraw)
            }
            if (stage == Stage.DESTROYED && activity === seen.activity) seen.destroyedAt = SystemClock.elapsedRealtime()
        }
        callback = cb
        instrumentation.runOnMainSync { ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(cb) }
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        Phone.waitFor("the alarm screen opens", GONE_MS) { seen.firstPassAt != 0L }
        return seen
    }

    private fun watch(seen: Seen, activity: Activity, mayDraw: Seen.(Long) -> Boolean) {
        val observer = activity.window.decorView.viewTreeObserver
        // Android asks before each draw; "false" cancels it and brings another pass.
        observer.addOnPreDrawListener(
            ViewTreeObserver.OnPreDrawListener {
                val now = SystemClock.elapsedRealtime()
                if (seen.firstPassAt == 0L) seen.firstPassAt = now
                if (seen.firstDrawAt != 0L || seen.mayDraw(now - seen.firstPassAt)) return@OnPreDrawListener true
                seen.passes++
                false
            },
        )
        observer.addOnDrawListener {
            if (seen.firstDrawAt == 0L) {
                seen.finishingAtFirstDraw = activity.isFinishing
                seen.firstDrawAt = SystemClock.elapsedRealtime()
            }
        }
        main.post(
            object : Runnable {
                override fun run() {
                    if (activity.isFinishing) seen.finishingAt = SystemClock.elapsedRealtime() else main.postDelayed(this, FINISH_POLL_MS)
                }
            },
        )
    }

    /** The click of "Acknowledge alarm", as TalkBack makes it, or null while the button is not composed. */
    private fun acknowledgeButton(view: View): (() -> Unit)? = when (view) {
        is ViewRootForTest ->
            view.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
                .firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == "alarm_acknowledge" }
                ?.config?.getOrNull(SemanticsActions.OnClick)?.action?.let { action -> { action() } }
        is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { acknowledgeButton(view.getChildAt(it)) }
        else -> null
    }

    private companion object {
        const val TAG = "AlarmScreenFirstDraw"

        /**
         * Passes of the main thread, and time, in which the composition's effects have run: what it
         * posted comes before the next pass. Few passes, so that also slow ones stay under [FirstDraw.LIMIT_MS].
         */
        const val HOLD_PASSES = 3
        const val HOLD_MS = 200L

        /** The cancelled pass after which the button is tapped. */
        const val TAP_PASS = 2

        /** What a slow emulator may add to the limit. */
        const val SLOW_MS = 1_500L
        const val CLOSE_MS = 10_000L

        /** Android takes a screen that never drew away later than one it showed. */
        const val GONE_MS = 20_000L
        const val FINISH_POLL_MS = 5L
    }
}
