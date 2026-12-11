package io.github.sanieldous.napreceiver.core.alarm

/** Section 14.2, "Alarmton": which addresses of a sound the alarm plays. */
public object AlarmSound {

    /**
     * Only sounds the phone itself offers: its media store and its settings, as the sound picker
     * of the system returns them. Some phones write the user of the phone in front of the source
     * (`content://0@media/...`). Nothing else is played, in particular no file and no address in
     * the network (N4).
     */
    public fun isPlayable(uri: String): Boolean = FORM.containsMatchIn(uri)

    private val FORM = Regex("^content://(?:\\d{1,9}@)?(?:media|settings)/\\S+$")
}
