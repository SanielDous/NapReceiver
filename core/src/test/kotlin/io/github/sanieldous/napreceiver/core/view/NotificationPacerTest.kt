package io.github.sanieldous.napreceiver.core.view

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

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
}
