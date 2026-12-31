package io.github.sanieldous.napreceiver.core.video

import java.nio.ByteBuffer

/**
 * Issue #336, F5a: the memory of the app's own that Media3 writes a video sample into, instead of
 * the memory of the decoder. One per decoder.
 *
 * Android frees the input buffers of a decoder that failed before it tells the app of the failure.
 * Media3 asks for a buffer once, holds it until a sample arrives, and writes into it; in between
 * the memory may be gone, and the write ends the whole app (SIGSEGV), the sound and the alarm with
 * it. So Media3 gets this memory, and [fill] copies the sample into the decoder's buffer only when
 * it is queued, right after asking for that buffer again: a decoder that has failed answers with
 * an exception. What stays is a failure between that answer and the end of the copy: rare, but
 * seen in the emulator (spec section 7).
 *
 * Media3 holds one input buffer at a time, so one is enough here. The memory is kept from sample
 * to sample. Used from the playback thread only.
 */
public class StagedInput(private val allocate: (Int) -> ByteBuffer = ByteBuffer::allocateDirect) {
    private var memory: ByteBuffer? = null

    /** [memory], cut to the capacity of the decoder's buffer. */
    private var staged: ByteBuffer? = null

    /** A second view of [staged] to read from, so that the position and limit Media3 set stay. */
    private var reader: ByteBuffer? = null
    private var stagedIndex = NONE

    /**
     * What to write the next sample into, in place of [codecs], the decoder's input buffer [index]:
     * empty and exactly as large, so that a sample too large for the decoder is still found out.
     * Null if the decoder gave none. Throws an [IllegalStateException] if the phone has no memory
     * for it: an [OutOfMemoryError] would pass the renderer, which stops exceptions only, and end
     * the app; this way only the picture fails, and the sound plays on.
     */
    public fun handOut(index: Int, codecs: ByteBuffer?): ByteBuffer? {
        stagedIndex = NONE
        if (codecs == null) return null
        val buffer = staged?.takeIf { it.capacity() == codecs.capacity() } ?: cut(codecs.capacity())
        buffer.clear()
        buffer.order(codecs.order())
        stagedIndex = index
        return buffer
    }

    /**
     * Copies [size] bytes from [offset] on of what was written for the input buffer [index] to the
     * same place of the decoder's buffer, which [codecs] asks for only now; what it throws comes
     * out, and nothing is copied then. Size 0, as at the end of the stream, needs no buffer.
     */
    public fun fill(index: Int, offset: Int, size: Int, codecs: () -> ByteBuffer?) {
        if (size <= 0) return
        check(index == stagedIndex) { "input buffer $index was not handed out" }
        val from = checkNotNull(reader)
        from.clear()
        from.position(offset).limit(offset + size)
        val to = checkNotNull(codecs()) { "the decoder gave no input buffer $index" }
        to.clear()
        to.position(offset)
        to.put(from)
    }

    /** How many bytes from [offset] on were written for the handed out buffer, once it is flipped. */
    public fun writtenFrom(offset: Int): Int = (checkNotNull(staged).limit() - offset).coerceAtLeast(0)

    /** New memory only when a decoder's buffer is larger than every one before. */
    private fun cut(capacity: Int): ByteBuffer {
        val whole = memory?.takeIf { it.capacity() >= capacity } ?: allocated(capacity).also { memory = it }
        whole.clear()
        whole.limit(capacity)
        return whole.slice().also {
            staged = it
            reader = it.duplicate()
        }
    }

    private fun allocated(capacity: Int): ByteBuffer = try {
        allocate(capacity)
    } catch (e: OutOfMemoryError) {
        throw IllegalStateException("no memory for the input of the video decoder ($capacity bytes)", e)
    }

    private companion object {
        const val NONE = -1
    }
}
