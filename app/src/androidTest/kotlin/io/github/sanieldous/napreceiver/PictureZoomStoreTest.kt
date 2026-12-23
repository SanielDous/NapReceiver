package io.github.sanieldous.napreceiver

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.view.SavedZoom
import io.github.sanieldous.napreceiver.core.view.ZoomSection
import io.github.sanieldous.napreceiver.data.PictureZoomStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Issue #241: the section of the app's picture, kept for the picture in the notification. */
@RunWith(AndroidJUnit4::class)
class PictureZoomStoreTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = PictureZoomStore(context)

    @Before
    fun setUp() = store.clear()

    @After
    fun tearDown() = store.clear()

    @Test
    fun nothingStoredIsNothing() {
        assertNull(store.load())
    }

    @Test
    fun aSectionComesBackAsItWasStored() {
        val zoom = SavedZoom("cam-1", ZoomSection(2.5f, 0.31f, 0.72f), 2304, 1296)
        store.save(zoom)
        assertEquals(zoom, store.load())
        assertEquals("a new store reads the same", zoom, PictureZoomStore(context).load())
        val whole = zoom.copy(section = ZoomSection(), videoWidth = 0, videoHeight = 0)
        store.save(whole)
        assertEquals(whole, store.load())
    }

    /** Issue #250, F6: the section goes with its camera, and only with its camera. */
    @Test
    fun deletingACameraTakesOnlyItsSection() {
        val zoom = SavedZoom("cam-1", ZoomSection(2.5f, 0.31f, 0.72f), 2304, 1296)
        val other = SavedZoom("cam-2", ZoomSection(1.5f, 0.6f, 0.4f), 1920, 1080)
        store.save(zoom)
        store.save(other)
        store.delete("cam-2")
        assertNull(store.load("cam-2"))
        assertNull("the last one was cam-2's", store.load())
        assertEquals("another camera's stays", zoom, store.load("cam-1"))
        store.delete("cam-1")
        assertNull(store.load("cam-1"))
    }

    /** Issue #250, F6: every camera keeps its last section, also in a new store; the last one stays for the service. */
    @Test
    fun everyCameraKeepsItsOwnSection() {
        val first = SavedZoom("cam-1", ZoomSection(2.5f, 0.31f, 0.72f), 2304, 1296)
        val second = SavedZoom("cam-2", ZoomSection(1.5f, 0.6f, 0.4f), 1920, 1080)
        store.save(first)
        store.save(second)
        val again = PictureZoomStore(context)
        assertEquals(first, again.load("cam-1"))
        assertEquals(second, again.load("cam-2"))
        assertEquals("the service reads the last one", second, again.load())
        assertNull(again.load("cam-3"))
    }

    /** Issue #250, F6: a file of an older version holds only the last section; it counts for its camera. */
    @Test
    fun anOlderFileCountsForItsCamera() {
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit()
            .putString("camera", "cam-1").putFloat("scale", 2f).putFloat("centerX", 0.4f).putFloat("centerY", 0.6f)
            .putInt("videoWidth", 1920).putInt("videoHeight", 1080).commit()
        assertEquals(SavedZoom("cam-1", ZoomSection(2f, 0.4f, 0.6f), 1920, 1080), store.load("cam-1"))
        assertNull(store.load("cam-2"))
    }

    @Test
    fun anUnreadableEntryIsNothing() {
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit().putString("scale", "2").commit()
        assertNull(store.load())
    }

    private companion object {
        /** The file of PictureZoomStore. */
        const val PREFERENCES = "picture_zoom"
    }
}
