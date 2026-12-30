package io.github.sanieldous.napreceiver.core.watchdog

/**
 * Issue #312 (decision of 23.12.2026): since when the player has sound of the camera it does not
 * play, for [WatchdogEvent.PlayerHeld]. Judged by what arrives, not by the player's own word: the
 * readiness of Media3's audio renderer stays true while its output runs dry (review of PR #364), so
 * it cannot tell a quiet camera from a stuck player.
 *
 * Two signs, the earlier counts:
 * - The camera's sound packets keep arriving: the newest is younger than [gapMs] at each tick, from
 *   the first tick at which that held. A camera that sends nothing in a quiet room (F19a) sends no
 *   sound packets, so it holds nothing. One that sends sparse packets in silence (AMR sends a
 *   silence descriptor every 160 ms, Opus with DTX a frame every 400 ms) holds them, but a healthy
 *   decoder turns each into sound (comfort noise or silence), which the watchdog counts; it holds
 *   nothing either. A stray packet now and then (a gap of [gapMs] or more) is no flow.
 * - The playback thread stands still: it has not carried out a probe of the app since
 *   [threadLateSinceMs]. Then nothing is decoded, whatever the camera sends, also for a quiet one.
 *
 * The watchdog counts a hold only while the stream is connected, and from the later of its start
 * and the last decoded sound. Not thread-safe: one thread, once a tick.
 */
public class HeldSound(private val gapMs: Long = WatchdogConfig().maxHealthyGap.inWholeMilliseconds) {

    /** Since when the camera's sound packets keep arriving, at the last tick; null while they do not. */
    public var arrivingSinceMs: Long? = null
        private set

    /** Since when the playback thread owed an answer at the last tick; null while it did not. For the log. */
    public var threadLateSinceMs: Long? = null
        private set

    /**
     * Once a tick: [lastSoundPacketAtMs] is when the newest sound packet of the current session
     * arrived (null before its first; a new session starts with null), [threadLateSinceMs] since
     * when the playback thread owes an answer, null while it does not. Gives the start of the hold,
     * null while there is none.
     */
    public fun tick(nowMs: Long, lastSoundPacketAtMs: Long?, threadLateSinceMs: Long?): Long? {
        val arriving = lastSoundPacketAtMs != null && nowMs - lastSoundPacketAtMs < gapMs
        arrivingSinceMs = if (arriving) arrivingSinceMs ?: nowMs else null
        this.threadLateSinceMs = threadLateSinceMs
        return listOfNotNull(arrivingSinceMs, threadLateSinceMs).minOrNull()
    }
}
