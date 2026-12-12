package io.github.sanieldous.napreceiver.core.view

/**
 * Section 8.1, "Medienkarte", and F11: the line below the state, on the media card and in the
 * ongoing notification. The texts come in already written; this only decides which of them stand
 * there and in which order.
 */
public object StatusLine {

    public const val SEPARATOR: String = " · "

    /**
     * What is heard comes first, with [vibrates] right behind it, so that where the card cuts the
     * text short, it cuts the rest. During an outage its [cause] leads, and the silence hint and
     * the level are left out: they belong to a working connection.
     *
     * [hearing] is empty while the monitor is heard, and [vibrates] is only said behind it.
     * [silenceHint] is the short form of the hint (F29a); the long one is for the home screen.
     * Empty texts are left out.
     */
    public fun parts(
        cause: String,
        hearing: String,
        vibrates: String,
        battery: String,
        silenceHint: String,
        level: String,
    ): List<String> {
        val heard = if (hearing.isEmpty()) emptyList() else listOf(hearing, vibrates)
        val rest = if (cause.isEmpty()) listOf(battery, silenceHint, level) else listOf(battery)
        return (listOf(cause) + heard + rest).filter { it.isNotEmpty() }
    }

    public fun join(parts: List<String>): String = parts.joinToString(SEPARATOR)
}
