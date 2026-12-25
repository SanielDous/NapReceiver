package io.github.sanieldous.napreceiver.core.view

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NotificationPacerTest {

    @Test
    fun `the first content is written at once`() {
        assertEquals(0L, NotificationPacer(500).waitMs("connecting", 1_000))
    }

    @Test
    fun `the same content is not written again`() {
        val pacer = NotificationPacer(500)
        pacer.wrote("connected", 1_000)
        assertNull(pacer.waitMs("connected", 1_001))
        assertNull(pacer.waitMs("connected", 60_000))
    }

    @Test
    fun `the same content is written again, paced, once the notification is gone`() {
        val pacer = NotificationPacer(500)
        pacer.wrote("connected", 1_000)
        assertEquals(300L, pacer.waitMs("connected", 1_200) { false })
        assertEquals(0L, pacer.waitMs("connected", 2_000) { false })
    }

    @Test
    fun `an urgent change is written at once, the same content still not`() {
        val pacer = NotificationPacer(500)
        pacer.wrote("connected, picture", 1_000)
        assertEquals(0L, pacer.waitMs("interrupted", 1_010, urgent = true))
        assertNull(pacer.waitMs("connected, picture", 1_010, urgent = true))
    }

    @Test
    fun `an unpaced write is written once more at the end of the gap, then no more`() {
        val pacer = NotificationPacer(500)
        pacer.wrote("connected", 1_000)
        pacer.wrote("alarm", 1_100, unpaced = true)
        // Android may have shed it: the same content is due again, at the end of the gap only.
        assertEquals(500L, pacer.waitMs("alarm", 1_100))
        assertEquals(100L, pacer.waitMs("alarm", 1_500))
        assertEquals(0L, pacer.waitMs("alarm", 1_600))
        pacer.wrote("alarm", 1_600)
        assertNull(pacer.waitMs("alarm", 1_700))
        assertNull(pacer.waitMs("alarm", 9_000))
    }

    @Test
    fun `a change after an unpaced write is paced like any other and settles it`() {
        val pacer = NotificationPacer(500)
        pacer.wrote("connecting", 1_000, unpaced = true)
        assertEquals(400L, pacer.waitMs("connected", 1_100))
        pacer.wrote("connected", 1_500)
        assertNull(pacer.waitMs("connected", 1_600))
    }

    @Test
    fun `another content waits for the rest of the gap`() {
        val pacer = NotificationPacer(500)
        pacer.wrote("connected", 1_000)
        assertEquals(500L, pacer.waitMs("muted", 1_000))
        assertEquals(380L, pacer.waitMs("muted", 1_120))
        assertEquals(0L, pacer.waitMs("muted", 1_500))
        assertEquals(0L, pacer.waitMs("muted", 9_000))
    }

    @Test
    fun `a burst of changes costs at most one write per gap`() {
        val pacer = NotificationPacer(500)
        var writes = 0
        // 200 changes, 5 ms apart; each is written only once the pacer allows it.
        for (step in 0 until 200) {
            val now = step * 5L
            val content = "state $step"
            val wait = pacer.waitMs(content, now)
            if (wait == 0L) {
                pacer.wrote(content, now)
                writes++
            }
        }
        // 1 s of changes: the first write and one at each 500 ms.
        assertEquals(2, writes)
    }

    /**
     * Issue #370: the pacer used the way MonitorService.writeOngoing uses it (a waiting change
     * is kept as the one pending write, replaced by every newer change, and written when its wait
     * is over; a write that did not wait is written once more at the end of the gap). Whatever
     * comes in whatever rhythm, the last content stands within one gap of the last change, two
     * paced writes are never closer than the gap, and nothing is written after a stop.
     */
    @Test
    fun `used like the service, the last state always lands within a gap, and never after a stop`() {
        val random = java.util.Random(370)
        repeat(2_000) { round ->
            val service = PacedService(GAP)
            var now = 0L
            var last: String? = null
            val changes = 1 + random.nextInt(60)
            repeat(changes) {
                now += random.nextInt(if (random.nextBoolean()) 40 else 700).toLong()
                service.runDue(now)
                // Few contents, so that a change back to what stands also happens.
                val content = "state ${random.nextInt(4)}"
                if (random.nextInt(25) == 0) service.goInFront(content, now) else service.show(content, now, urgent = random.nextInt(15) == 0)
                last = content
            }
            val lastChange = now
            service.runDue(lastChange + GAP)
            assertEquals(last, service.standing, "round $round: the last state stands a gap after the last change")
            assertNull(service.pendingAt, "round $round: nothing is left to write")
            val paced = service.writes.zipWithNext().filter { (_, b) -> !b.unpaced }.map { (a, b) -> b.atMs - a.atMs }
            assertTrue(paced.all { it >= GAP }, "round $round: paced writes ${service.writes}")

            // A stop while a write waits: it never comes.
            service.show("stopping ${round}", lastChange + GAP + 1, urgent = false)
            service.show("stopping again", lastChange + GAP + 2, urgent = false)
            val count = service.writes.size
            service.stop()
            service.runDue(lastChange + 10 * GAP)
            assertEquals(count, service.writes.size, "round $round: no write after the stop")
        }
    }

    @Test
    fun `going in front writes at once and once more at the end of the gap`() {
        val service = PacedService(GAP)
        service.show("connected", 1_000, urgent = false)
        service.goInFront("connecting", 1_100)
        assertEquals(listOf(1_000L, 1_100L), service.writes.map { it.atMs })
        service.runDue(1_600)
        assertEquals(listOf(1_000L, 1_100L, 1_600L), service.writes.map { it.atMs })
        assertEquals("connecting", service.standing)
        service.runDue(9_000)
        assertEquals(3, service.writes.size)
    }

    /** MonitorService.writeOngoing, writePendingOngoing, wroteOngoing and leaveFront, without Android. */
    private class PacedService(private val gapMs: Long) {
        data class Write(val content: String, val atMs: Long, val unpaced: Boolean)

        private val pacer = NotificationPacer(gapMs)
        val writes = mutableListOf<Write>()
        var standing: String? = null
        private var monitoring = true
        private var pending: String? = null
        var pendingAt: Long? = null

        fun show(content: String, nowMs: Long, urgent: Boolean) {
            forget()
            val wait = pacer.waitMs(content, nowMs, urgent) ?: return
            if (wait > 0) {
                pending = content
                pendingAt = nowMs + wait
                return
            }
            post(content, nowMs, unpaced = urgent)
        }

        fun goInFront(content: String, nowMs: Long) {
            forget()
            post(content, nowMs, unpaced = true)
        }

        fun stop() {
            forget()
            monitoring = false
            standing = null
        }

        /** Runs the pending write if it is due by [nowMs], as the handler would at its time. */
        fun runDue(nowMs: Long) {
            while (true) {
                val at = pendingAt ?: return
                if (at > nowMs) return
                val content = pending ?: return
                pending = null
                pendingAt = null
                if (monitoring) show(content, at, urgent = false)
            }
        }

        private fun post(content: String, nowMs: Long, unpaced: Boolean) {
            writes += Write(content, nowMs, unpaced)
            standing = content
            pacer.wrote(content, nowMs, unpaced)
            if (unpaced) {
                pending = content
                pendingAt = nowMs + gapMs
            }
        }

        private fun forget() {
            pending = null
            pendingAt = null
        }
    }

    private companion object {
        const val GAP = 500L
    }
}
