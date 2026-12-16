package io.github.sanieldous.napreceiver.core.stream

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.TreeSet
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RtpWrapGuardTest {

    /** An RTP packet of version 2 with [sequence], [timestamp] and [payload]. */
    private fun rtp(sequence: Int, timestamp: Long, payloadType: Int = 96, marker: Boolean = false, payload: Int = 20): ByteArray =
        ByteArray(RtpWrapGuard.RTP_HEADER_BYTES + payload).also {
            it[0] = 0x80.toByte()
            it[1] = ((if (marker) 0x80 else 0) or payloadType).toByte()
            it[2] = (sequence ushr 8).toByte()
            it[3] = sequence.toByte()
            it[4] = (timestamp ushr 24).toByte()
            it[5] = (timestamp ushr 16).toByte()
            it[6] = (timestamp ushr 8).toByte()
            it[7] = timestamp.toByte()
            for (i in RtpWrapGuard.RTP_HEADER_BYTES until it.size) it[i] = (i * 7).toByte()
        }

    private fun sequenceOf(packet: ByteArray, offset: Int = 0): Int =
        ((packet[offset + 2].toInt() and 0xFF) shl 8) or (packet[offset + 3].toInt() and 0xFF)

    private fun frame(channel: Int, packet: ByteArray): ByteArray =
        byteArrayOf('$'.code.toByte(), channel.toByte(), (packet.size ushr 8).toByte(), packet.size.toByte()) + packet

    /**
     * A camera's video: frames of [packetsPerFrame] packets that share a timestamp, numbered on from
     * [first] across the wrap, [count] packets in all.
     */
    private fun cameraVideo(first: Int, count: Int, packetsPerFrame: Int = 3): List<Pair<Int, Long>> =
        (0 until count).map { i -> ((first + i) and 0xFFFF) to (90_000L + (i / packetsPerFrame) * 6_000L) }

    // --- Media3 1.11.1, as it reads the packets of one channel --------------------------------------

    /**
     * Media3's RtpPacketReorderingQueue of 1.11.1, line by line, with the wrap error of
     * androidx/media#3621, and RtpExtractor around it: each packet is offered, then the queue is
     * emptied as far as it goes, with a cutoff 30 ms before the arrival.
     */
    private class Media3Reader {
        private class Held(val sequence: Int, val arrivalMs: Long)

        private val queue = TreeSet<Held> { a, b -> shift(a.sequence, b.sequence) }
        private var started = false
        private var lastReceived = -1
        private var lastDequeued = -1
        val delivered = mutableListOf<Int>()

        fun read(sequence: Int, arrivalMs: Long) {
            offer(sequence, arrivalMs)
            while (true) delivered += poll(arrivalMs - 30) ?: return
        }

        private fun offer(sequence: Int, arrivalMs: Long) {
            if (!started) {
                queue.clear()
                lastDequeued = previous(sequence)
                started = true
                add(Held(sequence, arrivalMs))
                return
            }
            val expected = next(lastReceived)
            if (abs(shift(sequence, expected)) < LEAP) {
                if (shift(sequence, lastDequeued) > 0) add(Held(sequence, arrivalMs))
            } else {
                lastDequeued = previous(sequence)
                queue.clear()
                add(Held(sequence, arrivalMs))
            }
        }

        private fun poll(cutoffMs: Long): Int? {
            val head = queue.firstOrNull() ?: return null
            if (head.sequence == next(lastDequeued) || cutoffMs >= head.arrivalMs) {
                queue.pollFirst()
                lastDequeued = head.sequence
                return head.sequence
            }
            return null
        }

        private fun add(held: Held) {
            lastReceived = held.sequence
            queue.add(held)
        }

        companion object {
            const val LEAP = 1000
            const val MAX = 65535

            fun next(sequence: Int) = Math.floorMod(sequence + 1, MAX + 1)
            fun previous(sequence: Int) = Math.floorMod(sequence - 1, MAX + 1)

            fun shift(sequence: Int, previous: Int): Int {
                val plain = sequence - previous
                if (abs(plain) > LEAP) {
                    val shift = minOf(sequence, previous) - maxOf(sequence, previous) + MAX
                    if (shift < LEAP) return if (sequence < previous) shift else -shift
                }
                return plain
            }
        }
    }

    /** Feeds [packets] through [guard] (if any) and Media3's queue; the packets Media3 hands on, by index. */
    private fun throughMedia3(packets: List<Pair<Int, Long>>, guard: RtpWrapGuard?): List<Int> {
        val reader = Media3Reader()
        val indexOf = HashMap<Int, ArrayDeque<Int>>()
        packets.forEachIndexed { index, (sequence, timestamp) ->
            val packet = rtp(sequence, timestamp)
            guard?.rewrite(0, packet, 0, packet.size)
            val seen = sequenceOf(packet)
            indexOf.getOrPut(seen) { ArrayDeque() }.addLast(index)
            reader.read(seen, arrivalMs = index * 10L)
        }
        return reader.delivered.map { indexOf.getValue(it).removeFirst() }
    }

    @Test
    fun `media3 alone loses the packet numbered 0 at every wrap`() {
        val packets = cameraVideo(first = 65_000, count = 140_000)
        val delivered = throughMedia3(packets, guard = null)
        val lost = packets.indices.toSet() - delivered.toSet()
        // The camera wraps three times; each time the packet after 65535 is gone.
        assertEquals(setOf(536, 66_072, 131_608), lost)
        assertTrue(lost.all { packets[it].first == 0 })
    }

    @Test
    fun `with the guard media3 hands on every packet, in order, across many wraps`() {
        val jumps = mutableListOf<Pair<Int, Int>>()
        val packets = cameraVideo(first = 65_000, count = 140_000)
        val delivered = throughMedia3(packets, RtpWrapGuard { _, from, to -> jumps += from to to })
        assertEquals(packets.indices.toList(), delivered)
        assertTrue(jumps.isNotEmpty())
        assertTrue(jumps.all { (from, to) -> from >= RtpWrapGuard.GUARD_START && to == RtpWrapGuard.RESTART_AT })
    }

    @Test
    fun `the guard renumbers only where a frame begins, so that no frame spans the jump`() {
        val guard = RtpWrapGuard()
        val packets = cameraVideo(first = 61_000, count = 2_000, packetsPerFrame = 5)
        var previous: Pair<Int, Long>? = null
        packets.forEach { (sequence, timestamp) ->
            val packet = rtp(sequence, timestamp)
            guard.rewrite(0, packet, 0, packet.size)
            val seen = sequenceOf(packet)
            previous?.let { (lastSeen, lastTimestamp) ->
                // Media3's readers check the numbers within a frame: there they follow each other.
                if (timestamp == lastTimestamp) assertEquals((lastSeen + 1) and 0xFFFF, seen)
            }
            assertTrue(seen < 65_535, "never near the wrap: $seen")
            previous = seen to timestamp
        }
    }

    @Test
    fun `numbers far from the wrap stay as the camera sent them`() {
        val guard = RtpWrapGuard { _, _, _ -> error("no jump") }
        cameraVideo(first = 100, count = 50_000).forEach { (sequence, timestamp) ->
            val packet = rtp(sequence, timestamp)
            val before = packet.copyOf()
            guard.rewrite(0, packet, 0, packet.size)
            assertContentEquals(before, packet)
        }
    }

    @Test
    fun `each channel is renumbered on its own, the first packet near the wrap at once`() {
        val jumps = mutableListOf<Pair<Int, Int>>()
        val guard = RtpWrapGuard { channel, from, _ -> jumps += channel to from }
        val first = rtp(65_000, 1)
        guard.rewrite(0, first, 0, first.size)
        assertEquals(RtpWrapGuard.RESTART_AT, sequenceOf(first))
        val audio = rtp(10, 1, payloadType = 8)
        guard.rewrite(2, audio, 0, audio.size)
        assertEquals(10, sequenceOf(audio))
        val second = rtp(65_001, 2)
        guard.rewrite(0, second, 0, second.size)
        assertEquals(RtpWrapGuard.RESTART_AT + 1, sequenceOf(second))
        // Across the camera's own wrap the new numbers simply go on.
        val afterWrap = rtp(0, 3)
        guard.rewrite(0, afterWrap, 0, afterWrap.size)
        assertEquals(RtpWrapGuard.RESTART_AT + 536, sequenceOf(afterWrap))
        assertEquals(listOf(0 to 65_000), jumps)
    }

    @Test
    fun `a first packet below the guard stays as it is`() {
        val guard = RtpWrapGuard { _, _, _ -> error("no jump") }
        val first = rtp(RtpWrapGuard.GUARD_START - 1, 1)
        guard.rewrite(0, first, 0, first.size)
        assertEquals(RtpWrapGuard.GUARD_START - 1, sequenceOf(first))
    }

    @Test
    fun `a session whose first frame spans the wrap loses nothing with the guard`() {
        // The first frame is numbered 65534, 65535, 0, 1, 2.
        val packets = cameraVideo(first = 65_534, count = 1_000, packetsPerFrame = 5)
        assertEquals(setOf(2), packets.indices.toSet() - throughMedia3(packets, guard = null).toSet())
        assertEquals(packets.indices.toList(), throughMedia3(packets, RtpWrapGuard()))
    }

    @Test
    fun `rtcp, other versions and short packets are left alone`() {
        val guard = RtpWrapGuard { _, _, _ -> error("no jump") }
        for (type in 200..204) {
            val report = rtp(65_000, 1).also { it[1] = type.toByte() }
            val next = rtp(65_001, 2).also { it[1] = type.toByte() }
            guard.rewrite(1, report, 0, report.size)
            val before = next.copyOf()
            guard.rewrite(1, next, 0, next.size)
            assertContentEquals(before, next)
        }
        val oldVersion = rtp(65_000, 1).also { it[0] = 0x40 }
        guard.rewrite(4, oldVersion, 0, oldVersion.size)
        val oldVersionNext = rtp(65_001, 2).also { it[0] = 0x40 }
        val before = oldVersionNext.copyOf()
        guard.rewrite(4, oldVersionNext, 0, oldVersionNext.size)
        assertContentEquals(before, oldVersionNext)
        val short = ByteArray(8)
        guard.rewrite(0, short, 0, short.size)
        assertContentEquals(ByteArray(8), short)
    }

    // --- F5b: RTP-Info against the first packet ---------------------------------------------------

    private data class Noted(val channel: Int, val clockHz: Int?, val rtpTime: Long, val firstTimestamp: Long)

    /** A description as the test camera sends it: video and sound, each with its control. */
    private val description = "v=0\r\nm=video 0 RTP/AVP 96\r\na=rtpmap:96 H264/90000\r\na=control:trackID=0\r\n" +
        "m=audio 0 RTP/AVP 8\r\na=rtpmap:8 PCMA/8000\r\na=control:trackID=1\r\n"

    private fun noting(noted: MutableList<Noted>, failed: MutableList<Throwable> = mutableListOf()) = RtpWrapGuard(
        onRtpInfo = { channel, clock, time, first -> noted += Noted(channel, clock, time, first) },
        onRtpInfoFailed = { failed += it },
    )

    @Test
    fun `a rtptime that differs from the first packet of its channel is told once, with the clock of its payload type`() {
        val noted = mutableListOf<Noted>()
        val guard = noting(noted)
        guard.sdp(description)
        guard.rtpInfo("url=rtsp://192.0.2.10/cam/trackID=0;seq=100;rtptime=5000,url=rtsp://192.0.2.10/cam/trackID=1;seq=200;rtptime=1000")
        guard.rewrite(0, rtp(100, 5_000), 0, RtpWrapGuard.RTP_HEADER_BYTES)
        guard.rewrite(2, rtp(200, 1_800, payloadType = 8), 0, RtpWrapGuard.RTP_HEADER_BYTES)
        guard.rewrite(2, rtp(201, 1_960, payloadType = 8), 0, RtpWrapGuard.RTP_HEADER_BYTES)
        assertEquals(listOf(Noted(2, 8_000, 1_000, 1_800)), noted)
    }

    @Test
    fun `an answer that comes after the first packet is compared then, one without seq or of no known track not at all`() {
        val noted = mutableListOf<Noted>()
        val guard = noting(noted)
        guard.sdp(description)
        guard.rewrite(0, rtp(100, 5_000), 0, RtpWrapGuard.RTP_HEADER_BYTES)
        guard.rewrite(2, rtp(300, 77, payloadType = 8), 0, RtpWrapGuard.RTP_HEADER_BYTES)
        guard.rtpInfo("url=rtsp://192.0.2.10/cam/trackID=1;rtptime=4000, url=rtsp://192.0.2.10/cam/trackID=0;seq=100;rtptime=4100, " +
            "url=rtsp://192.0.2.10/cam/trackID=7;seq=300;rtptime=9")
        assertEquals(listOf(Noted(0, 90_000, 4_100, 5_000)), noted)
    }

    @Test
    fun `the sound is never compared with the video's rtptime, even when their numbers meet`() {
        val noted = mutableListOf<Noted>()
        val guard = noting(noted)
        guard.sdp(description)
        // Only the video's entry names number 300; the first packet of the sound has it too.
        guard.rtpInfo("url=rtsp://192.0.2.10/cam/trackID=0;seq=300;rtptime=4000")
        guard.rewrite(2, rtp(300, 77, payloadType = 8), 0, RtpWrapGuard.RTP_HEADER_BYTES)
        guard.rewrite(0, rtp(300, 4_500), 0, RtpWrapGuard.RTP_HEADER_BYTES)
        assertEquals(listOf(Noted(0, 90_000, 4_000, 4_500)), noted)
    }

    @Test
    fun `the guard of a connection finds the clocks in the sdp and rtp-info in the answer to play`() {
        val out = ByteArrayOutputStream()
        out.write(message("RTSP/1.0 200 OK", "CSeq: 2", body = description))
        out.write(message("RTSP/1.0 200 OK", "CSeq: 4", "Session: 1", "RTP-Info: url=rtsp://192.0.2.10/cam/trackID=1;seq=9;rtptime=16000"))
        out.write(frame(2, rtp(9, 24_000, payloadType = 8)))
        out.write(frame(2, rtp(10, 24_160, payloadType = 8)))
        val sent = out.toByteArray()
        listOf(1, 3, 4096).forEach { piece ->
            val noted = mutableListOf<Noted>()
            assertContentEquals(sent, readAll(InterleavedRtpGuard(Trickle(sent, piece), noting(noted)), 1_000))
            assertEquals(listOf(Noted(2, 8_000, 16_000, 24_000)), noted, "pieces of $piece")
        }
    }

    @Test
    fun `a failure to read rtp-info is told once, the stream passes and nothing more is compared`() {
        val noted = mutableListOf<Noted>()
        val failed = mutableListOf<Throwable>()
        val guard = RtpWrapGuard(
            onRtpInfo = { channel, clock, time, first ->
                noted += Noted(channel, clock, time, first)
                throw IllegalStateException("test")
            },
            onRtpInfoFailed = { failed += it },
        )
        guard.sdp(description)
        guard.rewrite(2, rtp(9, 24_000, payloadType = 8), 0, RtpWrapGuard.RTP_HEADER_BYTES)
        guard.rtpInfo("url=rtsp://192.0.2.10/cam/trackID=1;seq=9;rtptime=16000")
        guard.rtpInfo("url=rtsp://192.0.2.10/cam/trackID=1;seq=9;rtptime=16000")
        guard.sdp(description)
        val packet = rtp(10, 24_160, payloadType = 8)
        guard.rewrite(2, packet, 0, RtpWrapGuard.RTP_HEADER_BYTES)
        assertEquals(10, sequenceOf(packet))
        assertEquals(1, noted.size)
        assertEquals(1, failed.size)
        // Also when it fails as the first packet is compared.
        val late = RtpWrapGuard(onRtpInfo = { _, _, _, _ -> throw IllegalStateException("test") }, onRtpInfoFailed = { failed += it })
        late.sdp(description)
        late.rtpInfo("url=rtsp://192.0.2.10/cam/trackID=1;seq=9;rtptime=16000")
        late.rewrite(2, rtp(9, 24_000, payloadType = 8), 0, RtpWrapGuard.RTP_HEADER_BYTES)
        assertEquals(2, failed.size)
    }

    // --- the stream of the connection ----------------------------------------------------------------

    private fun message(vararg lines: String, body: String = ""): ByteArray {
        val head = lines.joinToString("") { "$it\r\n" } +
            (if (body.isNotEmpty()) "Content-Length: ${body.toByteArray().size}\r\n" else "") + "\r\n"
        return (head + body).toByteArray()
    }

    /** A connection as a camera sends it: answers, packets of picture and sound near the wrap, RTCP. */
    private fun connection(): Pair<ByteArray, List<Int>> {
        val out = ByteArrayOutputStream()
        val starts = mutableListOf<Int>()
        fun put(bytes: ByteArray, packet: Boolean = false) {
            if (packet) starts += out.size() + 4
            out.write(bytes)
        }
        put(message("RTSP/1.0 200 OK", "CSeq: 1", "Public: OPTIONS, DESCRIBE"))
        // An SDP body with a dollar sign and CR LF inside, which is no packet.
        put(message("RTSP/1.0 200 OK", "CSeq: 2", body = "v=0\r\ns=\$weird\r\nm=video 0 RTP/AVP 96\r\n\$\r\n"))
        put(message("RTSP/1.0 200 OK", "CSeq: 3", "Session: 1", "RTP-Info: url=x;seq=65000;rtptime=0"))
        var timestamp = 0L
        for (i in 0 until 600) {
            if (i % 3 == 0) timestamp += 6_000
            put(frame(0, rtp((65_000 + i) and 0xFFFF, timestamp, payload = if (i % 7 == 0) 1_400 else 40)), packet = true)
            if (i % 5 == 0) put(frame(2, rtp((65_400 + i / 5) and 0xFFFF, timestamp, payloadType = 8, payload = 320)), packet = true)
            if (i % 50 == 0) put(frame(1, rtp(0, 0, payloadType = 200 - 128, marker = true, payload = 16)))
            if (i == 300) put(message("RTSP/1.0 200 OK", "CSeq: 4", "Session: 1"))
        }
        return out.toByteArray() to starts
    }

    /** Reads all of [input] with reads of [chunk] bytes, single bytes for 1. */
    private fun readAll(input: InputStream, chunk: Int): ByteArray {
        val out = ByteArrayOutputStream()
        if (chunk == 1) {
            while (true) out.write(input.read().takeIf { it >= 0 } ?: break)
        } else {
            val buffer = ByteArray(chunk)
            while (true) {
                val count = input.read(buffer, 0, buffer.size)
                if (count < 0) break
                out.write(buffer, 0, count)
            }
        }
        return out.toByteArray()
    }

    /** A camera whose bytes come in pieces of [piece], as TCP hands them over. */
    private class Trickle(private val bytes: ByteArray, private val piece: Int) : InputStream() {
        private var position = 0

        override fun read(): Int = if (position < bytes.size) bytes[position++].toInt() and 0xFF else -1

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (position >= bytes.size) return -1
            val count = minOf(len, piece, bytes.size - position)
            System.arraycopy(bytes, position, b, off, count)
            position += count
            return count
        }
    }

    @Test
    fun `every byte passes and only the sequence numbers of rtp change, however the bytes come`() {
        val (sent, packetStarts) = connection()
        val expected = sent.copyOf().also { copy ->
            val guard = RtpWrapGuard()
            // The reference: the same guard on each packet where it stands.
            packetStarts.forEach { start ->
                val channel = copy[start - 3].toInt() and 0xFF
                val length = ((copy[start - 2].toInt() and 0xFF) shl 8) or (copy[start - 1].toInt() and 0xFF)
                guard.rewrite(channel, copy, start, length)
            }
        }
        assertTrue(!expected.contentEquals(sent), "the stream comes near the wrap")
        for (piece in listOf(1, 2, 3, 5, 13, 100, 1_500, 70_000)) {
            for (chunk in listOf(1, 7, 512, 20_000)) {
                val read = readAll(InterleavedRtpGuard(Trickle(sent, piece), RtpWrapGuard()), chunk)
                assertContentEquals(expected, read, "pieces of $piece, reads of $chunk")
            }
        }
    }

    @Test
    fun `the packets media3 gets go on without a gap`() {
        val (sent, packetStarts) = connection()
        val read = readAll(InterleavedRtpGuard(ByteArrayInputStream(sent), RtpWrapGuard()), 4_096)
        // Media3's way of reading the video channel: its numbers, through its queue.
        val reader = Media3Reader()
        val video = packetStarts.filter { read[it - 3].toInt() == 0 }
        video.forEachIndexed { index, start -> reader.read(sequenceOf(read, start), arrivalMs = index * 10L) }
        assertEquals(600, video.size)
        assertEquals(600, reader.delivered.size)
        // Without the guard, the packet after 65535 would be gone.
        val unguarded = Media3Reader()
        video.forEachIndexed { index, start -> unguarded.read(sequenceOf(sent, start), arrivalMs = index * 10L) }
        assertEquals(599, unguarded.delivered.size)
    }

    @Test
    fun `a packet cut short by the end of the connection is handed on as it came`() {
        val whole = frame(0, rtp(65_100, 1)) + frame(0, rtp(65_101, 2))
        val cut = whole.copyOf(whole.size - 10)
        val read = readAll(InterleavedRtpGuard(ByteArrayInputStream(cut), RtpWrapGuard()), 64)
        assertEquals(cut.size, read.size)
        assertEquals(RtpWrapGuard.RESTART_AT, sequenceOf(read, 4))
        // The second header is there in full, so it is renumbered; its payload is cut.
        assertEquals(RtpWrapGuard.RESTART_AT + 1, sequenceOf(read, 4 + 32 + 4))
        assertEquals(-1, InterleavedRtpGuard(ByteArrayInputStream(ByteArray(0)), RtpWrapGuard()).read())
    }
}
