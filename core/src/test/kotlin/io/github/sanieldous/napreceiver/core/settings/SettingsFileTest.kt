package io.github.sanieldous.napreceiver.core.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SettingsFileTest {

    private val camera = FileCamera(
        id = "camera-1",
        settings = CameraSettings(
            name = "Nursery",
            mainUrl = "rtsp://192.0.2.10:554/stream1",
            backgroundUrl = "rtsp://192.0.2.10:554/stream2",
            noiseGateDbfs = -40,
            gainDb = 6,
            deviceId = "urn:uuid:test-device",
        ),
        user = "viewer",
        selected = true,
    )
    private val app = AppSettings(gracePeriodSeconds = 45, lowBatteryPercent = null, theme = Theme.FOLLOW_SYSTEM, alarmVibration = false)

    @Test
    fun `what is written comes back unchanged`() {
        val content = SettingsFileContent(app, listOf(camera, camera.copy(id = "camera-2", selected = false, settings = camera.settings.copy(name = "Hall", backgroundUrl = "", noiseGateDbfs = null, deviceId = null))))
        assertEquals(content, SettingsFile.read(SettingsFile.write(content)))
    }

    @Test
    fun `a password typed into an address never reaches the file`() {
        val typed = camera.copy(settings = camera.settings.copy(mainUrl = "rtsp://viewer:s3cret@192.0.2.10:554/stream1", backgroundUrl = "rtsp://viewer:s3cret@192.0.2.10:554/stream2"))
        val text = SettingsFile.write(SettingsFileContent(app, listOf(typed)))
        assertFalse("s3cret" in text, text)
        assertFalse("password" in text.lowercase())
    }

    @Test
    fun `a password in an address of the file is not taken over`() {
        val text = "napreceiver-settings 1\n[camera]\nname=A\nmainUrl=rtsp://u:pw@192.0.2.10/stream1\n"
        val read = assertNotNull(SettingsFile.read(text)).cameras.single()
        assertEquals("rtsp://192.0.2.10/stream1", read.settings.mainUrl)
    }

    @Test
    fun `what is no settings file is refused`() {
        assertNull(SettingsFile.read(""))
        assertNull(SettingsFile.read("{\"gracePeriodSeconds\": 45}"))
        assertNull(SettingsFile.read("napreceiver-settings 2\n[app]\n"))
        assertNull(SettingsFile.read(SettingsFile.HEADER + "\n" + "x".repeat(SettingsFile.MAX_CHARS)))
    }

    @Test
    fun `values out of range are forced into the limits and nonsense becomes the default`() {
        val text = "\uFEFFnapreceiver-settings 1\r\n[app]\r\ngracePeriodSeconds=1\r\ndetectionTimeSeconds=abc\r\nunknown=1\r\n" +
            "[camera]\r\nname=A\r\nmainUrl=rtsp://192.0.2.10/stream1\r\ngainDb=99\r\nnoiseGateDbfs=-5\r\ntransport=CARRIER_PIGEON\r\nid=../../x\r\n"
        val read = assertNotNull(SettingsFile.read(text))
        assertEquals(SettingsSpec.gracePeriodSeconds.min, read.app.gracePeriodSeconds)
        assertEquals(SettingsSpec.detectionTimeSeconds.default, read.app.detectionTimeSeconds)
        val camera = read.cameras.single()
        assertEquals(SettingsSpec.gainDb.max, camera.settings.gainDb)
        assertEquals(SettingsSpec.noiseGateDbfs.max, camera.settings.noiseGateDbfs)
        assertEquals("", camera.id)
        assertFalse(camera.selected)
    }

    @Test
    fun `a transport from a file of an older version is skipped and not written again`() {
        val entry = "[camera]\nid=camera-1\nname=Nursery\nmainUrl=rtsp://192.0.2.10:554/stream1\n"
        val withoutTransport = assertNotNull(SettingsFile.read("napreceiver-settings 1\n$entry")).cameras.single()
        for (value in listOf("UDP", "TCP", "CARRIER_PIGEON", "")) {
            val read = assertNotNull(SettingsFile.read("napreceiver-settings 1\n${entry}transport=$value\n"))
            assertEquals(listOf(withoutTransport), read.cameras, value)
        }
        assertFalse("transport" in SettingsFile.write(SettingsFileContent(app, listOf(camera))))
    }

    @Test
    fun `a camera without a usable name or address is left out`() {
        val text = "napreceiver-settings 1\n[camera]\nname=\nmainUrl=rtsp://192.0.2.10/a\n[camera]\nname=B\nmainUrl=http://192.0.2.10/a\n" +
            "[camera]\nname=C\nmainUrl=rtsp://192.0.2.10/a\nbackgroundUrl=nonsense\n[camera]\nname=D\nmainUrl=rtsp://192.0.2.11/a\n"
        assertEquals(listOf("D"), assertNotNull(SettingsFile.read(text)).cameras.map { it.settings.name })
    }

    @Test
    fun `a camera whose address has an at sign behind the host is left out, not cut into another address`() {
        val text = "napreceiver-settings 1\n[camera]\nname=A\nmainUrl=rtsp://192.0.2.10/a@b\n" +
            "[camera]\nname=B\nmainUrl=rtsp://192.0.2.10/s\nbackgroundUrl=rtsp://admin:pa/ss@192.0.2.10/s\n" +
            "[camera]\nname=C\nmainUrl=rtsp://192.0.2.10/a%40b\n"
        val read = assertNotNull(SettingsFile.read(text)).cameras
        assertEquals(listOf("C"), read.map { it.settings.name })
        assertEquals("rtsp://192.0.2.10/a%40b", read.single().settings.mainUrl)
    }

    @Test
    fun `audio only in the background is never read from a file`() {
        val text = "napreceiver-settings 1\n[camera]\nname=A\nmainUrl=rtsp://192.0.2.10/a\naudioOnlyInBackground=true\n"
        assertFalse(assertNotNull(SettingsFile.read(text)).cameras.single().settings.audioOnlyInBackground)
        assertFalse("audioOnly" in SettingsFile.write(SettingsFileContent(app, listOf(camera.copy(settings = camera.settings.copy(audioOnlyInBackground = true))))))
    }

    @Test
    fun `odd names cannot add entries and line breaks do not come back`() {
        val odd = camera.copy(settings = camera.settings.copy(name = "A\\n\nselected=false\r[app]"), user = "x\\y")
        val read = assertNotNull(SettingsFile.read(SettingsFile.write(SettingsFileContent(app, listOf(odd)))))
        assertEquals(listOf(odd.copy(settings = odd.settings.copy(name = "A\\n selected=false [app]"))), read.cameras)
        assertEquals(app, read.app)
        // An address or a user name with a line break is not read at all.
        assertEquals(0, assertNotNull(SettingsFile.read("napreceiver-settings 1\n[camera]\nname=A\nmainUrl=rtsp://192.0.2.10/a\\nb\n")).cameras.size)
        assertEquals(0, assertNotNull(SettingsFile.read("napreceiver-settings 1\n[camera]\nname=A\nmainUrl=rtsp://192.0.2.10/a\nuser=a\\rb\n")).cameras.size)
    }

    @Test
    fun `a camera whose address may hold a password elsewhere is not written`() {
        assertTrue(SettingsFile.holdsSecret("rtsp://192.0.2.10:554/user=admin&password=geheim&channel=1"))
        assertTrue(SettingsFile.holdsSecret("rtsp://192.0.2.10/live?pwd=x"))
        assertTrue(SettingsFile.holdsSecret("rtsp://u:p/ss@192.0.2.10/s"))
        assertFalse(SettingsFile.holdsSecret("rtsp://u:p@192.0.2.10/stream1"))
        assertFalse(SettingsFile.holdsSecret("rtsp://192.0.2.10/cam/realmonitor?channel=1&subtype=0"))
        assertFalse(SettingsFile.holdsSecret(""))
        val unsafe = camera.copy(id = "camera-9", settings = camera.settings.copy(name = "Cheap", mainUrl = "rtsp://192.0.2.10:554/user=admin&password=geheim"))
        val text = SettingsFile.write(SettingsFileContent(app, listOf(unsafe, camera)))
        assertFalse("geheim" in text, text)
        assertEquals(listOf(camera), assertNotNull(SettingsFile.read(text)).cameras)
    }

    @Test
    fun `the alarm sound of one phone is neither written nor read and an id counts once`() {
        val text = SettingsFile.write(SettingsFileContent(app.copy(alarmSoundUri = "content://media/internal/audio/media/7"), listOf(camera)))
        assertFalse("alarmSoundUri" in text)
        val read = assertNotNull(SettingsFile.read("$text\n[app]\nalarmSoundUri=http://example.org/a.mp3\n[camera]\nid=camera-1\nname=Twin\nmainUrl=rtsp://192.0.2.11/a\n"))
        assertNull(read.app.alarmSoundUri)
        assertEquals(listOf("Nursery"), read.cameras.map { it.settings.name })
    }

    @Test
    fun `picture-in-picture travels in the file both ways`() {
        // F8a, S7: the setting is a preference like the others; a file switches it on and off.
        val on = SettingsFile.write(SettingsFileContent(app, listOf(camera)))
        assertTrue("pictureInPicture=true" in on, on)
        assertTrue(assertNotNull(SettingsFile.read(on)).app.pictureInPicture)
        val off = SettingsFile.write(SettingsFileContent(app.copy(pictureInPicture = false), listOf(camera)))
        assertTrue("pictureInPicture=false" in off, off)
        assertFalse(assertNotNull(SettingsFile.read(off)).app.pictureInPicture)
        // Issue #267: a file from before the setting existed has no line for it and gets the
        // default, on; a file that says "false" was written so and stays off.
        val older = on.lines().filterNot { it.startsWith("pictureInPicture=") }.joinToString("\n")
        assertTrue(assertNotNull(SettingsFile.read(older)).app.pictureInPicture)
    }

    @Test
    fun `a settings file never switches on the way through a VPN over mobile data`() {
        val text = SettingsFile.write(SettingsFileContent(app.copy(vpnOverMobileData = true), listOf(camera)))
        assertFalse("vpnOverMobileData" in text, text)
        assertFalse(assertNotNull(SettingsFile.read(text)).app.vpnOverMobileData)
        // Written by hand or by another app: still off.
        val read = assertNotNull(SettingsFile.read("napreceiver-settings 1\n[app]\nvpnOverMobileData=true\n"))
        assertFalse(read.app.vpnOverMobileData)
    }

    @Test
    fun `no more cameras than the limit are read`() {
        val many = (1..SettingsFile.MAX_CAMERAS + 5).joinToString("") { "[camera]\nname=C$it\nmainUrl=rtsp://192.0.2.10/s$it\n" }
        val read = assertNotNull(SettingsFile.read("napreceiver-settings 1\n$many"))
        assertEquals(SettingsFile.MAX_CAMERAS, read.cameras.size)
        assertTrue(read.cameras.none { it.settings.name == "C${SettingsFile.MAX_CAMERAS + 1}" })
        // Issue #250, S7: those not read are named, so that the note can say so.
        assertEquals((SettingsFile.MAX_CAMERAS + 1..SettingsFile.MAX_CAMERAS + 5).map { "C$it" }, read.beyondLimit)
    }
}
