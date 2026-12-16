package io.github.sanieldous.napreceiver.core.picture

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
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
    fun `a picture waits for the key frame of a new decoder, a stuck decoder longer`() {
        assertEquals(10.seconds, PictureSchedule.CAPTURE_TIMEOUT)
        assertEquals(20.seconds, PictureSchedule.DECODER_STALL_LIMIT)
        assertTrue(PictureSchedule.CAPTURE_TIMEOUT < PictureSchedule.DECODER_STALL_LIMIT)
        assertEquals(1.seconds, PictureSchedule.WAIT_CHECK)
        assertEquals(1500.milliseconds, PictureSchedule.DATA_FLOW)
        assertTrue(PictureSchedule.WAIT_CHECK + PictureSchedule.DATA_FLOW < 3.seconds)
        assertEquals(500.milliseconds, PictureSchedule.WAIT_LOOK)
        assertEquals(6, PictureSchedule.WAIT_SAMPLES)
    }

    @Test
    fun `the log says why no picture is taken`() {
        assertEquals(null, allowed.heldBackBy)
        assertEquals("no working connection", allowed.copy(working = false).heldBackBy)
        assertEquals("the app is in front", allowed.copy(inBackground = false).heldBackBy)
        assertEquals("the screen is off or locked", allowed.copy(locked = true).heldBackBy)
        assertEquals(null, allowed.copy(locked = true, lockScreenAllowed = true).heldBackBy)
        // The first reason that holds, as the log needs only one.
        assertEquals("no working connection", allowed.copy(working = false, inBackground = false, locked = true).heldBackBy)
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
    fun `a failure that spares the sound lets the picture come back in the next background`() {
        val schedule = PictureSchedule()
        schedule.attempted(0)
        schedule.taken(0)
        schedule.fail(threatensSound = false)
        assertTrue(schedule.failed)
        assertFalse(schedule.offForRun)
        assertFalse(schedule.due(10.minutes.inWholeMilliseconds, allowed))
        assertTrue(schedule.rearm())
        assertFalse(schedule.failed)
        assertEquals(1, schedule.rearms)
        // At once, not a minute after the last attempt of the night.
        assertTrue(schedule.due(10.minutes.inWholeMilliseconds, allowed))
        // Coming back while on is nothing.
        assertFalse(schedule.rearm())
    }

    @Test
    fun `a failure that touched the sound keeps the picture off for the run`() {
        val schedule = PictureSchedule()
        schedule.fail(threatensSound = true)
        assertTrue(schedule.offForRun)
        assertFalse(schedule.rearm())
        assertTrue(schedule.failed)
    }

    @Test
    fun `a failure that touched the sound after a harmless one keeps the picture off for the run`() {
        val schedule = PictureSchedule()
        schedule.fail(threatensSound = false)
        assertFalse(schedule.offForRun)
        schedule.fail(threatensSound = true)
        assertTrue(schedule.offForRun)
        assertFalse(schedule.rearm())
        // A harmless one after it changes nothing.
        schedule.fail(threatensSound = false)
        assertTrue(schedule.offForRun)
    }

    @Test
    fun `after three times back without a picture it stays off for the run`() {
        val schedule = PictureSchedule()
        schedule.fail(threatensSound = false)
        repeat(PictureSchedule.MAX_FAILED_REARMS) { time ->
            assertTrue(schedule.rearm(), "time $time")
            schedule.fail(threatensSound = false)
        }
        assertEquals(3, schedule.failedRearms)
        assertTrue(schedule.offForRun)
        assertFalse(schedule.rearm())
    }

    @Test
    fun `a comeback that brought a picture does not count against the picture`() {
        val schedule = PictureSchedule()
        schedule.fail(threatensSound = false)
        repeat(10) { time ->
            assertTrue(schedule.rearm(), "time $time")
            schedule.attempted(time * 1_000L)
            schedule.taken(time * 1_000L)
            schedule.fail(threatensSound = false)
        }
        assertEquals(0, schedule.failedRearms)
        assertFalse(schedule.offForRun)
        assertEquals(10, schedule.rearms)
    }

    @Test
    fun `a shorter interval for tests also shortens the least gap`() {
        val schedule = PictureSchedule(interval = 2.seconds)
        schedule.attempted(0)
        assertTrue(schedule.due(2_000, allowed))
    }

    /** The service's tick, once a second from [from] to [to], as it runs in MonitorService.updatePicture. */
    private fun PictureSchedule.ticks(
        from: Long,
        to: Long,
        conditions: PictureConditions = allowed,
        video: PictureSchedule.Video = PictureSchedule.Video.MISSING,
    ): List<PictureAction> = (from..to step 1_000).map { now ->
        next(now, conditions, video, busy = false).also { if (it == PictureAction.TAKE) attempted(now) }
    }

    @Test
    fun `with video the tick takes a picture when one is due`() {
        val schedule = PictureSchedule()
        val actions = schedule.ticks(0, 120_000, video = PictureSchedule.Video.THERE)
        assertEquals(listOf(0, 15, 30, 45, 60, 75, 90, 105, 120).size, actions.count { it == PictureAction.TAKE })
        schedule.taken(120_000)
        assertEquals(PictureAction.NONE, schedule.next(121_000, allowed, PictureSchedule.Video.THERE, busy = false))
        assertEquals(PictureAction.TAKE, schedule.next(180_000, allowed, PictureSchedule.Video.THERE, busy = false))
        assertEquals(PictureAction.NONE, schedule.next(240_000, allowed, PictureSchedule.Video.THERE, busy = true))
    }

    @Test
    fun `thirty seconds without a video size end the picture`() {
        val schedule = PictureSchedule()
        val actions = schedule.ticks(0, 30_000)
        assertTrue(actions.dropLast(1).all { it == PictureAction.NONE })
        assertEquals(PictureAction.GIVE_UP, actions.last())
        schedule.fail()
        assertEquals(PictureAction.NONE, schedule.next(31_000, allowed, PictureSchedule.Video.MISSING, busy = false))
    }

    @Test
    fun `the clock without video starts again with an outage, the app in front or the lock screen`() {
        for (notAllowed in listOf(allowed.copy(working = false), allowed.copy(inBackground = false), allowed.copy(locked = true))) {
            val schedule = PictureSchedule()
            assertTrue(schedule.ticks(0, 20_000).all { it == PictureAction.NONE })
            assertTrue(schedule.ticks(21_000, 25_000, conditions = notAllowed).all { it == PictureAction.NONE })
            // 30 s again from here, not from the beginning.
            assertTrue(schedule.ticks(26_000, 55_000).all { it == PictureAction.NONE }, "$notAllowed")
            assertEquals(PictureAction.GIVE_UP, schedule.ticks(56_000, 56_000).single())
        }
    }

    @Test
    fun `the clock without video starts again when the video is there`() {
        val schedule = PictureSchedule()
        schedule.ticks(0, 20_000)
        schedule.ticks(21_000, 21_000, video = PictureSchedule.Video.THERE)
        assertTrue(schedule.ticks(22_000, 51_000).all { it == PictureAction.NONE })
        assertEquals(PictureAction.GIVE_UP, schedule.ticks(52_000, 52_000).single())
    }

    @Test
    fun `a camera that sends sound alone in the background gives no picture and no failure`() {
        val schedule = PictureSchedule()
        assertTrue(schedule.ticks(0, 600_000, video = PictureSchedule.Video.NOT_EXPECTED).all { it == PictureAction.NONE })
        assertFalse(schedule.failed)
    }

    @Test
    fun `a wait the video renderer causes in the background ends the picture at once`() {
        assertTrue(PictureSchedule.waitIsTheVideos(tapOn = true, videoReady = false))
        // The renderer said it was ready: the wait is another's.
        assertFalse(PictureSchedule.waitIsTheVideos(tapOn = true, videoReady = true))
        // Without the picture's surface the video is not the picture's business.
        assertFalse(PictureSchedule.waitIsTheVideos(tapOn = false, videoReady = false))
    }

    @Test
    fun `a wait that goes on while the data comes in ends the picture, one for the network does not`() {
        // Every 0.5 s: data all along, through both windows.
        val flowing = listOf(1_000L, 2_000, 3_000, 4_000, 5_000, 6_000)
        assertTrue(PictureSchedule.waitWithDataArriving(stillWaiting = true, connected = true, flowing))
        // Ended by itself: the network's.
        assertFalse(PictureSchedule.waitWithDataArriving(stillWaiting = false, connected = true, flowing))
        // The connection is gone: the watchdog's.
        assertFalse(PictureSchedule.waitWithDataArriving(stillWaiting = true, connected = false, flowing))
        // Too early to tell: the windows are not full yet.
        assertFalse(PictureSchedule.waitWithDataArriving(stillWaiting = true, connected = true, flowing.dropLast(1)))
        // No data came: the network's.
        assertFalse(PictureSchedule.waitWithDataArriving(stillWaiting = true, connected = true, List(6) { 1_000L }))
        // The data came back only at the end of the first window (CI, PR 115): the player gets its time.
        assertFalse(PictureSchedule.waitWithDataArriving(stillWaiting = true, connected = true, listOf(1_000L, 1_000, 1_000, 9_000, 9_500, 9_900)))
        // Data in the first window, then none: the network's again.
        assertFalse(PictureSchedule.waitWithDataArriving(stillWaiting = true, connected = true, listOf(1_000L, 2_000, 3_000, 3_000, 3_000, 3_000)))
    }

    @Test
    fun `the windows slide along a long wait, so a first second without data is no way out`() {
        // A gap of the Wi-Fi for the first 2 s, then the data comes back and the player waits on.
        val counts = mutableListOf<Long>()
        val verdicts = (0 until 12).map { look ->
            counts += if (look <= 4) 1_000L else 1_000L + (look - 4) * 1_000L
            PictureSchedule.waitWithDataArriving(stillWaiting = true, connected = true, counts.takeLast(PictureSchedule.WAIT_SAMPLES))
        }
        // The data is back at the look at 2.5 s, and keeps coming. The player then has 1.5 s to
        // play again; at 4 s it still waits, and only then is the wait blamed, not before.
        assertEquals(8, verdicts.indexOf(true))
        assertTrue(verdicts.drop(8).all { it })
    }

    @Test
    fun `a decoder is stuck only when it gives no frame for the limit while video waits for it`() {
        assertFalse(PictureSchedule.decoderStalled(sinceLastFrameMs = 19_999, videoWaiting = true))
        assertTrue(PictureSchedule.decoderStalled(sinceLastFrameMs = 20_000, videoWaiting = true))
        // A camera that sends no video gives the decoder nothing to do.
        assertFalse(PictureSchedule.decoderStalled(sinceLastFrameMs = 600_000, videoWaiting = false))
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
