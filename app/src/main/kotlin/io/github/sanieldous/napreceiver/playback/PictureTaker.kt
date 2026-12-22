package io.github.sanieldous.napreceiver.playback

import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.Rect
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import io.github.sanieldous.napreceiver.core.picture.PictureSchedule
import io.github.sanieldous.napreceiver.core.view.Crop
import java.io.ByteArrayOutputStream
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * F11a: takes one still picture of the stream that plays anyway, without a connection or a
 * session of its own. In the background the video renderer draws into the surface of a [FrameTap]
 * all the time; a picture is the next frame that arrives there after [take], scaled down and
 * compressed in memory. Nothing is written to the disk or to the log, and nothing here touches the
 * decoder or the player.
 *
 * Main thread only; the tap's results come by a post. Whatever goes wrong reaches [onFailure]
 * once; the caller switches the picture off (for the run, or until the next background).
 *
 * [decoderRestarts] counts the video decoders the renderer restarted for a picture that stood
 * still (F5a); like a new session, a new decoder gives frames only from its first key frame on.
 */
internal class PictureTaker(
    private val handler: Handler,
    private val session: () -> Int,
    private val decoderRestarts: () -> Int,
    private val onPicture: (ByteArray) -> Unit,
    private val onFailure: (String) -> Unit,
) {
    /** The tap of this time in the background, null while there is none. */
    private var tap: FrameTap? = null
    private var waiting = false

    /** The session the picture began in, and the decoder restarts by then. */
    private var startedIn = 0
    private var restartsAtStart = 0

    // A new session in the meantime, as with a change of mode, or a new decoder gives frames only
    // from its first key frame on: no frame is no failure then.
    private val timeout = Runnable {
        if (!waiting) return@Runnable
        val current = tap
        when {
            current == null -> abort()
            session() != startedIn || decoderRestarts() != restartsAtStart -> abort()
            else -> fail(
                "no frame within ${PictureSchedule.CAPTURE_TIMEOUT.inWholeSeconds} s " +
                    "(${current.framesSeen.get()} frames at the picture surface so far)",
            )
        }
    }

    /** A picture is being taken. */
    val busy: Boolean
        get() = waiting

    /** A new tap for the background; its frames are handed over on the main thread. */
    fun newTap(): FrameTap {
        lateinit var created: FrameTap
        created = FrameTap { result -> handler.post { arrived(created, result) } }
        tap = created
        return created
    }

    /** The tap goes back to the renderer's care; a picture under way ends without a failure. */
    fun dropTap() {
        abort()
        tap = null
    }

    /**
     * Starts a picture. False if there is nothing to take one of right now; that is no failure.
     * [section] gives the part of a frame of the given width and height the picture shows, null for
     * all of it (issue #241); it runs on the tap's thread.
     */
    fun take(timeoutMs: Long, section: Section? = null): Boolean {
        if (waiting) return true
        val current = tap ?: return false
        waiting = true
        startedIn = session()
        restartsAtStart = decoderRestarts()
        current.request(section)
        handler.postDelayed(timeout, timeoutMs)
        return true
    }

    /** Ends a picture under way without a failure, for example when the connection is lost. */
    fun abort() {
        handler.removeCallbacks(timeout)
        if (!waiting) return
        waiting = false
        tap?.cancel()
    }

    private fun arrived(from: FrameTap, result: Result<ByteArray>) {
        if (from !== tap || !waiting) return
        handler.removeCallbacks(timeout)
        waiting = false
        val picture = result.getOrElse { e ->
            onFailure("the frame could not be read: ${e.javaClass.simpleName}")
            return
        }
        onPicture(picture)
    }

    private fun fail(reason: String) {
        abort()
        onFailure(reason)
    }
}

/** Issue #241: the part of a frame of a width and height that the picture shows; null for all of it. */
internal typealias Section = (width: Int, height: Int) -> Crop?

/**
 * F11a: the surface the video decoder draws into in the background, an [ImageReader]. Every frame
 * is taken off at once, so that the decoder never waits for it; the first one after [request] is
 * turned into a picture on the tap's own thread. The reader is made on the playback thread, only
 * while no decoder runs, and closed on the tap's thread, once the release of the decoder that drew
 * into it is done on the decoders' worker (issue #217: the playback thread may not have waited for
 * it): at the end of the tap ([detach]), at a new size ([surfaceFor]) and when the service ends. So
 * it is never closed while a decoder may still draw into it, nor while a frame of it is being read.
 * A release that hangs keeps the reader and its thread until the hardware answers.
 */
internal class FrameTap(private val onFrame: (Result<ByteArray>) -> Unit) {
    private val thread = HandlerThread("picture").apply { start() }
    private val handler = Handler(thread.looper)
    private val wanted = AtomicBoolean(false)
    private val section = AtomicReference<Section?>(null)

    /** Frames that reached the surface, for the diagnostic log. */
    val framesSeen = AtomicInteger()

    @Volatile
    private var reader: ImageReader? = null

    /** Every surface this tap gave out, for the log of the first frames. */
    private val surfaces = CopyOnWriteArraySet<Surface>()

    /** Whether [output], as the player names the output of a frame, is one of this tap's. */
    fun owns(output: Any): Boolean = surfaces.any { it === output }

    /** The size of the current surface, for the diagnostic log; 0 before there is one. */
    @Volatile
    var width = 0
        private set

    @Volatile
    var height = 0
        private set

    /**
     * The surface for frames of [width] x [height]. Playback thread only, while no decoder is set
     * up for the surface given before: one of another size replaces it. The old one closes through
     * [closeLater], which runs it once the release of the decoder that drew into it is done
     * (issue #217: the playback thread may not have waited for it).
     */
    fun surfaceFor(width: Int, height: Int, closeLater: (() -> Unit) -> Unit = { it() }): Surface {
        reader?.let { current ->
            if (current.width == width && current.height == height) return current.surface
            closeLater { close(current) }
            reader = null
        }
        val next = ImageReader.newInstance(width, height, ImageFormat.YUV_420_888, MAX_IMAGES)
        next.setOnImageAvailableListener({ onImage(next) }, handler)
        reader = next
        surfaces += next.surface
        this.width = width
        this.height = height
        return next.surface
    }

    /** The next frame becomes a picture, of its [part] (issue #241), or whole. Any thread. */
    fun request(part: Section? = null) {
        section.set(part)
        wanted.set(true)
    }

    /** No picture is wanted any more. Any thread. */
    fun cancel() = wanted.set(false)

    /**
     * After the decoder let go of the surface: the reader closes, then the thread ends. Any
     * thread: the renderer calls it on the decoders' worker, behind the release (issue #217).
     */
    fun detach() {
        reader?.let(::close)
        reader = null
        handler.post { thread.quitSafely() }
    }

    private fun close(old: ImageReader) {
        handler.post {
            old.setOnImageAvailableListener(null, null)
            old.close()
        }
    }

    private fun onImage(from: ImageReader) {
        val image = try {
            from.acquireLatestImage() ?: return
        } catch (e: Exception) {
            // A closed reader, or a frame of a kind the reader cannot give.
            if (wanted.getAndSet(false)) onFrame(Result.failure(e))
            return
        }
        try {
            framesSeen.incrementAndGet()
            if (wanted.getAndSet(false)) {
                val part = section.get()
                onFrame(runCatching { Jpeg.of(image, part) })
            }
        } finally {
            image.close()
        }
    }

    private companion object {
        /** One being read, one just arrived, one for the decoder to fill. */
        const val MAX_IMAGES = 3
    }
}

/** Turns a decoded frame into a small JPEG, in memory only. */
private object Jpeg {
    private const val QUALITY = 80

    /** [section] picks the part of the frame (issue #241); without it, or with an empty one, all of it. */
    fun of(image: Image, section: Section? = null): ByteArray {
        val frame = image.cropRect
        val part = section?.invoke(frame.width(), frame.height())
            ?.takeIf { it.width > 0 && it.height > 0 && it.left >= 0 && it.top >= 0 }
            ?.takeIf { it.left + it.width <= frame.width() && it.top + it.height <= frame.height() }
        val crop = if (part == null) {
            frame
        } else {
            Rect(frame.left + part.left, frame.top + part.top, frame.left + part.left + part.width, frame.top + part.top + part.height)
        }
        val step = PictureSchedule.scaleStep(crop.width())
        val width = crop.width() / step
        val height = crop.height() / step
        require(width > 0 && height > 0) { "empty frame" }
        val (yPlane, uPlane, vPlane) = image.planes
        val y = yPlane.buffer
        val u = uPlane.buffer
        val v = vPlane.buffer
        val pixels = IntArray(width * height)
        for (row in 0 until height) {
            val sy = crop.top + row * step
            val yRow = sy * yPlane.rowStride
            val uRow = (sy / 2) * uPlane.rowStride
            val vRow = (sy / 2) * vPlane.rowStride
            for (column in 0 until width) {
                val sx = crop.left + column * step
                val luma = (y.get(yRow + sx * yPlane.pixelStride).toInt() and 0xFF) - 16
                val cb = (u.get(uRow + (sx / 2) * uPlane.pixelStride).toInt() and 0xFF) - 128
                val cr = (v.get(vRow + (sx / 2) * vPlane.pixelStride).toInt() and 0xFF) - 128
                // BT.601, limited range, as decoders put it out.
                val c = 298 * luma + 128
                val red = ((c + 409 * cr) shr 8).coerceIn(0, 255)
                val green = ((c - 100 * cb - 208 * cr) shr 8).coerceIn(0, 255)
                val blue = ((c + 516 * cb) shr 8).coerceIn(0, 255)
                pixels[row * width + column] = (0xFF shl 24) or (red shl 16) or (green shl 8) or blue
            }
        }
        val bitmap = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        try {
            val out = ByteArrayOutputStream()
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, out)) { "not compressed" }
            return out.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }
}
