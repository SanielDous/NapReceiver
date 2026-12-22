package io.github.sanieldous.napreceiver.core.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SettingsCodecTest {

    /** Every value differs from its default, so a forgotten field shows up. */
    private val changed = AppSettings(
        gracePeriodSeconds = 45,
        alarmSoundUri = "content://media/internal/audio/media/7",
        alarmVolume = AlarmVolume.ALWAYS_MAXIMUM,
        alarmVibration = false,
        otherAudioBehavior = OtherAudioBehavior.DUCK_OTHER_AUDIO,
        lowBatteryPercent = null,
        theme = Theme.FOLLOW_SYSTEM,
        detectionTimeSeconds = 9,
        silenceAlarmOnReconnect = false,
        alarmRampSeconds = null,
        alarmRepeatMinutes = 12,
        maxReconnectDelaySeconds = 40,
        lowMediaVolumePercent = 20,
        silenceHintMinutes = null,
        warnOnBluetoothOutput = false,
        callBehavior = CallBehavior.DUCK,
        noiseVibration = NoiseVibration.ALWAYS,
        keepScreenOnWithVideo = false,
        levelInNotification = false,
        startAfterBoot = true,
        diagnosticLog = true,
        warnOnLowAlarmVolume = false,
        notificationPicture = true,
        pictureOnLockScreen = true,
        pictureFollowsZoom = false,
        pictureInPicture = false,
        vpnOverMobileData = true,
    )

    @Test
    fun `defaults survive the way there and back`() {
        assertEquals(AppSettings(), SettingsCodec.fromMap(SettingsCodec.toMap(AppSettings())))
    }

    @Test
    fun `changed values survive the way there and back`() {
        assertEquals(changed, SettingsCodec.fromMap(SettingsCodec.toMap(changed)))
    }

    @Test
    fun `every setting has its own entry`() {
        // A new field in AppSettings without an entry here would silently fall back to its default.
        val fields = AppSettings::class.java.declaredFields.count { !it.isSynthetic && !it.name.startsWith("$") }
        assertEquals(fields, SettingsCodec.toMap(changed).size)
        val default = SettingsCodec.toMap(AppSettings())
        val other = SettingsCodec.toMap(changed)
        for (key in other.keys - "alarmSoundUri") {
            assertFalse(default[key] == other[key], "the test value of $key equals its default")
        }
    }

    @Test
    fun `an empty map gives the defaults`() {
        assertEquals(AppSettings(), SettingsCodec.fromMap(emptyMap()))
    }

    @Test
    fun `unreadable values fall back to the default`() {
        val read = SettingsCodec.fromMap(
            mapOf(
                "gracePeriodSeconds" to "soon",
                "alarmVibration" to "maybe",
                "theme" to "PINK",
                "silenceHintMinutes" to "never",
                "lowBatteryPercent" to "",
                "alarmSoundUri" to " ",
                "fromANewerVersion" to "42",
            ),
        )
        assertEquals(AppSettings(), read)
    }

    @Test
    fun `numbers outside the limits are forced back`() {
        val read = SettingsCodec.fromMap(
            mapOf(
                "gracePeriodSeconds" to "1",
                "detectionTimeSeconds" to "999",
                "silenceHintMinutes" to "5",
                "alarmRepeatMinutes" to " 31 ",
            ),
        )
        assertEquals(10, read.gracePeriodSeconds)
        assertEquals(15, read.detectionTimeSeconds)
        assertEquals(10, read.silenceHintMinutes)
        assertEquals(30, read.alarmRepeatMinutes)
    }

    @Test
    fun `off switches an optional number off`() {
        val read = SettingsCodec.fromMap(mapOf("silenceHintMinutes" to "off", "lowBatteryPercent" to " off "))
        assertNull(read.silenceHintMinutes)
        assertNull(read.lowBatteryPercent)
    }

    @Test
    fun `the picture in the notification is off unless stored as on`() {
        // F11a: a file or a store from before the setting existed gives no picture.
        val read = SettingsCodec.fromMap(mapOf("diagnosticLog" to "true"))
        assertFalse(read.notificationPicture)
        assertFalse(read.pictureOnLockScreen)
        val unreadable = SettingsCodec.fromMap(mapOf("notificationPicture" to "yes", "pictureOnLockScreen" to "1"))
        assertFalse(unreadable.notificationPicture)
        assertFalse(unreadable.pictureOnLockScreen)
        val on = SettingsCodec.fromMap(mapOf("notificationPicture" to "true", "pictureOnLockScreen" to "true"))
        assertEquals(AppSettings(notificationPicture = true, pictureOnLockScreen = true), on)
    }

    @Test
    fun `the zoomed picture is on unless stored as off`() {
        // Issue #241: a file or a store from before the setting existed follows the zoom.
        assertTrue(SettingsCodec.fromMap(mapOf("notificationPicture" to "true")).pictureFollowsZoom)
        assertTrue(SettingsCodec.fromMap(mapOf("pictureFollowsZoom" to "no")).pictureFollowsZoom)
        assertFalse(SettingsCodec.fromMap(mapOf("pictureFollowsZoom" to "false")).pictureFollowsZoom)
    }

    @Test
    fun `picture-in-picture is on unless stored as off`() {
        // F8a, issue #267: a file or a store from before the setting existed takes the default, on.
        assertTrue(SettingsCodec.fromMap(SettingsCodec.toMap(AppSettings()) - "pictureInPicture").pictureInPicture)
        assertTrue(SettingsCodec.fromMap(mapOf("pictureInPicture" to "yes")).pictureInPicture)
        assertEquals(AppSettings(pictureInPicture = false), SettingsCodec.fromMap(mapOf("pictureInPicture" to "false")))
    }

    @Test
    fun `the map holds nothing but settings`() {
        val keys = SettingsCodec.toMap(changed).keys
        assertFalse(keys.any { "password" in it.lowercase() || "user" in it.lowercase() })
    }

    @Test
    fun `the way through a VPN over mobile data is off unless it was switched on`() {
        assertFalse(AppSettings().vpnOverMobileData)
        // Settings stored before the setting existed have no entry: off.
        assertFalse(SettingsCodec.fromMap(SettingsCodec.toMap(AppSettings()) - "vpnOverMobileData").vpnOverMobileData)
        assertFalse(SettingsCodec.fromMap(emptyMap()).vpnOverMobileData)
        for (text in listOf("", "yes", "1", "on", "TRUE", "false")) {
            assertFalse(SettingsCodec.fromMap(mapOf("vpnOverMobileData" to text)).vpnOverMobileData, text)
        }
        assertTrue(SettingsCodec.fromMap(mapOf("vpnOverMobileData" to "true")).vpnOverMobileData)
    }

    @Test
    fun `the old switch for the vibration on a noise is still understood`() {
        assertEquals(NoiseVibration.NEVER, SettingsCodec.fromMap(mapOf("vibrateOnNoiseWhenInaudible" to "false")).noiseVibration)
        assertEquals(NoiseVibration.WHEN_INAUDIBLE, SettingsCodec.fromMap(mapOf("vibrateOnNoiseWhenInaudible" to "true")).noiseVibration)
        assertEquals(NoiseVibration.WHEN_INAUDIBLE, SettingsCodec.fromMap(emptyMap()).noiseVibration)
        // The new choice wins over what is left of the old one.
        assertEquals(
            NoiseVibration.ALWAYS,
            SettingsCodec.fromMap(mapOf("vibrateOnNoiseWhenInaudible" to "false", "noiseVibration" to "ALWAYS")).noiseVibration,
        )
    }
}
