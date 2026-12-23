package io.github.sanieldous.napreceiver.playback

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import android.os.SystemClock
import io.github.sanieldous.napreceiver.core.alarm.DecodedTone
import io.github.sanieldous.napreceiver.core.alarm.TrackProgress
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicBoolean

/**
 * F23, issue #292: the alarm sound on the app's own output. An [AudioTrack] on the alarm stream
 * (usage alarm, sonification) in streaming mode, fed by a thread of its own that loops over the
 * decoded PCM: after the last byte comes the first, with no end of stream, no stop and no rewind
 * in between, so the loop has no pause. The playback head therefore grows as long as the tone
 * sounds; it stands still when the output is stuck, the track is paused or the thread starves, and
 * [playing] says so (see [TrackProgress]). A stuck output also blocks the thread's writes.
 *
 * [start], [playing], [setVolume], [playAgain] and [stop] on the main thread.
 */
internal class OwnAlarmTrack private constructor(private val track: AudioTrack, private val pcm: AlarmToneCache.Pcm) {

    private val progress = TrackProgress()

    @Volatile
    private var running = true
    private val released = AtomicBoolean(false)
    private val writer = Thread(::writeLoop, "alarm-tone-writer")

    /** Tests: the thread stops feeding the track, which runs dry and stands still while "playing". */
    @Volatile
    var stalledForTests = false

    /** Frames the head grew since the start; for tests and the log. */
    val framesPlayed: Long
        get() = progress.framesPlayed

    /** Reads the playback head; every [TrackProgress.SAMPLE_MS] while the alarm runs. */
    fun sample(nowMs: Long) {
        val head = runCatching { track.playbackHeadPosition }.getOrNull() ?: return
        progress.sample(nowMs, head)
    }

    /** The track plays and its head grew within the last second. */
    fun playing(nowMs: Long): Boolean {
        sample(nowMs)
        val state = runCatching { track.playState }.getOrDefault(AudioTrack.PLAYSTATE_STOPPED)
        return running && state == AudioTrack.PLAYSTATE_PLAYING && progress.advancing(nowMs)
    }

    /** The gain of the tone, on top of the alarm volume of the phone (the ramp, section 14.3). */
    fun setVolume(volume: Float): Boolean = runCatching { track.setVolume(volume) == AudioTrack.SUCCESS }.getOrDefault(false)

    /** A track that may have stopped plays again, at full gain. */
    fun playAgain() {
        setVolume(1f)
        runCatching { if (track.playState != AudioTrack.PLAYSTATE_PLAYING) track.play() }
    }

    /** Tests: as if the output had paused the track; the thread waits, the head stands still. */
    fun pauseForTests() {
        runCatching { track.pause() }
    }

    /** Silences the tone at once (nothing of the buffer plays out) and ends the thread. */
    fun stop() {
        running = false
        runCatching { track.pause() }
        runCatching { track.flush() }
        runCatching { track.stop() }
        writer.interrupt()
        if (!writer.isAlive) release()
    }

    private fun release() {
        if (released.compareAndSet(false, true)) runCatching { track.release() }
    }

    private fun writeLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val frame = pcm.channels * 2
        val chunk = ((pcm.sampleRate * frame * CHUNK_MS / 1000) / frame * frame).coerceAtLeast(frame)
        var file: RandomAccessFile? = null
        try {
            val bytes = pcm.bytes
            val buffer = if (bytes == null) ByteArray(chunk) else null
            if (bytes == null) file = RandomAccessFile(checkNotNull(pcm.file), "r")
            var position = 0L
            while (running) {
                if (stalledForTests) {
                    SystemClock.sleep(STALL_POLL_MS)
                    continue
                }
                val piece = DecodedTone.piece(position, pcm.size, chunk)
                val written = if (bytes != null) {
                    track.write(bytes, position.toInt(), piece, AudioTrack.WRITE_BLOCKING)
                } else {
                    val source = checkNotNull(file)
                    source.seek(position)
                    source.readFully(checkNotNull(buffer), 0, piece)
                    writeAll(checkNotNull(buffer), piece)
                }
                if (written < 0) {
                    if (running) DiagnosticLog.add(TAG, "the app's own alarm output failed (error $written)")
                    break
                }
                // A paused track takes nothing for a while; no busy loop meanwhile.
                if (written == 0) SystemClock.sleep(IDLE_MS)
                position = DecodedTone.advance(position, written, pcm.size)
            }
        } catch (ended: InterruptedException) {
            // The alarm ended.
            Thread.currentThread().interrupt()
        } catch (error: Exception) {
            if (running) DiagnosticLog.add(TAG, "the app's own alarm output stopped: ${error.javaClass.simpleName}")
        } finally {
            runCatching { file?.close() }
            if (!running) release()
        }
    }

    /** Writes [length] bytes of [buffer] whole; the count, or a negative error of the track. */
    private fun writeAll(buffer: ByteArray, length: Int): Int {
        var offset = 0
        while (offset < length && running) {
            val written = track.write(buffer, offset, length - offset, AudioTrack.WRITE_BLOCKING)
            if (written < 0) return written
            if (written == 0) SystemClock.sleep(IDLE_MS)
            offset += written
        }
        return if (offset < length) offset - offset % (pcm.channels * 2) else length
    }

    companion object {
        /**
         * Starts [pcm] at [volume] on the app's own output; null if the output cannot be started.
         * Returns at once: the thread fills the track while it already plays.
         */
        fun start(pcm: AlarmToneCache.Pcm, volume: Float): OwnAlarmTrack? {
            val mask = if (pcm.channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
            val frame = pcm.channels * 2
            val minimum = AudioTrack.getMinBufferSize(pcm.sampleRate, mask, AudioFormat.ENCODING_PCM_16BIT)
            if (minimum <= 0) return null
            val wanted = pcm.sampleRate.toLong() * frame * BUFFER_MS / 1000
            val size = (maxOf(2L * minimum, wanted) / frame * frame).toInt()
            val track = runCatching {
                AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ALARM)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build(),
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(pcm.sampleRate)
                            .setChannelMask(mask)
                            .build(),
                    )
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(size)
                    .build()
            }.getOrNull() ?: return null
            val started = runCatching {
                check(track.state == AudioTrack.STATE_INITIALIZED)
                track.setVolume(volume)
                track.play()
                check(track.playState == AudioTrack.PLAYSTATE_PLAYING)
                OwnAlarmTrack(track, pcm).also { it.writer.start() }
            }.getOrNull()
            if (started == null) runCatching { track.release() }
            return started
        }

        private const val TAG = "Alarm"

        /** The track holds about half a second: a slow phone may keep the thread waiting that long. */
        private const val BUFFER_MS = 500L

        /** The thread writes in pieces of this length. */
        private const val CHUNK_MS = 100
        private const val IDLE_MS = 10L
        private const val STALL_POLL_MS = 50L
    }
}
