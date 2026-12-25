package io.github.sanieldous.napreceiver.core.view

import io.github.sanieldous.napreceiver.core.audio.Hearing

/**
 * Section 8.1, "Medienkarte", and F11: the state and the line below it, on the media card, in the
 * ongoing notification and on the home screen. The texts come in already written; this only
 * decides which of them stand where and in which order.
 */
public object StatusLine {

    public const val SEPARATOR: String = " · "

    /**
     * Decision of 12.12.2026 (issue #93): while the connection stands, the state says "receiving
     * sound" only if the user hears the monitor. Otherwise the reason why not is the state itself,
     * for example "Connected, muted", and it is no longer said again in the line below it.
     *
     * [connected] is true while the state of a working connection is shown, not one of an outage,
     * of connecting or of an alarm. During those the state names them, and what is heard stays in
     * the line below.
     */
    public fun hearingInTitle(connected: Boolean, hearing: Hearing): Boolean = connected && hearing != Hearing.HEARD

    /**
     * What is heard comes first, with [vibrates] right behind it, so that where the card cuts the
     * text short, it cuts the rest. During an outage its [cause] leads, and the silence hint and
     * the level are left out: they belong to a working connection.
     *
     * [hearing] is empty while the monitor is heard, and [vibrates] is only said behind a reason
     * why it is not heard. With [hearingInTitle] that reason stands in the state above the line:
     * it is not said twice, and [vibrates] leads the line.
     * [silenceHint] is the short form of the hint (F29a); the long one is for the home screen.
     * [picture] says when the picture in the notification was taken (F11a); it stands last and,
     * like the level, only beside a working connection.
     * [stream] says that the main stream runs in place of the background stream (F18b); it stands
     * behind the silence hint, and only while the watchdog counts the stream as [connected], like
     * the level beside it: not while a change of mode or the first connection waits for sound.
     * [delay] says quietly that the sound arrives some seconds late (N3, decision of the owner of
     * 24.12.2026, issue #348): right behind [stream], under the same condition.
     * [notes] are the short notes about the phone (issue #261: "Do not disturb" that silences the
     * alarm, sound on a Bluetooth device). They stand right behind what is heard, before the
     * battery, also during an outage: an alarm that "Do not disturb" would silence matters most
     * then.
     * Empty texts are left out.
     */
    public fun parts(
        cause: String,
        hearing: String,
        vibrates: String,
        battery: String,
        silenceHint: String,
        level: String,
        hearingInTitle: Boolean = false,
        picture: String = "",
        stream: String = "",
        connected: Boolean = true,
        delay: String = "",
        notes: List<String> = emptyList(),
    ): List<String> {
        val heard = when {
            hearingInTitle -> listOf(vibrates)
            hearing.isEmpty() -> emptyList()
            else -> listOf(hearing, vibrates)
        }
        val rest = if (cause.isEmpty()) listOf(battery, silenceHint, stream.takeIf { connected }.orEmpty(), delay.takeIf { connected }.orEmpty(), level, picture) else listOf(battery)
        return (listOf(cause) + heard + notes + rest).filter { it.isNotEmpty() }
    }

    public fun join(parts: List<String>): String = parts.joinToString(SEPARATOR)
}
