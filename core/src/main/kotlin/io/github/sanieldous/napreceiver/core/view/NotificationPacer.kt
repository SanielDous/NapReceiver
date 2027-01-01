package io.github.sanieldous.napreceiver.core.view

/**
 * Paces the updates of one notification that is rewritten often, the ongoing notification of
 * monitoring (F11, section 8.1 "Medienkarte").
 *
 * Android drops an app's updates of a notification it already shows while their rate is above
 * five a second (`NotificationManagerService`, `mMaxPackageEnqueueRate`), for every notification
 * of the app, not only for the one that is posted too often. The rate is an average over the
 * accepted posts of the app (`RateEstimator`): the time between posts, weighted with 0.7 for the
 * old average and 0.3 for the newest gap from Android 15 on, 0.8 and 0.2 before; an update is
 * dropped while 1 / (weighted gap) is above 5. The service wrote the ongoing notification on every
 * change of what it shows, up to five times within a few milliseconds, and Android shed updates:
 * the ongoing notification could stand with an old state, and an update of another notification
 * right after, such as the alarm's, could be lost with it.
 *
 * So the same content is never written twice (like the card: "Gleiche Texte werden nicht erneut
 * an die Karte geschickt"), and between two writes lie at least [minGapMs]. What changes in that
 * time is written at its end, the latest content only. A write that did not wait (urgent, or the
 * one with which the service goes in front) can itself be shed, which the app cannot see; its
 * content is written once more at the end of the gap even if nothing changed.
 */
public class NotificationPacer(private val minGapMs: Long) {

    private var written = false
    private var shown: Any? = null
    private var shownAtMs = 0L
    private var rewriteDue = false

    /**
     * How long to wait before writing [content] at [nowMs]: null if it is what stands already,
     * 0 to write it now, otherwise the milliseconds until the gap is over. [stands] says whether
     * the notification is still there, asked only for the same content: one that the user swiped
     * away (Android 14 lets them) is written again, paced like any other. An [urgent] change,
     * rare by its nature, is written at once.
     */
    public fun waitMs(content: Any, nowMs: Long, urgent: Boolean = false, stands: () -> Boolean = { true }): Long? {
        val gapLeft = (shownAtMs + minGapMs - nowMs).coerceAtLeast(0L)
        return when {
            !written -> 0L
            content == shown -> if (rewriteDue || !stands()) gapLeft else null
            urgent -> 0L
            else -> gapLeft
        }
    }

    /**
     * [content] was written at [nowMs]. [unpaced] says it did not wait for the gap: then the same
     * content is due once more at the end of the gap (see the class).
     */
    public fun wrote(content: Any, nowMs: Long, unpaced: Boolean = false) {
        written = true
        shown = content
        shownAtMs = nowMs
        rewriteDue = unpaced
    }
}
