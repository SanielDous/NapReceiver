package io.github.sanieldous.napreceiver.data

import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.settings.FileCamera
import io.github.sanieldous.napreceiver.core.settings.SettingsFile
import io.github.sanieldous.napreceiver.core.settings.SettingsFileContent

/** What reading a settings file did. */
data class ImportResult(
    val cameras: Int,
    /** Names of the cameras whose password has to be entered on this phone. */
    val passwordsMissing: List<String>,
)

/**
 * S7: writes the settings and the cameras into a text and reads them in again. A password is
 * never written. Reading replaces the settings of the app; cameras of the file replace the ones
 * with the same id and are added otherwise, cameras the file does not name stay as they are.
 */
class SettingsTransfer(private val settings: SettingsStore, private val cameras: CameraStore) {

    fun export(): String {
        val selected = cameras.selectedId
        return SettingsFile.write(
            SettingsFileContent(
                app = settings.load(),
                cameras = cameras.all().map { FileCamera(it.id, it.settings, it.credentials.user, it.id == selected) },
            ),
        )
    }

    /** Null if [text] is no settings file; nothing is changed then. */
    fun import(text: String): ImportResult? {
        val content = SettingsFile.read(text) ?: return null
        settings.save(content.app)
        val hadSelection = cameras.selectedId != null
        val passwordsMissing = mutableListOf<String>()
        var count = 0
        var wanted: String? = null
        for (fromFile in content.cameras) {
            val known = fromFile.id.takeIf { it.isNotEmpty() }?.let(cameras::get)
            // The password stays on the phone, and only for the user name it was entered for.
            val password = known?.credentials?.password.orEmpty()
                .takeIf { known != null && !cameras.credentialsLost(known.id) && known.credentials.user == fromFile.user }
                .orEmpty()
            val settingsOfCamera = fromFile.settings.copy(
                // F10b: the passed test stays valid only for the addresses it was made with.
                audioOnlyInBackground = known != null && known.settings.audioOnlyInBackground &&
                    known.settings.mainUrl == fromFile.settings.mainUrl &&
                    known.settings.backgroundUrl == fromFile.settings.backgroundUrl,
            )
            val camera = Camera(known?.id ?: fromFile.id.ifEmpty { cameras.newId() }, settingsOfCamera, Credentials(fromFile.user, password))
            cameras.save(camera)
            count++
            if (fromFile.user.isNotEmpty() && password.isEmpty()) passwordsMissing += fromFile.settings.name
            if (fromFile.selected && wanted == null) wanted = camera.id
        }
        // The camera in use stays the one the user chose on this phone.
        if (!hadSelection && wanted != null) cameras.selectedId = wanted
        return ImportResult(count, passwordsMissing)
    }
}
