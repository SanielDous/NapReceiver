package io.github.sanieldous.napreceiver

import android.content.Context
import android.media.AudioManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.playback.AlarmPlayer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Section 14.2: "always at full volume" raises the alarm volume for the alarm and puts it back. */
@RunWith(AndroidJUnit4::class)
class AlarmPlayerTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val audio = context.getSystemService(AudioManager::class.java)
    private val maximum = audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)
    private var volumeBefore = 0
    private val player = AlarmPlayer(context)

    @Before
    fun setUp() {
        volumeBefore = audio.getStreamVolume(AudioManager.STREAM_ALARM)
        assumeTrue("the alarm volume has more than one step", maximum >= 2)
        audio.setStreamVolume(AudioManager.STREAM_ALARM, QUIET, 0)
        assumeTrue("the test may set the alarm volume", audio.getStreamVolume(AudioManager.STREAM_ALARM) == QUIET)
    }

    @After
    fun tearDown() {
        player.stop()
        audio.setStreamVolume(AudioManager.STREAM_ALARM, volumeBefore, 0)
    }

    @Test
    fun theAlarmVolumeIsRaisedForTheAlarmAndPutBack() {
        player.start(vibrate = false, rampSeconds = 5, alwaysMaximum = true)
        assertEquals(maximum, audio.getStreamVolume(AudioManager.STREAM_ALARM))
        player.stop()
        assertEquals(QUIET, audio.getStreamVolume(AudioManager.STREAM_ALARM))
    }

    @Test
    fun aVolumeSetDuringTheAlarmStays() {
        player.start(vibrate = false, alwaysMaximum = true)
        audio.setStreamVolume(AudioManager.STREAM_ALARM, maximum - 1, 0)
        player.stop()
        assertEquals(maximum - 1, audio.getStreamVolume(AudioManager.STREAM_ALARM))
    }

    @Test
    fun withoutTheSettingTheVolumeOfThePhoneIsLeftAlone() {
        player.start(vibrate = false, rampSeconds = null, alwaysMaximum = false)
        assertEquals(QUIET, audio.getStreamVolume(AudioManager.STREAM_ALARM))
        player.stop()
        assertEquals(QUIET, audio.getStreamVolume(AudioManager.STREAM_ALARM))
    }

    private companion object {
        const val QUIET = 1
    }
}
