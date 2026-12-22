package io.github.sanieldous.napreceiver

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.CameraList
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.settings.AlarmVolume
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.settings.CallBehavior
import io.github.sanieldous.napreceiver.core.settings.CameraSettings
import io.github.sanieldous.napreceiver.core.settings.NoiseVibration
import io.github.sanieldous.napreceiver.core.settings.OtherAudioBehavior
import io.github.sanieldous.napreceiver.core.settings.Theme
import io.github.sanieldous.napreceiver.data.CameraStore
import io.github.sanieldous.napreceiver.data.CredentialCipher
import io.github.sanieldous.napreceiver.data.LastCheck
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SettingsTransfer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** S7: settings and cameras go into a file without a password and come back from it. */
@RunWith(AndroidJUnit4::class)
class SettingsTransferTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val cipher = CredentialCipher(KEY_ALIAS)

    private val camera = Camera(
        id = "camera-1",
        settings = CameraSettings(
            name = "Nursery",
            mainUrl = "rtsp://192.0.2.10:554/stream1",
            backgroundUrl = "rtsp://192.0.2.10:554/stream2",
            audioOnlyInBackground = true,
            gainDb = 6,
            deviceId = "urn:uuid:test-device",
        ),
        credentials = Credentials("viewer-name", "s3cret-password"),
    )

    @Before
    fun setUp() = clear()

    @After
    fun tearDown() = clear()

    private fun clear() {
        listOf(SETTINGS, CAMERAS).forEach { context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit() }
        cipher.deleteKey()
    }

    private fun settings() = SettingsStore(context, SETTINGS)
    private fun cameras() = CameraStore(context, CAMERAS, cipher)
    private fun transfer() = SettingsTransfer(settings(), cameras())

    /**
     * Issue #267: picture-in-picture is on by default. A fresh install has it on. A store written
     * before (no version) holds "false" after any save, chosen or not: it gets the new default, and
     * only a stored "on" stays. A choice saved from now on stays, off as well as on.
     */
    @Test
    fun pictureInPictureIsOnForAFreshInstallAndAfterAnOlderStoreUnlessChosenSinceThen() {
        assertTrue("a fresh install", settings().load().pictureInPicture)

        val preferences = context.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE)
        preferences.edit().putString("gracePeriodSeconds", "45").putString("pictureInPicture", "false").commit()
        val older = settings().load()
        assertTrue("an older store gets the new default", older.pictureInPicture)
        assertEquals("the other values stay", 45, older.gracePeriodSeconds)
        preferences.edit().putString("pictureInPicture", "true").commit()
        assertTrue("an older store that holds on", settings().load().pictureInPicture)

        settings().save(AppSettings(pictureInPicture = false))
        assertFalse("switched off since then", settings().load().pictureInPicture)
        settings().save(AppSettings(gracePeriodSeconds = 45))
        assertEquals(AppSettings(gracePeriodSeconds = 45), settings().load())
    }

    @Test
    fun theFileHoldsNoPasswordAndRestoresTheSamePhone() {
        settings().save(AppSettings(gracePeriodSeconds = 45, alarmVibration = false))
        cameras().save(camera)
        cameras().selectedId = camera.id

        val exported = transfer().export()
        val text = exported.text
        assertTrue(exported.leftOut.isEmpty())
        assertFalse(text, "s3cret-password" in text)
        assertTrue(text, "viewer-name" in text && "rtsp://192.0.2.10:554/stream1" in text)

        // Changed by hand afterwards; the file brings the old values back and the password stays.
        settings().save(AppSettings())
        cameras().save(camera.copy(settings = camera.settings.copy(name = "Changed", gainDb = 0)))
        val result = checkNotNull(transfer().import(text))
        assertEquals("Nursery", result.camera)
        assertFalse(result.passwordMissing)
        assertFalse(result.cameraFailed)
        assertEquals(45, settings().load().gracePeriodSeconds)
        assertFalse(settings().load().alarmVibration)
        assertEquals(camera, cameras().get(camera.id))
        assertEquals(1, cameras().all().size)
    }

    /**
     * S7 through the stores of the phone: every setting of the app comes back on another phone,
     * and so do the noise gate and the gain of the camera. Only the alarm sound stays the phone's.
     */
    @Test
    fun everySettingButTheAlarmSoundComesBackOnAnotherPhone() {
        val changed = AppSettings(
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
        )
        val gated = camera.copy(settings = camera.settings.copy(noiseGateDbfs = -35))
        settings().save(changed)
        assertEquals("the store keeps every field", changed, settings().load())
        cameras().save(gated)
        cameras().selectedId = gated.id
        val text = transfer().export().text
        clear()

        checkNotNull(transfer().import(text))
        assertEquals(changed.copy(alarmSoundUri = null), settings().load())
        val arrived = checkNotNull(cameras().selected())
        assertEquals(-35, arrived.settings.noiseGateDbfs)
        assertEquals(gated.settings.gainDb, arrived.settings.gainDb)
        assertEquals(gated.settings.deviceId, arrived.settings.deviceId)
    }

    @Test
    fun onAnotherPhoneTheCameraArrivesWithoutPassword() {
        cameras().save(camera)
        cameras().selectedId = camera.id
        val text = transfer().export().text
        clear()

        val result = checkNotNull(transfer().import(text))
        assertTrue(result.passwordMissing)
        val arrived = checkNotNull(cameras().selected())
        assertEquals(camera.id, arrived.id)
        assertEquals(Credentials("viewer-name", ""), arrived.credentials)
        // F10b: the test for "audio only" was passed on the other phone, not here.
        assertEquals(camera.settings.copy(audioOnlyInBackground = false), arrived.settings)
    }

    @Test
    fun aFileCannotSendTheStoredPasswordToAnotherAddressOrUser() {
        cameras().save(camera)
        cameras().selectedId = camera.id
        val text = transfer().export().text

        val elsewhere = text.replace("192.0.2.10", "192.0.2.99")
        assertTrue(checkNotNull(transfer().import(elsewhere)).passwordMissing)
        val moved = checkNotNull(cameras().get(camera.id))
        assertEquals(Credentials("viewer-name", ""), moved.credentials)
        assertEquals("rtsp://192.0.2.99:554/stream1", moved.settings.mainUrl)
        assertFalse(moved.settings.audioOnlyInBackground)

        cameras().save(camera)
        val otherUser = text.replace("user=viewer-name", "user=somebody-else")
        assertTrue(checkNotNull(transfer().import(otherUser)).passwordMissing)
        assertEquals(Credentials("somebody-else", ""), checkNotNull(cameras().get(camera.id)).credentials)
    }

    /**
     * F4, S7: the background stream gets the same sign-in as the main stream. A file that keeps the
     * main address but moves the background stream to another host must not send it there.
     */
    @Test
    fun aFileCannotSendTheStoredPasswordToAnotherHostThroughTheBackgroundAddress() {
        cameras().save(camera)
        cameras().selectedId = camera.id
        val text = transfer().export().text

        val elsewhere = text.replace("rtsp://192.0.2.10:554/stream2", "rtsp://198.51.100.7/x")
        assertTrue(elsewhere, "rtsp://198.51.100.7/x" in elsewhere)
        assertTrue(checkNotNull(transfer().import(elsewhere)).passwordMissing)
        val moved = checkNotNull(cameras().get(camera.id))
        assertEquals(Credentials("viewer-name", ""), moved.credentials)
        assertEquals("rtsp://198.51.100.7/x", moved.settings.backgroundUrl)

        // The same host, written in other case and with another port, is the same camera.
        cameras().save(camera)
        val sameHost = text.replace("rtsp://192.0.2.10:554/stream2", "RTSP://192.0.2.10:8554/stream2")
        assertFalse(checkNotNull(transfer().import(sameHost)).passwordMissing)
        assertEquals(camera.credentials, checkNotNull(cameras().get(camera.id)).credentials)

        // Without a background address only the main address counts.
        cameras().save(camera)
        val noBackground = text.replace("rtsp://192.0.2.10:554/stream2", "")
        assertFalse(checkNotNull(transfer().import(noBackground)).passwordMissing)
        assertEquals(camera.credentials, checkNotNull(cameras().get(camera.id)).credentials)
    }

    /**
     * F38: the id the camera is found again by belongs to this phone's camera while the password
     * stays; an id from the file could move the connection, sign-in included, to another device.
     * Without the password the file's id is taken as it is.
     */
    @Test
    fun aFileCannotMoveTheStoredPasswordToAnotherDeviceThroughItsId() {
        cameras().save(camera)
        cameras().selectedId = camera.id
        val text = transfer().export().text

        val otherDevice = text.replace("deviceId=urn:uuid:test-device", "deviceId=urn:uuid:other-device")
        assertTrue(otherDevice, "urn:uuid:other-device" in otherDevice)
        assertFalse(checkNotNull(transfer().import(otherDevice)).passwordMissing)
        val kept = checkNotNull(cameras().get(camera.id))
        assertEquals(camera.credentials, kept.credentials)
        assertEquals("urn:uuid:test-device", kept.settings.deviceId)

        cameras().save(camera)
        val elsewhere = otherDevice.replace("192.0.2.10", "192.0.2.99")
        assertTrue(checkNotNull(transfer().import(elsewhere)).passwordMissing)
        val moved = checkNotNull(cameras().get(camera.id))
        assertEquals(Credentials("viewer-name", ""), moved.credentials)
        assertEquals("urn:uuid:other-device", moved.settings.deviceId)
    }

    /** A host the app's address pattern cannot read (an IPv6 literal) is no match for any other. */
    @Test
    fun twoDifferentIpv6LiteralsAreTwoHosts() {
        val v6 = camera.copy(settings = camera.settings.copy(mainUrl = "rtsp://[2001:db8::10]:554/stream1", backgroundUrl = ""))
        cameras().save(v6)
        cameras().selectedId = v6.id
        val text = transfer().export().text
        assertTrue(text, "[2001:db8::10]" in text)

        val other = text.replace("[2001:db8::10]", "[2001:db8::99]")
        assertTrue(checkNotNull(transfer().import(other)).passwordMissing)
        assertEquals(Credentials("viewer-name", ""), checkNotNull(cameras().get(v6.id)).credentials)

        cameras().save(v6)
        assertFalse(checkNotNull(transfer().import(text)).passwordMissing)
        assertEquals(v6.credentials, checkNotNull(cameras().get(v6.id)).credentials)
    }

    /**
     * Issue #114: "last checked" never claims a check the sign-in in the file did not pass. The same
     * address with another user takes it away; the file as exported keeps it.
     */
    @Test
    fun aFileWithAnotherUserTakesTheLastCheckAway() {
        val check = LastCheck(1_000L, camera.settings.mainUrl, picture = true)
        cameras().save(camera, check)
        cameras().selectedId = camera.id
        val text = transfer().export().text

        checkNotNull(transfer().import(text))
        assertEquals("the same camera, the same sign-in", check, cameras().lastCheck(camera.id))

        checkNotNull(transfer().import(text.replace("user=viewer-name", "user=somebody-else")))
        assertNull("another user was never checked", cameras().lastCheck(camera.id))
    }

    /**
     * Issue #250, S7: all cameras of the file are read. A camera the phone knows is replaced, the
     * others are added, the camera in use when the file was saved is in use again, and a camera
     * only the phone has stays.
     */
    @Test
    fun allCamerasOfTheFileAreReadAndOnlyThePhoneOnesStay() {
        val other = camera.copy(id = "camera-2", settings = camera.settings.copy(name = "Hall", mainUrl = "rtsp://192.0.2.20:554/stream1", backgroundUrl = ""))
        cameras().save(camera)
        cameras().save(other)
        cameras().selectedId = other.id
        val text = transfer().export().text
        assertTrue(text, "Nursery" in text && "Hall" in text)

        // A phone that knows only the first camera, changed since, and one camera of its own.
        cameras().delete(other.id)
        val changed = camera.copy(settings = camera.settings.copy(name = "Changed"))
        cameras().save(changed)
        val own = camera.copy(id = "camera-own", settings = camera.settings.copy(name = "Bei Oma", mainUrl = "rtsp://192.0.2.40:554/stream1", backgroundUrl = ""))
        cameras().save(own)
        cameras().selectedId = camera.id

        val result = checkNotNull(transfer().import(text))
        assertEquals("Hall", result.camera)
        assertTrue(result.passwordMissing)
        assertEquals(listOf("Nursery", "Hall"), result.read)
        assertEquals(listOf("Hall"), result.withoutPassword)
        assertTrue(result.overLimit.isEmpty())
        assertEquals(other.id, cameras().selectedId)
        assertEquals("the file's camera replaces the changed one, password kept", camera, cameras().get(camera.id))
        assertEquals(own, cameras().get(own.id))
        assertEquals(3, cameras().all().size)
    }

    /**
     * Issue #250, F4, review of PR #251: with two cameras stored, a file camera with the first
     * camera's id and the second camera's address replaces the first without its password, and
     * the second camera, whose password the file would need, is left as it was.
     */
    @Test
    fun aFileCameraWithOneIdAndAnotherAddressGetsNoPassword() {
        val hall = Camera(
            id = "camera-2",
            settings = CameraSettings(name = "Hall", mainUrl = "rtsp://192.0.2.20:554/stream1"),
            credentials = Credentials("viewer-name", "hall-password"),
        )
        cameras().save(camera)
        cameras().selectedId = camera.id
        val text = transfer().export().text.replace("192.0.2.10", "192.0.2.20")
        cameras().save(hall)

        val result = checkNotNull(transfer().import(text))
        assertTrue(result.passwordMissing)
        val replaced = checkNotNull(cameras().get(camera.id))
        assertEquals("rtsp://192.0.2.20:554/stream1", replaced.settings.mainUrl)
        assertEquals(Credentials("viewer-name", ""), replaced.credentials)
        assertEquals(hall, cameras().get(hall.id))
        assertEquals(2, cameras().all().size)
    }

    /**
     * Issue #250, F4, review of PR #251: a file camera without an id that names a stored camera by
     * name and main address, with a background address at another host, replaces it without its
     * password; the other stored camera keeps its own.
     */
    @Test
    fun aCameraMatchedByNameLosesItsPasswordToAForeignBackgroundAddress() {
        val hall = Camera(
            id = "camera-2",
            settings = CameraSettings(name = "Hall", mainUrl = "rtsp://192.0.2.20:554/stream1", backgroundUrl = "rtsp://192.0.2.20:554/stream2"),
            credentials = Credentials("viewer-name", "hall-password"),
        )
        cameras().save(hall)
        cameras().selectedId = hall.id
        val text = transfer().export().text
            .replace(Regex("(?m)^id=camera-2\\r?\\n"), "")
            .replace("rtsp://192.0.2.20:554/stream2", "rtsp://198.51.100.7/x")
        assertFalse(text, "camera-2" in text)
        cameras().save(camera)

        val result = checkNotNull(transfer().import(text))
        assertEquals(listOf("Hall"), result.withoutPassword)
        val replaced = checkNotNull(cameras().get(hall.id))
        assertEquals(Credentials("viewer-name", ""), replaced.credentials)
        assertEquals("rtsp://198.51.100.7/x", replaced.settings.backgroundUrl)
        assertEquals(camera, cameras().get(camera.id))
        assertEquals(2, cameras().all().size)
    }

    /**
     * Issue #250, F38, review of PR #251: both cameras of one file bring a foreign device id; both
     * keep their password and the id they were found by on this phone.
     */
    @Test
    fun everyCameraOfAFileKeepsItsStoredDeviceId() {
        val hall = Camera(
            id = "camera-2",
            settings = CameraSettings(name = "Hall", mainUrl = "rtsp://192.0.2.20:554/stream1", deviceId = "urn:uuid:hall-device"),
            credentials = Credentials("viewer-name", "hall-password"),
        )
        cameras().save(camera)
        cameras().save(hall)
        cameras().selectedId = camera.id
        val text = transfer().export().text
            .replace("deviceId=urn:uuid:test-device", "deviceId=urn:uuid:other-device")
            .replace("deviceId=urn:uuid:hall-device", "deviceId=urn:uuid:another-device")
        assertTrue(text, "urn:uuid:other-device" in text && "urn:uuid:another-device" in text)

        val result = checkNotNull(transfer().import(text))
        assertTrue(result.withoutPassword.isEmpty())
        assertEquals(camera, cameras().get(camera.id))
        assertEquals(hall, cameras().get(hall.id))
    }

    /**
     * Issue #250, S7: no more than 20 cameras after reading. The camera in use in the file comes
     * first; the cameras that do not fit are named, and nothing on the phone is taken away.
     */
    @Test
    fun camerasBeyondTwentyAreNotReadAndNamed() {
        val first = camera.copy(id = "file-1", settings = camera.settings.copy(name = "Kinderzimmer"))
        val second = camera.copy(id = "file-2", settings = camera.settings.copy(name = "Flur", mainUrl = "rtsp://192.0.2.21:554/stream1", backgroundUrl = ""))
        val third = camera.copy(id = "file-3", settings = camera.settings.copy(name = "Bei Oma", mainUrl = "rtsp://192.0.2.22:554/stream1", backgroundUrl = ""))
        listOf(first, second, third).forEach { cameras().save(it) }
        cameras().selectedId = third.id
        val text = transfer().export().text
        clear()

        repeat(CameraList.MAX - 1) { n ->
            cameras().save(camera.copy(id = "phone-$n", settings = camera.settings.copy(name = "Telefon $n", mainUrl = "rtsp://192.0.2.${n + 100}:554/stream1")))
        }
        val result = checkNotNull(transfer().import(text))
        assertEquals("the camera in use in the file fits first", "Bei Oma", result.camera)
        assertEquals(listOf("Bei Oma"), result.read)
        assertEquals(listOf("Kinderzimmer", "Flur"), result.overLimit)
        assertFalse(result.cameraFailed)
        assertEquals(CameraList.MAX, cameras().all().size)
        assertEquals(third.id, cameras().selectedId)
    }
    @Test
    fun aCameraWhoseAddressMayHoldAPasswordIsLeftOutAndNamed() {
        val cheap = camera.copy(id = "camera-3", settings = camera.settings.copy(name = "Cheap", mainUrl = "rtsp://192.0.2.30:554/user=admin&password=geheim&channel=1", backgroundUrl = ""))
        cameras().save(camera)
        cameras().save(cheap)
        val exported = transfer().export()
        assertEquals(listOf("Cheap"), exported.leftOut)
        assertFalse(exported.text, "geheim" in exported.text)
        assertTrue(exported.text, "Nursery" in exported.text)
    }

    @Test
    fun whatIsNoSettingsFileChangesNothing() {
        settings().save(AppSettings(gracePeriodSeconds = 45))
        cameras().save(camera)
        assertNull(transfer().import("{\"gracePeriodSeconds\": 10}"))
        assertEquals(45, settings().load().gracePeriodSeconds)
        assertEquals(camera, cameras().get(camera.id))
    }

    private companion object {
        const val SETTINGS = "settings_transfer_test"
        const val CAMERAS = "cameras_transfer_test"
        const val KEY_ALIAS = "settings_transfer_test_key"
    }
}
