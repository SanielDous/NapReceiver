package io.github.sanieldous.napreceiver.core.view

/**
 * Paces the updates of one notification that is rewritten often, the ongoing notification of
 * monitoring (F11, section 8.1 "Medienkarte").
 *
 * Android drops an app's updates of a notification it already shows once their rate rises above
 * five per second (`NotificationManagerService`, `mMaxPackageEnqueueRate`), for every notification
 * of the app, not only for the one that is posted too often. The service wrote the ongoing
 * notification on every change of what it shows, up to five times within a few milliseconds, and
 * Android shed updates: the ongoing notification could stand with an old state, and an update of
 * another notification right after, such as the alarm's, could be lost with it.
 *
 * So the same content is never written twice (like the card: "Gleiche Texte werden nicht erneut
 * an die Karte geschickt"), and between two writes lie at least [minGapMs]. What changes in that
 * time is written at its end, the latest content only.
 */
public class NotificationPacer(private val minGapMs: Long) {

    private var written = false
    private var shown: Any? = null
    private var shownAtMs = 0L

    /**
     * How long to wait before writing [content] at [nowMs]: null if it is what stands already,
     * 0 to write it now, otherwise the milliseconds until the gap is over. [stands] says whether
     * the notification is still there, asked only for the same content: one that the user swiped
     * away (Android 14 lets them) is written again, as before, paced like any other. An [urgent]
     * change, rare by its nature, is written at once.
     */
    public fun waitMs(content: Any, nowMs: Long, urgent: Boolean = false, stands: () -> Boolean = { true }): Long? = when {
        !written -> 0L
        content == shown && stands() -> null
        urgent -> 0L
        else -> (shownAtMs + minGapMs - nowMs).coerceAtLeast(0L)
    }

    /**
     * [content] was written at [nowMs]. A write outside of [waitMs], such as the one with which
     * the service goes in front, passes null: it counts for the gap, and any content differs from it.
     */
    public fun wrote(content: Any?, nowMs: Long) {
        written = true
        shown = content
        shownAtMs = nowMs
    }
}
