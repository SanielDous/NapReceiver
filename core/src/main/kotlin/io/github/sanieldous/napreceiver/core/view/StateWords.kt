package io.github.sanieldous.napreceiver.core.view

/**
 * Section 8.1, the card of the home screen: the state of monitoring in words, kept apart so that
 * no screen has to split a sentence. The card shows the [headline] alone, as large as the state
 * is, and the [cause] smaller below it; the media card and the notification keep the one [text]
 * they always had, for example "Interrupted: No data from the camera".
 */
public data class StateWords(
    /** The state alone: "Interrupted", "Alarm", "Connecting…", "Receiving sound". */
    public val headline: String,
    /** Why, if the state has a reason to say; empty otherwise. */
    public val cause: String = "",
    /** State and cause in the one text of the other surfaces; the [headline] where there is no cause. */
    public val text: String = headline,
) {
    /**
     * O11: what TalkBack reads for the card, the state and its cause in one announcement, so that
     * the cause is neither missing nor read a second time.
     */
    public val spoken: String get() = if (cause.isEmpty()) headline else "$headline. $cause"

    public companion object {
        /** Monitoring is off: no words of the watchdog. */
        public val NONE: StateWords = StateWords("")
    }
}
