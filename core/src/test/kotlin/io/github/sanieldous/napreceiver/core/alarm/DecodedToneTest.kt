package io.github.sanieldous.napreceiver.core.alarm

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DecodedToneTest {

    @Test
    fun `short sounds stay in memory, longer ones go to a file, the longest are not kept`() {
        assertEquals(DecodedTone.Place.MEMORY, DecodedTone.placeFor(0))
        assertEquals(DecodedTone.Place.MEMORY, DecodedTone.placeFor(DecodedTone.MEMORY_CAP_BYTES))
        assertEquals(DecodedTone.Place.FILE, DecodedTone.placeFor(DecodedTone.MEMORY_CAP_BYTES + 1))
        assertEquals(DecodedTone.Place.FILE, DecodedTone.placeFor(DecodedTone.DISK_CAP_BYTES))
        assertEquals(DecodedTone.Place.TOO_LONG, DecodedTone.placeFor(DecodedTone.DISK_CAP_BYTES + 1))
    }

    @Test
    fun `the caps hold the sounds they are meant for`() {
        val stereo48kPerSecond = 48_000L * 2 * 2
        // The phone's alarm sounds, a few seconds long, stay in memory.
        assertTrue(10 * stereo48kPerSecond <= DecodedTone.MEMORY_CAP_BYTES)
        // Two and a half minutes of stereo still play on the app's own output.
        assertTrue(150 * stereo48kPerSecond <= DecodedTone.DISK_CAP_BYTES)
        assertTrue(DecodedTone.MEMORY_CAP_BYTES < DecodedTone.DISK_CAP_BYTES)
    }

    @Test
    fun `a sound of the media store is its own key`() {
        val uri = "content://media/internal/audio/media/42"
        assertEquals(DecodedTone.key(uri, null, null), DecodedTone.key(uri, null, "ignored"))
        assertNotEquals(DecodedTone.key(uri, null, null), DecodedTone.key("content://media/internal/audio/media/43", null, null))
    }

    @Test
    fun `the default sound's key changes with the sound the phone has set`() {
        val default = "content://settings/system/alarm_alert"
        val before = DecodedTone.key(default, 4, "content://media/internal/audio/media/1")
        val after = DecodedTone.key(default, 4, "content://media/internal/audio/media/2")
        assertNotEquals(before, after)
        // The same sound behind another type of default is another copy.
        assertNotEquals(before, DecodedTone.key("content://settings/system/ringtone", 1, "content://media/internal/audio/media/1"))
        // Nothing set on the phone: nothing to decode.
        assertNull(DecodedTone.key(default, 4, null))
    }

    @Test
    fun `the loop runs the end of the sound straight into its start`() {
        val total = 10_000L
        val chunk = 4_000
        var position = 0L
        val pieces = mutableListOf<Pair<Long, Int>>()
        repeat(6) {
            val piece = DecodedTone.piece(position, total, chunk)
            pieces += position to piece
            position = DecodedTone.advance(position, piece, total)
        }
        assertEquals(
            listOf(0L to 4_000, 4_000L to 4_000, 8_000L to 2_000, 0L to 4_000, 4_000L to 4_000, 8_000L to 2_000),
            pieces,
        )
        // Every byte once per loop, none twice, none left out.
        assertEquals(2 * total, pieces.sumOf { it.second.toLong() })
    }

    @Test
    fun `a sound shorter than one piece is written whole every time`() {
        assertEquals(400, DecodedTone.piece(0, 400, 4_000))
        assertEquals(0L, DecodedTone.advance(0, 400, 400))
    }

    @Test
    fun `a write of part of a piece goes on where it stopped`() {
        assertEquals(1_000L, DecodedTone.advance(0, 1_000, 10_000))
        assertEquals(3_000, DecodedTone.piece(1_000, 10_000, 3_000))
    }

    @Test
    fun `nonsense positions are refused`() {
        assertFailsWith<IllegalArgumentException> { DecodedTone.piece(10, 10, 4) }
        assertFailsWith<IllegalArgumentException> { DecodedTone.piece(0, 0, 4) }
        assertFailsWith<IllegalArgumentException> { DecodedTone.piece(0, 10, 0) }
    }

    @Test
    fun `the reasons in the log name no sound`() {
        DecodedTone.Fallback.entries.forEach { reason ->
            assertTrue("content://" !in reason.log && "/" !in reason.log, reason.name)
        }
    }
}
