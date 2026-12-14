package io.github.sanieldous.napreceiver.playback

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import java.util.Arrays
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * F11a: turns the picture of the notification into the bitmap of the media session, at once and
 * on the calling thread.
 *
 * Media3's own loader decodes on another thread and hands the bitmap over later. Media3 1.11
 * forgets such a pending result only when newer metadata has a picture again; a picture dropped
 * in the meantime (screen off, outage, alarm) would come back with the old text when the late
 * result arrives, and stay. A future that is already done is used at once instead, so no result
 * can arrive late. The pictures are small JPEGs of at most 640 px, made by the service itself.
 *
 * The loader keeps the bitmap of the last picture itself, so a change of the text alone (every
 * update of the notification sets the metadata again) does not decode the same JPEG again on the
 * main thread. Media3 1.11 also puts a cache of its own around every loader (MediaSession.Builder
 * .build), but its documentation asks custom loaders to bring one; this one does not rely on it.
 */
@OptIn(UnstableApi::class)
internal class PictureBitmapLoader : BitmapLoader {

    override fun supportsMimeType(mimeType: String): Boolean = mimeType == JPEG

    /**
     * The last picture and its bitmap. The session asks on its application thread, the main
     * thread, where the service also calls [forget].
     */
    private var lastData: ByteArray? = null
    private var lastBitmap: Bitmap? = null

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> {
        val cached = lastBitmap
        if (cached != null && Arrays.equals(lastData, data)) return Futures.immediateFuture(cached)
        val bitmap = runCatching { BitmapFactory.decodeByteArray(data, 0, data.size) }.getOrNull()
        return if (bitmap != null) {
            lastData = data
            lastBitmap = bitmap
            Futures.immediateFuture(bitmap)
        } else {
            Futures.immediateFailedFuture(IllegalArgumentException("not a picture"))
        }
    }

    /** N4: the picture is no longer shown; nothing of it stays here. */
    fun forget() {
        lastData = null
        lastBitmap = null
    }

    /** The app shows no pictures from elsewhere. */
    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> =
        Futures.immediateFailedFuture(UnsupportedOperationException("only the pictures of the camera"))

    private companion object {
        const val JPEG = "image/jpeg"
    }
}
