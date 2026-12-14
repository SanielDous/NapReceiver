package io.github.sanieldous.napreceiver

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.sanieldous.napreceiver.playback.PictureBitmapLoader
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

/** F11a, N4: the loader decodes an unchanged picture once and keeps nothing once it is forgotten. */
@RunWith(AndroidJUnit4::class)
class PictureBitmapLoaderTest {

    @Test
    fun anUnchangedPictureIsDecodedOnceAndForgottenWhenItGoes() {
        val loader = PictureBitmapLoader()
        val jpeg = jpeg()

        val first = loader.decodeBitmap(jpeg).get()
        // Every change of the text sets the metadata again, with the same picture.
        assertSame("the same picture is not decoded again", first, loader.decodeBitmap(jpeg.copyOf()).get())

        loader.forget()
        assertNotSame("a forgotten picture is decoded anew", first, loader.decodeBitmap(jpeg).get())
    }

    private fun jpeg(): ByteArray {
        val bitmap = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(GREY)
        return ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, out)
            bitmap.recycle()
            out.toByteArray()
        }
    }

    private companion object {
        const val SIZE = 16
        const val QUALITY = 80
        const val GREY = 0xFF808080.toInt()
    }
}
