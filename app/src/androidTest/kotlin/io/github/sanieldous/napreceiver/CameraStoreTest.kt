package io.github.sanieldous.napreceiver

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.CameraList
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.settings.CameraSettings
import io.github.sanieldous.napreceiver.data.CameraStore
import io.github.sanieldous.napreceiver.data.CredentialCipher
import io.github.sanieldous.napreceiver.data.LastCheck
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** F1, F2, F4: cameras survive a restart and their credentials are not stored in the clear. */
@RunWith(AndroidJUnit4::class)
class CameraStoreTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val cipher = CredentialCipher(KEY_ALIAS)
    private val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    private val camera = Camera(
        id = "camera-1",
        settings = CameraSettings(
            name = "Nursery",
            mainUrl = "rtsp://192.0.2.10:554/stream1",
            backgroundUrl = "rtsp://192.0.2.10:554/stream2",
            audioOnlyInBackground = true,
            noiseGateDbfs = -40,
            gainDb = 6,
            deviceId = "urn:uuid:test-device",
        ),
        credentials = Credentials("viewer-name", "s3cret pässword"),
    )

    @Before
    fun setUp() = clear()

    @After
    fun tearDown() = clear()

    private fun clear() {
        preferences.edit().clear().commit()
        cipher.deleteKey()
    }

    /** A new object each time: nothing may depend on what an earlier object remembered. */
    private fun store() = CameraStore(context, PREFERENCES, cipher)

    /**
     * Issue #114, review of #124 (finding 7): "last checked" never claims a check that the current
     * streams and sign-in did not pass. A new name keeps it; a sign-in or address saved without a
     * check takes it away.
     */
    @Test
    fun theLastCheckGoesWhenStreamsOrSignInAreSavedWithoutACheck() {
        val check = LastCheck(1_000L, camera.settings.mainUrl, picture = true)
        store().save(camera, check)
        assertEquals(check, store().lastCheck(camera.id))

        store().save(camera.copy(settings = camera.settings.copy(name = "Kinderzimmer")), null)
        assertEquals("a new name keeps it", check, store().lastCheck(camera.id))

        store().save(camera.copy(credentials = Credentials("viewer-name", "another password")), null)
        assertNull("a new sign-in without a check takes it away", store().lastCheck(camera.id))

        store().save(camera, check)
        store().save(camera.copy(settings = camera.settings.copy(mainUrl = "rtsp://192.0.2.11:554/stream1")), null)
        assertNull("a new address without a check takes it away", store().lastCheck(camera.id))

        // A check made at another address does not count for this one.
        store().save(camera, LastCheck(2_000L, "rtsp://192.0.2.11:554/stream1", picture = true))
        assertNull(store().lastCheck(camera.id))
    }

    @Test
    fun aSavedCameraComesBackUnchanged() {
        store().save(camera)

        val loaded = store().get(camera.id)
        assertEquals(camera, loaded)
        // The text of a camera hides its credentials, so compare them on their own as well.
        assertEquals(camera.credentials.user, loaded?.credentials?.user)
        assertEquals(camera.credentials.password, loaded?.credentials?.password)
        assertEquals(listOf(camera), store().all())
        assertFalse(store().isEmpty())
        assertFalse(store().credentialsLost(camera.id))
    }

    @Test
    fun credentialsAreNotStoredInTheClear() {
        store().save(camera)

        val stored = preferences.all.values.joinToString("\n") { it.toString() }
        assertFalse(camera.credentials.user in stored)
        assertFalse(camera.credentials.password in stored)
        assertTrue(camera.settings.mainUrl in stored)
    }

    @Test
    fun credentialsTypedIntoTheAddressAreNotStoredInTheClear() {
        val typed = Camera(
            id = "camera-3",
            settings = CameraSettings(
                name = "Typed",
                mainUrl = "rtsp://other:hidden@192.0.2.10:554/stream1",
                backgroundUrl = "rtsp://other:hidden@192.0.2.10:554/stream2",
            ),
        )
        store().save(typed)

        val stored = preferences.all.values.joinToString("\n") { it.toString() }
        assertTrue(stored, "rtsp://192.0.2.10:554/stream1" in stored)
        assertFalse("hidden" in stored)
        assertFalse("other" in stored)
        val loaded = store().get(typed.id)!!
        assertEquals("rtsp://192.0.2.10:554/stream1", loaded.settings.mainUrl)
        assertEquals("other", loaded.credentials.user)
        assertEquals("hidden", loaded.credentials.password)
        assertEquals(typed.mainStreamUrl, loaded.mainStreamUrl)
        assertEquals(typed.backgroundStreamUrl, loaded.backgroundStreamUrl)
    }

    /** F4: an address that may hide a password is refused, never stored as it is or cut into another. */
    @Test
    fun anAddressWithAnAtSignBehindTheHostIsNotStored() {
        for (address in listOf("rtsp://other:pa/ss@192.0.2.10/stream1", "rtsp://192.0.2.10/a@b")) {
            val refused = camera.copy(settings = camera.settings.copy(backgroundUrl = address))
            assertTrue(address, runCatching { store().save(refused) }.isFailure)
            assertTrue(address, store().isEmpty())
            assertTrue(address, preferences.all.isEmpty())
        }
    }

    @Test
    fun theSameTextIsEncryptedDifferentlyEachTime() {
        assertNotEquals(cipher.encrypt("same"), cipher.encrypt("same"))
        assertEquals("same", cipher.decrypt(cipher.encrypt("same")))
        assertEquals("", cipher.decrypt(cipher.encrypt("")))
    }

    @Test
    fun savingAgainReplacesTheCamera() {
        store().save(camera)
        val changed = camera.copy(
            settings = camera.settings.copy(name = "Bedroom", noiseGateDbfs = null, deviceId = null),
            credentials = Credentials("other", "new"),
        )
        store().save(changed)

        assertEquals(listOf(changed), store().all())
    }

    @Test
    fun camerasKeepTheirOrderAndCanBeDeleted() {
        val second = camera.copy(id = "camera-2", settings = camera.settings.copy(name = "Second"))
        store().save(camera)
        store().save(second)
        assertEquals(listOf(camera, second), store().all())

        store().selectedId = second.id
        store().delete(second.id)

        assertEquals(listOf(camera), store().all())
        assertNull(store().get(second.id))
        assertNull(store().selectedId)
        assertTrue(preferences.all.keys.none { it.startsWith(second.id) })
    }

    @Test
    fun theSelectedCameraIsRememberedAndFallsBackToTheFirst() {
        val second = camera.copy(id = "camera-2")
        assertNull(store().selected())
        store().save(camera)
        store().save(second)
        assertEquals(camera, store().selected())

        store().selectedId = second.id
        assertEquals(second, store().selected())

        store().selectedId = "unknown"
        assertNull(store().selectedId)
    }

    @Test
    fun aLostKeyLeavesTheCameraButNotItsCredentials() {
        store().save(camera)
        cipher.deleteKey()

        val loaded = store().get(camera.id)
        assertEquals(camera.settings, loaded?.settings)
        assertEquals(Credentials(), loaded?.credentials)
        assertTrue(store().credentialsLost(camera.id))
    }

    @Test
    fun aTransportStoredByAnOlderVersionIsIgnoredAndRemoved() {
        store().save(camera)
        preferences.edit().putString("${camera.id}.transport", "UDP").commit()

        assertEquals(camera, store().get(camera.id))
        store().save(camera)
        assertFalse(preferences.contains("${camera.id}.transport"))
    }

    @Test
    fun numbersOutsideTheLimitsAreBroughtBack() {
        store().save(camera.copy(settings = camera.settings.copy(gainDb = 99, noiseGateDbfs = -5)))

        val loaded = store().get(camera.id)!!.settings
        assertEquals(20, loaded.gainDb)
        assertEquals(-20, loaded.noiseGateDbfs)

        // Values that were written past the store are brought back when reading as well.
        preferences.edit()
            .putInt("${camera.id}.gainDb", -7)
            .putInt("${camera.id}.noiseGateDbfs", -90)
            .commit()
        val read = store().get(camera.id)!!.settings
        assertEquals(0, read.gainDb)
        assertEquals(-60, read.noiseGateDbfs)
    }

    /**
     * Issue #250, F1a: at most 20 cameras; a 21st is refused, a stored one can still be changed.
     * The name is read without the key, for the notice that a start failed (F22a).
     */
    @Test
    fun atMostTwentyCamerasAndTheNameIsReadWithoutTheKey() {
        val store = store()
        repeat(CameraList.MAX) { n ->
            store.save(camera.copy(id = "camera-$n", settings = camera.settings.copy(name = "Kamera $n", mainUrl = "rtsp://192.0.2.${n + 100}:554/stream1")))
        }
        assertEquals(CameraList.MAX, store.all().size)
        val refused = runCatching { store.save(camera.copy(id = "camera-extra")) }
        assertTrue("a 21st camera is refused", refused.isFailure)
        assertNull(store.get("camera-extra"))
        assertEquals(CameraList.MAX, store().all().size)

        store.save(camera.copy(id = "camera-3", settings = camera.settings.copy(name = "Bei Oma")))
        assertEquals("a stored camera can still be changed", "Bei Oma", store().get("camera-3")?.settings?.name)

        cipher.deleteKey()
        assertEquals("Bei Oma", store().name("camera-3"))
        assertEquals("", store().name("unknown"))
        assertTrue("camera-3" in store())
        assertFalse("unknown" in store())
    }

    private companion object {
        const val PREFERENCES = "cameras-test"
        const val KEY_ALIAS = "napreceiver.credentials.test"
    }
}
