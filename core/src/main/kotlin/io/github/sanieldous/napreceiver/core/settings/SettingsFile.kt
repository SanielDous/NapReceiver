package io.github.sanieldous.napreceiver.core.settings

import io.github.sanieldous.napreceiver.core.stream.RtspUrl

/** One camera as it stands in a settings file: everything but the password (S7). */
public data class FileCamera(
    /** Empty if the file names none that can be used; the camera then counts as a new one. */
    val id: String,
    val settings: CameraSettings,
    val user: String,
    val selected: Boolean,
)

public data class SettingsFileContent(
    val app: AppSettings,
    val cameras: List<FileCamera>,
    /** Issue #250, S7: the names of the cameras of the file past [SettingsFile.MAX_CAMERAS], not read. */
    val beyondLimit: List<String> = emptyList(),
)

/**
 * S7: the settings of the app and the cameras as a text file, to keep and to read in again.
 * The file never holds a password: addresses are written without credentials, and there is no
 * entry for a password; a camera whose address may hold one elsewhere is left out. It does hold the addresses, names and user names of the cameras.
 *
 * Reading is forgiving in the values and strict in the kind of file: a text that does not start
 * with the header is not a settings file. Unknown entries are skipped, numbers are forced into
 * their limits (S5), and a camera without a usable name or address is left out.
 */
public object SettingsFile {

    public const val HEADER: String = "napreceiver-settings 1"

    /** A file larger than this is not one of ours. */
    public const val MAX_CHARS: Int = 200_000
    public const val MAX_CAMERAS: Int = 20

    public fun write(content: SettingsFileContent): String = buildString {
        append(HEADER).append('\n')
        append(APP).append('\n')
        (SettingsCodec.toMap(content.app.coerced()) - NOT_IN_FILE).toSortedMap().forEach { (key, value) -> line(key, value) }
        content.cameras.filterNot { holdsSecret(it.settings.mainUrl) || holdsSecret(it.settings.backgroundUrl) }.take(MAX_CAMERAS).forEach { camera ->
            val settings = camera.settings.coerced()
            append(CAMERA).append('\n')
            line(ID, camera.id)
            line(NAME, settings.name)
            line(MAIN_URL, RtspUrl.withoutCredentials(settings.mainUrl))
            line(BACKGROUND_URL, RtspUrl.withoutCredentials(settings.backgroundUrl))
            line(NOISE_GATE, settings.noiseGateDbfs?.toString() ?: SettingsCodec.OFF)
            line(GAIN, settings.gainDb.toString())
            settings.deviceId?.let { line(DEVICE_ID, it) }
            line(USER, camera.user)
            line(SELECTED, camera.selected.toString())
        }
    }

    /** Null if [text] is no settings file. */
    public fun read(text: String): SettingsFileContent? {
        if (text.length > MAX_CHARS) return null
        val lines = text.removePrefix("\uFEFF").lineSequence().map { it.trimEnd('\r') }.toList()
        if (lines.firstOrNull()?.trim() != HEADER) return null
        val app = mutableMapOf<String, String>()
        val cameras = mutableListOf<MutableMap<String, String>>()
        val beyond = mutableListOf<MutableMap<String, String>>()
        var current: MutableMap<String, String>? = null
        for (line in lines.drop(1)) {
            when (line.trim()) {
                "" -> continue
                APP -> current = app
                CAMERA -> current = when {
                    cameras.size < MAX_CAMERAS -> mutableMapOf<String, String>().also(cameras::add)
                    // Issue #250: only to name them; the length of the file bounds them.
                    else -> mutableMapOf<String, String>().also(beyond::add)
                }
                else -> {
                    if (line.startsWith("#")) continue
                    val split = line.indexOf('=')
                    if (split <= 0) continue
                    // The first value of a name counts.
                    current?.putIfAbsent(line.substring(0, split).trim(), unescape(line.substring(split + 1)))
                }
            }
        }
        // The alarm sound names a file of one phone; an address from a file is not played. The way
        // through a VPN over mobile data is switched on only after its confirmation, never by a file.
        val read = cameras.mapNotNull(::cameraOf).distinctBy { it.id.ifEmpty { it } }
        return SettingsFileContent(
            SettingsCodec.fromMap(app - NOT_IN_FILE),
            read,
            beyondLimit = beyond.mapNotNull { cameraOf(it)?.settings?.name },
        )
    }

    /**
     * Whether an address may hold a password outside the place for user name and password, where
     * it cannot be taken out reliably: some cameras want it in the path, and a password with a
     * slash typed into an address is not recognised as one. Such an address is not written.
     */
    public fun holdsSecret(url: String): Boolean {
        val typedBehindHost = '@' in url && RtspUrl.credentialsIn(url) == null
        return typedBehindHost || SECRET_WORD.containsMatchIn(RtspUrl.withoutCredentials(url))
    }

    private fun cameraOf(map: Map<String, String>): FileCamera? {
        // Nothing that ends a line belongs into an address or a name.
        if (listOf(MAIN_URL, BACKGROUND_URL, DEVICE_ID, USER).any { key -> map[key].orEmpty().any { it < ' ' } }) return null
        val name = map[NAME].orEmpty().map { if (it < ' ') ' ' else it }.joinToString("").trim()
        // An address with an `@` behind the host stays as it is and is refused below.
        val mainUrl = RtspUrl.withoutCredentials(map[MAIN_URL]?.trim().orEmpty())
        val backgroundUrl = RtspUrl.withoutCredentials(map[BACKGROUND_URL]?.trim().orEmpty())
        if (name.isEmpty() || name.length > MAX_VALUE || !RtspUrl.isRtsp(mainUrl) || mainUrl.length > MAX_VALUE) return null
        if (backgroundUrl.isNotEmpty() && (!RtspUrl.isRtsp(backgroundUrl) || backgroundUrl.length > MAX_VALUE)) return null
        val gate = map[NOISE_GATE]?.trim()
        val settings = CameraSettings(
            name = name,
            mainUrl = mainUrl,
            backgroundUrl = backgroundUrl,
            // The transport of older files ("transport=UDP") is skipped: the stream always comes over TCP (#67).
            // F10b: "audio only" belongs to a test that was passed on this phone; it is not in the file.
            audioOnlyInBackground = false,
            noiseGateDbfs = if (gate == null || gate == SettingsCodec.OFF) null else gate.toIntOrNull(),
            gainDb = map[GAIN]?.trim()?.toIntOrNull() ?: SettingsSpec.gainDb.default,
            deviceId = map[DEVICE_ID]?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_VALUE },
        ).coerced()
        return FileCamera(
            id = map[ID]?.trim()?.takeIf(ID_FORM::matches).orEmpty(),
            settings = settings,
            user = map[USER].orEmpty().trim().take(MAX_VALUE),
            selected = map[SELECTED]?.trim() == "true",
        )
    }

    private fun StringBuilder.line(key: String, value: String) {
        append(key).append('=').append(escape(value)).append('\n')
    }

    private fun escape(value: String): String =
        value.replace("\\", "\\\\").replace("\n", "\\n").replace("\r", "\\r")

    private fun unescape(value: String): String = buildString {
        var index = 0
        while (index < value.length) {
            val char = value[index]
            if (char == '\\' && index + 1 < value.length) {
                when (value[index + 1]) {
                    'n' -> append('\n')
                    'r' -> append('\r')
                    else -> append(value[index + 1])
                }
                index += 2
            } else {
                append(char)
                index++
            }
        }
    }

    private const val APP = "[app]"
    private const val CAMERA = "[camera]"
    private const val ID = "id"
    private const val NAME = "name"
    private const val MAIN_URL = "mainUrl"
    private const val BACKGROUND_URL = "backgroundUrl"
    private const val NOISE_GATE = "noiseGateDbfs"
    private const val GAIN = "gainDb"
    private const val DEVICE_ID = "deviceId"
    private const val USER = "user"
    private const val SELECTED = "selected"

    /** Entries of the settings that stay on the phone: the alarm sound, and the way through a VPN over mobile data. */
    private val NOT_IN_FILE = setOf(SettingsCodec.ALARM_SOUND, SettingsCodec.VPN_OVER_MOBILE_DATA)
    private const val MAX_VALUE = 2_000
    private val SECRET_WORD = Regex("(?i)(pass|pwd|secret|token|key)")
    private val ID_FORM = Regex("[A-Za-z0-9_-]{1,64}")
}
