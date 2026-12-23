package io.github.sanieldous.napreceiver.core.view

/**
 * The checks after notifications were moved from a channel that is to be deleted (issue #93,
 * issue #275), for keys [K] of notifications (tag and id).
 *
 * A move is an update, which Android may drop; deleting the channel would then take the
 * notification away. So the channel goes only once nothing of the app stands on it any more, and
 * what is still there is moved once more. Two rules keep that from doing harm:
 * - one chain of checks at a time: a second start while one runs (the app's screen and the
 *   service both start within a second) neither moves again nor starts a second chain;
 * - a notification the app took away since the move began is never moved again, though it may
 *   still be listed for a moment (Android removes it asynchronously): it must not come back.
 */
public class ChannelMove<K> {

    /** What a check decides. */
    public sealed interface Step {
        /** Nothing of the app is left on the old channel: delete it. */
        public data object Delete : Step

        /** Move these once more and check again. */
        public data class MoveAgain<K>(val keys: List<K>) : Step

        /** Still there after the last check: keep the channel until the next start. */
        public data object Keep : Step
    }

    private var running = false
    private val taken = HashSet<K>()

    /** Whether a chain of checks runs. */
    public val pending: Boolean
        @Synchronized get() = running

    /** Starts a chain; false if one runs already, and then nothing is to be moved. */
    @Synchronized
    public fun begin(): Boolean {
        if (running) return false
        running = true
        taken.clear()
        return true
    }

    /** The app took [key] away. Counts only while a chain runs. */
    @Synchronized
    public fun cancelled(key: K) {
        if (running) taken += key
    }

    /** Decides at a check what to do with [left], still on the old channel; [last] is the last check. */
    @Synchronized
    public fun check(left: List<K>, last: Boolean): Step {
        val shown = left.filterNot { it in taken }
        return when {
            shown.isEmpty() -> end(Step.Delete)
            !last -> Step.MoveAgain(shown)
            else -> end(Step.Keep)
        }
    }

    /** Ends the chain without a check, as when the old channel is gone. */
    @Synchronized
    public fun end() {
        running = false
        taken.clear()
    }

    private fun end(step: Step): Step {
        end()
        return step
    }
}
