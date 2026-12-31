package io.github.sanieldous.napreceiver

import android.os.SystemClock
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.LevelMeter

/**
 * F8a, issue #242: watches that the test tone of the camera keeps arriving without a gap, for the
 * tests of picture-in-picture. [check] is called at every poll of a test: the tone must be at its
 * level, and sound must have arrived within every second. [assertNeverRanDry] says whether the
 * sound output ran dry since the watch began; the line comes only with the detailed log (the
 * tests switch it on with the setting). It compares the newest such line, which carries the time
 * to the millisecond, not their number: the details of the log live in a ring of 1000 lines, so old
 * lines can go while new ones come. A failure says what the network did ([NetworkSpan]): a gap
 * around a Wi-Fi scan of the emulator, or a finding. The limit of a second stands either way.
 */
internal class SoundWatch(private val meter: LevelMeter, private val relay: TcpRelay) {
    private var buffers = meter.totalBuffers
    private var checkedAt = SystemClock.elapsedRealtime()
    private val dryBefore = lastDryLine()
    private val whole = NetworkSpan.begin(relay)

    init {
        meter.probeHz = TONE_HZ
    }

    fun check(what: String) {
        val level = meter.probeDbfs
        if (level !in TONE_LEVEL_DBFS) throw AssertionError("$what: the test tone is at $level dBFS\n${DiagnosticLog.text()}")
        val now = SystemClock.elapsedRealtime()
        if (now - checkedAt >= SECOND_MS) {
            val count = meter.totalBuffers
            if (count <= buffers) {
                val network = NetworkSpan.begin(relay, backMs = now - checkedAt).end(SILENT_PAUSE_MS)
                throw AssertionError("$what: no sound for ${now - checkedAt} ms; $network\n${DiagnosticLog.text()}")
            }
            buffers = count
            checkedAt = now
        }
    }

    fun assertNeverRanDry(what: String) {
        val dry = lastDryLine()
        if (dry != null && dry != dryBefore) {
            throw AssertionError("$what: the sound output ran dry; since the watch began: ${whole.end(DRY_PAUSE_MS)}\n${DiagnosticLog.text()}")
        }
    }

    companion object {
        private const val TONE_HZ = 1000.0

        /** ffmpeg's sine source has an amplitude of 1/8, which is -18 dBFS. */
        private val TONE_LEVEL_DBFS = -24.0..-12.0
        private const val SECOND_MS = 1_000L

        /** A second without sound is explained only by a wait for the camera of about that length. */
        const val SILENT_PAUSE_MS = 700L

        /** A fresh session holds 250 ms of sound at the least (F5), so a shorter wait runs nothing dry. */
        const val DRY_PAUSE_MS = 250L

        private fun lastDryLine(): String? = DiagnosticLog.text().lines().lastOrNull { "sound output ran dry" in it }
    }
}
