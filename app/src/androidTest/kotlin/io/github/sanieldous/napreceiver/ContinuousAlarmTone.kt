package io.github.sanieldous.napreceiver

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import io.github.sanieldous.napreceiver.core.alarm.AlarmSound
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

/**
 * Issue #292: an alarm sound without silence of its own, so that any pause heard while it loops is
 * a pause of the player, not of the file. The phone's own alarm sounds have silence in them (the
 * emulator's lasts 1.9 s with about 1 s of beep). The test puts a short WAV file of a steady 1000 Hz
 * tone into Android's media store as an alarm sound, the way a user's own alarm sound lives there,
 * so that the app may choose it ([AlarmSound.isPlayable]); [remove] takes it away again.
 */
internal object ContinuousAlarmTone {

    /** Writes the tone into the media store and returns its address, as the sound picker gives it. */
    fun insert(context: Context): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, "napreceiver-test-tone-${System.nanoTime()}.wav")
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/x-wav")
            put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_ALARMS)
            put(MediaStore.Audio.Media.IS_ALARM, 1)
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val uri = checkNotNull(resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)) {
            "the media store took no alarm sound"
        }
        checkNotNull(resolver.openOutputStream(uri, "w")) { "the media store gave no file to write" }.use { it.write(wav()) }
        resolver.update(uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)
        check(AlarmSound.isPlayable(uri.toString())) { "the app would not play $uri" }
        return uri
    }

    fun remove(context: Context, uri: Uri) {
        runCatching { context.contentResolver.delete(uri, null, null) }
    }

    /**
     * [SECONDS] of a 1000 Hz sine at a quarter of full scale, 16 bit mono: a whole number of
     * periods, so that the end runs into the start without a click.
     */
    private fun wav(): ByteArray {
        val frames = RATE * SECONDS
        val pcm = ByteBuffer.allocate(frames * 2).order(ByteOrder.LITTLE_ENDIAN)
        repeat(frames) { i -> pcm.putShort((sin(2 * PI * HZ * i / RATE) * Short.MAX_VALUE / 4).toInt().toShort()) }
        val header = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(HEADER_BYTES - 8 + frames * 2)
            put("WAVE".toByteArray())
            put("fmt ".toByteArray())
            putInt(16)
            putShort(1) // PCM
            putShort(1) // mono
            putInt(RATE)
            putInt(RATE * 2)
            putShort(2)
            putShort(16)
            put("data".toByteArray())
            putInt(frames * 2)
        }
        return ByteArrayOutputStream().apply {
            write(header.array())
            write(pcm.array())
        }.toByteArray()
    }

    private const val RATE = 48_000
    private const val HZ = 1000
    private const val SECONDS = 2
    private const val HEADER_BYTES = 44
}
