package io.github.sanieldous.napreceiver.core.alarm

/**
 * F23, issue #292: the alarm sound is decoded into PCM before an alarm and looped by the app
 * itself. These are the rules that do not need Android: where the PCM is kept, which sound a
 * decoded copy belongs to, and why the alarm plays on Android's ringtone player instead.
 */
public object DecodedTone {

    /**
     * PCM up to this size stays in memory: 2 MiB, about 11 s of 16-bit stereo at 48 kHz. Alarm
     * sounds of the phone are a few seconds long; they never touch the disk.
     */
    public const val MEMORY_CAP_BYTES: Long = 2L * 1024 * 1024

    /**
     * PCM up to this size is kept in a file in the app's cache and streamed from there: 32 MiB,
     * about 2 min 54 s of 16-bit stereo at 48 kHz, 6 min of mono at 44.1 kHz. A longer sound (a
     * whole song chosen as alarm sound) plays on Android's ringtone player as before; there its
     * pause at the end of the file comes only once in several minutes. 32 MiB is little against the
     * free space of a phone, and the cache holds at most two sounds (the chosen and the phone's).
     */
    public const val DISK_CAP_BYTES: Long = 32L * 1024 * 1024

    /**
     * Decoding a sound must not take longer than this; a file that hangs the decoder plays on
     * Android's ringtone player. A few seconds of sound take milliseconds even on a slow phone.
     */
    public const val DECODE_LIMIT_MS: Long = 60_000L

    /** Where decoded PCM of [bytes] bytes is kept. */
    public fun placeFor(bytes: Long): Place = when {
        bytes <= MEMORY_CAP_BYTES -> Place.MEMORY
        bytes <= DISK_CAP_BYTES -> Place.FILE
        else -> Place.TOO_LONG
    }

    public enum class Place { MEMORY, FILE, TOO_LONG }

    /**
     * Which sound a decoded copy belongs to. A sound of the media store is itself. "The phone's
     * default" ([defaultType] given, for the settings address of a default sound) is the sound that
     * stands behind it now, [actualDefault]: when the user changes the alarm sound of the phone, the
     * key changes and the old copy no longer counts. Null if there is nothing behind the default
     * ("none" chosen on the phone).
     */
    public fun key(uri: String, defaultType: Int?, actualDefault: String?): String? = when {
        defaultType == null -> "sound:$uri"
        actualDefault == null -> null
        else -> "default:$defaultType:$actualDefault"
    }

    /**
     * The next piece of a loop over [total] bytes, from [position]: at most [chunk] bytes, never
     * past the end. After the last piece the loop goes on at 0, with nothing in between: the end of
     * the sound runs straight into its start. [chunk] and [total] are whole frames.
     */
    public fun piece(position: Long, total: Long, chunk: Int): Int {
        require(total > 0 && chunk > 0 && position in 0 until total)
        return minOf(chunk.toLong(), total - position).toInt()
    }

    /** Where the loop stands after [written] bytes from [position]. */
    public fun advance(position: Long, written: Int, total: Long): Long = (position + written) % total

    /** Why the alarm plays on Android's ringtone player and not on the app's own output. */
    public enum class Fallback(public val log: String) {
        /** The decoded sound is not ready yet; an alarm never waits for the decoder. */
        NOT_READY("the sound is not decoded yet"),

        /** The sound could not be opened (gone, no permission). */
        UNREADABLE("the sound could not be opened"),

        /** The sound is protected (DRM). */
        PROTECTED("the sound is protected (DRM)"),

        /** No decoder for the sound, or the decoder failed. */
        UNDECODABLE("the sound could not be decoded"),

        /** More than [DISK_CAP_BYTES] of PCM. */
        TOO_LONG("the sound is too long to keep decoded"),

        /** The decoder took longer than [DECODE_LIMIT_MS]. */
        TOO_SLOW("decoding took too long"),

        /** The app's own output could not be started. */
        OUTPUT("the app's own sound output could not start"),

        /** A new start on the app's own output did not play either; the other way is tried. */
        STALLED("a new start on the app's own sound output did not play"),

        /** Nothing stands behind the phone's default sound. */
        NO_SOUND("no sound is set on the phone"),

        /** A test made decoding fail. */
        TEST("decoding fails for a test"),
    }
}
