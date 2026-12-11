package io.github.sanieldous.napreceiver.core.session

/** What a controller of the media session may do besides showing the state of the monitor. */
public enum class SessionRight {
    /**
     * Use the player commands that change something: the volume, which is how the app mutes the
     * monitor (F11), and also audio attributes, tracks, speed and the video surface. Each of these
     * could silence the monitor or let it fall behind while the watchdog sees nothing wrong.
     * Without this right a controller only gets the commands that read.
     */
    CHANGE_PLAYBACK,

    /** The two taps for "mute" and "stop" on the media card (F11, F12). */
    MUTE_AND_STOP,

    /** Acknowledge the alarm, which silences its sound (F25). */
    ACKNOWLEDGE_ALARM,
}

/**
 * F11, F12, F25: who may do what through the media session.
 *
 * Only the app itself may change the playback, mute or stop. The media card of Android counts as
 * the app: it reaches the session through the app's own media notification controller. Any
 * other app, also one with access to the notifications, gets the commands that read.
 *
 * Acknowledging the alarm is open to every controller. The button sits in the media controls of
 * the platform, which every surface that shows them sees, for example a watch. A button there
 * whose tap is dropped would be worse at night than none. Closing it would not protect anything
 * either: an app with access to the notifications can already send the acknowledge action of the
 * alarm notification.
 *
 * The caller is told apart by its UID, which Android sets. The package name a controller reports
 * cannot always be checked, because another app's package may not be visible to this one.
 */
public object SessionAccess {

    public fun rights(callerUid: Int, ownUid: Int): Set<SessionRight> =
        if (callerUid == ownUid) SessionRight.entries.toSet() else setOf(SessionRight.ACKNOWLEDGE_ALARM)
}
