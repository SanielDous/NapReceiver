package io.github.sanieldous.napreceiver

import android.os.SystemClock

/**
 * Whether a gap in the sound came from the emulator's Wi-Fi: a Wi-Fi scan completed (Android's log)
 * and, around it, no byte of the camera reached the [TcpRelay], which runs on the phone in front of
 * the app. A scan can lose a segment on the virtual Wi-Fi, and what follows waits for its repetition
 * (`e2e/quiet-emulator.sh`, "Wi-Fi scans"). Only both together name the environment: when the
 * relay's reads went on while the sound stopped, the gap is a finding about the app. It names a
 * failure and never turns one green.
 *
 * TCPOFOQueue in /proc/net/netstat counts the segments TCP put aside out of order, the mark of a
 * lost one; it is told where [begin] was asked for it.
 */
internal class NetworkSpan private constructor(
    private val relay: TcpRelay,
    private val startedAtMs: Long,
    private val outOfOrder: Long?,
) {
    /**
     * What the network did since the span began. [leastPauseMs]: a pause of the relay's reads from
     * the camera shorter than this does not explain the gap.
     */
    fun end(leastPauseMs: Long): String {
        // The two clocks: the log carries the wall clock, the relay the time since boot.
        val toElapsed = SystemClock.elapsedRealtime() - System.currentTimeMillis()
        val scans = completedScans().map { it + toElapsed }.filter { it >= startedAtMs - AROUND_MS }
        val pauses = relay.readPauses(startedAtMs)
        val longest = pauses.maxByOrNull { it.lastsMs }
        val rose = outOfOrder?.let { before -> outOfOrderSegments()?.let { it - before } }
        val figures = "Wi-Fi scans completed ${scans.size}, the relay's longest wait for the camera ${longest?.lastsMs ?: 0} ms" +
            (rose?.let { ", TCPOFOQueue rose by $it" } ?: "")
        return "$figures: " + if (explainsAGap(pauses, scans, leastPauseMs)) {
            ENVIRONMENT
        } else {
            "no lost packet around a Wi-Fi scan, so a finding"
        }
    }

    companion object {
        /** verdict.py of the big run looks for these words (GAP_AROUND_SCAN). */
        const val ENVIRONMENT = "environment: the camera's data stopped on the emulator's Wi-Fi around a scan"

        /** A scan counts for a pause from this long before its beginning to this long after its end. */
        private const val AROUND_MS = 1_000L

        /**
         * A span from [backMs] ago, for a gap that began before it was noticed; [withSegments] also
         * counts the segments out of order from now on, which costs a shell command.
         */
        fun begin(relay: TcpRelay, backMs: Long = 0, withSegments: Boolean = false) =
            NetworkSpan(relay, SystemClock.elapsedRealtime() - backMs, if (withSegments) outOfOrderSegments() else null)

        fun explainsAGap(pauses: List<TcpRelay.ReadPause>, scansAtMs: List<Long>, leastPauseMs: Long): Boolean =
            pauses.any { pause ->
                pause.lastsMs >= leastPauseMs && scansAtMs.any { it in pause.fromMs - AROUND_MS..pause.toMs + AROUND_MS }
            }

        /** The scans Android's log says completed, on the wall clock. */
        fun completedScans(): List<Long> =
            Phone.shell("logcat -d -v epoch -s WifiNative:D").lines()
                .filter { "Scan result ready" in it }
                .mapNotNull { it.trim().substringBefore(' ').toDoubleOrNull()?.times(1_000)?.toLong() }

        private fun outOfOrderSegments(): Long? {
            val rows = Phone.shell("cat /proc/net/netstat").lines().filter { it.startsWith("TcpExt:") }
            if (rows.size < 2) return null
            val index = rows[0].split(' ').indexOf("TCPOFOQueue")
            return rows[1].split(' ').getOrNull(index)?.toLongOrNull()
        }
    }
}
