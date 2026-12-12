package io.github.sanieldous.napreceiver.core.picture

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class NotificationPictureTest {

    private val allowed = PictureConditions(working = true, inBackground = true, locked = false, lockScreenAllowed = false)

    @Test
    fun `the values of the specification`() {
        assertEquals(1.minutes, PictureSchedule.INTERVAL)
        assertEquals(2.minutes, PictureSchedule.STALE_AFTER)
        assertEquals(15.seconds, PictureSchedule.MINIMUM_GAP)
        assertEquals(640, PictureSchedule.MAX_WIDTH)
        assertEquals(30.seconds, PictureSchedule.NO_VIDEO_LIMIT)
    }

    @Test
    fun `a picture gives the frames back well before the player would wait for the video`() {
        // Media3's default joining time, which the service sets on the video renderer.
        assertEquals(5.seconds, PictureSchedule.VIDEO_JOINING_TIME)
        assertTrue(PictureSchedule.CAPTURE_TIMEOUT + 2.seconds <= PictureSchedule.VIDEO_JOINING_TIME)
        assertTrue(PictureSchedule.CAPTURE_TIMEOUT >= 1.seconds, "a frame needs some time")
        // A wait of the player is watched until the renderer had its full joining time again.
        assertTrue(PictureSchedule.WATCH_AFTER_CAPTURE > PictureSchedule.VIDEO_JOINING_TIME)
    }

    @Test
    fun `a picture only with a working connection, the app closed, and the lock screen as chosen`() {
        assertTrue(allowed.allowed)
        assertFalse(allowed.copy(working = false).allowed)
        assertFalse(allowed.copy(inBackground = false).allowed)
        assertFalse(allowed.copy(locked = true).allowed)
        assertTrue(allowed.copy(locked = true, lockScreenAllowed = true).allowed)
        assertFalse(allowed.copy(working = false, locked = true, lockScreenAllowed = true).allowed)
    }

    @Test
    fun `the first picture is due at once, the next one after the interval`() {
        val schedule = PictureSchedule()
        assertTrue(schedule.due(1_000, allowed))
        schedule.attempted(1_000)
        schedule.taken(1_200)
        assertFalse(schedule.due(1_000 + 59_999, allowed))
        assertTrue(schedule.due(1_000 + 60_000, allowed))
    }

    @Test
    fun `nothing is due while the conditions do not allow it`() {
        val schedule = PictureSchedule()
        assertFalse(schedule.due(0, allowed.copy(working = false)))
        assertFalse(schedule.due(0, allowed.copy(inBackground = false)))
        assertFalse(schedule.due(0, allowed.copy(locked = true)))
    }

    @Test
    fun `a picture is shown until it is two minutes old`() {
        val schedule = PictureSchedule()
        schedule.attempted(0)
        schedule.taken(0)
        assertTrue(schedule.shows(120_000, allowed))
        assertFalse(schedule.shows(120_001, allowed))
        // Once dropped, it does not come back.
        assertFalse(schedule.shows(1_000, allowed))
    }

    @Test
    fun `an outage drops the picture, and it does not come back with the connection`() {
        val schedule = PictureSchedule()
        schedule.attempted(0)
        schedule.taken(0)
        assertFalse(schedule.shows(5_000, allowed.copy(working = false)))
        assertFalse(schedule.shows(6_000, allowed))
    }

    @Test
    fun `the lock screen drops the picture unless it was chosen`() {
        val schedule = PictureSchedule()
        schedule.attempted(0)
        schedule.taken(0)
        assertTrue(schedule.shows(1_000, allowed.copy(locked = true, lockScreenAllowed = true)))
        assertFalse(schedule.shows(2_000, allowed.copy(locked = true)))
        assertFalse(schedule.shows(3_000, allowed))
    }

    @Test
    fun `the app in front drops the picture`() {
        val schedule = PictureSchedule()
        schedule.attempted(0)
        schedule.taken(0)
        assertFalse(schedule.shows(1_000, allowed.copy(inBackground = false)))
    }

    @Test
    fun `after a dropped picture the next one comes soon, but not sooner than the least gap`() {
        val schedule = PictureSchedule()
        schedule.attempted(0)
        schedule.taken(0)
        assertFalse(schedule.shows(3_000, allowed.copy(locked = true)))
        assertFalse(schedule.due(14_999, allowed))
        assertTrue(schedule.due(15_000, allowed))
    }

    @Test
    fun `an attempt without a picture is tried again after the least gap`() {
        val schedule = PictureSchedule()
        schedule.attempted(0)
        assertFalse(schedule.due(14_999, allowed))
        assertTrue(schedule.due(15_000, allowed))
    }

    @Test
    fun `a failure ends the picture for the run`() {
        val schedule = PictureSchedule()
        schedule.attempted(0)
        schedule.taken(0)
        schedule.fail()
        assertTrue(schedule.failed)
        assertFalse(schedule.shows(1_000, allowed))
        assertFalse(schedule.due(10.minutes.inWholeMilliseconds, allowed))
        schedule.taken(20.minutes.inWholeMilliseconds)
        assertFalse(schedule.shows(20.minutes.inWholeMilliseconds, allowed))
    }

    @Test
    fun `a shorter interval for tests also shortens the least gap`() {
        val schedule = PictureSchedule(interval = 2.seconds)
        schedule.attempted(0)
        assertTrue(schedule.due(2_000, allowed))
    }

    @Test
    fun `thirty seconds without a video size end the picture`() {
        val schedule = PictureSchedule()
        assertFalse(schedule.withoutVideo(0, allowed))
        assertFalse(schedule.withoutVideo(29_999, allowed))
        assertTrue(schedule.withoutVideo(30_000, allowed))
    }

    @Test
    fun `the time without video counts only while pictures are allowed, and a picture ends it`() {
        val schedule = PictureSchedule()
        schedule.withoutVideo(0, allowed)
        assertFalse(schedule.withoutVideo(20_000, allowed.copy(working = false)))
        assertFalse(schedule.withoutVideo(21_000, allowed))
        assertFalse(schedule.withoutVideo(50_999, allowed))
        assertTrue(schedule.withoutVideo(51_000, allowed))
        schedule.attempted(52_000)
        assertFalse(schedule.withoutVideo(53_000, allowed))
        assertFalse(schedule.withoutVideo(82_999, allowed))
    }

    @Test
    fun `wide frames are scaled down to at most 640 pixels`() {
        assertEquals(1, PictureSchedule.scaleStep(320))
        assertEquals(1, PictureSchedule.scaleStep(640))
        assertEquals(2, PictureSchedule.scaleStep(1280))
        assertEquals(3, PictureSchedule.scaleStep(1920))
        assertEquals(4, PictureSchedule.scaleStep(2560))
        for (width in listOf(641, 1280, 1920, 2304, 2560, 3840)) {
            assertTrue(width / PictureSchedule.scaleStep(width) <= 640, "$width")
        }
    }
}
