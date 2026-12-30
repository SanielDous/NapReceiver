package io.github.sanieldous.napreceiver.core.camera

/**
 * F37, issue #132: one stream a camera names (through ONVIF or the usual paths). What it says
 * about itself is an announcement, not a proof: it only sets the order in which the check tries it.
 */
public data class StreamOffer(
    /** The address without user name and password. */
    public val url: String,
    public val name: String = "",
    /** 0 if the camera does not tell. */
    public val width: Int = 0,
    public val height: Int = 0,
    /** For a stream without a size: true for the larger of two, false for the smaller, null unknown. */
    public val large: Boolean? = null,
    /** The video encoding the camera announces, e.g. "H264" or "JPEG"; empty if unknown. */
    public val videoEncoding: String = "",
    /** Whether the camera announces an audio encoder for it; null if unknown. */
    public val announcesAudio: Boolean? = null,
) {
    /** Picture size in pixels, 0 if unknown. */
    public val area: Long get() = if (width > 0 && height > 0) width.toLong() * height else 0

    /**
     * Issue #132: a stream whose announcement says it will likely not do: a video encoding the
     * player of the app cannot read over RTSP, or no sound. It is tried last, not left out: the
     * announcement may be wrong, the check decides.
     */
    public val doubtful: Boolean get() = !StreamChoice.playableEncoding(videoEncoding) || announcesAudio == false
}

/** One stream played by the check, with what it proved. */
public data class StreamTrial(
    public val offer: StreamOffer,
    public val result: ConnectionTestResult,
    /** Decoded sound of the stream arrived in time (F19). */
    public val soundArrived: Boolean,
) {
    public val verdict: CheckVerdict get() = CheckVerdict.of(result, soundArrived)

    /** Issue #132: proven for monitoring: it answered, signed in, and decoded sound arrived. */
    public val passed: Boolean get() = verdict.passed

    /** The failure, if it did not play; null if it played (with or without sound). */
    public val failure: ConnectionFailure? get() = (result as? ConnectionTestResult.Failed)?.reason

    /**
     * A failure that is not one of this stream but of the camera or the phone: the sign-in, the way
     * to the camera, the permission, a running monitoring. Then no other stream is tried.
     */
    public val stopsAll: Boolean get() = failure in StreamChoice.STOPPING
}

/**
 * Issue #132, "use what is proven, not what is announced": the order in which the check tries the
 * streams a camera names, and the choice from what the check proved.
 */
public object StreamChoice {

    /**
     * The video encodings the RTSP client of Media3 1.11.1 reads (`RtpPayloadFormat.isFormatSupported`:
     * H.263, H.264, H.265, MPEG-4 video, VP8, VP9), as ONVIF names them. JPEG (MJPEG) is not among
     * them. An empty name is unknown and not held against a stream.
     */
    public fun playableEncoding(encoding: String): Boolean =
        encoding.isBlank() || encoding.trim().uppercase() in PLAYABLE

    /** The main stream: the largest first, the doubtful ones last; a stream of unknown size after those with a size. */
    public fun mainOrder(offers: List<StreamOffer>): List<StreamOffer> =
        offers.sortedWith(compareBy<StreamOffer> { it.doubtful }.thenByDescending { mainRank(it) })

    /**
     * The background stream: the smallest first, the doubtful ones last, without [exclude] (the
     * main stream that is expected).
     */
    public fun backgroundOrder(offers: List<StreamOffer>, exclude: String?): List<StreamOffer> =
        offers.filter { it.url != exclude }.sortedWith(compareBy<StreamOffer> { it.doubtful }.thenBy { backgroundRank(it) })

    // Sized streams by their size; without one, the larger of two before them and the smaller after.
    private fun mainRank(offer: StreamOffer): Long = when {
        offer.area > 0 -> offer.area
        offer.large == true -> Long.MAX_VALUE
        offer.large == false -> 0
        else -> -1
    }

    private fun backgroundRank(offer: StreamOffer): Long = when {
        offer.area > 0 -> offer.area
        offer.large == false -> 0
        offer.large == true -> Long.MAX_VALUE - 1
        else -> Long.MAX_VALUE
    }

    /**
     * Issue #356: whether a stream of [offers] other than [mainUrl] may show a picture on this phone,
     * by what the check knows. The main stream played, but no decoder of this phone takes its
     * picture ([unplayableFormats], e.g. `video/hevc`). The stream choice stays as it is (the largest
     * that passes, owner's decision of 25.12.2026); this only decides whether the page points to
     * another stream. A stream counts as "maybe" unless the app knows better:
     * - played in this check: only if it played with sound and a picture this phone can show;
     * - not played: not if the camera announces a picture Media3 does not read from RTSP (JPEG), nor
     *   one in a format of [unplayableFormats] (the phone has no decoder for it); an unknown
     *   encoding is not held against it.
     * Without another stream, false.
     */
    public fun otherMayShowPicture(
        offers: List<StreamOffer>,
        mainUrl: String,
        unplayableFormats: Set<String>,
        trials: List<StreamTrial>,
    ): Boolean = offers.distinctBy { it.url }.filter { it.url != mainUrl }.any { offer ->
        val played = trials.filter { it.offer.url == offer.url }
        if (played.isNotEmpty()) {
            played.any { it.passed && (it.result as? ConnectionTestResult.Reachable)?.hasPicture == true }
        } else {
            val encoding = offer.videoEncoding
            playableEncoding(encoding) && (encoding.isBlank() || formatOf(encoding) !in unplayableFormats)
        }
    }

    /** The format (MIME type) of a video encoding as ONVIF names it, empty if unknown. */
    public fun formatOf(encoding: String): String = FORMATS[encoding.trim().uppercase()].orEmpty()

    private val FORMATS = mapOf(
        "H264" to "video/avc",
        "H.264" to "video/avc",
        "H265" to "video/hevc",
        "H.265" to "video/hevc",
        "HEVC" to "video/hevc",
        "MPEG4" to "video/mp4v-es",
        "MPEG-4" to "video/mp4v-es",
        "MP4V-ES" to "video/mp4v-es",
        "H263" to "video/3gpp",
        "VP8" to "video/x-vnd.on2.vp8",
        "VP9" to "video/x-vnd.on2.vp9",
    )

    internal val STOPPING: Set<ConnectionFailure> = setOf(
        ConnectionFailure.AUTHENTICATION_FAILED,
        ConnectionFailure.NO_WIFI,
        ConnectionFailure.VPN_BLOCKS_HOME_NETWORK,
        // N4a, issue #131: no way to the camera, or none that may be used, for any of its streams.
        ConnectionFailure.NO_WIFI_OR_VPN,
        ConnectionFailure.NOT_IN_VPN,
        ConnectionFailure.VPN_WITHOUT_NAME_SERVER,
        ConnectionFailure.PERMISSION_MISSING,
        ConnectionFailure.MONITORING_RUNNING,
        // F4b: the certificate holds for the camera, not for one stream; the user decides first.
        ConnectionFailure.CERTIFICATE_NOT_CONFIRMED,
        ConnectionFailure.CERTIFICATE_CHANGED,
    )

    private val PLAYABLE = setOf("H264", "H.264", "H265", "H.265", "HEVC", "MPEG4", "MPEG-4", "MP4V-ES", "H263", "VP8", "VP9")
}

/**
 * Issue #132: the check of the streams of a camera, one after the other (cameras often allow few
 * connections). First the background stream: from the smallest upwards, the first whose sound
 * arrives; none but the main stream is a valid result, "no background stream of its own". Then the
 * main stream: from the largest downwards, the first that passes. A stream that fails is skipped as
 * long as another passes; a failure of the camera or the phone ([StreamTrial.stopsAll]) ends it all.
 *
 * The check asks [next] for the stream to play and hands its result to [record] until [next] gives
 * null. At most [maxBackground] and [maxMain] streams are played for each part, so that the time stays
 * bounded.
 */
public class StreamSelection(
    offers: List<StreamOffer>,
    private val maxBackground: Int = MAX_BACKGROUND_TRIALS,
    private val maxMain: Int = MAX_MAIN_TRIALS,
) {
    public val mainOrder: List<StreamOffer> = StreamChoice.mainOrder(offers.distinctBy { it.url })
    public val backgroundOrder: List<StreamOffer> = StreamChoice.backgroundOrder(mainOrder, exclude = mainOrder.firstOrNull()?.url)

    private val backgroundTrials = mutableListOf<StreamTrial>()
    private val mainTrials = mutableListOf<StreamTrial>()

    /** Every stream played, in the order played. */
    public val trials: List<StreamTrial> get() = backgroundTrials + mainTrials

    /** The failure of the camera or the phone that ended the check, if any. */
    public val stopped: StreamTrial? get() = trials.firstOrNull { it.stopsAll }

    private val backgroundPassed: StreamTrial? get() = backgroundTrials.firstOrNull { it.passed }

    /** Whether the part of the check that is running is the one for the background stream. */
    public val forBackground: Boolean get() = nextBackground() != null

    /** The stream to play next, null when the check has come to its end. */
    public fun next(): StreamOffer? = if (stopped != null) null else nextBackground() ?: nextMain()

    private fun nextBackground(): StreamOffer? {
        if (stopped != null || backgroundPassed != null || backgroundTrials.size >= maxBackground) return null
        return backgroundOrder.firstOrNull { offer -> backgroundTrials.none { it.offer.url == offer.url } }
    }

    private fun nextMain(): StreamOffer? {
        if (stopped != null || main != null) return null
        val untried = mainOrder.filter { offer -> mainTrials.none { it.offer.url == offer.url } }
        // Beyond the bound only the stream that passed as background is played again: it is proven
        // to work, and "a stream that fails is skipped as long as another passes".
        if (mainTrials.size >= maxMain) return backgroundPassed?.offer?.takeIf { proven -> untried.any { it.url == proven.url } }
        // A stream that failed already is not played again; one that passed as background is, for
        // its picture and the live view.
        return untried.firstOrNull { offer -> backgroundTrials.none { it.offer.url == offer.url && !it.passed } }
    }

    /** What playing [offer] proved. */
    public fun record(offer: StreamOffer, result: ConnectionTestResult, soundArrived: Boolean) {
        val trial = StreamTrial(offer, result, soundArrived)
        if (nextBackground()?.url == offer.url) backgroundTrials += trial else mainTrials += trial
    }

    /** The main stream: the largest that passed. */
    public val main: StreamTrial? get() = mainTrials.firstOrNull { it.passed }

    /**
     * The background stream, null for "none of its own": then the main stream is used. Without a
     * main stream none either: a proven background never goes with a main stream that failed.
     */
    public val background: StreamTrial?
        get() {
            val main = main ?: return null
            return backgroundPassed?.takeIf { it.offer.url != main.offer.url }
        }

    /**
     * Without a main stream, the trial that says best why: the failure of the camera or the phone,
     * else the largest stream that played without sound, else the first main stream tried.
     */
    public val failure: StreamTrial?
        get() = when {
            main != null -> null
            stopped != null -> stopped
            else -> mainTrials.firstOrNull { it.result is ConnectionTestResult.Reachable }
                ?: mainTrials.firstOrNull()
                ?: backgroundTrials.firstOrNull { it.result is ConnectionTestResult.Reachable }
                ?: backgroundTrials.firstOrNull()
        }

    /** The streams that were played and are used for nothing, with why. */
    public val skipped: List<StreamTrial>
        get() {
            val used = setOfNotNull(main?.offer?.url, background?.offer?.url, failure?.offer?.url)
            return trials.filter { it.offer.url !in used && !it.passed }.distinctBy { it.offer.url }
        }

    /**
     * Whether the camera itself answered in this check: some stream played, or a stream was refused
     * or not known by the camera. Then a stream that does not answer is that stream, not the camera.
     */
    public val cameraAnswered: Boolean
        get() = trials.any {
            it.result is ConnectionTestResult.Reachable ||
                it.failure == ConnectionFailure.AUTHENTICATION_FAILED ||
                it.failure == ConnectionFailure.STREAM_NOT_FOUND ||
                it.failure == ConnectionFailure.STREAM_UNREADABLE
        }

    public companion object {
        public const val MAX_BACKGROUND_TRIALS: Int = 2
        public const val MAX_MAIN_TRIALS: Int = 2
    }
}
