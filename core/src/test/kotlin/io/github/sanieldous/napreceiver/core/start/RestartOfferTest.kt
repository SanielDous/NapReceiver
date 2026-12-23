package io.github.sanieldous.napreceiver.core.start

import io.github.sanieldous.napreceiver.core.resume.RunRecord
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RestartOfferTest {

    private val on = AppSettings(startAfterBoot = true)

    /** A flag without run data counts as a run of an earlier start of the phone. */
    private val flagOnly = RunRecord(running = true)
    private val notRunning = RunRecord(running = false)

    private fun due(
        record: RunRecord = flagOnly,
        settings: AppSettings = on,
        cameraStored: Boolean = true,
        currentBootCount: Int? = BOOT,
        nowMs: Long = NOW,
    ): Boolean = RestartOffer.dueAfterBoot(record, currentBootCount, nowMs, settings, cameraStored)

    @Test
    fun `the offer is off unless the user switches it on`() {
        assertFalse(AppSettings().startAfterBoot)
        assertFalse(due(settings = AppSettings()))
    }

    @Test
    fun `the offer is due when monitoring was running and the setting is on`() {
        assertTrue(due())
    }

    @Test
    fun `nothing is offered when monitoring was not running`() {
        assertFalse(due(record = notRunning))
    }

    @Test
    fun `nothing is offered without a camera to start`() {
        assertFalse(due(cameraStored = false))
    }

    /**
     * Since Android 15 an app that leaves the stopped state (after "Force stop") gets the broadcast
     * of a restart as well, although the phone did not restart (run 51191354763). A run of this
     * start of the phone is no restart: no notice.
     */
    @Test
    fun `nothing is offered for a run of this start of the phone`() {
        val thisBoot = RunRecord(running = true, bootCount = BOOT, heartbeatMs = NOW - 3_000)
        assertFalse(due(record = thisBoot))
        assertFalse(RestartOffer.phoneRestarted(thisBoot, BOOT, NOW))
    }

    /** The clock alone can miss a restart: without a count of the starts the reminder comes. */
    @Test
    fun `without a count of the starts the offer is due`() {
        val thisBoot = RunRecord(running = true, bootCount = BOOT, heartbeatMs = NOW - 3_000)
        assertTrue(due(record = thisBoot.copy(bootCount = null), currentBootCount = null))
        assertTrue(due(record = thisBoot.copy(bootCount = null)))
        assertTrue(due(record = thisBoot, currentBootCount = null))
    }

    @Test
    fun `the offer is due for a run of an earlier start of the phone`() {
        val earlier = RunRecord(running = true, bootCount = BOOT - 1, heartbeatMs = NOW - 3_000)
        assertTrue(due(record = earlier))
        assertTrue(RestartOffer.phoneRestarted(earlier, BOOT, NOW))
        // Without a count of the starts: the clock since the start has jumped back.
        val beforeTheClock = RunRecord(running = true, heartbeatMs = NOW + 60_000)
        assertTrue(due(record = beforeTheClock, currentBootCount = null))
        // A flag without run data, as older versions and the tests store it.
        assertTrue(due(record = flagOnly, currentBootCount = null))
    }

    @Test
    fun `a tap starts monitoring of a camera that is ready`() {
        assertEquals(RestartOffer.Tap.START, RestartOffer.onTap(monitoring = false, cameraReady = true))
    }

    @Test
    fun `a tap while monitoring runs only opens the app`() {
        assertEquals(RestartOffer.Tap.OPEN_ONLY, RestartOffer.onTap(monitoring = true, cameraReady = true))
    }

    @Test
    fun `a tap without a camera that can be started only opens the app`() {
        assertEquals(RestartOffer.Tap.OPEN_ONLY, RestartOffer.onTap(monitoring = false, cameraReady = false))
        assertEquals(RestartOffer.Tap.OPEN_ONLY, RestartOffer.onTap(monitoring = true, cameraReady = false))
    }

    private companion object {
        const val BOOT = 7
        const val NOW = 600_000L
    }
}
