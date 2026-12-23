package io.github.sanieldous.napreceiver.core.camera

import io.github.sanieldous.napreceiver.core.discovery.PickedAddress
import io.github.sanieldous.napreceiver.core.settings.FileCamera
import io.github.sanieldous.napreceiver.core.settings.SettingsFile

/**
 * Issue #250, F1a: the rules for several stored cameras. One of them is the camera in use; the app
 * monitors one camera at a time (section 2). The cameras keep the order in which they were added;
 * there is no other order. The name is no identifier: two cameras may have the same name.
 */
public object CameraList {

    /** F1a: at most this many cameras are stored on a phone, as many as a settings file holds. */
    public const val MAX: Int = SettingsFile.MAX_CAMERAS

    /** F1a: whether one more camera may be added to [count] stored ones. */
    public fun canAdd(count: Int): Boolean = count < MAX

    /** F1a: what the camera symbol of the home screen opens. */
    public enum class Opening {
        /** No camera yet: the assistant for a new camera. */
        NEW,

        /** Exactly one camera: its own page, no list. */
        THE_ONE,

        /** Two or more: the list of the cameras. */
        LIST,
    }

    public fun opening(count: Int): Opening = when {
        count <= 0 -> Opening.NEW
        count == 1 -> Opening.THE_ONE
        else -> Opening.LIST
    }

    /**
     * F1a: whether the name on the state card of the home screen offers the choice of a camera: only
     * with two or more cameras, and only while monitoring is off (no change of camera while it runs).
     */
    public fun choosable(count: Int, monitoring: Boolean): Boolean = count >= 2 && !monitoring

    /**
     * F1a: whether another camera is already called [name]. A hint, never a block. Spaces around the
     * name and the case of the letters do not count; an empty name is never taken.
     */
    public fun nameTaken(name: String, others: Collection<String>): Boolean {
        val wanted = name.trim()
        if (wanted.isEmpty()) return false
        return others.any { it.trim().equals(wanted, ignoreCase = true) }
    }

    /**
     * F1a: the line below the name in the list and in the choice: the host of the main address
     * only, never a user name, a password, the port or the path. Empty if the address has none.
     */
    public fun hostLine(mainUrl: String): String = PickedAddress.hostOf(mainUrl).orEmpty()

    /** A camera on the phone, as far as reading a settings file needs it. */
    public data class Known(val id: String, val name: String, val mainUrl: String)

    /** One camera of a settings file and the camera on the phone it replaces; null adds it. */
    public data class ImportStep(val fromFile: FileCamera, val replaces: String?)

    /**
     * S7, F1a: what reading the cameras of a settings file does. [steps] in the order of the file;
     * [overLimit] the cameras that are not read because the phone would hold more than [MAX];
     * [inUse] the camera of the file that becomes the camera in use, if it is read.
     */
    public data class ImportPlan(
        val steps: List<ImportStep>,
        val overLimit: List<FileCamera>,
        val inUse: FileCamera?,
    )

    /**
     * S7, F1a: every camera of the file is read. One that is already on the phone (the same id, or,
     * for a file without ids, the same name and main address) is replaced; any other is added while
     * the phone holds fewer than [max] cameras. Cameras on the phone that are not in the file stay.
     * The camera marked as in use in the file (else its first) is taken first, so that it is read
     * whenever any is; the others follow in the order of the file. A camera that would come twice
     * (a file written by hand) is read once.
     */
    public fun planImport(known: List<Known>, fromFile: List<FileCamera>, max: Int = MAX): ImportPlan {
        val marked = fromFile.firstOrNull { it.selected } ?: fromFile.firstOrNull()
        val order = listOfNotNull(marked) + fromFile.filter { it !== marked }
        var count = known.size
        val planned = mutableListOf<ImportStep>()
        val overLimit = mutableListOf<FileCamera>()
        for (camera in order) {
            val byId = known.firstOrNull { camera.id.isNotEmpty() && it.id == camera.id }
            // A file written by hand may name no id; the same camera must not arrive twice.
            val byName = known.firstOrNull { it.name == camera.settings.name && it.mainUrl == camera.settings.mainUrl }
            if (byId != null) {
                // An id stands in a file once (SettingsFile.read); a camera matched by its name
                // before gives way to the one with its id and is added instead, if there is room.
                val earlier = planned.indexOfFirst { it.replaces == byId.id }
                if (earlier >= 0) {
                    val moved = planned.removeAt(earlier).fromFile
                    if (count < max) {
                        planned += ImportStep(moved, null)
                        count++
                    } else {
                        overLimit += moved
                    }
                }
                planned += ImportStep(camera, byId.id)
                continue
            }
            if (byName != null && planned.none { it.replaces == byName.id }) {
                planned += ImportStep(camera, byName.id)
                continue
            }
            val twice = planned.any {
                it.replaces == null && it.fromFile.id.isEmpty() && camera.id.isEmpty() &&
                    it.fromFile.settings.name == camera.settings.name && it.fromFile.settings.mainUrl == camera.settings.mainUrl
            }
            if (twice) continue
            if (count < max) {
                planned += ImportStep(camera, null)
                count++
            } else {
                overLimit += camera
            }
        }
        val steps = fromFile.mapNotNull { camera -> planned.firstOrNull { it.fromFile === camera } }
        return ImportPlan(
            steps = steps,
            overLimit = fromFile.filter { camera -> overLimit.any { it === camera } },
            inUse = marked?.takeIf { m -> steps.any { it.fromFile === m } },
        )
    }
}
