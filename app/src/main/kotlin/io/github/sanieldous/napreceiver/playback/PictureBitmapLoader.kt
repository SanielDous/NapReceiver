package io.github.sanieldous.napreceiver.playback

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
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
 * The session caches the last one, so an unchanged picture is decoded once.
 */
@OptIn(UnstableApi::class)
internal class PictureBitmapLoader : BitmapLoader {

    override fun supportsMimeType(mimeType: String): Boolean = mimeType == JPEG

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> {
        val bitmap = runCatching { BitmapFactory.decodeByteArray(data, 0, data.size) }.getOrNull()
        return if (bitmap != null) {
            Futures.immediateFuture(bitmap)
        } else {
            Futures.immediateFailedFuture(IllegalArgumentException("not a picture"))
        }
    }

    /** The app shows no pictures from elsewhere. */
    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> =
        Futures.immediateFailedFuture(UnsupportedOperationException("only the pictures of the camera"))

    private companion object {
        const val JPEG = "image/jpeg"
    }
}
