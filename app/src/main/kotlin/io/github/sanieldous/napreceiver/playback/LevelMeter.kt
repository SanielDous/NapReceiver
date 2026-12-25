package io.github.sanieldous.napreceiver.playback

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import io.github.sanieldous.napreceiver.core.audio.AudioLevel
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * F30: measures the level of the decoded audio before it reaches the speaker. Besides the level
 * display this is the "audio progress" signal of the watchdog (F19), and it shows whether a
 * camera sends real microphone sound or only digital silence (e.g. in a privacy mode).
 */
@OptIn(UnstableApi::class)
class LevelMeter : TeeAudioProcessor.AudioBufferSink {

    /**
     * [constantPercent] is the share of buffers in which every sample has the same value, the
     * candidate sign of a switched off microphone (issue #16). [lowestSample] and [highestSample]
     * are the extreme sample values of the period.
     */
    data class Summary(
        val buffers: Int,
        val averageDbfs: Int,
        val minDbfs: Int,
        val maxDbfs: Int,
        val constantPercent: Int,
        val lowestSample: Int,
        val highestSample: Int,
    )

    /** Level of the most recent buffer, for the screen. */
    @Volatile
    var currentDbfs: Double = AudioLevel.SILENCE_DBFS
        private set

    /** Counts every decoded buffer, of all sessions. */
    @Volatile
    var totalBuffers: Int = 0
        private set

    /** The session of the player that [sessionBuffers] counts for; see [beginSession]. */
    @Volatile
    var session: Int = 0
        private set

    /**
     * Counts the decoded buffers of [session]. A growing value is the "audio progress" of the
     * watchdog (F19).
     */
    @Volatile
    var sessionBuffers: Int = 0
        private set

    /**
     * Starts counting for session [id]. Called on the playback thread, which also hands the
     * buffers over, after the player stopped the previous session: every buffer counted from then
     * on belongs to the new one. The count is reset before the session is named, so the session
     * is never seen with the count of the previous one.
     */
    fun beginSession(id: Int) {
        sessionSamples = 0
        sessionBuffers = 0
        firstBufferAtMs = 0
        session = id
    }

    /**
     * N3, issue #301: the 16-bit samples of [session] that passed, over all channels. With
     * [samplesPerSecond], how much sound of the session reached the speaker's path ([sessionSoundMs]).
     */
    @Volatile
    private var sessionSamples: Long = 0

    /**
     * N3, issue #301: how much sound of [session] passed here, in ms of media; null for a format
     * whose samples are not counted. It runs ahead of what was heard by the audio track's buffer.
     */
    fun sessionSoundMs(): Long? {
        val rate = samplesPerSecond
        if (encoding != C.ENCODING_PCM_16BIT || rate <= 0) return null
        return sessionSamples * 1_000 / rate
    }

    /**
     * When the first buffer of [session] was decoded, in [SystemClock.elapsedRealtime], 0 before.
     * For the log of a change of mode (review of PR 110, item 5).
     */
    @Volatile
    var firstBufferAtMs: Long = 0
        private set

    /**
     * T2: frequency whose level is measured besides the overall level, 0 for none. The end-to-end
     * tests set it to the frequency of their test tone.
     */
    @Volatile
    var probeHz: Double = 0.0

    /** Level of [probeHz] in the most recent buffer. */
    @Volatile
    var probeDbfs: Double = AudioLevel.SILENCE_DBFS
        private set

    /**
     * True while the level of the current format can be measured. Other formats are counted as
     * audio progress only, and nothing can be said about silence.
     */
    val measurable: Boolean
        get() = encoding == C.ENCODING_PCM_16BIT

    @Volatile
    private var encoding = C.ENCODING_INVALID
    @Volatile
    private var samplesPerSecond = 0
    private var loudest = Double.NEGATIVE_INFINITY
    private var samples = ShortArray(0)

    private val lock = Any()
    private var buffers = 0
    private var constant = 0
    private var lowest = Int.MAX_VALUE
    private var highest = Int.MIN_VALUE
    private var sum = 0.0
    private var min = 0.0
    private var max = AudioLevel.SILENCE_DBFS

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        this.encoding = encoding
        // Channels are interleaved. Counting them into the rate keeps the tone detection right
        // as long as all channels carry the same signal, which holds for a mono camera.
        samplesPerSecond = sampleRateHz * channelCount
    }

    override fun handleBuffer(buffer: ByteBuffer) {
        totalBuffers++
        // The time of the first buffer before the count: whoever sees a buffer sees its time too.
        if (sessionBuffers == 0) firstBufferAtMs = SystemClock.elapsedRealtime()
        sessionBuffers++
        if (encoding != C.ENCODING_PCM_16BIT) return
        val shorts = buffer.order(ByteOrder.nativeOrder()).asShortBuffer()
        val count = shorts.remaining()
        if (count == 0) return
        sessionSamples += count
        if (samples.size < count) samples = ShortArray(count)
        shorts.get(samples, 0, count)
        val level = AudioLevel.rmsDbfs(samples, 0, count)
        var low = samples[0].toInt()
        var high = low
        for (i in 1 until count) {
            val sample = samples[i].toInt()
            if (sample < low) low = sample
            if (sample > high) high = sample
        }
        currentDbfs = level
        val probe = probeHz
        if (probe > 0 && samplesPerSecond > 0) {
            probeDbfs = AudioLevel.toneDbfs(samples, samplesPerSecond, probe, 0, count)
        }
        synchronized(lock) {
            buffers++
            if (low == high) constant++
            if (low < lowest) lowest = low
            if (high > highest) highest = high
            sum += level
            if (level > loudest) loudest = level
            if (level < min) min = level
            if (level > max) max = level
        }
    }

    /**
     * F29a: loudest level since the previous call, `null` if nothing was measured. It has its own
     * period, independent of [takeSummary].
     */
    fun takeLoudestDbfs(): Double? = synchronized(lock) {
        val result = loudest.takeIf { it != Double.NEGATIVE_INFINITY }
        loudest = Double.NEGATIVE_INFINITY
        result
    }

    /** Returns the statistics since the last call and starts a new period. */
    fun takeSummary(): Summary = synchronized(lock) {
        val summary = if (buffers == 0) {
            Summary(0, 0, 0, 0, 0, 0, 0)
        } else {
            Summary(
                buffers,
                (sum / buffers).toInt(),
                min.toInt(),
                max.toInt(),
                constant * 100 / buffers,
                lowest,
                highest,
            )
        }
        buffers = 0
        constant = 0
        lowest = Int.MAX_VALUE
        highest = Int.MIN_VALUE
        sum = 0.0
        min = 0.0
        max = AudioLevel.SILENCE_DBFS
        summary
    }
}
