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
 *
 * Issue #250, F6: besides the section stored last, it keeps the last section of every camera, so
 * that a camera chosen again, also after the app was closed, shows its own section again. The
 * entry of a camera goes with the camera. A file of an older version holds only the last section;
 * it is read as that camera's.
 */
class PictureZoomStore(context: Context) {

    private val preferences: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    fun save(zoom: SavedZoom) {
        if (load() == zoom && read(cameraPrefix(zoom.cameraId), zoom.cameraId) == zoom) return
        val edit = preferences.edit()
        write(edit, "", zoom)
        // Every id has its entry, also the empty one of a camera started without an id (tests), so
        // that the service's picture keeps it when another camera is stored last.
        write(edit, cameraPrefix(zoom.cameraId), zoom)
        edit.apply()
    }

    /** What was stored last; null if nothing was, or it cannot be read. */
    fun load(): SavedZoom? = read("", null)

    /**
     * Issue #250, F6: the last section of the camera [cameraId]; null if none is stored. An entry
     * of an older version, which knew only the last section, counts for its camera.
     */
    fun load(cameraId: String): SavedZoom? =
        read(cameraPrefix(cameraId), cameraId) ?: load()?.takeIf { it.cameraId == cameraId }

    /** Issue #250, F6: the section goes with its camera when that camera is deleted. */
    fun delete(cameraId: String) {
        val edit = preferences.edit()
        KEYS.forEach { edit.remove(cameraPrefix(cameraId) + it) }
        if (load()?.cameraId == cameraId) KEYS.forEach { edit.remove(it) }
        edit.apply()
    }

    private fun write(edit: SharedPreferences.Editor, prefix: String, zoom: SavedZoom) {
        edit.putString(prefix + KEY_CAMERA, zoom.cameraId)
            .putFloat(prefix + KEY_SCALE, zoom.section.scale)
            .putFloat(prefix + KEY_CENTER_X, zoom.section.centerX)
            .putFloat(prefix + KEY_CENTER_Y, zoom.section.centerY)
            .putInt(prefix + KEY_VIDEO_WIDTH, zoom.videoWidth)
            .putInt(prefix + KEY_VIDEO_HEIGHT, zoom.videoHeight)
    }

    private fun read(prefix: String, cameraId: String?): SavedZoom? = try {
        if (!preferences.contains(prefix + KEY_SCALE)) {
            null
        } else {
            SavedZoom(
                cameraId = cameraId ?: preferences.getString(prefix + KEY_CAMERA, "").orEmpty(),
                section = ZoomSection(
                    scale = preferences.getFloat(prefix + KEY_SCALE, 1f),
                    centerX = preferences.getFloat(prefix + KEY_CENTER_X, 0.5f),
                    centerY = preferences.getFloat(prefix + KEY_CENTER_Y, 0.5f),
                ),
                videoWidth = preferences.getInt(prefix + KEY_VIDEO_WIDTH, 0),
                videoHeight = preferences.getInt(prefix + KEY_VIDEO_HEIGHT, 0),
            )
        }
    } catch (_: ClassCastException) {
        null
    }

    /** The keys of one camera begin with its id; ids hold no "/" (CameraStore). */
    private fun cameraPrefix(cameraId: String) = "camera/$cameraId/"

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
        val KEYS = listOf(KEY_CAMERA, KEY_SCALE, KEY_CENTER_X, KEY_CENTER_Y, KEY_VIDEO_WIDTH, KEY_VIDEO_HEIGHT)
    }
}
