package io.github.sanieldous.napreceiver.core.start

import io.github.sanieldous.napreceiver.core.start.StartTicket.Verdict
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class StartTicketTest {

    private val ticket = StartTicket.create(Random(1))

    private fun judge(
        requested: Boolean = true,
        carried: String? = ticket,
        stored: String? = ticket,
        fromHistory: Boolean = false,
    ): Verdict = StartTicket.judge(requested, carried, stored, fromHistory)

    @Test
    fun `a ticket is 32 lower-case hex digits`() {
        assertEquals(StartTicket.LENGTH, ticket.length)
        assertTrue(StartTicket.wellFormed(ticket), ticket)
        assertTrue(StartTicket.wellFormed(StartTicket.create()))
    }

    @Test
    fun `two tickets differ`() {
        assertNotEquals(StartTicket.create(), StartTicket.create())
        assertNotEquals(StartTicket.create(Random(1)), StartTicket.create(Random(2)))
    }

    @Test
    fun `the ticket of the app's own notification starts monitoring`() {
        assertEquals(Verdict.ACCEPTED, judge())
    }

    @Test
    fun `an intent without the request is no request`() {
        assertEquals(Verdict.NONE, judge(requested = false))
        assertEquals(Verdict.NONE, judge(requested = false, carried = null, stored = null))
    }

    @Test
    fun `the extra of the old form, true, only opens the app`() {
        // Another app sends what the reminder sent before: a boolean, no text.
        assertEquals(Verdict.REFUSED, judge(carried = null))
    }

    @Test
    fun `without a stored ticket nothing is due, whatever the request carries`() {
        assertEquals(Verdict.REFUSED, judge(stored = null))
        assertEquals(Verdict.REFUSED, judge(carried = "", stored = ""))
    }

    @Test
    fun `another ticket only opens the app`() {
        assertEquals(Verdict.REFUSED, judge(carried = StartTicket.create(Random(2))))
        assertEquals(Verdict.REFUSED, judge(carried = ticket.dropLast(1)))
        assertEquals(Verdict.REFUSED, judge(carried = ticket + "0"))
        assertEquals(Verdict.REFUSED, judge(carried = ticket.uppercase()))
        assertEquals(Verdict.REFUSED, judge(carried = "true"))
    }

    @Test
    fun `a stored value that is no ticket accepts nothing`() {
        assertEquals(Verdict.REFUSED, judge(carried = "x", stored = "x"))
        assertFalse(StartTicket.wellFormed(null))
        assertFalse(StartTicket.wellFormed("g".repeat(StartTicket.LENGTH)))
    }

    @Test
    fun `the intent of an earlier tap from the list of recent apps is no tap and no refusal`() {
        assertEquals(Verdict.FROM_HISTORY, judge(fromHistory = true))
        assertEquals(Verdict.FROM_HISTORY, judge(fromHistory = true, stored = null))
    }
}
