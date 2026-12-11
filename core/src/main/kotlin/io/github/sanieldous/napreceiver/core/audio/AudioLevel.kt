package io.github.sanieldous.napreceiver.core.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Level maths on 16-bit PCM. A sine with peak 32768 reads 0 dBFS. */
public object AudioLevel {

    /** Returned for digital silence instead of negative infinity. */
    public const val SILENCE_DBFS: Double = -96.0

    private const val FULL_SCALE = 32768.0
    private val SQRT2 = sqrt(2.0)

    /** Below this a room counts as quiet; the level bars start here. */
    public const val QUIET_DBFS: Double = -60.0

    /** A filled step of the level bar in the notification. */
    public const val BAR_FULL: String = "\u25AE"

    /**
     * An empty step. A hollow rectangle looks like a character the font lacks (issue #82); a low
     * line from the ASCII range is in every font and reads as the empty part of the bar.
     */
    public const val BAR_EMPTY: String = "_"

    /**
     * F30: how many of [steps] steps of a level bar are filled, from [QUIET_DBFS] up to full scale.
     * Sound above the quiet level always fills at least one step, so that "sound arrives" is visible.
     */
    public fun barSteps(dbfs: Double, steps: Int): Int {
        if (steps <= 0 || dbfs.isNaN() || dbfs <= QUIET_DBFS) return 0
        val filled = ((dbfs - QUIET_DBFS) / -QUIET_DBFS * steps).roundToInt()
        return filled.coerceIn(1, steps)
    }

    /** F30: the level bar of the notification, [steps] characters long. */
    public fun bar(dbfs: Double, steps: Int): String {
        val filled = barSteps(dbfs, steps)
        return BAR_FULL.repeat(filled) + BAR_EMPTY.repeat(steps.coerceAtLeast(0) - filled)
    }

    /** F30: how full the level bar in the app is, from 0 at [QUIET_DBFS] to 1 at full scale. */
    public fun barFraction(dbfs: Double): Float =
        if (dbfs.isNaN()) 0f else ((dbfs - QUIET_DBFS) / -QUIET_DBFS).coerceIn(0.0, 1.0).toFloat()

    /** F30: RMS level in dBFS, referenced to a full-scale sine. */
    public fun rmsDbfs(samples: ShortArray, offset: Int = 0, length: Int = samples.size - offset): Double {
        if (length <= 0) return SILENCE_DBFS
        var sum = 0.0
        for (i in offset until offset + length) {
            val s = samples[i].toDouble()
            sum += s * s
        }
        return amplitudeToDbfs(sqrt(sum / length) * SQRT2)
    }

    /**
     * T2: level in dBFS of a single frequency (Goertzel). Used by the end-to-end tests to prove
     * that the known test tone really arrives, without recording the speaker.
     */
    public fun toneDbfs(
        samples: ShortArray,
        sampleRate: Int,
        frequencyHz: Double,
        offset: Int = 0,
        length: Int = samples.size - offset,
    ): Double {
        if (length <= 0) return SILENCE_DBFS
        val coefficient = 2.0 * cos(2.0 * PI * frequencyHz / sampleRate)
        var s1 = 0.0
        var s2 = 0.0
        for (i in offset until offset + length) {
            val s0 = samples[i] + coefficient * s1 - s2
            s2 = s1
            s1 = s0
        }
        val power = s1 * s1 + s2 * s2 - coefficient * s1 * s2
        val amplitude = 2.0 * sqrt(power.coerceAtLeast(0.0)) / length
        return amplitudeToDbfs(amplitude)
    }

    /** F32: amplify in place, clipping instead of wrapping around. */
    public fun applyGain(
        samples: ShortArray,
        gainDb: Double,
        offset: Int = 0,
        length: Int = samples.size - offset,
    ) {
        if (gainDb == 0.0) return
        val factor = 10.0.pow(gainDb / 20.0)
        for (i in offset until offset + length) {
            samples[i] = (samples[i] * factor).roundToInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
        }
    }

    private fun amplitudeToDbfs(amplitude: Double): Double =
        if (amplitude <= 0.0) {
            SILENCE_DBFS
        } else {
            (20.0 * log10(amplitude / FULL_SCALE)).coerceAtLeast(SILENCE_DBFS)
        }
}
