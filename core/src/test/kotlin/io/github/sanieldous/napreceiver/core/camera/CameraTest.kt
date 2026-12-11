package io.github.sanieldous.napreceiver.core.camera

import io.github.sanieldous.napreceiver.core.settings.CameraSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CameraTest {

    private val camera = Camera(
        id = "a",
        settings = CameraSettings(
            name = "Nursery",
            mainUrl = "rtsp://192.0.2.10:554/stream1",
            backgroundUrl = "rtsp://192.0.2.10:554/stream2",
        ),
        credentials = Credentials("viewer", "p@ss word"),
    )

    @Test
    fun `stream addresses carry the encoded credentials`() {
        assertEquals("rtsp://viewer:p%40ss%20word@192.0.2.10:554/stream1", camera.mainStreamUrl)
        assertEquals("rtsp://viewer:p%40ss%20word@192.0.2.10:554/stream2", camera.backgroundStreamUrl)
    }

    @Test
    fun `without a background address the background stream is empty`() {
        val single = camera.copy(settings = camera.settings.copy(backgroundUrl = "  "))
        assertEquals("", single.backgroundStreamUrl)
    }

    @Test
    fun `without a user name the address stays as typed`() {
        val open = camera.copy(credentials = Credentials())
        assertEquals("rtsp://192.0.2.10:554/stream1", open.mainStreamUrl)
    }

    @Test
    fun `text made from a camera contains no credentials`() {
        val typedWithCredentials = camera.copy(
            settings = camera.settings.copy(mainUrl = "rtsp://other:hidden@192.0.2.10/stream1"),
        )
        for (text in listOf(camera.toString(), camera.credentials.toString(), typedWithCredentials.toString())) {
            assertFalse("viewer" in text, text)
            assertFalse("p@ss" in text, text)
            assertFalse("hidden" in text, text)
        }
        assertTrue("192.0.2.10" in camera.toString())
    }

    @Test
    fun `credentials typed into the address move out of it`() {
        val typed = Camera(
            id = "a",
            settings = CameraSettings(
                name = "Nursery",
                mainUrl = " rtsp://other:hid%40den@192.0.2.10/stream1 ",
                backgroundUrl = "rtsp://other:hid%40den@192.0.2.10/stream2",
            ),
        )
        val stored = typed.normalized()

        assertEquals("rtsp://192.0.2.10/stream1", stored.settings.mainUrl)
        assertEquals("rtsp://192.0.2.10/stream2", stored.settings.backgroundUrl)
        assertEquals("other", stored.credentials.user)
        assertEquals("hid@den", stored.credentials.password)
        assertEquals(typed.mainStreamUrl.trim(), stored.mainStreamUrl)
        assertEquals(typed.backgroundStreamUrl, stored.backgroundStreamUrl)
        assertFalse("hid" in stored.settings.toString())
    }

    @Test
    fun `credentials in their own fields win over those in the address`() {
        val both = camera.copy(settings = camera.settings.copy(mainUrl = "rtsp://other:hidden@192.0.2.10/stream1"))
        val stored = both.normalized()

        assertEquals(camera.credentials, stored.credentials)
        assertEquals("rtsp://192.0.2.10/stream1", stored.settings.mainUrl)
        assertEquals(both.mainStreamUrl, stored.mainStreamUrl)
    }

    @Test
    fun `a camera without credentials in the address stays as it is`() {
        assertEquals(camera, camera.normalized())
        val open = camera.copy(credentials = Credentials())
        assertEquals(open, open.normalized())
    }

    @Test
    fun `an address with an at sign behind the host is refused and stays refused when stored`() {
        val refused = listOf(
            "rtsp://admin:pa/ss@192.0.2.5/stream1",
            "rtsp://admin:pa?ss@192.0.2.5/stream1",
            "rtsp://192.0.2.10:8554/baby@night?x=1",
            "rtsp://192.0.2.10/a@b",
        )
        for (typed in refused) {
            val camera = Camera("a", CameraSettings(name = "Nursery", mainUrl = typed, backgroundUrl = typed))
            val problems = setOf(CameraProblem.MAIN_URL_INVALID, CameraProblem.BACKGROUND_URL_INVALID)
            assertEquals(problems, camera.problems(), typed)
            // Normalizing must not turn it into a different address that looks valid.
            val stored = camera.normalized()
            assertEquals(camera, stored, typed)
            assertEquals(problems, stored.problems(), typed)
            assertEquals("", stored.backgroundStreamUrl, typed)
        }
        val typed = Camera("a", CameraSettings(name = "Nursery", mainUrl = refused[0]))
        assertFalse("admin" in typed.toString(), typed.toString())
        assertFalse("ss@" in typed.toString(), typed.toString())
    }

    @Test
    fun `an at sign in the path written as percent 40 is accepted and kept`() {
        val camera = Camera("a", CameraSettings(name = "Nursery", mainUrl = "rtsp://192.0.2.10/a%40b"), Credentials("viewer", "pw"))
        assertEquals(emptySet(), camera.problems())
        assertEquals("rtsp://192.0.2.10/a%40b", camera.normalized().settings.mainUrl)
        assertEquals("rtsp://viewer:pw@192.0.2.10/a%40b", camera.mainStreamUrl)
    }

    @Test
    fun `a password with two at signs in the address moves out whole`() {
        val camera = Camera("a", CameraSettings(name = "Nursery", mainUrl = "rtsp://admin:p@ss@192.0.2.5/stream1"))
        assertEquals(emptySet(), camera.problems())
        val stored = camera.normalized()
        assertEquals("rtsp://192.0.2.5/stream1", stored.settings.mainUrl)
        assertEquals(Credentials("admin", "p@ss"), stored.credentials)
        assertEquals("rtsp://admin:p%40ss@192.0.2.5/stream1", stored.mainStreamUrl)
    }

    @Test
    fun `a complete camera has no problems`() {
        assertEquals(emptySet(), camera.problems())
    }

    @Test
    fun `problems name what is missing or wrong`() {
        val broken = camera.copy(
            settings = CameraSettings(name = " ", mainUrl = "http://192.0.2.10/", backgroundUrl = "stream2"),
        )
        assertEquals(
            setOf(CameraProblem.NAME_MISSING, CameraProblem.MAIN_URL_INVALID, CameraProblem.BACKGROUND_URL_INVALID),
            broken.problems(),
        )
    }

    @Test
    fun `an empty background address is not a problem`() {
        assertEquals(emptySet(), camera.copy(settings = camera.settings.copy(backgroundUrl = "")).problems())
    }
}
