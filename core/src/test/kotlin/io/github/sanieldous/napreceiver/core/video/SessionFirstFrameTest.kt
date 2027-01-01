package io.github.sanieldous.napreceiver.core.video

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SessionFirstFrameTest {

    @Test
    fun `the first frame of a session counts once its playback began`() {
        val frames = SessionFirstFrame()
        frames.sessionBegins()
        frames.playbackBegins(100)
        assertTrue(frames.rendered(renderTimeMs = 900, nowMs = 902))
        assertEquals(902L, frames.firstAtMs)
        assertTrue(frames.rendered(renderTimeMs = 5_000, nowMs = 5_001), "a later first frame of the session (a new decoder)")
        assertEquals(902L, frames.firstAtMs, "the first one stays")
    }

    @Test
    fun `a frame the old session drew before the change is not the new session's`() {
        // Big run 51523643807: the change began before the old session's first frame, which the
        // old session drew just before its stop and the main thread heard of after the change began.
        val frames = SessionFirstFrame()
        frames.sessionBegins()
        frames.playbackBegins(0)
        frames.sessionBegins() // the change, at 1 000 ms on the main thread
        assertFalse(frames.rendered(renderTimeMs = 990, nowMs = 1_003), "reported before the new playback began")
        assertEquals(0L, frames.firstAtMs)
        frames.playbackBegins(1_005)
        assertFalse(frames.rendered(renderTimeMs = 995, nowMs = 1_007), "reported after the new playback began")
        assertEquals(0L, frames.firstAtMs)
        assertTrue(frames.rendered(renderTimeMs = 2_000, nowMs = 2_001))
        assertEquals(2_001L, frames.firstAtMs)
    }

    @Test
    fun `no frame counts while a session is set up`() {
        val frames = SessionFirstFrame()
        frames.sessionBegins()
        assertFalse(frames.rendered(renderTimeMs = 10_000, nowMs = 10_001))
        assertEquals(0L, frames.firstAtMs)
    }

    @Test
    fun `a frame drawn in the very millisecond the playback began is the old session's`() {
        val frames = SessionFirstFrame()
        frames.sessionBegins()
        frames.playbackBegins(500)
        assertFalse(frames.rendered(renderTimeMs = 500, nowMs = 501))
        assertTrue(frames.rendered(renderTimeMs = 501, nowMs = 502))
    }
}
