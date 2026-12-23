package io.github.sanieldous.napreceiver.data

import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.CameraList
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
    /** Name of the camera of the file that is now the camera in use; null if none of the file is. */
    val camera: String?,
    /** The password of that camera has to be entered on this phone. */
    val passwordMissing: Boolean,
    /** The settings were read, but a camera of the file could not be stored. */
    val cameraFailed: Boolean,
    /** Issue #250: the names of all cameras that were read, in the order of the file. */
    val read: List<String> = listOfNotNull(camera),
    /** Issue #250: the names of the cameras read whose password has to be entered on this phone. */
    val withoutPassword: List<String> = if (passwordMissing) listOfNotNull(camera) else emptyList(),
    /** Issue #250, F1a: the names of the cameras that were not read, because the phone holds 20. */
    val overLimit: List<String> = emptyList(),
)

/**
 * S7: writes the settings and the cameras into a text and reads them in again. A password is
 * never written. Reading replaces the settings of the app. Issue #250: every camera of the file is
 * read; one that is on the phone already is replaced, the others are added up to 20 cameras on the
 * phone, and cameras of the phone that are not in the file stay. The camera that was in use when
 * the file was written becomes the camera in use.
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
        if (content.cameras.isEmpty()) return ImportResult(camera = null, passwordMissing = false, cameraFailed = false, overLimit = content.beyondLimit)
        val all = try {
            cameras.all()
        } catch (_: Exception) {
            return ImportResult(camera = null, passwordMissing = false, cameraFailed = true)
        }
        val plan = CameraList.planImport(all.map { CameraList.Known(it.id, it.settings.name, it.settings.mainUrl) }, content.cameras)
        val read = mutableListOf<String>()
        val withoutPassword = mutableListOf<String>()
        var failed = false
        var inUseId: String? = null
        var inUseWithoutPassword = false
        for (step in plan.steps) {
            val fromFile = step.fromFile
            try {
                val known = all.firstOrNull { it.id == step.replaces }
                // The password stays on the phone, and only for the user name and the device it was
                // entered for: a file must not send it to another address, neither through the main
                // nor through the background address (F4).
                val keptFrom = known?.takeIf {
                    !cameras.credentialsLost(it.id) && it.credentials.user == fromFile.user &&
                        ImportedPassword.mayStay(
                            it.settings.mainUrl,
                            fromFile.settings.mainUrl,
                            fromFile.settings.backgroundUrl,
                            storedBackgroundUrl = it.settings.backgroundUrl,
                        )
                }
                val password = keptFrom?.credentials?.password.orEmpty()
                val settingsOfCamera = fromFile.settings.copy(
                    // F38: with the password, the camera keeps the id it was found by on this phone. An
                    // id from the file could make "find the camera again" move the connection, sign-in
                    // included, to another device.
                    deviceId = if (keptFrom != null) keptFrom.settings.deviceId else fromFile.settings.deviceId,
                    // F10b: the passed test stays valid only for the addresses it was made with.
                    audioOnlyInBackground = known != null && known.settings.audioOnlyInBackground &&
                        known.settings.mainUrl == fromFile.settings.mainUrl &&
                        known.settings.backgroundUrl == fromFile.settings.backgroundUrl,
                )
                // A file from another phone may bring an id this phone uses for another camera; it
                // must not overwrite that one.
                val id = known?.id ?: fromFile.id.takeIf { it.isNotEmpty() && all.none { other -> other.id == it } } ?: cameras.newId()
                val camera = Camera(id, settingsOfCamera, Credentials(fromFile.user, password))
                // Issue #114: no check was made with what the file brings; a changed address or
                // sign-in takes the last check away.
                cameras.save(camera, null)
                read += fromFile.settings.name
                if (fromFile.user.isNotEmpty() && password.isEmpty()) withoutPassword += fromFile.settings.name
                if (fromFile === plan.inUse) {
                    inUseId = id
                    inUseWithoutPassword = fromFile.user.isNotEmpty() && password.isEmpty()
                }
            } catch (_: Exception) {
                // The keystore can fail. The settings are read by then; the user is told what is missing.
                failed = true
            }
        }
        inUseId?.let { cameras.selectedId = it }
        val inUse = plan.inUse?.takeIf { inUseId != null }
        return ImportResult(
            camera = inUse?.settings?.name,
            passwordMissing = inUse != null && inUseWithoutPassword,
            cameraFailed = failed,
            read = read,
            withoutPassword = withoutPassword,
            // Issue #250: also the cameras of the file past the limit of the file itself.
            overLimit = plan.overLimit.map { it.settings.name } + content.beyondLimit,
        )
    }
}
