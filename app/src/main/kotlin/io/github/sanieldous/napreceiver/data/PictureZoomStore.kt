package io.github.sanieldous.napreceiver.data

import android.content.Context
import android.content.SharedPreferences
import io.github.sanieldous.napreceiver.core.view.SavedZoom
import io.github.sanieldous.napreceiver.core.view.ZoomSection

/**
 * F11a, issue #241: the section the app's picture shows, for the picture in the notification. The
 * home screen writes it whenever the zoom changes and when its picture appears (whole, as the
 * picture always begins); the service reads it for every picture, also when the screen is long
 * gone or the process was started anew.
 *
 * It is no setting: it has a file of its own and is not part of a settings file (S7). It holds the
 * id of the stored camera, the video size and the section, no address and no picture.
 */
class PictureZoomStore(context: Context) {

    private val preferences: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    fun save(zoom: SavedZoom) {
        if (load() == zoom) return
        preferences.edit()
            .putString(KEY_CAMERA, zoom.cameraId)
            .putFloat(KEY_SCALE, zoom.section.scale)
            .putFloat(KEY_CENTER_X, zoom.section.centerX)
            .putFloat(KEY_CENTER_Y, zoom.section.centerY)
            .putInt(KEY_VIDEO_WIDTH, zoom.videoWidth)
            .putInt(KEY_VIDEO_HEIGHT, zoom.videoHeight)
            .apply()
    }

    /** What was stored last; null if nothing was, or it cannot be read. */
    fun load(): SavedZoom? = try {
        if (!preferences.contains(KEY_SCALE)) {
            null
        } else {
            SavedZoom(
                cameraId = preferences.getString(KEY_CAMERA, "").orEmpty(),
                section = ZoomSection(
                    scale = preferences.getFloat(KEY_SCALE, 1f),
                    centerX = preferences.getFloat(KEY_CENTER_X, 0.5f),
                    centerY = preferences.getFloat(KEY_CENTER_Y, 0.5f),
                ),
                videoWidth = preferences.getInt(KEY_VIDEO_WIDTH, 0),
                videoHeight = preferences.getInt(KEY_VIDEO_HEIGHT, 0),
            )
        }
    } catch (_: ClassCastException) {
        null
    }

    fun clear() {
        preferences.edit().clear().apply()
    }

    private companion object {
        const val PREFERENCES = "picture_zoom"
        const val KEY_CAMERA = "camera"
        const val KEY_SCALE = "scale"
        const val KEY_CENTER_X = "centerX"
        const val KEY_CENTER_Y = "centerY"
        const val KEY_VIDEO_WIDTH = "videoWidth"
        const val KEY_VIDEO_HEIGHT = "videoHeight"
    }
}
