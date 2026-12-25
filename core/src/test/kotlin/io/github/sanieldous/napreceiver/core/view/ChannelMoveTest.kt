package io.github.sanieldous.napreceiver.core.view

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ChannelMoveTest {

    @Test
    fun `a second start while a chain runs moves nothing and starts no second chain`() {
        val move = ChannelMove<Int>()
        assertTrue(move.begin())
        assertFalse(move.begin(), "the second ensure() within the second")
        assertTrue(move.pending)
        assertEquals(ChannelMove.Step.Delete, move.check(emptyList(), last = false))
        assertFalse(move.pending)
        assertTrue(move.begin(), "a later start may move again")
    }

    @Test
    fun `what is still on the old channel is moved once more, then kept`() {
        val move = ChannelMove<Int>()
        move.begin()
        assertEquals(ChannelMove.Step.MoveAgain(listOf(2, 3)), move.check(listOf(2, 3), last = false))
        assertTrue(move.pending)
        assertEquals(ChannelMove.Step.Keep, move.check(listOf(3), last = true))
        assertFalse(move.pending)
    }

    @Test
    fun `a notification the app took away is never moved again`() {
        val move = ChannelMove<Int>()
        move.begin()
        // The app cancels the alarm notification; Android still lists it on the old channel.
        move.cancelled(2)
        assertEquals(ChannelMove.Step.MoveAgain(listOf(3)), move.check(listOf(2, 3), last = false))
        // Only the one taken away is left: the channel goes, and takes it along.
        assertEquals(ChannelMove.Step.Delete, move.check(listOf(2), last = true))
    }

    @Test
    fun `a cancel outside a chain is forgotten, and a new chain starts clean`() {
        val move = ChannelMove<Int>()
        move.cancelled(2)
        move.begin()
        assertEquals(ChannelMove.Step.MoveAgain(listOf(2)), move.check(listOf(2), last = false))
        move.cancelled(2)
        move.end()
        move.begin()
        assertEquals(ChannelMove.Step.MoveAgain(listOf(2)), move.check(listOf(2), last = false))
    }
}
