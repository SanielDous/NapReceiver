package io.github.sanieldous.napreceiver.core.stream

import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream

/**
 * Issue #140: keeps the RTP sequence numbers of every interleaved channel clear of their wrap from
 * 65535 to 0.
 *
 * Media3 1.11.1 loses the packet numbered 0 that follows 65535: its reordering queue computes the
 * distance between the two as 0 instead of 1 (`RtpPacketReorderingQueue`, androidx/media#3621,
 * fixed in its main branch after 1.12.0-rc01, in no release yet). With RTP over TCP nothing else
 * is ever lost, so this is the one gap of the stream: in the picture a frame, and when the packet
 * belonged to a key frame, everything up to the next one ("Received RTP packet with unexpected
 * sequence number. Expected: 0; received: 1" in the log). A camera that sends 1 Mbit/s wraps about
 * every 12 minutes.
 *
 * So the numbers the player sees never come near the wrap: once a channel's number reaches
 * [GUARD_START], its next packet that begins a new frame (a timestamp other than the packet
 * before) is renumbered to [RESTART_AT], and the channel goes on from there. Media3 takes a jump of
 * that size as a new start of the stream and loses nothing; its readers check the numbers only
 * within one frame, which never spans the jump (a reader of sound notes the jump with a warning and
 * keeps the packet). The first packet of a channel at or above [GUARD_START] is renumbered as
 * well, wherever in its frame it stands, so that a first frame cannot span the wrap either: Media3
 * has no number of the channel yet, so this is no jump for it. Apart from that, a channel whose
 * packets all share one timestamp is never renumbered.
 *
 * What Media3 1.11.1 logs around this, all harmless: at a jump, a reader of sound without frames
 * of several packets (`RtpPcmReader`, also Opus and AMR) warns "Expected: 61440; received: 4096"
 * and keeps the packet. A connection may begin within a frame of several packets; the H.264 and
 * H.265 readers then drop the rest of that frame, which could not be decoded anyway, with
 * "Expected: 0; received: <the first number>. Dropping packet." (0 is what a reader that has no
 * number yet expects). That happens with and without the guard.
 *
 * RTCP is left as it is. One instance belongs to one connection; [rewrite] is called on the
 * thread that reads it. [onRenumbered] hears of each jump, and whether it was the channel's first
 * packet.
 *
 * F5b, issue #150: it also compares, once per channel, the `rtptime` the answer to PLAY announced
 * in `RTP-Info` ([rtpInfo]) with the timestamp of the channel's first packet. An entry of
 * `RTP-Info` belongs to a channel when its URL names the `a=control` of a media section of the
 * description ([sdp]) whose payload type the channel's first packet carries, and its `seq` is the
 * number of that packet; so the sound is never compared with the video's `rtptime`. The clock is
 * the one `a=rtpmap` gives in that media section. Media3's readers of sound may take the announced
 * value as the base of their times ([SessionRenewal.rtpInfo]). [onRtpInfo] hears of each that
 * differs. [onRtpInfoSummary] hears once per connection how many entries there were, how many
 * belonged to a track, and for each channel compared how many ticks its first packet lies after
 * the announced value (negative: before): once every such entry was compared, or [SUMMARY_PACKETS]
 * packets after `RTP-Info`. Should the reading of a description or of `RTP-Info` ever fail, the
 * stream passes as before, [onRtpInfoFailed] hears of it once, and nothing more is compared on this
 * connection.
 */
public class RtpWrapGuard(
    private val onRtpInfo: (channel: Int, clockHz: Int?, rtpTime: Long, firstTimestamp: Long) -> Unit = { _, _, _, _ -> },
    private val onRtpInfoFailed: (Throwable) -> Unit = {},
    private val onRtpInfoSummary: (entries: Int, matched: Int, laterTicks: Map<Int, Long>) -> Unit = { _, _, _ -> },
    /**
     * N3, issue #301: each RTP packet of the sound as it is read from the connection, with its
     * timestamp and the clock of its track ([SoundLag]). On the thread that reads; keep it short.
     */
    private val onAudioPacket: (timestamp: Long, clockHz: Int) -> Unit = { _, _ -> },
    /**
     * Issue #312: once per connection, a payload type the picture and the sound of the description
     * share: [onAudioPacket] hears of none of its packets.
     */
    private val onSharedPayloadType: (payloadType: Int) -> Unit = {},
    private val onRenumbered: (channel: Int, from: Int, to: Int, firstPacket: Boolean) -> Unit = { _, _, _, _ -> },
) {
    private class Channel {
        /** Added to the camera's numbers, modulo 2^16. */
        var offset = 0
        var lastTimestamp = NO_TIMESTAMP

        /** The camera's own number, timestamp and payload type of the first packet. */
        var firstSequence = -1
        var firstTimestamp = NO_TIMESTAMP
        var payloadType = -1
        var compared = false
    }

    /** F5b: a media section of the description: its payload type and the clock its `a=rtpmap` gives. */
    private class Section(val payloadType: Int, val audio: Boolean = false) {
        var clockHz: Int? = null
    }

    /** F5b: what `RTP-Info` announced for a track. */
    private class Announced(val rtpTime: Long, val clockHz: Int?)

    private val channels = HashMap<Int, Channel>()

    /** F5b: the media section of each `a=control`. */
    private val controls = HashMap<String, Section>()

    /** Issue #301: the media sections of the sound, by payload type; written and read by the one reading thread. */
    private val audioSections = HashMap<Int, Section>()

    /**
     * Issue #312: payload types a section of the picture uses as well. A camera may give its sound
     * and its picture the same dynamic payload type (each m-line is its own RTP session); a packet
     * of such a type cannot be told apart by its header, so it is told as sound of neither. Better
     * no word on the sound than the picture counted as sound: the watchdog would take a camera that
     * sends only its picture in a quiet room for one whose sound arrives and is not played.
     */
    private val videoPayloadTypes = HashSet<Int>()

    /** Issue #312: [onSharedPayloadType] was told. */
    private var sharedTold = false

    /** F5b: the `rtptime` that `RTP-Info` announced, by payload type and sequence number. */
    private val announced = HashMap<Pair<Int, Int>, Announced>()

    /** F5b: reading failed once; nothing more is compared. */
    private var failed = false

    /** F5b: the entries of `RTP-Info`, null before it came; those of a track; the channels compared. */
    private var entries: Int? = null
    private var matched = 0
    private val laterTicks = LinkedHashMap<Int, Long>()
    private var packetsSinceInfo = 0
    private var summarized = false

    /** F5b: the body of an RTSP message, a description or anything else. */
    public fun sdp(body: String) {
        reading {
            var section: Section? = null
            body.lineSequence().forEach { raw ->
                val line = raw.trim()
                when {
                    line.startsWith("m=") -> {
                        val fields = line.split(' ')
                        val audio = fields[0] == "m=audio"
                        section = fields.getOrNull(3)?.toIntOrNull()?.takeIf { it in PAYLOAD_TYPES }?.let { Section(it, audio) }
                        section?.takeIf { audio && audioSections.size < MAX_TRACKS }?.let { audioSections[it.payloadType] = it }
                        section?.takeIf { !audio && videoPayloadTypes.size < MAX_TRACKS }?.let { videoPayloadTypes += it.payloadType }
                    }
                    line.startsWith("a=control:") -> {
                        val control = line.removePrefix("a=control:").trim()
                        val current = section
                        if (current != null && control.isNotEmpty() && control != "*" && controls.size < MAX_TRACKS) {
                            controls[control] = current
                        }
                    }
                    else -> RTPMAP.matchEntire(line)?.let { match ->
                        val current = section ?: return@let
                        val clock = match.groupValues[2].toIntOrNull()?.takeIf { it > 0 }
                        if (match.groupValues[1].toIntOrNull() == current.payloadType && clock != null) current.clockHz = clock
                    }
                }
            }
            if (!sharedTold) {
                audioSections.keys.firstOrNull { it in videoPayloadTypes }?.let {
                    sharedTold = true
                    onSharedPayloadType(it)
                }
            }
        }
    }

    /** F5b: the value of an `RTP-Info` header line (RFC 2326, 12.33). */
    public fun rtpInfo(value: String) {
        reading {
            if (entries != null) return@reading
            val all = value.split(',')
            entries = all.size
            all.forEach { entry ->
                val parameters = entry.split(';').associate { part ->
                    part.substringBefore('=').trim().lowercase() to part.substringAfter('=', "").trim()
                }
                val url = parameters["url"] ?: return@forEach
                val sequence = parameters["seq"]?.toIntOrNull() ?: return@forEach
                val time = parameters["rtptime"]?.toLongOrNull() ?: return@forEach
                // Only a URL that names exactly one track.
                val section = controls.filterKeys { url == it || url.endsWith("/$it") }.values.toSet().singleOrNull() ?: return@forEach
                if (announced.size < MAX_TRACKS) {
                    announced[section.payloadType to (sequence and SEQUENCE_MASK)] = Announced(time and TIMESTAMP_MASK, section.clockHz)
                    matched++
                }
            }
            channels.forEach { (channel, state) -> compare(channel, state) }
            summarizeIfDone()
        }
    }

    private fun summarizeIfDone() {
        val count = entries ?: return
        if (summarized || (laterTicks.size < matched && packetsSinceInfo < SUMMARY_PACKETS)) return
        summarized = true
        onRtpInfoSummary(count, matched, laterTicks.toMap())
    }

    private inline fun reading(block: () -> Unit) {
        if (failed) return
        try {
            block()
        } catch (e: RuntimeException) {
            failed = true
            onRtpInfoFailed(e)
        }
    }

    private fun compare(channel: Int, state: Channel) {
        if (failed || state.compared || state.firstSequence < 0) return
        val announcement = announced[state.payloadType to state.firstSequence] ?: return
        state.compared = true
        val later = (state.firstTimestamp - announcement.rtpTime) and TIMESTAMP_MASK
        laterTicks[channel] = if (later >= 1L shl 31) later - (1L shl 32) else later
        if (announcement.rtpTime != state.firstTimestamp) {
            onRtpInfo(channel, announcement.clockHz, announcement.rtpTime, state.firstTimestamp)
        }
    }

    /**
     * Renumbers, in place, the RTP packet of interleaved [channel] whose first [length] bytes
     * (at least its fixed header) stand at [offset] in [data]. Anything that is no RTP packet of
     * version 2 stays as it is.
     */
    public fun rewrite(channel: Int, data: ByteArray, offset: Int, length: Int) {
        if (length < RTP_HEADER_BYTES) return
        if ((data[offset].toInt() and 0xFF) ushr 6 != RTP_VERSION) return
        // RTCP shares the first byte with RTP; its packet types 200 to 204 read as these (RFC 5761).
        if ((data[offset + 1].toInt() and 0x7F) in RTCP_TYPES) return
        val sequence = ((data[offset + 2].toInt() and 0xFF) shl 8) or (data[offset + 3].toInt() and 0xFF)
        val timestamp = ((data[offset + 4].toLong() and 0xFF) shl 24) or
            ((data[offset + 5].toLong() and 0xFF) shl 16) or
            ((data[offset + 6].toLong() and 0xFF) shl 8) or
            (data[offset + 7].toLong() and 0xFF)
        audioSections[data[offset + 1].toInt() and 0x7F]?.takeUnless { it.payloadType in videoPayloadTypes }?.let { section ->
            (section.clockHz ?: STATIC_CLOCKS[section.payloadType])?.let { onAudioPacket(timestamp, it) }
        }
        val state = channels.getOrPut(channel, ::Channel)
        if (state.firstSequence < 0) {
            state.firstSequence = sequence
            state.firstTimestamp = timestamp
            state.payloadType = data[offset + 1].toInt() and 0x7F
            reading { compare(channel, state) }
        }
        if (entries != null && !summarized) {
            packetsSinceInfo++
            reading { summarizeIfDone() }
        }
        var out = (sequence + state.offset) and SEQUENCE_MASK
        // The first packet of a channel may stand anywhere: Media3 has no number for it yet. So a
        // session whose first frame would span the wrap begins at RESTART_AT instead.
        val first = state.lastTimestamp == NO_TIMESTAMP
        val newFrame = !first && timestamp != state.lastTimestamp
        if ((first || newFrame) && out >= GUARD_START) {
            state.offset = (RESTART_AT - sequence) and SEQUENCE_MASK
            onRenumbered(channel, out, RESTART_AT, first)
            out = RESTART_AT
        }
        state.lastTimestamp = timestamp
        if (out != sequence) {
            data[offset + 2] = (out ushr 8).toByte()
            data[offset + 3] = out.toByte()
        }
    }

    public companion object {
        /**
         * From here on, the next new frame is renumbered. 4096 packets before the wrap: a frame
         * begins many times within them.
         */
        public const val GUARD_START: Int = 61_440

        /**
         * Where the numbers go on. Far more than Media3's 1000 away from where they were, so that
         * Media3 starts anew instead of waiting for the packets in between.
         */
        public const val RESTART_AT: Int = 4_096

        /** The fixed header of an RTP packet, with its sequence number and timestamp. */
        public const val RTP_HEADER_BYTES: Int = 12

        private const val RTP_VERSION = 2
        private const val SEQUENCE_MASK = 0xFFFF
        private const val NO_TIMESTAMP = -1L
        private const val TIMESTAMP_MASK = 0xFFFF_FFFFL
        private val RTCP_TYPES = 72..76
        private val RTPMAP = Regex("a=rtpmap:(\\d+) [^/\\s]+/(\\d+).*")
        private val PAYLOAD_TYPES = 0..127

        /** RFC 3551: the clocks of the static payload types of sound, for a description without `a=rtpmap`. */
        private val STATIC_CLOCKS = mapOf(0 to 8_000, 3 to 8_000, 4 to 8_000, 5 to 8_000, 7 to 8_000, 8 to 8_000, 9 to 8_000, 10 to 44_100, 11 to 44_100, 15 to 8_000, 18 to 8_000)

        /** More tracks than a camera ever describes; what lies beyond is not compared. */
        private const val MAX_TRACKS = 16

        /** F5b: the summary of `RTP-Info` comes at the latest this many packets after it. */
        public const val SUMMARY_PACKETS: Int = 200
    }
}

/**
 * Issue #140: the stream of an RTSP connection with RTP over TCP (RFC 2326, 10.12), with [guard]
 * applied to every interleaved packet before the player reads it. Every byte passes, in order and
 * unchanged apart from the sequence numbers.
 *
 * To know where a packet begins, it follows the connection exactly as Media3 1.11.1 reads it
 * (`RtspMessageChannel`): a unit that begins with `$` is a packet (channel, two bytes of length,
 * the packet); anything else is an RTSP message, read line by line (each ending with CR LF) up to
 * its start line, then its header lines up to an empty one, then as many bytes of body as its
 * Content-Length says. Of a packet, only its first [RtpWrapGuard.RTP_HEADER_BYTES] are held back
 * until they are all there; the camera sends them together.
 *
 * Only for the one thread that reads the connection, as Media3 does.
 */
public class InterleavedRtpGuard(input: InputStream, private val guard: RtpWrapGuard) : FilterInputStream(input) {
    private val buffer = ByteArray(BUFFER_BYTES)

    /** The bytes in [buffer]: [start] to [ready] may be read, [ready] to [end] are not looked at yet. */
    private var start = 0
    private var ready = 0
    private var end = 0
    private var ended = false

    private var part = Part.START

    /** The bytes of a packet or of a message body that still pass as they are. */
    private var passLeft = 0L

    private var inHeader = false
    private var bodyLength = 0L

    /** F5b: the body of the message that passes now, for [RtpWrapGuard.sdp]; null while a packet passes. */
    private var body: ByteArrayOutputStream? = null
    private val line = ByteArray(MAX_LINE_BYTES)
    private var lineLength = 0
    private var lineHeld = 0
    private var lastByte: Byte = 0

    private enum class Part { START, PASS, MESSAGE }

    override fun read(): Int {
        while (start == ready) {
            if (!advance()) return -1
        }
        return buffer[start++].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (off < 0 || len < 0 || len > b.size - off) throw IndexOutOfBoundsException()
        if (len == 0) return 0
        while (start == ready) {
            if (!advance()) return -1
        }
        val count = minOf(len, ready - start)
        System.arraycopy(buffer, start, b, off, count)
        start += count
        return count
    }

    override fun skip(n: Long): Long {
        if (n <= 0) return 0
        while (start == ready) {
            if (!advance()) return 0
        }
        val count = minOf(n, (ready - start).toLong()).toInt()
        start += count
        return count.toLong()
    }

    override fun available(): Int = ready - start

    override fun markSupported(): Boolean = false

    override fun mark(readlimit: Int): Unit = Unit

    override fun reset(): Unit = throw IOException("mark/reset not supported")

    /**
     * Makes bytes ready to read, from what is held or, if that is not enough, after reading more
     * from the connection. False once the connection ended and every byte was read.
     */
    private fun advance(): Boolean {
        if (start == ready && start > 0) {
            System.arraycopy(buffer, start, buffer, 0, end - start)
            end -= start
            ready = 0
            start = 0
        }
        if (look()) return true
        if (ended) {
            // A unit cut short by the end of the connection is handed on as it came.
            if (end > ready) {
                ready = end
                return true
            }
            return false
        }
        val count = `in`.read(buffer, end, buffer.size - end)
        if (count < 0) ended = true else end += count
        return true
    }

    /** Looks at the bytes not looked at yet. True if some became ready to read. */
    private fun look(): Boolean {
        val held = end - ready
        if (held == 0) return false
        when (part) {
            Part.PASS -> {
                val count = minOf(held.toLong(), passLeft).toInt()
                body?.let { if (it.size() < MAX_BODY_BYTES) it.write(buffer, ready, minOf(count, MAX_BODY_BYTES - it.size())) }
                ready += count
                passLeft -= count
                if (passLeft == 0L) {
                    part = Part.START
                    body?.let { guard.sdp(it.toString(Charsets.UTF_8.name())) }
                    body = null
                }
                return true
            }
            Part.START -> {
                if (buffer[ready] != INTERLEAVED) {
                    part = Part.MESSAGE
                    inHeader = false
                    bodyLength = 0
                    lineLength = 0
                    lineHeld = 0
                    lastByte = 0
                    return look()
                }
                if (held < INTERLEAVED_HEADER_BYTES) return false
                val channel = buffer[ready + 1].toInt() and 0xFF
                val length = ((buffer[ready + 2].toInt() and 0xFF) shl 8) or (buffer[ready + 3].toInt() and 0xFF)
                val head = minOf(length, RtpWrapGuard.RTP_HEADER_BYTES)
                if (held < INTERLEAVED_HEADER_BYTES + head) return false
                guard.rewrite(channel, buffer, ready + INTERLEAVED_HEADER_BYTES, head)
                ready += INTERLEAVED_HEADER_BYTES + head
                passLeft = (length - head).toLong()
                part = if (passLeft > 0) Part.PASS else Part.START
                return true
            }
            Part.MESSAGE -> {
                while (ready < end) {
                    val byte = buffer[ready++]
                    if (endOfLine(byte)) {
                        lineEnded()
                        if (part != Part.MESSAGE) break
                    }
                }
                return true
            }
        }
    }

    /** Adds [byte] to the line; true if it ended the line (CR LF, as Media3 reads lines). */
    private fun endOfLine(byte: Byte): Boolean {
        val ends = byte == LF && lineLength >= 1 && lastByte == CR
        if (lineHeld < line.size) line[lineHeld++] = byte
        lineLength++
        lastByte = byte
        return ends
    }

    private fun lineEnded() {
        // A line longer than the room for it keeps only its beginning, which never ends a header.
        val whole = lineHeld == lineLength
        val text = String(line, 0, if (whole) lineHeld - 2 else lineHeld, Charsets.UTF_8)
        lineLength = 0
        lineHeld = 0
        lastByte = 0
        if (!inHeader) {
            // Media3 skips lines until a start line.
            if (REQUEST_LINE.matches(text) || STATUS_LINE.matches(text)) inHeader = true
            return
        }
        CONTENT_LENGTH.find(text)?.groupValues?.get(1)?.toLongOrNull()?.let { bodyLength = it }
        RTP_INFO.find(text)?.groupValues?.get(1)?.let(guard::rtpInfo)
        if (text.isEmpty()) {
            if (bodyLength > 0) {
                passLeft = bodyLength
                body = ByteArrayOutputStream()
                part = Part.PASS
            } else {
                part = Part.START
            }
        }
    }

    private companion object {
        const val BUFFER_BYTES = 16 * 1024
        const val INTERLEAVED_HEADER_BYTES = 4
        const val INTERLEAVED = '$'.code.toByte()
        const val CR = '\r'.code.toByte()
        const val LF = '\n'.code.toByte()

        /** Longer lines are still followed to their end; they are no start line and no length. */
        const val MAX_LINE_BYTES = 8 * 1024

        /** Of a body, the beginning that is looked at for the clocks; an SDP is far shorter. */
        const val MAX_BODY_BYTES = 16 * 1024

        // As in Media3's RtspMessageUtil.
        val REQUEST_LINE = Regex("([A-Z_]+) (.*) RTSP/1\\.0")
        val STATUS_LINE = Regex("RTSP/1\\.0 (\\d+) (.+)")
        val CONTENT_LENGTH = Regex("Content-Length:\\s?(\\d+)", RegexOption.IGNORE_CASE)
        val RTP_INFO = Regex("^RTP-Info:\\s*(.*)$", RegexOption.IGNORE_CASE)
    }
}
