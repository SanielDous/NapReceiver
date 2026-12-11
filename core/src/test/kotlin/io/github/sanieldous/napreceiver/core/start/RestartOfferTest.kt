package io.github.sanieldous.napreceiver.core.start

import io.github.sanieldous.napreceiver.core.settings.AppSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RestartOfferTest {

    private val on = AppSettings(startAfterBoot = true)

    @Test
    fun `the offer is off unless the user switches it on`() {
        assertFalse(AppSettings().startAfterBoot)
        assertFalse(RestartOffer.dueAfterBoot(wasMonitoring = true, settings = AppSettings(), cameraStored = true))
    }

    @Test
    fun `the offer is due when monitoring was running and the setting is on`() {
        assertTrue(RestartOffer.dueAfterBoot(wasMonitoring = true, settings = on, cameraStored = true))
    }

    @Test
    fun `nothing is offered when monitoring was not running`() {
        assertFalse(RestartOffer.dueAfterBoot(wasMonitoring = false, settings = on, cameraStored = true))
    }

    @Test
    fun `nothing is offered without a camera to start`() {
        assertFalse(RestartOffer.dueAfterBoot(wasMonitoring = true, settings = on, cameraStored = false))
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
}
