package io.github.sanieldous.napreceiver.data

import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.settings.FileCamera
import io.github.sanieldous.napreceiver.core.settings.ImportedPassword
import io.github.sanieldous.napreceiver.core.settings.SettingsFile
import io.github.sanieldous.napreceiver.core.settings.SettingsFileContent

data class ExportResult(
    val text: String,
    /** Names of cameras that are not in the file, because their address may hold a password. */
    val leftOut: List<String>,
)

/** What reading a settings file did. */
data class ImportResult(
    /** Name of the camera that was read and is now the camera in use; null if the file held none. */
    val camera: String?,
    /** The password of that camera has to be entered on this phone. */
    val passwordMissing: Boolean,
    /** The settings were read, the camera could not be stored. */
    val cameraFailed: Boolean,
)

/**
 * S7: writes the settings and the cameras into a text and reads them in again. A password is
 * never written. Reading replaces the settings of the app. Version 1 works with one camera, so of
 * the cameras in a file one is read: the one that was in use when the file was written. It
 * replaces the same camera on this phone or is added, and becomes the camera in use.
 */
class SettingsTransfer(private val settings: SettingsStore, private val cameras: CameraStore) {

    fun export(): ExportResult {
        val selected = cameras.selected()?.id
        val (unsafe, safe) = cameras.all().partition {
            SettingsFile.holdsSecret(it.settings.mainUrl) || SettingsFile.holdsSecret(it.settings.backgroundUrl)
        }
        val text = SettingsFile.write(
            SettingsFileContent(
                app = settings.load(),
                cameras = safe.map { FileCamera(it.id, it.settings, it.credentials.user, it.id == selected) },
            ),
        )
        return ExportResult(text, unsafe.map { it.settings.name })
    }

    /** Null if [text] is no settings file; nothing is changed then. */
    fun import(text: String): ImportResult? {
        val content = SettingsFile.read(text) ?: return null
        settings.save(content.app)
        val fromFile = content.cameras.firstOrNull { it.selected } ?: content.cameras.firstOrNull()
            ?: return ImportResult(camera = null, passwordMissing = false, cameraFailed = false)
        return try {
            val all = cameras.all()
            val known = all.firstOrNull { it.id == fromFile.id }
                // A file written by hand may name no id; the same camera must not arrive twice.
                ?: all.firstOrNull { it.settings.name == fromFile.settings.name && it.settings.mainUrl == fromFile.settings.mainUrl }
            // The password stays on the phone, and only for the user name and the device it was
            // entered for: a file must not send it to another address, neither through the main
            // nor through the background address (F4).
            val keptFrom = known?.takeIf {
                !cameras.credentialsLost(it.id) && it.credentials.user == fromFile.user &&
                    ImportedPassword.mayStay(it.settings.mainUrl, fromFile.settings.mainUrl, fromFile.settings.backgroundUrl)
            }
            val password = keptFrom?.credentials?.password.orEmpty()
            val settingsOfCamera = fromFile.settings.copy(
                // F38: with the password, the camera keeps the id it was found by on this phone. An id
                // from the file could make "find the camera again" move the connection, sign-in
                // included, to another device.
                deviceId = if (keptFrom != null) keptFrom.settings.deviceId else fromFile.settings.deviceId,
                // F10b: the passed test stays valid only for the addresses it was made with.
                audioOnlyInBackground = known != null && known.settings.audioOnlyInBackground &&
                    known.settings.mainUrl == fromFile.settings.mainUrl &&
                    known.settings.backgroundUrl == fromFile.settings.backgroundUrl,
            )
            val camera = Camera(known?.id ?: fromFile.id.ifEmpty { cameras.newId() }, settingsOfCamera, Credentials(fromFile.user, password))
            // Issue #114: no check was made with what the file brings; a changed address or
            // sign-in takes the last check away.
            cameras.save(camera, null)
            cameras.selectedId = camera.id
            ImportResult(fromFile.settings.name, passwordMissing = fromFile.user.isNotEmpty() && password.isEmpty(), cameraFailed = false)
        } catch (_: Exception) {
            // The keystore can fail. The settings are read by then; the user is told what is missing.
            ImportResult(fromFile.settings.name, passwordMissing = false, cameraFailed = true)
        }
    }
}
