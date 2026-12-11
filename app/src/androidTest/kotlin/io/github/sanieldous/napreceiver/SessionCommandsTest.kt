package io.github.sanieldous.napreceiver

import android.os.Process
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.sanieldous.napreceiver.core.session.SessionAccess
import io.github.sanieldous.napreceiver.playback.MonitorService
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * F11, F25: what a controller of the media session gets. A controller of another app cannot be
 * built here, because the tests run as the app; so this checks the decision for another UID.
 */
@RunWith(AndroidJUnit4::class)
class SessionCommandsTest {

    @Test
    fun anotherAppOnlyGetsTheCommandsThatRead() {
        val commands = MonitorService.playerCommandsFor(SessionAccess.rights(Process.myUid() + 1, Process.myUid()))
        for (command in CHANGING) {
            assertFalse("another app must not get command $command", commands.contains(command))
        }
        for (command in READING) {
            assertTrue("another app may read with command $command", commands.contains(command))
        }
    }

    @Test
    fun theAppItselfGetsTheVolumeAndThePicture() {
        val commands = MonitorService.playerCommandsFor(SessionAccess.rights(Process.myUid(), Process.myUid()))
        assertTrue(commands.contains(Player.COMMAND_SET_VOLUME))
        assertTrue(commands.contains(Player.COMMAND_SET_VIDEO_SURFACE))
    }

    private companion object {
        val CHANGING = listOf(
            Player.COMMAND_SET_VOLUME,
            Player.COMMAND_SET_AUDIO_ATTRIBUTES,
            Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS,
            Player.COMMAND_SET_SPEED_AND_PITCH,
            Player.COMMAND_SET_VIDEO_SURFACE,
            Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS,
            Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS,
            Player.COMMAND_PLAY_PAUSE,
            Player.COMMAND_STOP,
        )
        val READING = listOf(
            Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
            Player.COMMAND_GET_METADATA,
            Player.COMMAND_GET_VOLUME,
        )
    }
}
