package io.github.sanieldous.napreceiver.core.alarm

/**
 * F23, the check of the alarm tone (issue #261): a new start of the tone must never silence the
 * alarm. Whether a tone plays is read from its player, and that reading can be wrong; a new tone
 * object can exist and still not sound. So a new tone is only a candidate: the old one is left
 * alone while the candidate starts, and only when the candidate is seen playing a moment later
 * does it take over and the old one stop. A candidate that does not play is dropped, and the old
 * tone is told to play again.
 *
 * [T] is the caller's tone; [Tones] reads and steers it. Plain state, one instance per alarm.
 */
public class ToneHandover<T : Any>(private val tones: Tones<T>) {

    /** How the caller's tones are read and steered. */
    public interface Tones<T> {
        public fun isPlaying(tone: T): Boolean

        public fun stop(tone: T)

        /** Asks a tone that may have stopped to play again, at full volume. */
        public fun playAgain(tone: T)
    }

    /** The tone that counts for the alarm; null if none ever started. */
    public var current: T? = null
        private set

    /** A new tone that started beside [current] and is not yet seen playing. */
    public var candidate: T? = null
        private set

    /** The alarm began with [tone], or with none. */
    public fun begin(tone: T?) {
        candidate?.let(tones::stop)
        candidate = null
        current = tone
    }

    /**
     * A new start of the tone produced [fresh], or nothing. The old tone is not touched while a
     * candidate starts; without a candidate it is asked to play again.
     */
    public fun offer(fresh: T?) {
        candidate?.let(tones::stop)
        candidate = fresh
        if (fresh == null) current?.let(tones::playAgain)
        // There is nothing to keep: the new tone is the only one, and it counts at once.
        if (current == null && fresh != null) {
            current = fresh
            candidate = null
        }
    }

    /**
     * Settles a candidate at the next check and says whether the alarm's tone plays now. A
     * candidate that plays takes over (the old tone stops, [handedOver] is true); one that does not
     * is stopped, and the old tone, untouched until now, is asked to play again.
     */
    public fun settle(): Settled<T> {
        val fresh = candidate
        var handedOver = false
        if (fresh != null) {
            candidate = null
            if (tones.isPlaying(fresh)) {
                current?.let(tones::stop)
                current = fresh
                handedOver = true
            } else {
                tones.stop(fresh)
                current?.let(tones::playAgain)
            }
        }
        val playing = current?.let(tones::isPlaying) ?: false
        return Settled(playing = playing, handedOver = handedOver, current = current)
    }

    /** The alarm ends: every tone stops. */
    public fun stopAll() {
        candidate?.let(tones::stop)
        candidate = null
        current?.let(tones::stop)
        current = null
    }

    /** What [settle] found. */
    public data class Settled<T>(val playing: Boolean, val handedOver: Boolean, val current: T?)
}
