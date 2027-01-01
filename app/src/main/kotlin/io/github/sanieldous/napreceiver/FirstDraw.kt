package io.github.sanieldous.napreceiver

import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewTreeObserver
import kotlinx.coroutines.CompletableDeferred

/**
 * F24, issue #425: tells when the window of [decor] has begun to draw for the first time. The alarm
 * screen closes itself only then: a `finish()` before the first frame once stayed without effect over
 * the lock screen until the phone was unlocked (issue #350).
 *
 * The content's first composition does not say so. The first pass of a window may measure and lay out
 * without drawing (its surface is not there yet, or a draw was held back), and what the composition
 * started runs before the next pass.
 *
 * Main thread only. Create it in `onCreate`, before the window is attached.
 */
internal class FirstDraw(private val decor: View) {

    private val begun = CompletableDeferred<Unit>()
    private var waiting = false

    init {
        decor.viewTreeObserver.addOnDrawListener(
            object : ViewTreeObserver.OnDrawListener {
                private var seen = false

                override fun onDraw() {
                    if (seen) return
                    seen = true
                    // After this draw pass. A draw listener must not be removed while it is called;
                    // and the view is asked again, because the observer it had before it was attached
                    // was merged into the window's.
                    MAIN.post {
                        decor.viewTreeObserver.takeIf { it.isAlive }?.removeOnDrawListener(this)
                        begun.complete(Unit)
                    }
                }
            },
        )
    }

    /**
     * Returns once the first draw has begun, at once if it has before. A window that does not draw
     * (the display is off again) ends the wait [LIMIT_MS] after the first call: the alarm screen must
     * close all the same. The clock is the main thread's own, and starts only with the composed
     * content, so that a slow start of the app does not use it up.
     */
    suspend fun await() {
        if (Faults.alarmScreenClosesAtOnce) return
        if (!waiting) {
            waiting = true
            MAIN.postDelayed({ begun.complete(Unit) }, LIMIT_MS)
        }
        begun.await()
    }

    companion object {
        /** F24: the screen closes within about a second. */
        const val LIMIT_MS = 1_000L

        private val MAIN = Handler(Looper.getMainLooper())
    }
}
