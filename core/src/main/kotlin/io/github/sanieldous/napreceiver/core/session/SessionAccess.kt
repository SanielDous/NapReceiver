package io.github.sanieldous.napreceiver.core.session

/** What a controller of the media session may do besides showing the state of the monitor. */
public enum class SessionRight {
    /** Set the volume of the monitor, which is how the app mutes it (F11). */
    CHANGE_VOLUME,

    /** The two taps for "mute" and "stop" on the media card (F11, F12). */
    MUTE_AND_STOP,

    /** Acknowledge the alarm, which silences its sound (F25). */
    ACKNOWLEDGE_ALARM,
}

/**
 * F11, F12, F25: only the app itself may silence the monitor, stop it or acknowledge the alarm.
 * The media card of Android counts as the app: it reaches the session through the app's own media
 * notification controller. Any other app, also one with access to the notifications, only gets
 * to see the state.
 *
 * The caller is told apart by its UID, which Android sets. The package name a controller reports
 * cannot always be checked, because another app's package may not be visible to this one.
 */
public object SessionAccess {

    public fun rights(callerUid: Int, ownUid: Int): Set<SessionRight> =
        if (callerUid == ownUid) SessionRight.entries.toSet() else emptySet()
}
