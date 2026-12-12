package io.github.sanieldous.napreceiver.playback

import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import io.github.sanieldous.napreceiver.core.picture.PictureSchedule
import java.io.ByteArrayOutputStream
import java.util.Collections

/**
 * F11a: takes one still picture of the stream that plays anyway, without a connection or a
 * session of its own. For a moment the video renderer gives its frames to a surface of an
 * [ImageReader] instead of the placeholder it decodes onto in the background; the first frame is
 * scaled down, compressed in memory and handed over, and the frames go back. Nothing is written to
 * the disk or to the log.
 *
 * Main thread only, apart from the callbacks of the renderer, which only post. Whatever goes wrong
 * reaches [onFailure] once; the caller switches the picture off for the run.
 */
@OptIn(UnstableApi::class)
internal class PictureTaker(
    private val player: ExoPlayer,
    private val renderer: () -> GatedVideoRenderer?,
    private val handler: Handler,
    private val session: () -> Int,
    private val onPicture: (ByteArray) -> Unit,
    private val onFailure: (String) -> Unit,
) {
    private var thread: HandlerThread? = null
    private var grabber: FrameGrabber? = null

    /** The session the picture began in. */
    private var startedIn = 0

    /** Readers the renderer may still hold, until the playback thread has let go of them. */
    private val open = Collections.synchronizedSet(mutableSetOf<FrameGrabber>())

    // A new session in the meantime, as with a change of mode, starts a new decoder only after
    // the picture: no frame is no failure then.
    private val timeout = Runnable {
        when {
            grabber == null -> Unit
            session() != startedIn -> giveBack()
            else -> fail("no frame within ${PictureSchedule.CAPTURE_TIMEOUT.inWholeSeconds} s")
        }
    }

    /** A picture is being taken. */
    val busy: Boolean
        get() = grabber != null

    /** Until when, after the last picture, the renderer may still be joining its old output. */
    private var joiningUntilMs = 0L

    /**
     * A picture is being taken, or the frames went back so recently that the renderer may still
     * be waiting for its first frame on the old output: a wait of the player now is the picture's.
     */
    val watching: Boolean
        get() = busy || SystemClock.elapsedRealtime() < joiningUntilMs

    /**
     * Starts a picture. False if there is nothing to take one of right now (no video renderer or
     * no video format yet); that is no failure.
     */
    fun take(timeoutMs: Long): Boolean {
        if (grabber != null) return true
        val target = renderer() ?: return false
        val format = player.videoFormat ?: return false
        if (format.width <= 0 || format.height <= 0) return false
        val looper = (thread ?: HandlerThread("picture").also { it.start(); thread = it }).looper
        val next = try {
            FrameGrabber(format.width, format.height, looper) { from, result -> handler.post { arrived(from, result) } }
        } catch (e: Exception) {
            fail("no reader for ${format.width}x${format.height}: ${e.javaClass.simpleName}")
            return true
        }
        grabber = next
        startedIn = session()
        open += next
        player.createMessage(target).setType(GatedVideoRenderer.MSG_SET_CAPTURE_OUTPUT).setPayload(next.surface).send()
        handler.postDelayed(timeout, timeoutMs)
        return true
    }

    /** The renderer kept the frames for the screen; the picture is dropped without a failure. */
    fun refused() {
        if (grabber != null) giveBack()
    }

    /** The renderer could not switch its output. */
    fun failed(e: Exception) {
        if (grabber != null) fail("the video output could not be switched: ${e.javaClass.simpleName}")
    }

    /** Ends a picture under way without a failure, for example when the connection is lost. */
    fun abort() {
        if (grabber != null) giveBack()
    }

    /** After the player is released nothing holds the readers any more. */
    fun releaseNow() {
        handler.removeCallbacks(timeout)
        grabber = null
        val looper = thread?.looper
        synchronized(open) {
            open.forEach { g -> if (looper != null) Handler(looper).post { g.close() } }
            open.clear()
        }
        thread?.quitSafely()
        thread = null
    }

    private fun arrived(from: FrameGrabber, result: Result<ByteArray>) {
        if (from !== grabber) return
        val picture = result.getOrElse { e ->
            fail("the frame could not be read: ${e.javaClass.simpleName}")
            return
        }
        giveBack()
        onPicture(picture)
    }

    private fun fail(reason: String) {
        giveBack()
        onFailure(reason)
    }

    /**
     * Gives the frames back to the usual output. The reader is closed on its own thread once the
     * playback thread has handled the switch, which comes before in the same queue: never while
     * the decoder may still draw into it, and never while a frame of it is being read.
     */
    private fun giveBack() {
        handler.removeCallbacks(timeout)
        val done = grabber ?: return
        grabber = null
        joiningUntilMs = SystemClock.elapsedRealtime() + PictureSchedule.WATCH_AFTER_CAPTURE.inWholeMilliseconds
        val looper = thread?.looper ?: return
        renderer()?.let { player.createMessage(it).setType(GatedVideoRenderer.MSG_SET_CAPTURE_OUTPUT).setPayload(null).send() }
        player.createMessage { _, _ ->
            done.close()
            open -= done
        }.setLooper(looper).send()
    }
}

/**
 * One [ImageReader] for one picture. Its listener runs on the picture thread and takes every frame
 * that arrives, so that the decoder never waits for it; only the first is read.
 */
private class FrameGrabber(
    width: Int,
    height: Int,
    looper: Looper,
    private val done: (FrameGrabber, Result<ByteArray>) -> Unit,
) {
    private val reader = ImageReader.newInstance(width, height, ImageFormat.YUV_420_888, MAX_IMAGES)
    val surface: Surface = reader.surface
    private var finished = false
    private var closed = false

    init {
        reader.setOnImageAvailableListener({ onImage() }, Handler(looper))
    }

    private fun onImage() {
        if (closed) return
        val image = try {
            reader.acquireLatestImage() ?: return
        } catch (e: Exception) {
            // For example a frame of another size than the reader expects.
            if (!finished) {
                finished = true
                done(this, Result.failure(e))
            }
            return
        }
        try {
            if (!finished) {
                finished = true
                done(this, runCatching { Jpeg.of(image) })
            }
        } finally {
            image.close()
        }
    }

    /** On the picture thread only, after the renderer let go of the surface. */
    fun close() {
        if (closed) return
        closed = true
        reader.setOnImageAvailableListener(null, null)
        reader.close()
    }

    private companion object {
        const val MAX_IMAGES = 3
    }
}

/** Turns a decoded frame into a small JPEG, in memory only. */
private object Jpeg {
    private const val QUALITY = 80

    fun of(image: Image): ByteArray {
        val crop = image.cropRect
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
