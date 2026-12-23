package io.github.sanieldous.napreceiver.core.camera

import io.github.sanieldous.napreceiver.core.settings.CameraSettings
import io.github.sanieldous.napreceiver.core.stream.RtspUrl

/** F1: user name and password of a camera. F4: they never appear in text made from this object. */
public data class Credentials(val user: String = "", val password: String = "") {
    override fun toString(): String = "Credentials(<removed>)"
}

/** F1, F2: one camera as the user set it up. */
public data class Camera(
    val id: String,
    val settings: CameraSettings,
    val credentials: Credentials = Credentials(),
) {
    /** The address the player connects to while the app is visible, with the credentials in it. */
    public val mainStreamUrl: String
        get() = RtspUrl.withCredentials(settings.mainUrl, credentials.user, credentials.password)

    /**
     * F2: the address for the background, with the credentials in it. Empty if the camera has no
     * own background address; the main address is then used for both.
     */
    public val backgroundStreamUrl: String
        get() = if (RtspUrl.isRtsp(settings.backgroundUrl)) {
            RtspUrl.withCredentials(settings.backgroundUrl, credentials.user, credentials.password)
        } else {
            ""
        }

    /**
     * F4: addresses typed with credentials in them must not reach a log through this text. N4,
     * issue #250: nor the name, which can say something about the household ("Bei Oma").
     */
    override fun toString(): String =
        "Camera(id=$id, mainUrl=${RtspUrl.redacted(settings.mainUrl)}, " +
            "backgroundUrl=${RtspUrl.redacted(settings.backgroundUrl)})"

    /**
     * F4: the form in which a camera is stored. Credentials that were typed into an address move
     * into [credentials], so that the addresses never hold a password. Credentials entered in their
     * own fields win over those in an address. An address with an `@` behind the host stays as it
     * is, so that [problems] still names it.
     */
    public fun normalized(): Camera {
        val typed = RtspUrl.credentialsIn(settings.mainUrl) ?: RtspUrl.credentialsIn(settings.backgroundUrl)
        return copy(
            settings = settings.copy(
                mainUrl = RtspUrl.withoutCredentials(settings.mainUrl),
                backgroundUrl = RtspUrl.withoutCredentials(settings.backgroundUrl),
            ),
            credentials = if (credentials.user.isEmpty() && typed != null) {
                Credentials(typed.first, typed.second)
            } else {
                credentials
            },
        )
    }

    /** What keeps this camera from being saved or used. Empty if it is fine. */
    public fun problems(): Set<CameraProblem> = buildSet {
        if (settings.name.isBlank()) add(CameraProblem.NAME_MISSING)
        if (!RtspUrl.isRtsp(settings.mainUrl)) add(CameraProblem.MAIN_URL_INVALID)
        if (settings.backgroundUrl.isNotBlank() && !RtspUrl.isRtsp(settings.backgroundUrl)) {
            add(CameraProblem.BACKGROUND_URL_INVALID)
        }
    }
}

public enum class CameraProblem { NAME_MISSING, MAIN_URL_INVALID, BACKGROUND_URL_INVALID }
