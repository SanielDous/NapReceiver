package io.github.sanieldous.napreceiver.data

import android.content.Context
import android.content.SharedPreferences
import io.github.sanieldous.napreceiver.core.camera.AcceptedCertificate
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.CameraList
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.camera.RememberedCertificates
import io.github.sanieldous.napreceiver.core.settings.CameraSettings
import io.github.sanieldous.napreceiver.core.stream.RtspUrl
import java.util.UUID

/**
 * F1, F2, F4: the cameras of the user, kept on the device. User name and password are stored
 * encrypted, everything else as plain preference values. Credentials typed into an address are
 * moved out of it before saving, so the addresses hold no password.
 *
 * The app has no cloud backup (`allowBackup="false"`), and its data extraction rules exclude
 * everything from the transfer to a new phone (S7). Should a phone copy app data anyway, names and
 * addresses can arrive there; the credentials cannot be read without the key and have to be
 * entered again ([credentialsLost]).
 */
class CameraStore(
    context: Context,
    preferencesName: String = DEFAULT_PREFERENCES,
    private val cipher: CredentialCipher = CredentialCipher(),
) {

    private val preferences: SharedPreferences =
        context.applicationContext.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)

    fun newId(): String = UUID.randomUUID().toString()

    /** All cameras in the order they were added. */
    fun all(): List<Camera> = ids().mapNotNull(::get)

    fun isEmpty(): Boolean = ids().isEmpty()

    /** Issue #250: whether a camera with this id is stored. */
    operator fun contains(id: String): Boolean = id in ids()

    /**
     * Issue #250: the name of the camera, without reading its credentials (no keystore); empty if
     * there is no such camera. N4: the name is for the user's eyes, never for the log.
     */
    fun name(id: String): String =
        if (id.isEmpty() || id !in ids()) "" else preferences.getString(key(id, NAME), "").orEmpty()

    fun get(id: String): Camera? {
        if (id !in ids()) return null
        val mainUrl = preferences.getString(key(id, MAIN_URL), null) ?: return null
        val settings = CameraSettings(
            name = preferences.getString(key(id, NAME), "").orEmpty(),
            mainUrl = mainUrl,
            backgroundUrl = preferences.getString(key(id, BACKGROUND_URL), "").orEmpty(),
            audioOnlyInBackground = preferences.getBoolean(key(id, AUDIO_ONLY), false),
            noiseGateDbfs = if (preferences.contains(key(id, NOISE_GATE))) {
                preferences.getInt(key(id, NOISE_GATE), 0)
            } else {
                null
            },
            gainDb = preferences.getInt(key(id, GAIN), 0),
            deviceId = preferences.getString(key(id, DEVICE_ID), null),
        ).coerced()
        return Camera(id, settings, Credentials(readSecret(id, USER).orEmpty(), readSecret(id, PASSWORD).orEmpty()))
    }

    /**
     * True if credentials were stored for this camera but can no longer be read. The user then has
     * to enter them again; the camera itself is still there.
     */
    fun credentialsLost(id: String): Boolean =
        listOf(USER, PASSWORD).any { field ->
            preferences.getString(key(id, field), null)?.let { cipher.decrypt(it) == null } ?: false
        }

    /** Adds the camera or replaces the one with the same id. */
    fun save(camera: Camera): Unit = synchronized(LOCK) {
        val id = camera.id
        require(id.isNotEmpty() && SEPARATOR !in id && '.' !in id) { "unusable camera id" }
        // F4: such an address may hide a password, which would then be stored in the clear.
        require(!RtspUrl.hasAtBehindHost(camera.settings.mainUrl) && !RtspUrl.hasAtBehindHost(camera.settings.backgroundUrl)) {
            "address with an @ behind the host"
        }
        val normalized = camera.normalized()
        val settings = normalized.settings.coerced()
        // Encrypt first: if the keystore fails, nothing half-written is left behind.
        val user = cipher.encrypt(normalized.credentials.user)
        val password = cipher.encrypt(normalized.credentials.password)
        val ids = ids()
        // Issue #250, F1a: at most 20 cameras; the screens and the settings file keep to it first.
        check(id in ids || CameraList.canAdd(ids.size)) { "no room for another camera" }
        // F4b: a remembered certificate stays only while an address of the camera still names its
        // place (host and port); this covers the page of the camera and a settings file alike.
        val kept = if (id in ids) certificates(id).keptFor(settings.mainUrl, settings.backgroundUrl) else RememberedCertificates()
        preferences.edit().apply {
            if (kept.isEmpty()) remove(key(id, CERTIFICATE)) else putString(key(id, CERTIFICATE), kept.encoded())
            if (id !in ids) putString(IDS, (ids + id).joinToString(SEPARATOR))
            putString(key(id, NAME), settings.name)
            putString(key(id, MAIN_URL), settings.mainUrl)
            putString(key(id, BACKGROUND_URL), settings.backgroundUrl)
            remove(key(id, OLD_TRANSPORT))
            putBoolean(key(id, AUDIO_ONLY), settings.audioOnlyInBackground)
            settings.noiseGateDbfs?.let { putInt(key(id, NOISE_GATE), it) } ?: remove(key(id, NOISE_GATE))
            putInt(key(id, GAIN), settings.gainDb)
            settings.deviceId?.let { putString(key(id, DEVICE_ID), it) } ?: remove(key(id, DEVICE_ID))
            putString(key(id, USER), user)
            putString(key(id, PASSWORD), password)
        }.apply()
    }

    /**
     * Issue #114: the last check of the camera that passed, for its page. Kept beside the camera,
     * not in it: it is no setting, travels in no settings file, and holds no credentials.
     */
    fun lastCheck(id: String): LastCheck? {
        val at = preferences.getLong(key(id, CHECKED_AT), 0L).takeIf { it > 0L } ?: return null
        val url = preferences.getString(key(id, CHECKED_URL), null) ?: return null
        return LastCheck(at, url, preferences.getBoolean(key(id, CHECKED_PICTURE), false))
    }

    /**
     * Issue #114: saves the camera with [check], the check that passed for it, if any. The check
     * belongs to the address it was made at. Streams or sign-in saved without a check take the last
     * one away: "last checked" must never claim a check that the current sign-in did not pass.
     */
    fun save(camera: Camera, check: LastCheck?): Unit = synchronized(LOCK) {
        val before = get(camera.id)?.normalized()
        save(camera)
        val now = camera.normalized()
        val passed = check?.takeIf { it.mainUrl == RtspUrl.withoutCredentials(now.settings.mainUrl) }
        // A check holds for these streams with this sign-in; a change of either without a new
        // check takes it away.
        val unchanged = before != null &&
            before.settings.mainUrl == now.settings.mainUrl &&
            before.settings.backgroundUrl == now.settings.backgroundUrl &&
            before.credentials == now.credentials
        when {
            passed != null -> saveLastCheck(camera.id, passed)
            !unchanged -> clearLastCheck(camera.id)
        }
    }

    private fun clearLastCheck(id: String) {
        preferences.edit().apply {
            remove(key(id, CHECKED_AT))
            remove(key(id, CHECKED_URL))
            remove(key(id, CHECKED_PICTURE))
        }.apply()
    }

    /**
     * F4b: the certificates remembered for the camera, one for each place (host and port) of its
     * `rtsps://` addresses. Not secret, so stored as they are; they never go into a settings file (S7).
     */
    fun certificates(id: String): RememberedCertificates =
        if (id.isEmpty() || id !in ids()) RememberedCertificates() else RememberedCertificates.decoded(preferences.getString(key(id, CERTIFICATE), null))

    /**
     * F4b: remembers [accepted] for the stored camera, if it was accepted at the place of its main
     * or background address; otherwise nothing changes. Called after [save], which takes away the
     * certificates of places the camera no longer has.
     */
    fun rememberCertificate(id: String, accepted: AcceptedCertificate): Unit = synchronized(LOCK) {
        if (id !in ids()) return
        val mainUrl = preferences.getString(key(id, MAIN_URL), null) ?: return
        val backgroundUrl = preferences.getString(key(id, BACKGROUND_URL), null).orEmpty()
        if (!accepted.holdsFor(mainUrl) && !accepted.holdsFor(backgroundUrl)) return
        val now = certificates(id).with(accepted)
        preferences.edit().putString(key(id, CERTIFICATE), now.encoded()).apply()
    }

    fun saveLastCheck(id: String, check: LastCheck): Unit = synchronized(LOCK) {
        if (id !in ids()) return
        preferences.edit().apply {
            putLong(key(id, CHECKED_AT), check.atMillis)
            putString(key(id, CHECKED_URL), RtspUrl.withoutCredentials(check.mainUrl))
            putBoolean(key(id, CHECKED_PICTURE), check.picture)
        }.apply()
    }

    fun delete(id: String): Unit = synchronized(LOCK) {
        val ids = ids()
        if (id !in ids) return
        preferences.edit().apply {
            putString(IDS, (ids - id).joinToString(SEPARATOR))
            FIELDS.forEach { remove(key(id, it)) }
            if (preferences.getString(SELECTED, null) == id) remove(SELECTED)
        }.apply()
    }

    /**
     * The camera that monitoring uses, the one chosen last (F1a, issue #250): it stays chosen until
     * another is chosen, a new camera is added, or it is deleted. One camera is monitored at a time.
     */
    var selectedId: String?
        get() = preferences.getString(SELECTED, null)?.takeIf { it in ids() }
        set(value) = synchronized(LOCK) {
            preferences.edit().apply {
                if (value != null && value in ids()) putString(SELECTED, value) else remove(SELECTED)
            }.apply()
        }

    /** The selected camera, or the first one if none is selected. */
    fun selected(): Camera? = (selectedId ?: ids().firstOrNull())?.let(::get)

    private fun readSecret(id: String, field: String): String? =
        preferences.getString(key(id, field), null)?.let(cipher::decrypt)

    private fun ids(): List<String> =
        preferences.getString(IDS, "").orEmpty().split(SEPARATOR).filter { it.isNotEmpty() }

    private fun key(id: String, field: String): String = "$id.$field"

    private companion object {
        const val DEFAULT_PREFERENCES = "cameras"
        const val SEPARATOR = ","
        const val IDS = "ids"
        const val SELECTED = "selected"
        const val NAME = "name"
        const val MAIN_URL = "mainUrl"
        const val BACKGROUND_URL = "backgroundUrl"
        /** Written by older versions; the stream always comes over TCP now (#67). Only removed. */
        const val OLD_TRANSPORT = "transport"
        const val AUDIO_ONLY = "audioOnlyInBackground"
        const val NOISE_GATE = "noiseGateDbfs"
        const val GAIN = "gainDb"
        const val DEVICE_ID = "deviceId"
        const val USER = "user"
        const val PASSWORD = "password"
        const val CHECKED_AT = "checkedAt"
        const val CHECKED_URL = "checkedUrl"
        const val CHECKED_PICTURE = "checkedPicture"
        const val CERTIFICATE = "certificate"
        val LOCK = Any()
        val FIELDS = listOf(
            NAME, MAIN_URL, BACKGROUND_URL, OLD_TRANSPORT, AUDIO_ONLY, NOISE_GATE, GAIN, DEVICE_ID, USER, PASSWORD,
            CHECKED_AT, CHECKED_URL, CHECKED_PICTURE, CERTIFICATE,
        )
    }
}

/**
 * Issue #114: when a check of the camera passed, at which main address (without credentials), and
 * whether a picture came with the sound. It holds for that address only.
 */
data class LastCheck(val atMillis: Long, val mainUrl: String, val picture: Boolean)
