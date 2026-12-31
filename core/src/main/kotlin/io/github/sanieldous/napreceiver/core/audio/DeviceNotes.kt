package io.github.sanieldous.napreceiver.core.audio

/**
 * Android's "Do not disturb" as the phone reports it to every app (its interruption filter),
 * without the access to the notification policy, which the app does not ask for.
 */
public enum class InterruptionFilter {
    /** "Do not disturb" is off. */
    ALL,

    /** Priority only: what gets through depends on the policy of the active modes. */
    PRIORITY,

    /** Alarms only: alarms always get through. */
    ALARMS,

    /** Total silence: nothing gets through, alarms neither. */
    NONE,

    /**
     * A value Android did not have when the app was written (review of #284, L1): not known, so
     * only the muted alarm stream decides, as with "alarms only".
     */
    UNKNOWN,
}

/** F23, F27 (issue #261, point 2): whether "Do not disturb" lets the alarm of the app through. */
public object DoNotDisturb {

    /**
     * True when "Do not disturb", as it stands right now, silences alarms, and with them the alarm
     * on connection loss (it plays as an alarm, F23): total silence always; priority mode when its
     * policy does not let alarms through. [priorityAllowsAlarms] is the alarm category of the
     * policy in effect, consolidated over all active modes. [alarmStreamMuted] is the alarm stream
     * muted by Android, which is how Android carries out a "Do not disturb" that silences alarms;
     * it measures the effect itself and catches a phone whose policy says something else. A muted
     * alarm stream without "Do not disturb" is not this note, so it counts only beside a filter.
     */
    public fun silencesAlarms(filter: InterruptionFilter, priorityAllowsAlarms: Boolean, alarmStreamMuted: Boolean): Boolean =
        when (filter) {
            InterruptionFilter.NONE -> true
            InterruptionFilter.PRIORITY -> !priorityAllowsAlarms || alarmStreamMuted
            InterruptionFilter.ALARMS, InterruptionFilter.UNKNOWN -> alarmStreamMuted
            InterruptionFilter.ALL -> false
        }

    /**
     * True when the media volume at zero is the work of "Do not disturb": total silence mutes the
     * media stream (AOSP, `AudioService.updateZenModeAffectedStreams`), and so does priority mode
     * whose policy leaves media out; the app reads a muted media stream as a volume of zero, and
     * Android refuses to raise it. Turning the volume up cannot help then, so the hint names the
     * mode instead (owner decisions of 23.12.2026, Issue #261; the priority case is an
     * interpretation the owner confirmed on 24.12.2026, #324). Alarms only leaves media alone; a
     * volume at zero beside it is the user's own. [priorityAllowsMedia] is the media category of
     * the policy in effect, consolidated over all active modes.
     */
    public fun silencesTheCamera(filter: InterruptionFilter, priorityAllowsMedia: Boolean, mediaVolumeZero: Boolean): Boolean =
        mediaVolumeZero && when (filter) {
            InterruptionFilter.NONE -> true
            InterruptionFilter.PRIORITY -> !priorityAllowsMedia
            InterruptionFilter.ALL, InterruptionFilter.ALARMS, InterruptionFilter.UNKNOWN -> false
        }
}

/**
 * Issue #261, points 2 and 4: what the running monitor says about the phone beside the state, in
 * amber, without an alarm. These do not replace what is heard ([Hearing]): the camera may well be
 * heard while "Do not disturb" would silence the alarm, and the sound on a Bluetooth device is
 * heard there. So they stand as notes of their own.
 */
public enum class DeviceNote {
    /**
     * "Do not disturb" silences alarms: an outage brings neither the tone nor the vibration of the
     * alarm (AOSP: the same restriction mutes `USAGE_ALARM` for audio and for vibration), at most
     * the alarm screen.
     */
    ALARM_SILENCED_BY_DND,

    /** The sound of the camera goes to a Bluetooth device and is heard only there. */
    SOUND_ON_BLUETOOTH,
}

public object DeviceNotes {

    /**
     * The notes to show right now, the one about the alarm first: it is the one that matters for
     * the alarm, the reason the app exists. The note about Bluetooth follows the setting "warn when
     * the sound goes to Bluetooth" (14.3): whoever switched the warning off listens through
     * Bluetooth on purpose, and an amber state all night would teach them to overlook amber.
     * "Do not disturb" has no such setting: a silent alarm is never what a baby monitor wants.
     */
    public fun of(alarmSilencedByDnd: Boolean, soundOnBluetooth: Boolean, warnOnBluetoothOutput: Boolean): List<DeviceNote> =
        buildList {
            if (alarmSilencedByDnd) add(DeviceNote.ALARM_SILENCED_BY_DND)
            if (soundOnBluetooth && warnOnBluetoothOutput) add(DeviceNote.SOUND_ON_BLUETOOTH)
        }
}
