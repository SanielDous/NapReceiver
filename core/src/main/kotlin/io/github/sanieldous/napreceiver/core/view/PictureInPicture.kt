package io.github.sanieldous.napreceiver.core.view

/** F8a, issue #242: whether this phone lets the app show the picture in a small window. */
public enum class PictureInPictureSupport {
    /** The phone offers picture-in-picture, and Android allows it for the app. */
    AVAILABLE,

    /** The phone has no picture-in-picture at all (no `FEATURE_PICTURE_IN_PICTURE`). */
    NOT_ON_THIS_PHONE,

    /** The phone has it, but the user switched it off for the app in Android's settings. */
    OFF_IN_ANDROID,
}

/**
 * F8a, issue #242: picture-in-picture, the picture of the camera in a small window above other apps
 * when the user leaves the app. The window opens by itself (Android's auto-enter); the app has no
 * button for it.
 */
public object PictureInPicture {

    /**
     * Whether leaving the app now opens the small window. Only with the setting on, where the phone
     * and Android allow it, from the home screen while monitoring runs: not from the settings, the
     * log, the setup or the camera pages, which have no picture, and not when the app itself
     * opened what comes in front ([openedByApp]: a page of Android's settings, the browser, a file
     * dialog), as for the hint when leaving the app (F9a). Everywhere else leaving the app is what
     * it always was: the sound plays on, the picture goes.
     */
    public fun opensWhenLeaving(
        setting: Boolean,
        support: PictureInPictureSupport,
        homeScreen: Boolean,
        monitoring: Boolean,
        openedByApp: Boolean,
    ): Boolean = setting && support == PictureInPictureSupport.AVAILABLE && homeScreen && monitoring && !openedByApp

    /**
     * F7: whether the picture keeps the screen on. "Keep the screen on" ([setting]) holds while
     * monitoring runs and the picture fills the app, never in the small window: there the screen
     * goes off as usual.
     */
    public fun keepsScreenOn(setting: Boolean, monitoring: Boolean, inWindow: Boolean): Boolean =
        setting && monitoring && !inWindow
}
