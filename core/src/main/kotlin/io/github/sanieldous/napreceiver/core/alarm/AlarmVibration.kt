package io.github.sanieldous.napreceiver.core.alarm

/**
 * F23, S5: whether the alarm that runs wants the phone to vibrate, and so whether its vibration is
 * started again after a mode such as "Do not disturb" changed.
 *
 * Android ends a running vibration of an alarm when a mode that silences alarms begins, tells the
 * app nothing and does not bring it back. A tone that already played only goes silent and is heard
 * again when the mode ends, so the check of the tone ([AlarmToneCheck]) sees nothing missing and
 * cannot be what brings the vibration back (device test of 2 Jan 2027, issue #183).
 *
 * Once wanted, it stays wanted until the alarm ends, also when a tone that was missing plays again
 * (the safe side, F23). Plain state, one instance per player; the caller vibrates.
 */
public class AlarmVibration {

    /** The alarm that runs wants the phone to vibrate. */
    public var wanted: Boolean = false
        private set

    /**
     * An alarm began. [settingOn]: the user wants alarms to vibrate. [soundDoubtful]: its sound may
     * not be heard, or is not the one the user chose; then the phone vibrates whatever the setting.
     * Returns whether to vibrate now.
     */
    public fun started(settingOn: Boolean, soundDoubtful: Boolean): Boolean {
        wanted = settingOn || soundDoubtful
        return wanted
    }

    /**
     * A check found the tone [playing] or not. Returns whether to vibrate now: only for a tone that
     * is missing. One that plays leaves the vibration alone, so that its pattern never stutters.
     */
    public fun toneChecked(playing: Boolean): Boolean {
        if (!playing) wanted = true
        return !playing
    }

    /** The alarm is over. */
    public fun ended() {
        wanted = false
    }
}
