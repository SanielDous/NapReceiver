package io.github.sanieldous.napreceiver.playback

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.res.AssetFileDescriptor
import android.database.ContentObserver
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.RingtoneManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.annotation.VisibleForTesting
import io.github.sanieldous.napreceiver.core.alarm.AlarmSound
import io.github.sanieldous.napreceiver.core.alarm.DecodedTone
import io.github.sanieldous.napreceiver.data.SettingsStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * F23, issue #292: the alarm sound, decoded into PCM before any alarm, so that [AlarmPlayer] can
 * loop it on the app's own output without a pause. Decoding runs on a thread of its own, at app
 * start, at the start of monitoring, when the chosen alarm sound changes and when the phone's own
 * sounds change. An alarm never waits for it: [lookup] answers at once, and a sound that is not
 * decoded yet (or cannot be) plays on Android's ringtone player as before.
 *
 * Kept are the two sounds an alarm may play: the one chosen in the app and the phone's own
 * (section 14.2). Short PCM stays in memory, longer PCM goes to a file in the app's cache, and the
 * longest is not kept ([DecodedTone]). Nothing here writes an address or a file name of the user
 * into the log.
 */
object AlarmToneCache {

    /** Decoded sound: 16-bit PCM, interleaved, in memory ([bytes]) or in [file]; [size] bytes. */
    class Pcm(val sampleRate: Int, val channels: Int, val bytes: ByteArray?, val file: File?, val size: Long)

    /** What [lookup] found: the PCM, or why there is none. */
    sealed interface Lookup {
        class Ready(val pcm: Pcm) : Lookup

        class Missing(val reason: DecodedTone.Fallback) : Lookup
    }

    private sealed interface Entry {
        data object Decoding : Entry

        class Ready(val pcm: Pcm) : Entry

        class Failed(val reason: DecodedTone.Fallback) : Entry
    }

    private val entries = ConcurrentHashMap<String, Entry>()
    private val decoder = Executors.newSingleThreadExecutor { job -> Thread(job, "alarm-tone-decoder").apply { isDaemon = true } }

    @Volatile
    private var chosen: String? = null

    @Volatile
    private var observer: ContentObserver? = null

    /**
     * Decodes, in the background, the sounds an alarm with [chosenUri] may play: that one, if the
     * app plays it at all ([AlarmSound.isPlayable]), and the phone's own. Returns at once; a sound
     * that is decoded already is not decoded again.
     */
    fun prepare(context: Context, chosenUri: String?) {
        val app = context.applicationContext
        chosen = chosenUri
        observePhoneSounds(app)
        decoder.execute { runCatching { prepareNow(app, chosenUri) } }
    }

    /** [prepare] with the alarm sound as stored, read in the background. */
    fun prepareStored(context: Context) {
        val app = context.applicationContext
        observePhoneSounds(app)
        decoder.execute {
            runCatching {
                val stored = SettingsStore(app).load().alarmSoundUri
                chosen = stored
                prepareNow(app, stored)
            }
        }
    }

    /**
     * The decoded PCM of [uri], or why there is none. Never waits: a sound that is not decoded yet
     * is decoded now in the background, for the next alarm. Main thread or any other.
     */
    fun lookup(context: Context, uri: Uri): Lookup {
        val app = context.applicationContext
        val key = runCatching { keyOf(app, uri) }.getOrNull() ?: return Lookup.Missing(DecodedTone.Fallback.NO_SOUND)
        return when (val entry = entries[key]) {
            is Entry.Ready -> {
                val file = entry.pcm.file
                if (file != null && !file.exists()) {
                    // Android may empty the cache of an app; the next alarm finds it decoded again.
                    entries.remove(key, entry)
                    decodeLater(app, key, uri)
                    Lookup.Missing(DecodedTone.Fallback.NOT_READY)
                } else {
                    Lookup.Ready(entry.pcm)
                }
            }
            is Entry.Failed -> Lookup.Missing(entry.reason)
            Entry.Decoding -> Lookup.Missing(DecodedTone.Fallback.NOT_READY)
            null -> {
                decodeLater(app, key, uri)
                Lookup.Missing(DecodedTone.Fallback.NOT_READY)
            }
        }
    }

    /** Which kind of sound is really set on the phone, as [AlarmPlayer] plays it; null if none is. */
    fun phoneSoundType(context: Context): Int? =
        listOf(RingtoneManager.TYPE_ALARM, RingtoneManager.TYPE_RINGTONE, RingtoneManager.TYPE_NOTIFICATION)
            .firstOrNull { type -> runCatching { RingtoneManager.getActualDefaultRingtoneUri(context, type) }.getOrNull() != null }

    private fun prepareNow(app: Context, chosenUri: String?) {
        val own = chosenUri?.takeIf(AlarmSound::isPlayable)?.let { runCatching { Uri.parse(it) }.getOrNull() }
        val phone = phoneSoundType(app)?.let(RingtoneManager::getDefaultUri)
        val wanted = listOfNotNull(own, phone).mapNotNull { uri -> keyOf(app, uri)?.let { it to uri } }.toMap()
        // Copies of sounds no alarm plays any more go, with their files.
        entries.keys.filter { it !in wanted }.forEach { key -> (entries.remove(key) as? Entry.Ready)?.pcm?.file?.delete() }
        val kept = entries.values.mapNotNull { (it as? Entry.Ready)?.pcm?.file }.toSet()
        directory(app).listFiles()?.filter { it !in kept }?.forEach { it.delete() }
        wanted.forEach { (key, uri) -> decodeNow(app, key, uri) }
    }

    private fun decodeLater(app: Context, key: String, uri: Uri) {
        decoder.execute { runCatching { decodeNow(app, key, uri) } }
    }

    /** On the decoder's thread: decodes [uri] unless a copy for [key] is there or failed before. */
    private fun decodeNow(app: Context, key: String, uri: Uri) {
        if (entries.putIfAbsent(key, Entry.Decoding) != null) return
        val startedMs = SystemClock.elapsedRealtime()
        val result = runCatching { decode(app, key, uri) }.getOrElse { Entry.Failed(DecodedTone.Fallback.UNDECODABLE) }
        entries[key] = result
        val ms = SystemClock.elapsedRealtime() - startedMs
        when (result) {
            is Entry.Ready -> DiagnosticLog.add(
                TAG,
                "alarm sound decoded for the app's own output in $ms ms: ${result.pcm.sampleRate} Hz, " +
                    "${result.pcm.channels} channel(s), ${result.pcm.size / 1024} KiB in ${if (result.pcm.file == null) "memory" else "a cache file"}",
            )
            is Entry.Failed -> DiagnosticLog.add(TAG, "alarm sound not decoded (${result.reason.log}); an alarm plays it on Android's ringtone player")
            Entry.Decoding -> Unit
        }
    }

    private fun decode(app: Context, key: String, uri: Uri): Entry {
        if (debuggable(app)) {
            while (holdDecodingForTests) SystemClock.sleep(HOLD_POLL_MS)
            if (failingDecodesForTests > 0) {
                failingDecodesForTests--
                return Entry.Failed(DecodedTone.Fallback.TEST)
            }
        }
        val descriptor = runCatching { open(app, uri) }.getOrNull() ?: return Entry.Failed(DecodedTone.Fallback.UNREADABLE)
        return descriptor.use { decode(app, key, it) }
    }

    /**
     * A sound of the media store is opened as itself. The settings address of a default sound gives
     * the copy the system keeps of it (`RingtoneManager.openDefaultRingtoneUri`, which opens it with
     * `openAssetFileDescriptor`), the copy Android's ringtone player plays as well.
     */
    private fun open(app: Context, uri: Uri): AssetFileDescriptor? =
        if (isDefault(uri)) {
            RingtoneManager.openDefaultRingtoneUri(app, uri)
        } else {
            app.contentResolver.openAssetFileDescriptor(uri, "r")
        }

    private fun decode(app: Context, key: String, descriptor: AssetFileDescriptor): Entry {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var sink: Sink? = null
        try {
            runCatching { extractor.setDataSource(descriptor) }.onFailure { return Entry.Failed(DecodedTone.Fallback.UNDECODABLE) }
            val track = (0 until extractor.trackCount).firstOrNull { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return Entry.Failed(DecodedTone.Fallback.UNDECODABLE)
            if (extractor.drmInitData != null || !extractor.psshInfo.isNullOrEmpty()) return Entry.Failed(DecodedTone.Fallback.PROTECTED)
            val format = extractor.getTrackFormat(track)
            extractor.selectTrack(track)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return Entry.Failed(DecodedTone.Fallback.UNDECODABLE)
            val running = MediaCodec.createDecoderByType(mime).also { codec = it }
            running.configure(format, null, null, 0)
            running.start()
            val output = Sink(app, key).also { sink = it }
            val deadline = SystemClock.elapsedRealtime() + DecodedTone.DECODE_LIMIT_MS
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputFormat: MediaFormat? = null
            while (true) {
                if (SystemClock.elapsedRealtime() > deadline) return Entry.Failed(DecodedTone.Fallback.TOO_SLOW)
                if (!inputDone) {
                    val index = running.dequeueInputBuffer(DEQUEUE_US)
                    if (index >= 0) {
                        val buffer = checkNotNull(running.getInputBuffer(index))
                        val read = extractor.readSampleData(buffer, 0)
                        if (read < 0) {
                            running.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            running.queueInputBuffer(index, 0, read, extractor.sampleTime.coerceAtLeast(0), 0)
                            extractor.advance()
                        }
                    }
                }
                val index = running.dequeueOutputBuffer(info, DEQUEUE_US)
                when {
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val changed = running.outputFormat
                        if (output.size > 0 && outputFormat != null && !sameLayout(outputFormat, changed)) {
                            return Entry.Failed(DecodedTone.Fallback.UNDECODABLE)
                        }
                        outputFormat = changed
                    }
                    index >= 0 -> {
                        val layout = outputFormat ?: running.outputFormat
                        outputFormat = layout
                        val buffer = running.getOutputBuffer(index)
                        if (buffer != null && info.size > 0) {
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            val written = output.write(buffer, encodingOf(layout), channelsOf(layout))
                            if (!written) {
                                running.releaseOutputBuffer(index, false)
                                return Entry.Failed(output.failure ?: DecodedTone.Fallback.UNDECODABLE)
                            }
                        }
                        running.releaseOutputBuffer(index, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
            }
            val layout = outputFormat ?: return Entry.Failed(DecodedTone.Fallback.UNDECODABLE)
            val rate = layout.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val channels = minOf(channelsOf(layout), 2)
            if (rate !in MIN_RATE..MAX_RATE || channels < 1) return Entry.Failed(DecodedTone.Fallback.UNDECODABLE)
            return output.finish(rate, channels)?.let { Entry.Ready(it) } ?: Entry.Failed(output.failure ?: DecodedTone.Fallback.UNDECODABLE)
        } finally {
            codec?.let { used ->
                runCatching { used.stop() }
                runCatching { used.release() }
            }
            runCatching { extractor.release() }
            sink?.abandon()
        }
    }

    private fun sameLayout(a: MediaFormat, b: MediaFormat): Boolean =
        a.getInteger(MediaFormat.KEY_SAMPLE_RATE) == b.getInteger(MediaFormat.KEY_SAMPLE_RATE) &&
            channelsOf(a) == channelsOf(b) && encodingOf(a) == encodingOf(b)

    private fun channelsOf(format: MediaFormat): Int = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)

    private fun encodingOf(format: MediaFormat): Int =
        if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) format.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT

    /**
     * Collects the decoded sound as 16-bit PCM with at most two channels (a third and more are left
     * out), in memory up to [DecodedTone.MEMORY_CAP_BYTES], then in a file of the cache; beyond
     * [DecodedTone.DISK_CAP_BYTES] it gives up.
     */
    private class Sink(private val app: Context, key: String) {
        private val memory = ByteArrayOutputStream()
        private val name = "%08x".format(key.hashCode())
        private var partial: File? = null
        private var file: OutputStream? = null
        private var finished = false
        var size = 0L
            private set
        var failure: DecodedTone.Fallback? = null
            private set

        fun write(buffer: ByteBuffer, encoding: Int, channels: Int): Boolean {
            val samples = buffer.order(ByteOrder.nativeOrder())
            val kept = minOf(channels, 2)
            val frameSamples = channels
            val bytesPerSample = when (encoding) {
                AudioFormat.ENCODING_PCM_8BIT -> 1
                AudioFormat.ENCODING_PCM_16BIT -> 2
                AudioFormat.ENCODING_PCM_FLOAT -> 4
                else -> {
                    failure = DecodedTone.Fallback.UNDECODABLE
                    return false
                }
            }
            val frames = samples.remaining() / (bytesPerSample * frameSamples)
            val out = ByteBuffer.allocate(frames * kept * 2).order(ByteOrder.LITTLE_ENDIAN)
            repeat(frames) {
                repeat(frameSamples) { channel ->
                    val sample: Short = when (encoding) {
                        AudioFormat.ENCODING_PCM_8BIT -> (((samples.get().toInt() and 0xFF) - 128) shl 8).toShort()
                        AudioFormat.ENCODING_PCM_FLOAT -> (samples.getFloat().coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt().toShort()
                        else -> samples.getShort()
                    }
                    if (channel < kept) out.putShort(sample)
                }
            }
            return add(out.array())
        }

        private fun add(bytes: ByteArray): Boolean {
            if (bytes.isEmpty()) return true
            val total = size + bytes.size
            when (DecodedTone.placeFor(total)) {
                DecodedTone.Place.MEMORY -> memory.write(bytes)
                DecodedTone.Place.FILE -> {
                    val stream = file ?: run {
                        val target = File(directory(app).apply { mkdirs() }, "$PARTIAL$name$SUFFIX")
                        partial = target
                        FileOutputStream(target).buffered().also {
                            file = it
                            memory.writeTo(it)
                            memory.reset()
                        }
                    }
                    stream.write(bytes)
                }
                DecodedTone.Place.TOO_LONG -> {
                    failure = DecodedTone.Fallback.TOO_LONG
                    return false
                }
            }
            size = total
            return true
        }

        fun finish(rate: Int, channels: Int): Pcm? {
            val frame = channels * 2L
            val whole = size - size % frame
            if (whole <= 0) return null
            val stream = file
            if (stream == null) {
                finished = true
                return Pcm(rate, channels, memory.toByteArray().copyOf(whole.toInt()), null, whole)
            }
            stream.close()
            file = null
            val target = File(directory(app), "$name-${SystemClock.elapsedRealtimeNanos()}$SUFFIX")
            val source = checkNotNull(partial)
            if (!source.renameTo(target)) return null
            partial = null
            finished = true
            return Pcm(rate, channels, null, target, whole)
        }

        /** After a failure: the file of the sound, if any, goes. */
        fun abandon() {
            if (finished) return
            runCatching { file?.close() }
            partial?.delete()
        }
    }

    /**
     * Android tells when the phone's alarm, ringtone or notification sound changes; the copy of the
     * new one is made at once, not at the next alarm.
     */
    private fun observePhoneSounds(app: Context) {
        if (observer != null) return
        synchronized(this) {
            if (observer != null) return
            val watching = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    val stored = chosen
                    decoder.execute { runCatching { prepareNow(app, stored) } }
                }
            }
            listOf(Settings.System.ALARM_ALERT, Settings.System.RINGTONE, Settings.System.NOTIFICATION_SOUND).forEach { name ->
                runCatching { app.contentResolver.registerContentObserver(Settings.System.getUriFor(name), false, watching) }
            }
            observer = watching
        }
    }

    private fun isDefault(uri: Uri): Boolean = uri.authority == Settings.AUTHORITY && RingtoneManager.getDefaultType(uri) != -1

    private fun keyOf(app: Context, uri: Uri): String? {
        if (!isDefault(uri)) return DecodedTone.key(uri.toString(), null, null)
        val type = RingtoneManager.getDefaultType(uri)
        val actual = RingtoneManager.getActualDefaultRingtoneUri(app, type)?.toString()
        return DecodedTone.key(uri.toString(), type, actual)
    }

    private fun directory(app: Context) = File(app.cacheDir, DIRECTORY)

    private fun debuggable(app: Context) = (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    /** Tests: the decoded copy of [uri] is ready for an alarm. */
    @VisibleForTesting
    fun isReady(context: Context, uri: Uri): Boolean = lookup(context, uri) is Lookup.Ready

    /** Tests: every decoded copy is forgotten, as in a new process. */
    @VisibleForTesting
    fun forgetForTests(context: Context) {
        if (!debuggable(context.applicationContext)) return
        decoder.submit {
            entries.values.forEach { (it as? Entry.Ready)?.pcm?.file?.delete() }
            entries.clear()
        }.get()
    }

    /**
     * Tests: so many of the next sounds fail to decode, as a protected or odd file would. Only a
     * debug build reads it.
     */
    @Volatile
    @VisibleForTesting
    var failingDecodesForTests: Int = 0

    /** Tests: while true, the decoder does not begin a sound, as on a very slow phone. */
    @Volatile
    @VisibleForTesting
    var holdDecodingForTests: Boolean = false

    private const val TAG = "Alarm"
    private const val DIRECTORY = "alarm-tone"
    private const val SUFFIX = ".pcm"
    private const val PARTIAL = "partial-"
    private const val DEQUEUE_US = 10_000L
    private const val HOLD_POLL_MS = 50L
    private const val MIN_RATE = 4_000
    private const val MAX_RATE = 192_000
}
