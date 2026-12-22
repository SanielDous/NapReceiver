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
