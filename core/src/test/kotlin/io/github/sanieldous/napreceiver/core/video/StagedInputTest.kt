package io.github.sanieldous.napreceiver.core.video

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

/** Issue #336, F5a: the decoder's memory is touched only when a sample is queued. */
class StagedInputTest {

    private val input = StagedInput()

    private fun codecs(capacity: Int = 16): ByteBuffer = ByteBuffer.allocateDirect(capacity)

    private fun ByteBuffer.all(): ByteArray = ByteArray(capacity()).also { duplicate().apply { clear() }.get(it) }

    private fun write(index: Int, codecs: ByteBuffer, vararg bytes: Byte) {
        val buffer = assertNotNull(input.handOut(index, codecs))
        buffer.put(bytes)
        buffer.flip()
    }

    @Test
    fun `a written sample leaves the decoder's buffer alone until it is queued`() {
        val codecs = codecs()
        write(3, codecs, 1, 2, 3)
        assertContentEquals(ByteArray(16), codecs.all())
        input.fill(3, 0, 3) { codecs }
        assertContentEquals(byteArrayOf(1, 2, 3) + ByteArray(13), codecs.all())
    }

    @Test
    fun `the decoder's buffer is asked for again, and only the new one is written to`() {
        val old = codecs()
        val fresh = codecs()
        write(0, old, 1, 2, 3)
        input.fill(0, 0, 3) { fresh }
        assertContentEquals(ByteArray(16), old.all())
        assertContentEquals(byteArrayOf(1, 2, 3) + ByteArray(13), fresh.all())
    }

    @Test
    fun `a decoder that failed throws, and nothing is copied`() {
        val codecs = codecs()
        write(0, codecs, 1, 2, 3)
        val failure = IllegalStateException("the decoder has failed")
        assertSame(failure, assertFailsWith<IllegalStateException> { input.fill(0, 0, 3) { throw failure } })
        assertFailsWith<IllegalStateException> { input.fill(0, 0, 3) { null } }
        assertContentEquals(ByteArray(16), codecs.all())
    }

    @Test
    fun `exactly offset and size are copied, wherever the decoder's buffer stands`() {
        val codecs = codecs(6).apply { limit(1) }
        write(0, codecs, 1, 2, 3, 4, 5, 6)
        input.fill(0, 2, 3) { codecs }
        assertContentEquals(byteArrayOf(0, 0, 3, 4, 5, 0), codecs.all())
    }

    @Test
    fun `position and limit of the handed out buffer stay as Media3 left them`() {
        val codecs = codecs()
        val buffer = assertNotNull(input.handOut(0, codecs))
        buffer.put(byteArrayOf(1, 2, 3, 4)).flip()
        buffer.position(1)
        assertEquals(2, input.writtenFrom(2))
        input.fill(0, 0, 4) { codecs }
        assertEquals(1, buffer.position())
        assertEquals(4, buffer.limit())
    }

    @Test
    fun `the end of the stream asks for no buffer`() {
        input.fill(1000, 0, 0) { error("not asked for") }
    }

    @Test
    fun `a buffer not handed out is refused`() {
        write(0, codecs(), 1)
        assertFailsWith<IllegalStateException> { input.fill(1, 0, 1) { error("not asked for") } }
        assertNull(input.handOut(0, null))
        assertFailsWith<IllegalStateException> { input.fill(0, 0, 1) { error("not asked for") } }
    }

    @Test
    fun `the buffer is as large as the decoder's, empty, and the same from sample to sample`() {
        val first = assertNotNull(input.handOut(0, codecs().order(ByteOrder.LITTLE_ENDIAN)))
        first.put(1).flip()
        val second = assertNotNull(input.handOut(1, codecs().order(ByteOrder.LITTLE_ENDIAN)))
        assertSame(first, second)
        assertEquals(ByteOrder.LITTLE_ENDIAN, second.order())
        assertEquals(0, second.position())
        assertEquals(16, second.limit())
    }

    @Test
    fun `a decoder's buffer of another size gets one of that size`() {
        for (capacity in listOf(16, 8, 32, 16)) {
            val codecs = codecs(capacity)
            val sample = ByteArray(capacity) { (it + capacity).toByte() }
            assertEquals(capacity, assertNotNull(input.handOut(0, codecs)).capacity())
            write(0, codecs, *sample)
            input.fill(0, 0, capacity) { codecs }
            assertContentEquals(sample, codecs.all())
        }
    }

    @Test
    fun `no memory is an exception, as any failure of the decoder, and the next try may work`() {
        var full = true
        val input = StagedInput { capacity -> if (full) throw OutOfMemoryError("full") else ByteBuffer.allocateDirect(capacity) }
        val codecs = codecs()
        // An Exception, not an Error: GatedVideoRenderer keeps only those from the player.
        val failure = assertFailsWith<IllegalStateException> { input.handOut(0, codecs) }
        assertIs<OutOfMemoryError>(failure.cause)
        assertFailsWith<IllegalStateException> { input.fill(0, 0, 1) { error("not asked for") } }
        full = false
        assertNotNull(input.handOut(0, codecs)).put(7).flip()
        input.fill(0, 0, 1) { codecs }
        assertEquals(7, codecs.get(0))
    }
}
