package io.github.sanieldous.napreceiver.core.camera

import io.github.sanieldous.napreceiver.core.settings.CameraSettings
import io.github.sanieldous.napreceiver.core.settings.FileCamera
import io.github.sanieldous.napreceiver.core.settings.SettingsFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Issue #250, F1a: several cameras, one in use. */
class CameraListTest {

    private fun file(id: String, name: String, host: String = "192.0.2.10", selected: Boolean = false) =
        FileCamera(id, CameraSettings(name = name, mainUrl = "rtsp://$host:554/stream1"), user = "viewer", selected = selected)

    private fun known(id: String, name: String, host: String = "192.0.2.10") =
        CameraList.Known(id, name, "rtsp://$host:554/stream1")

    @Test
    fun `at most twenty cameras, as many as a settings file holds`() {
        assertEquals(20, CameraList.MAX)
        assertEquals(SettingsFile.MAX_CAMERAS, CameraList.MAX)
        assertTrue(CameraList.canAdd(0))
        assertTrue(CameraList.canAdd(19))
        assertFalse(CameraList.canAdd(20))
        assertFalse(CameraList.canAdd(21))
    }

    @Test
    fun `the camera symbol opens the assistant, the one camera or the list`() {
        assertEquals(CameraList.Opening.NEW, CameraList.opening(0))
        assertEquals(CameraList.Opening.THE_ONE, CameraList.opening(1))
        assertEquals(CameraList.Opening.LIST, CameraList.opening(2))
        assertEquals(CameraList.Opening.LIST, CameraList.opening(20))
    }

    @Test
    fun `a camera is chosen only among two or more and never while monitoring runs`() {
        assertFalse(CameraList.choosable(0, monitoring = false))
        assertFalse(CameraList.choosable(1, monitoring = false))
        assertTrue(CameraList.choosable(2, monitoring = false))
        assertFalse(CameraList.choosable(2, monitoring = true))
        assertFalse(CameraList.choosable(5, monitoring = true))
    }

    @Test
    fun `a name that another camera has is found, without regard to case and spaces`() {
        val others = listOf("Kinderzimmer", "Bei Oma")
        assertTrue(CameraList.nameTaken("Kinderzimmer", others))
        assertTrue(CameraList.nameTaken("  kinderzimmer ", others))
        assertTrue(CameraList.nameTaken("BEI OMA", others))
        assertFalse(CameraList.nameTaken("Wohnzimmer", others))
        assertFalse(CameraList.nameTaken("", others))
        assertFalse(CameraList.nameTaken("   ", listOf("   ")))
        assertFalse(CameraList.nameTaken("Kinderzimmer", emptyList()))
    }

    @Test
    fun `below the name only the host stands, never the sign-in, the port or the path`() {
        assertEquals("192.0.2.10", CameraList.hostLine("rtsp://192.0.2.10:554/stream1"))
        assertEquals("192.0.2.10", CameraList.hostLine("rtsp://viewer:geheim@192.0.2.10:554/stream1"))
        assertEquals("kamera.example", CameraList.hostLine("rtsp://kamera.example/live"))
        assertEquals("", CameraList.hostLine("not an address"))
        assertFalse("geheim" in CameraList.hostLine("rtsp://viewer:geheim@192.0.2.10/stream1"))
    }

    @Test
    fun `every camera of a file is read, the known ones replaced and the others added`() {
        val nursery = file("a", "Kinderzimmer")
        val grandma = file("b", "Bei Oma", host = "192.0.2.20", selected = true)
        val plan = CameraList.planImport(listOf(known("a", "Altname"), known("c", "Flur", "192.0.2.30")), listOf(nursery, grandma))
        assertEquals(listOf(CameraList.ImportStep(nursery, "a"), CameraList.ImportStep(grandma, null)), plan.steps)
        assertTrue(plan.overLimit.isEmpty())
        assertSame(grandma, plan.inUse)
    }

    @Test
    fun `without a mark the first camera of the file is the one in use`() {
        val first = file("a", "Kinderzimmer")
        val second = file("b", "Bei Oma", host = "192.0.2.20")
        assertSame(first, CameraList.planImport(emptyList(), listOf(first, second)).inUse)
        assertNull(CameraList.planImport(emptyList(), emptyList()).inUse)
    }

    @Test
    fun `a file without ids replaces the camera with the same name and address`() {
        val byHand = file("", "Kinderzimmer")
        val plan = CameraList.planImport(listOf(known("a", "Kinderzimmer")), listOf(byHand))
        assertEquals(listOf(CameraList.ImportStep(byHand, "a")), plan.steps)
        // The same name at another address is another camera.
        val elsewhere = file("", "Kinderzimmer", host = "192.0.2.99")
        assertEquals(listOf(CameraList.ImportStep(elsewhere, null)), CameraList.planImport(listOf(known("a", "Kinderzimmer")), listOf(elsewhere)).steps)
    }

    @Test
    fun `the same camera written twice by hand is read once`() {
        val once = file("", "Kinderzimmer")
        val twice = file("", "Kinderzimmer")
        val plan = CameraList.planImport(emptyList(), listOf(once, twice))
        assertEquals(listOf(CameraList.ImportStep(once, null)), plan.steps)
        assertTrue(plan.overLimit.isEmpty())
    }

    @Test
    fun `beyond twenty cameras the rest is named and not read, the one in use first`() {
        val phone = (1..19).map { known("k$it", "Kamera $it", "192.0.2.$it") }
        val first = file("x1", "Neu 1", host = "198.51.100.1")
        val second = file("x2", "Neu 2", host = "198.51.100.2")
        val marked = file("x3", "Bei Oma", host = "198.51.100.3", selected = true)
        val replaced = file("k1", "Kamera 1", "192.0.2.1")
        val plan = CameraList.planImport(phone, listOf(first, second, marked, replaced))
        assertEquals(listOf(CameraList.ImportStep(marked, null), CameraList.ImportStep(replaced, "k1")), plan.steps)
        assertEquals(listOf(first, second), plan.overLimit)
        assertSame(marked, plan.inUse)
    }

    @Test
    fun `a full phone still takes the cameras it knows`() {
        val phone = (1..20).map { known("k$it", "Kamera $it", "192.0.2.$it") }
        val known = file("k5", "Kamera 5 neu", "192.0.2.5", selected = true)
        val stranger = file("x", "Bei Oma", "198.51.100.3")
        val plan = CameraList.planImport(phone, listOf(stranger, known))
        assertEquals(listOf(CameraList.ImportStep(known, "k5")), plan.steps)
        assertEquals(listOf(stranger), plan.overLimit)
        assertSame(known, plan.inUse)
    }

    @Test
    fun `the camera in use is not in use after the import when it did not fit`() {
        val phone = (1..20).map { known("k$it", "Kamera $it", "192.0.2.$it") }
        val marked = file("x", "Bei Oma", "198.51.100.3", selected = true)
        val plan = CameraList.planImport(phone, listOf(marked))
        assertTrue(plan.steps.isEmpty())
        assertNull(plan.inUse)
        assertEquals(listOf(marked), plan.overLimit)
    }

    @Test
    fun `a camera matched by name gives way to the one with its id and is added`() {
        val byName = file("other-phone", "Kinderzimmer")
        val byId = file("a", "Kinderzimmer neu", host = "192.0.2.11")
        val plan = CameraList.planImport(listOf(known("a", "Kinderzimmer")), listOf(byName, byId))
        assertEquals(listOf(CameraList.ImportStep(byName, null), CameraList.ImportStep(byId, "a")), plan.steps)
    }

    @Test
    fun `the name of a camera is not in its text for the log`() {
        val camera = Camera("a", CameraSettings(name = "Bei Oma", mainUrl = "rtsp://192.0.2.10:554/stream1"))
        assertFalse("Bei Oma" in camera.toString(), camera.toString())
        assertTrue("192.0.2.10" in camera.toString())
    }
}
