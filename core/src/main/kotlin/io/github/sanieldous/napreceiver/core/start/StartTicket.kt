package io.github.sanieldous.napreceiver.core.start

import java.security.SecureRandom
import java.util.Random

/**
 * 14.3, F41, issue #261 (10): the request to start monitoring that a tap on a notification of the
 * app carries (the reminder after a restart, "Monitoring ended unexpectedly").
 *
 * The activity can be opened by any other app on the phone, with any extras. So the request
 * carries a ticket: a random secret the app keeps in its private storage and puts only into the
 * intent of its own notifications. Android keeps that intent from other apps. The ticket counts
 * once; a request without it, or with another one, only opens the app.
 */
public object StartTicket {

    /** Hex digits of a ticket: 128 random bits. */
    public const val LENGTH: Int = 32

    /** A new ticket from [random]. */
    public fun create(random: Random = SecureRandom()): String {
        val bytes = ByteArray(LENGTH / 2).also(random::nextBytes)
        return buildString(LENGTH) {
            for (byte in bytes) {
                val value = byte.toInt() and 0xff
                append(HEX[value shr 4])
                append(HEX[value and 0x0f])
            }
        }
    }

    private const val HEX = "0123456789abcdef"

    /** Whether [ticket] has the form of one this app creates. */
    public fun wellFormed(ticket: String?): Boolean =
        ticket != null && ticket.length == LENGTH && ticket.all { it in '0'..'9' || it in 'a'..'f' }

    /** What becomes of a request to start. */
    public enum class Verdict {
        /** The intent asks for nothing. */
        NONE,

        /** Android handed over the intent of an earlier tap again (the list of recent apps): no tap. */
        FROM_HISTORY,

        /** The app's own notification: monitoring starts the way of the start button. */
        ACCEPTED,

        /** Someone else, or a ticket already used: the app only opens, and the log says so. */
        REFUSED,
    }

    /**
     * [requested]: the intent carries the extra of the request at all, of whatever type.
     * [carried]: the ticket in it, if it is text. [stored]: the ticket the app keeps, if any.
     */
    public fun judge(requested: Boolean, carried: String?, stored: String?, fromHistory: Boolean): Verdict = when {
        !requested -> Verdict.NONE
        fromHistory -> Verdict.FROM_HISTORY
        wellFormed(stored) && wellFormed(carried) && same(checkNotNull(carried), checkNotNull(stored)) -> Verdict.ACCEPTED
        else -> Verdict.REFUSED
    }

    /** Compares all of both, so that the time taken says nothing about how much matched. */
    private fun same(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var difference = 0
        for (i in a.indices) difference = difference or (a[i].code xor b[i].code)
        return difference == 0
    }
}
