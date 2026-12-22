package io.github.sanieldous.napreceiver

import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Socket

/**
 * The ear at the emulator's speaker (review of the tests, G1): `e2e/host-ear.py` on the runner
 * records what the emulator plays into PulseAudio, behind Android's mixer and its volumes, and
 * answers over a plain TCP connection. The emulator reaches the runner as 10.0.2.2. Only the
 * workflow `audible-sound.yml` starts it; see `e2e/host-ear-setup.sh`.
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
        val answer = JSONObject(ask("listen $ms", ms + ANSWER_MARGIN_MS))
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
        ).also { Log.i(TAG, it.toString()) }
    }

    /** Writes [text] into the marks of the recording, so that a human finds the moment. */
    fun mark(text: String) {
        Log.i(TAG, "mark: $text")
        ask("mark ${text.replace('\n', ' ')}", ANSWER_MARGIN_MS)
    }

    /**
     * Listens again and again until [condition] holds for one recording, and returns that one.
     * Fails with every recording heard on the way.
     */
    fun waitUntilHeard(what: String, timeoutMs: Long, condition: (Heard) -> Boolean): Heard {
        val since = System.currentTimeMillis()
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        val heard = mutableListOf<Heard>()
        do {
            val last = listen()
            if (condition(last)) return last
            heard += last
        } while (SystemClock.elapsedRealtime() < deadline)
        throw AssertionError(
            "Timed out after $timeoutMs ms waiting until $what. ${driverErrorsSince(since)}\nThe ear heard:\n" +
                heard.joinToString("\n"),
        )
    }

    /**
     * Whether the emulator's own audio driver failed meanwhile: the guest's audio HAL then logs
     * "pcm_writei failed" and the speaker plays nothing, whatever the app does (runs of #272).
     */
    fun driverErrorsSince(sinceMs: Long): String {
        val seconds = "%d.%03d".format(sinceMs / 1000, sinceMs % 1000)
        val log = shell("logcat -d -v epoch -T $seconds -s $DRIVER_TAG")
        val errors = log.lines().count { "pcm_writei failed" in it }
        return if (errors == 0) {
            "The emulator's audio driver reported no write error meanwhile."
        } else {
            "The emulator's audio driver reported $errors write errors meanwhile (\"pcm_writei failed\"): " +
                "its speaker failed, the app may not be at fault."
        }
    }

    private fun shell(command: String): String =
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command).let { descriptor ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes().toString(Charsets.UTF_8) }
        }

    private fun ask(request: String, timeoutMs: Long): String =
        Socket().use { socket ->
            socket.connect(address, CONNECT_TIMEOUT_MS)
            socket.soTimeout = timeoutMs.toInt()
            socket.getOutputStream().apply {
                write("$request\n".toByteArray())
                flush()
            }
            socket.getInputStream().bufferedReader().readLine() ?: error("the ear closed the connection on \"$request\"")
        }

    private const val TAG = "HostEar"
    private const val DRIVER_TAG = "android.hardware.audio@7.1-impl.ranchu"
    private const val DEFAULT_ADDRESS = "10.0.2.2:8766"
    private const val CONNECT_TIMEOUT_MS = 5_000
    private const val ANSWER_MARGIN_MS = 15_000L
    const val LISTEN_MS = 1_000L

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
