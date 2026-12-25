package io.github.sanieldous.napreceiver

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.math.PI
import kotlin.math.sin

/**
 * The ear at the emulator's speaker (review of the tests, G1): `e2e/host-ear.py` on the runner
 * records what the emulator plays into PulseAudio, behind Android's mixer and its volumes, and
 * answers over a plain TCP connection. The emulator reaches the runner as 10.0.2.2. Only the
 * workflow `audible-sound.yml` starts it (see `e2e/host-ear-setup.sh`), and the big run for its
 * probe of the real delay to the speaker (`EarDelayProbeTest`, started by `e2e/big-run/suite.sh`).
 */
internal object HostEar {

    /** What the ear heard in one recording, in dBFS; -120 is digital silence. See host-ear.py. */
    data class Heard(
        val rmsDbfs: Double,
        val toneDbfs: Double,
        val controlDbfs: Double,
        val otherDbfs: Double,
        val quietestDbfs: Double,
        val loudestDbfs: Double,
        val peak: Int,
        val atS: Double,
        /** The level of each quarter second, in order. */
        val quartersDbfs: List<Double> = emptyList(),
        /** The span of the recording on the phone's clock (ms since the epoch), for the driver's log. */
        val fromMs: Long = 0,
        val toMs: Long = 0,
    ) {
        /** The camera's 1000 Hz test tone stands clearly above everything else at that moment. */
        val toneHeard: Boolean
            get() = toneDbfs >= TONE_AUDIBLE_DBFS && toneDbfs - controlDbfs >= TONE_OVER_CONTROL_DB

        /** Some sound plays, all through the recording: no quarter second is silent. */
        val soundAllThrough: Boolean
            get() = quietestDbfs >= SOUND_AUDIBLE_DBFS

        /** Nothing can be heard: every quarter second is far below anything audible. */
        val silent: Boolean
            get() = loudestDbfs <= SILENT_DBFS

        override fun toString() =
            "heard at ${atS}s: rms $rmsDbfs dBFS, 1000 Hz $toneDbfs, 1500 Hz $controlDbfs, rest $otherDbfs, " +
                "quarter seconds $quietestDbfs..$loudestDbfs, peak $peak"
    }

    private val address: InetSocketAddress by lazy {
        val value = InstrumentationRegistry.getArguments().getString("hostEar") ?: DEFAULT_ADDRESS
        InetSocketAddress(value.substringBeforeLast(':'), value.substringAfterLast(':').toInt())
    }

    /** Records the next [ms] at the speaker and returns what was heard. */
    fun listen(ms: Long = LISTEN_MS): Heard {
        val fromMs = System.currentTimeMillis()
        val answer = JSONObject(ask("listen $ms", ms + ANSWER_MARGIN_MS))
        val toMs = System.currentTimeMillis()
        check(!answer.has("error")) { "the ear answered: ${answer.getString("error")}" }
        return Heard(
            rmsDbfs = answer.getDouble("rmsDbfs"),
            toneDbfs = answer.getDouble("toneDbfs"),
            controlDbfs = answer.getDouble("controlDbfs"),
            otherDbfs = answer.getDouble("otherDbfs"),
            quietestDbfs = answer.getDouble("quietestDbfs"),
            loudestDbfs = answer.getDouble("loudestDbfs"),
            peak = answer.getInt("peak"),
            atS = answer.getDouble("atS"),
            quartersDbfs = answer.optJSONArray("quartersDbfs")?.let { array -> List(array.length()) { array.getDouble(it) } }.orEmpty(),
            fromMs = fromMs,
            toMs = toMs,
        ).also { Log.i(TAG, it.toString()) }
    }

    /** Writes [text] into the marks of the recording, so that a human finds the moment. */
    fun mark(text: String) {
        Log.i(TAG, "mark: $text")
        ask("mark ${text.replace('\n', ' ')}", ANSWER_MARGIN_MS)
    }

    /** Like [mark], and returns the mark's place in the recording (s since the ear started). */
    fun markAt(text: String): Double {
        Log.i(TAG, "mark: $text")
        val answer = ask("mark ${text.replace('\n', ' ')}", ANSWER_MARGIN_MS)
        return answer.removePrefix("ok ").toDoubleOrNull() ?: error("the ear answered the mark with \"$answer\"")
    }

    /** When the camera's 1000 Hz tone stopped after a mark; see "tonestop" in host-ear.py. */
    data class ToneStop(val toneBeforeDbfs: Double, val controlBeforeDbfs: Double, val stopMs: Long?, val file: String) {
        /** The camera's tone was heard in the 500 ms before the mark, by the limits of [Heard.toneHeard]. */
        val toneBefore: Boolean
            get() = toneBeforeDbfs >= TONE_AUDIBLE_DBFS && toneBeforeDbfs - controlBeforeDbfs >= TONE_OVER_CONTROL_DB
    }

    /** Waits until the recording reaches [fromS] + [withinMs] and tells when the camera's tone stopped after [fromS]. */
    fun toneStop(fromS: Double, withinMs: Long): ToneStop {
        val answer = JSONObject(ask("tonestop $fromS $withinMs", withinMs + ANSWER_MARGIN_MS))
        check(!answer.has("error")) { "the ear answered: ${answer.getString("error")}" }
        return ToneStop(
            toneBeforeDbfs = answer.getDouble("toneBeforeDbfs"),
            controlBeforeDbfs = answer.getDouble("controlBeforeDbfs"),
            stopMs = if (answer.isNull("stopMs")) null else answer.getLong("stopMs"),
            file = answer.getString("file"),
        ).also { Log.i(TAG, "tone stop after $fromS s: $it") }
    }

    /**
     * Listens again and again until [condition] holds for one recording, and returns that one.
     * Fails with every recording heard on the way. [sound] says whether the condition waits for
     * a sound (a tone, the alarm) or for silence; which driver errors make the failure a
     * [HostAudioBroken] is in [HostAudioSpans].
     */
    fun waitUntilHeard(what: String, timeoutMs: Long, sound: Boolean = true, condition: (Heard) -> Boolean): Heard {
        val since = System.currentTimeMillis()
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        val heard = mutableListOf<Heard>()
        do {
            val last = listen()
            if (condition(last)) return last
            heard += last
        } while (SystemClock.elapsedRealtime() < deadline)
        val failure = "Timed out after $timeoutMs ms waiting until $what. The ear heard:\n" + heard.joinToString("\n")
        throw missed(failure, since, System.currentTimeMillis(), sound)
    }

    /**
     * Asserts that [heard] holds [condition], a sound the ear must hear. When it does not, the
     * failure is a [HostAudioBroken] only if the driver failed writes inside the span of that
     * recording; without a driver error there it is a finding about the app.
     */
    fun assertSound(what: String, heard: Heard, condition: (Heard) -> Boolean) {
        if (!condition(heard)) throw missed("Not heard: $what: $heard", heard.fromMs, heard.toMs, sound = true)
    }

    /** Asserts that [heard] is silent; see [HostAudioSpans.explainsSoundInSilence] for when a failure is the host's. */
    fun assertSilence(what: String, heard: Heard) {
        if (!heard.silent) throw missed("Not silent: $what: $heard", heard.fromMs, heard.toMs, sound = false)
    }

    private fun missed(failure: String, fromMs: Long, toMs: Long, sound: Boolean): AssertionError {
        val errors = runCatching { driverErrorTimes(fromMs - HostAudioSpans.LOOKBACK_MS, toMs) }.getOrElse {
            return AssertionError("$failure (the driver's log could not be read: $it)")
        }
        val inSpan = errors.count { it in fromMs..toMs }
        val host = if (sound) {
            HostAudioSpans.explainsMissedSound(errors, fromMs, toMs)
        } else {
            HostAudioSpans.explainsSoundInSilence(errors, fromMs, toMs)
        }
        return if (host) {
            val why = if (sound) {
                "so its speaker played nothing whatever the app did"
            } else {
                "a failure that began before this span, during which the broken device plays stale sound late"
            }
            HostAudioBroken(
                "$HOST_AUDIO_BROKEN: the emulator's audio driver failed $inSpan writes (\"pcm_writei failed\") while the ear " +
                    "listened, $why; not a finding about the app. $failure",
            )
        } else {
            AssertionError("$failure\nThe emulator's audio driver reported $inSpan write errors in that span.")
        }
    }

    /**
     * Whether the emulator's own audio driver failed meanwhile: the guest's audio HAL then logs
     * "pcm_writei failed" and the speaker plays nothing, whatever the app does (runs of #272).
     */
    fun driverErrorsSince(sinceMs: Long): String {
        val errors = driverErrorCount(sinceMs, System.currentTimeMillis())
        return if (errors == 0) {
            "The emulator's audio driver reported no write error meanwhile."
        } else {
            "The emulator's audio driver reported $errors write errors meanwhile (\"pcm_writei failed\"): " +
                "its speaker failed, the app may not be at fault."
        }
    }

    /** How often the emulator's audio driver failed a write between [fromMs] and [toMs] (wall clock). */
    fun driverErrorCount(fromMs: Long, toMs: Long): Int = driverErrorTimes(fromMs, toMs).size

    /** When the emulator's audio driver failed a write between [fromMs] and [toMs], in ms of the wall clock. */
    fun driverErrorTimes(fromMs: Long, toMs: Long): List<Long> {
        val seconds = "%d.%03d".format(fromMs / 1000, fromMs % 1000)
        val log = shell("logcat -d -v epoch -T $seconds -s $DRIVER_TAG")
        // "-v epoch": each line starts with the time in seconds, e.g. "1766469702.716  458  4699 W ...".
        return log.lines().filter { "pcm_writei failed" in it }
            .mapNotNull { line -> line.trim().substringBefore(' ').toDoubleOrNull()?.let { (it * 1000).toLong() } }
            .filter { it in fromMs..toMs }
    }

    /**
     * Waits until the emulator's speaker plays steadily: a tone of the test itself on the media
     * stream is heard in [STEADY_SECONDS] seconds in a row, without a write error of the audio
     * driver. In the first minutes after boot the emulator is busy with itself, and its audio
     * driver fails now and then for half a minute ("pcm_writei failed", the speaker silent): the
     * runs of #272 failed only then, in their first round. Measuring starts once the instrument
     * works; if it never does, the failure says so, and no test blames the app.
     *
     * [whilePlaying] runs once the speaker is steady, while the test's tone still plays, so that
     * the output stream stays open into what it starts (the ear probe starts the app's player
     * there): a stream that closes and opens again can find the driver failed anew.
     */
    fun waitUntilTheSpeakerIsSteady(
        context: Context,
        seconds: Int = STEADY_SECONDS,
        settleMs: Long = SETTLE_MS,
        whilePlaying: () -> Unit = {},
    ) {
        val audio = context.getSystemService(AudioManager::class.java)
        val volumeBefore = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC), 0)
        val track = testTone()
        val deadline = SystemClock.elapsedRealtime() + settleMs
        var steady = 0
        var failures = 0
        var last: Heard? = null
        var errors = ""
        try {
            mark("waiting until the speaker is steady for $seconds s")
            track.play()
            while (steady < seconds && SystemClock.elapsedRealtime() < deadline) {
                val since = System.currentTimeMillis()
                last = listen()
                errors = driverErrorsSince(since)
                if (last.toneHeard && "no write error" in errors) {
                    steady++
                } else {
                    // A failed driver stays failed while its stream is open: let Android close
                    // the stream (standby after 3 s without sound), then try again.
                    steady = 0
                    failures++
                    track.pause()
                    SystemClock.sleep(STANDBY_MS)
                    track.play()
                }
            }
            if (steady >= seconds) whilePlaying()
        } finally {
            track.stop()
            track.release()
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, volumeBefore, 0)
        }
        if (steady < seconds) throw HostAudioBroken(
            "$HOST_AUDIO_BROKEN: the emulator's speaker did not play steadily within $settleMs ms, so nothing can be measured. " +
                "Last heard: $last. $errors",
        )
        mark("the speaker is steady after $failures failed seconds")
    }

    /** One second of the camera's test tone, 1000 Hz at amplitude 1/8, looping on the media stream. */
    fun testTone(): AudioTrack {
        val samples = ShortArray(TONE_RATE) { i ->
            (sin(2 * PI * TONE_HZ * i / TONE_RATE) * Short.MAX_VALUE / 8).toInt().toShort()
        }
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build(),
            )
            .setAudioFormat(
                AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(TONE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(samples.size * 2)
            .build()
            .apply {
                write(samples, 0, samples.size)
                setLoopPoints(0, samples.size, -1)
            }
    }

    /**
     * Connects to the ear, with the tries of [EarConnection]: under load the emulator's network to
     * the host once took more than 5 s to answer a connection (run 51283076681, the runner about
     * 95 % busy while the camera started).
     */
    private fun connect(): Socket =
        EarConnection.connect(CONNECT_TRIES, address.toString(), { Log.w(TAG, it) }) {
            Socket().also { socket ->
                try {
                    socket.connect(address, CONNECT_TIMEOUT_MS)
                } catch (error: java.io.IOException) {
                    socket.close()
                    throw error
                }
            }
        }

    private fun shell(command: String): String =
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command).let { descriptor ->
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes().toString(Charsets.UTF_8) }
        }

    private fun ask(request: String, timeoutMs: Long): String =
        connect().use { socket ->
            socket.soTimeout = timeoutMs.toInt()
            socket.getOutputStream().apply {
                write("$request\n".toByteArray())
                flush()
            }
            socket.getInputStream().bufferedReader().readLine() ?: error("the ear closed the connection on \"$request\"")
        }

    /** The start of every failure that is the emulator's sound and not the app. */
    const val HOST_AUDIO_BROKEN = "Host audio broken"

    private const val TAG = "HostEar"
    private const val DRIVER_TAG = "android.hardware.audio@7.1-impl.ranchu"
    private const val DEFAULT_ADDRESS = "10.0.2.2:8766"
    private const val CONNECT_TIMEOUT_MS = 5_000
    private const val CONNECT_TRIES = 3
    private const val ANSWER_MARGIN_MS = 15_000L
    const val LISTEN_MS = 1_000L
    private const val TONE_RATE = 16_000
    private const val TONE_HZ = 1000.0

    /** The speaker counts as steady after this many good seconds in a row ... */
    private const val STEADY_SECONDS = 20

    /** ... and has this long to get there after boot. */
    private const val SETTLE_MS = 360_000L

    /** Android closes an output stream 3 s after its last sound; with room. */
    private const val STANDBY_MS = 5_000L

    /**
     * The limits of "heard" and "silent". With nothing playing the emulator's speaker gives about
     * -110 dBFS, with an open stream of silence about -100 (never above -98 in run 51194889330);
     * the camera's tone at full media volume comes at about -21, the alarm at its lowest volume
     * step at about -56.
     */
    const val TONE_AUDIBLE_DBFS = -60.0
    const val TONE_OVER_CONTROL_DB = 20.0
    const val SOUND_AUDIBLE_DBFS = -60.0
    const val SILENT_DBFS = -80.0
}

/**
 * A failure of the instrument, not of the app: the ear missed a sound while the emulator's audio
 * driver failed writes inside that listening span ("pcm_writei failed"), or the speaker never
 * played the test's own tone steadily. The message starts with [HostEar.HOST_AUDIO_BROKEN];
 * audible-sound.yml then repeats the class once on a fresh emulator (e2e/host-ear-report.py).
 * A sound missed without a driver error in its span is never one of these.
 */
class HostAudioBroken(message: String) : AssertionError(message)
