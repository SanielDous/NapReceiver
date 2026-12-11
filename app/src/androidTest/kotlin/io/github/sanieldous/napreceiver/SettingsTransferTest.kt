package io.github.sanieldous.napreceiver

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.settings.CameraSettings
import io.github.sanieldous.napreceiver.data.CameraStore
import io.github.sanieldous.napreceiver.data.CredentialCipher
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

    @Test
    fun theFileHoldsNoPasswordAndRestoresTheSamePhone() {
        settings().save(AppSettings(gracePeriodSeconds = 45, alarmVibration = false))
        cameras().save(camera)
        cameras().selectedId = camera.id

        val text = transfer().export()
        assertFalse(text, "s3cret-password" in text)
        assertTrue(text, "viewer-name" in text && "rtsp://192.0.2.10:554/stream1" in text)

        // Changed by hand afterwards; the file brings the old values back and the password stays.
        settings().save(AppSettings())
        cameras().save(camera.copy(settings = camera.settings.copy(name = "Changed", gainDb = 0)))
        val result = checkNotNull(transfer().import(text))
        assertEquals(1, result.cameras)
        assertTrue(result.passwordsMissing.isEmpty())
        assertEquals(45, settings().load().gracePeriodSeconds)
        assertFalse(settings().load().alarmVibration)
        assertEquals(camera, cameras().get(camera.id))
        assertEquals(1, cameras().all().size)
    }

    @Test
    fun onAnotherPhoneTheCameraArrivesWithoutPassword() {
        cameras().save(camera)
        cameras().selectedId = camera.id
        val text = transfer().export()
        clear()

        val result = checkNotNull(transfer().import(text))
        assertEquals(listOf("Nursery"), result.passwordsMissing)
        val arrived = checkNotNull(cameras().selected())
        assertEquals(camera.id, arrived.id)
        assertEquals(Credentials("viewer-name", ""), arrived.credentials)
        // F10b: the test for "audio only" was passed on the other phone, not here.
        assertEquals(camera.settings.copy(audioOnlyInBackground = false), arrived.settings)
    }

    @Test
    fun aPasswordIsNotKeptForAnotherUserOrAddressTestAndOtherCamerasStay() {
        val other = camera.copy(id = "camera-2", settings = camera.settings.copy(name = "Hall"))
        cameras().save(camera)
        cameras().save(other)
        cameras().selectedId = other.id
        val text = transfer().export()
            .replace("user=viewer-name\nselected=false", "user=somebody-else\nselected=true")
            .replace("mainUrl=rtsp://192.0.2.10:554/stream1\nbackgroundUrl=rtsp://192.0.2.10:554/stream2\ntransport=TCP\nnoiseGateDbfs=off\ngainDb=6\ndeviceId=urn:uuid:test-device\nuser=somebody-else", "mainUrl=rtsp://192.0.2.99:554/stream1\nbackgroundUrl=\ntransport=TCP\nnoiseGateDbfs=off\ngainDb=6\nuser=somebody-else")
        assertTrue(text, "somebody-else" in text && "192.0.2.99" in text)

        val result = checkNotNull(transfer().import(text))
        assertEquals(2, result.cameras)
        assertEquals(listOf("Nursery"), result.passwordsMissing)
        val changed = checkNotNull(cameras().get(camera.id))
        assertEquals(Credentials("somebody-else", ""), changed.credentials)
        assertFalse(changed.settings.audioOnlyInBackground)
        assertEquals("rtsp://192.0.2.99:554/stream1", changed.settings.mainUrl)
        assertEquals(other, cameras().get(other.id))
        // The camera in use stays the one chosen on this phone.
        assertEquals(other.id, cameras().selectedId)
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
