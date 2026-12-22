package io.github.sanieldous.napreceiver.core.view

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PictureInPictureTest {

    private fun opens(
        setting: Boolean = true,
        support: PictureInPictureSupport = PictureInPictureSupport.AVAILABLE,
        homeScreen: Boolean = true,
        monitoring: Boolean = true,
        openedByApp: Boolean = false,
    ) = PictureInPicture.opensWhenLeaving(setting, support, homeScreen, monitoring, openedByApp)

    @Test
    fun `F8a the window opens from the home screen while monitoring runs with the setting on`() {
        assertTrue(opens())
    }

    @Test
    fun `the setting is off by default and off means no window`() {
        assertFalse(opens(setting = false))
    }

    @Test
    fun `not on a phone without picture-in-picture nor where Android switched it off for the app`() {
        assertFalse(opens(support = PictureInPictureSupport.NOT_ON_THIS_PHONE))
        assertFalse(opens(support = PictureInPictureSupport.OFF_IN_ANDROID))
    }

    @Test
    fun `not from another screen nor while monitoring is off`() {
        assertFalse(opens(homeScreen = false))
        assertFalse(opens(monitoring = false))
    }

    @Test
    fun `not when the app itself opened what comes in front`() {
        assertFalse(opens(openedByApp = true))
    }

    @Test
    fun `it opens only when every condition holds`() {
        val supports = PictureInPictureSupport.entries
        val flags = listOf(false, true)
        for (setting in flags) for (support in supports) for (home in flags) for (monitoring in flags) for (opened in flags) {
            val expected = setting && support == PictureInPictureSupport.AVAILABLE && home && monitoring && !opened
            assertEquals(expected, opens(setting, support, home, monitoring, opened), "$setting $support $home $monitoring $opened")
        }
    }

    @Test
    fun `F7 the screen is kept on while the picture fills the app, never in the small window`() {
        assertTrue(PictureInPicture.keepsScreenOn(setting = true, monitoring = true, inWindow = false))
        assertFalse(PictureInPicture.keepsScreenOn(setting = true, monitoring = true, inWindow = true))
        assertFalse(PictureInPicture.keepsScreenOn(setting = false, monitoring = true, inWindow = false))
        assertFalse(PictureInPicture.keepsScreenOn(setting = true, monitoring = false, inWindow = false))
    }
}
