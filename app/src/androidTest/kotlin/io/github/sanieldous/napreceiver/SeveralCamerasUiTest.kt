package io.github.sanieldous.napreceiver

import android.Manifest
import android.content.Context
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.CameraList
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.settings.CameraSettings
import io.github.sanieldous.napreceiver.core.start.DeviceState
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.core.view.SavedZoom
import io.github.sanieldous.napreceiver.core.view.ZoomSection
import io.github.sanieldous.napreceiver.data.CameraStore
import io.github.sanieldous.napreceiver.data.PictureZoomStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.device.DeviceChecks
import io.github.sanieldous.napreceiver.playback.MonitorMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #250, F1a: several cameras. The name on the state card chooses the camera with two or
 * more, the choice is kept, the symbol opens the one camera's page or the list, monitoring locks
 * the choice and the list, and a name another camera has is hinted but never blocks.
 */
@RunWith(AndroidJUnit4::class)
class SeveralCamerasUiTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private var scenario: ActivityScenario<MainActivity>? = null

    /** The v2 rule, like the other UI tests: the old rules crash (see `CameraSetupUiTest`). */
    @get:Rule
    val compose = createEmptyComposeRule()

    private val nursery = camera("cam-nursery", "Kinderzimmer", "192.0.2.10")
    private val grandma = camera("cam-grandma", "Bei Oma", "192.0.2.20")

    @Before
    fun setUp() {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        clear()
        SetupMarker(context).finished = true
        DeviceChecks.fixedForTests = READY
    }

    @After
    fun tearDown() {
        try {
            instrumentation.runOnMainSync {
                MonitorMode.alarmSounding = false
                MonitorMode.runCameraId = ""
                MonitorMode.state = WatchdogState.OFF
            }
            PictureZoomStore(context).clear()
            scenario?.close()
        } finally {
            clear()
            DeviceChecks.fixedForTests = null
        }
    }

    /** Decisions 1 and 2: the name opens the choice; the camera chosen stays, also after a restart. */
    @Test
    fun theNameOnTheStateCardChoosesTheCameraAndTheChoiceStays() {
        store(nursery, grandma, selected = nursery)
        open()
        waitForTag("home_choose_camera")
        compose.onNodeWithTag("home_title", useUnmergedTree = true).assertTextEquals("Kinderzimmer")
        compose.onNodeWithTag("home_choose_camera")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
            .performClick()

        waitForTag("home_camera_chooser")
        // Name and host, never the sign-in.
        compose.onNodeWithTag("home_choose_${grandma.id}")
            .assertIsDisplayed()
            .assert(hasText("Bei Oma", substring = true))
            .assert(hasText("192.0.2.20", substring = true))
        assertEquals(0, compose.onAllNodes(hasText("tester", substring = true), useUnmergedTree = true).fetchSemanticsNodes().size)
        compose.onNodeWithTag("home_choose_${grandma.id}").performClick()
        waitUntilGone("home_camera_chooser")
        compose.waitUntil(UI_WAIT_MS) { titleIs("Bei Oma") }
        assertEquals(grandma.id, CameraStore(context).selectedId)

        scenario?.close()
        open()
        waitForTag("home_choose_camera")
        compose.waitUntil(UI_WAIT_MS) { titleIs("Bei Oma") }
    }

    /** With one camera there is nothing to choose; the symbol opens its page, which adds another. */
    @Test
    fun oneCameraHasNoChoiceAndTheSymbolOpensItsPage() {
        store(nursery, selected = nursery)
        open()
        waitForTag("home_state")
        compose.waitUntil(UI_WAIT_MS) { titleIs("Kinderzimmer") }
        assertEquals(0, count("home_choose_camera"))
        compose.onNodeWithTag("home_camera")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(context.getString(R.string.action_camera))))
            .performClick()

        waitForTag("camera_name")
        assertEquals("Kinderzimmer", fieldText("camera_name"))
        compose.onNodeWithTag("camera_add_another").performScrollTo().assertIsEnabled().performClick()
        waitUntilGone("camera_add_another")
        // Back from the new camera leads to the page of the one camera, not home.
        systemBack()
        waitForTag("camera_add_another")
        assertEquals("Kinderzimmer", fieldText("camera_name"))
    }

    /** With two or more the symbol is named "Cameras" and opens the list, name and host on each row. */
    @Test
    fun twoCamerasTheSymbolOpensTheList() {
        store(nursery, grandma, selected = grandma)
        open()
        waitForTag("home_choose_camera")
        compose.onNodeWithTag("home_camera")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(context.getString(R.string.action_cameras))))
            .performClick()

        waitForTag("cameras_screen")
        compose.onNodeWithTag("cameras_row_${nursery.id}").assertIsDisplayed()
        compose.onNodeWithTag("cameras_row_${grandma.id}").assertIsDisplayed()
        assertEquals(2, count("cameras_host"))
        assertEquals("only the camera in use is marked", 1, count("cameras_in_use"))
        compose.onNodeWithTag("cameras_add").assertIsEnabled()

        compose.onNodeWithTag("cameras_row_${nursery.id}").performClick()
        waitForTag("camera_name")
        assertEquals("Kinderzimmer", fieldText("camera_name"))
        assertEquals("the list adds cameras, not the page", 0, count("camera_add_another"))
        systemBack()
        waitForTag("cameras_screen")
        assertEquals("opening a camera does not choose it", grandma.id, CameraStore(context).selectedId)
        compose.onNodeWithTag("cameras_back").performClick()
        waitForTag("home_state")
    }

    /** Decision 1: while monitoring runs nothing is chosen or added, and an open choice closes. */
    @Test
    fun monitoringLocksTheChoiceAndTheList() {
        store(nursery, grandma, selected = nursery)
        open()
        waitForTag("home_choose_camera")
        compose.onNodeWithTag("home_choose_camera").performClick()
        waitForTag("home_camera_chooser")

        instrumentation.runOnMainSync { MonitorMode.state = WatchdogState.CONNECTED }
        waitUntilGone("home_camera_chooser")
        waitUntilGone("home_choose_camera")
        compose.onNodeWithTag("home_title", useUnmergedTree = true).assertTextEquals("Kinderzimmer")

        compose.onNodeWithTag("home_camera").performClick()
        waitForTag("cameras_screen")
        compose.onNodeWithTag("cameras_add").assertIsNotEnabled()
        compose.onNodeWithTag("cameras_locked").assertIsDisplayed()
        assertEquals(context.getString(R.string.cameras_monitored), inUseText())
    }

    /** Decision 4: the same name twice is allowed; a small hint says so, saving stays possible. */
    @Test
    fun aNameAnotherCameraHasIsHintedButDoesNotBlock() {
        store(nursery, grandma, selected = nursery)
        open()
        // Read and with two or more cameras: before, the symbol opens the camera in use.
        waitForTag("home_choose_camera")
        compose.onNodeWithTag("home_camera").performClick()
        waitForTag("cameras_screen")
        compose.onNodeWithTag("cameras_row_${grandma.id}").performClick()
        waitForTag("camera_name")
        assertEquals(0, count("camera_name_taken"))

        compose.onNodeWithTag("camera_name").performScrollTo().performTextReplacement(" kinderzimmer ")
        waitForTag("camera_name_taken")
        compose.onNodeWithTag("camera_save").performScrollTo().assertIsEnabled()

        compose.onNodeWithTag("camera_name").performScrollTo().performTextReplacement("Bei Opa")
        waitUntilGone("camera_name_taken")
    }

    /** M1 of the review of #251: while a run goes on, the screens show its camera, not the chosen one. */
    @Test
    fun whileMonitoringRunsTheScreensShowTheCameraOfTheRun() {
        store(nursery, grandma, selected = grandma)
        open()
        waitForTag("home_choose_camera")
        compose.waitUntil(UI_WAIT_MS) { titleIs("Bei Oma") }
        instrumentation.runOnMainSync {
            MonitorMode.runCameraId = nursery.id
            MonitorMode.state = WatchdogState.CONNECTED
        }
        compose.waitUntil(UI_WAIT_MS) { titleIs("Kinderzimmer") }
        compose.onNodeWithTag("home_camera").performClick()
        waitForTag("cameras_screen")
        compose.onNodeWithTag("cameras_row_${nursery.id}").assert(hasText(context.getString(R.string.cameras_monitored), substring = true))
        compose.onNodeWithTag("cameras_row_${grandma.id}").assert(hasText(context.getString(R.string.cameras_monitored), substring = true).not())
    }

    /**
     * Deleting with several cameras: back to the list while two or more are left, else home; the
     * camera, its secrets and its section are gone; the first of the rest is in use after the one
     * in use is deleted.
     */
    @Test
    fun deletingACameraLeadsBackAndTakesItsSectionAlong() {
        val hall = camera("cam-hall", "Flur", "192.0.2.30")
        store(nursery, grandma, hall, selected = hall)
        PictureZoomStore(context).save(SavedZoom(grandma.id, ZoomSection(2f, 0.4f, 0.6f), 1920, 1080))
        open()
        // Read and with two or more cameras: before, the symbol opens the camera in use.
        waitForTag("home_choose_camera")
        compose.onNodeWithTag("home_camera").performClick()
        waitForTag("cameras_screen")

        deleteFromList(grandma)
        waitForTag("cameras_screen")
        compose.waitUntil(UI_WAIT_MS) { count("cameras_row_${grandma.id}") == 0 }
        assertEquals(null, CameraStore(context).get(grandma.id))
        assertEquals(null, PictureZoomStore(context).load(grandma.id))
        assertEquals("another camera's delete leaves the choice", hall.id, CameraStore(context).selectedId)

        deleteFromList(hall)
        // One camera left: home, and the first of the rest is in use.
        waitForTag("home_state")
        waitUntilGone("cameras_screen")
        assertEquals(nursery.id, CameraStore(context).selected()?.id)
        compose.waitUntil(UI_WAIT_MS) { titleIs("Kinderzimmer") }
    }

    /** Saving a camera that is not in use leaves the choice as it is. */
    @Test
    fun savingAnotherCameraLeavesTheChoice() {
        store(nursery, grandma, selected = nursery)
        open()
        // Read and with two or more cameras: before, the symbol opens the camera in use.
        waitForTag("home_choose_camera")
        compose.onNodeWithTag("home_camera").performClick()
        waitForTag("cameras_screen")
        compose.onNodeWithTag("cameras_row_${grandma.id}").performClick()
        waitForTag("camera_name")
        compose.onNodeWithTag("camera_name").performScrollTo().performTextReplacement("Bei Opa")
        // Typing brings up the keyboard, and the page makes room for it while it slides in: a tap
        // aimed at "Save" a moment before can then hit nothing, and the list never comes back (CI
        // run 51582524031, API 36). So the tap waits until keyboard and page are at rest.
        compose.tapWhenAtRest("camera_save")
        waitForTag("cameras_screen")
        compose.waitUntil(UI_WAIT_MS) { CameraStore(context).name(grandma.id) == "Bei Opa" }
        assertEquals(nursery.id, CameraStore(context).selectedId)
    }

    /** Decision 1: while monitoring runs, also the page of a camera not monitored saves and deletes nothing. */
    @Test
    fun whileMonitoringRunsNoCameraIsSavedOrDeleted() {
        store(nursery, grandma, selected = nursery)
        open()
        waitForTag("home_choose_camera")
        instrumentation.runOnMainSync {
            MonitorMode.runCameraId = nursery.id
            MonitorMode.state = WatchdogState.CONNECTED
        }
        waitUntilGone("home_choose_camera")
        compose.onNodeWithTag("home_camera").performClick()
        waitForTag("cameras_screen")
        compose.onNodeWithTag("cameras_row_${grandma.id}").performClick()
        waitForTag("camera_name")
        compose.onNodeWithTag("camera_name").performScrollTo().performTextReplacement("Bei Opa")
        compose.onNodeWithTag("camera_save").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("camera_delete").performScrollTo().assertIsNotEnabled()
        assertEquals("Bei Oma", CameraStore(context).name(grandma.id))
    }

    /**
     * Review of PR #251: an open delete question closes when monitoring starts, and the camera
     * stays stored, so a tap that was meant before the start cannot delete it.
     */
    @Test
    fun anOpenDeleteQuestionClosesWhenMonitoringStarts() {
        store(nursery, grandma, selected = nursery)
        open()
        waitForTag("home_choose_camera")
        compose.onNodeWithTag("home_camera").performClick()
        waitForTag("cameras_screen")
        compose.onNodeWithTag("cameras_row_${grandma.id}").performScrollTo().performClick()
        waitForTag("camera_delete")
        compose.onNodeWithTag("camera_delete").performScrollTo().performClick()
        waitForTag("camera_delete_confirm")

        instrumentation.runOnMainSync {
            MonitorMode.runCameraId = nursery.id
            MonitorMode.state = WatchdogState.CONNECTED
        }
        waitUntilGone("camera_delete_confirm")
        compose.onNodeWithTag("camera_delete").performScrollTo().assertIsNotEnabled()
        compose.waitForIdle()
        assertEquals("Bei Oma", CameraStore(context).name(grandma.id))
        assertEquals(2, CameraStore(context).all().size)
    }

    /**
     * Decision 6 (issue #250): the stored section of a camera is on screen when the app opens with
     * it, another camera has its own (here none), and the first one keeps its section.
     */
    @Test
    fun theStoredSectionOfTheCameraIsOnScreen() {
        store(nursery, grandma, selected = nursery)
        PictureZoomStore(context).save(SavedZoom(nursery.id, ZoomSection(2f, 0.4f, 0.6f), 1920, 1080))
        open()
        waitForTag("home_choose_camera")
        waitForTag("video_zoom_reset")

        compose.onNodeWithTag("home_choose_camera").performClick()
        waitForTag("home_camera_chooser")
        compose.onNodeWithTag("home_choose_${grandma.id}").performClick()
        compose.waitUntil(UI_WAIT_MS) { titleIs("Bei Oma") }
        waitUntilGone("video_zoom_reset")

        compose.onNodeWithTag("home_choose_camera").performClick()
        waitForTag("home_camera_chooser")
        compose.onNodeWithTag("home_choose_${nursery.id}").performClick()
        compose.waitUntil(UI_WAIT_MS) { titleIs("Kinderzimmer") }
        waitForTag("video_zoom_reset")
        assertEquals(2f, checkNotNull(PictureZoomStore(context).load(nursery.id)).section.scale, 0.01f)
    }

    /** Decision 5: with 20 cameras "Add camera" is locked, and the list says why. */
    @Test
    fun twentyCamerasLockAdding() {
        val many = (0 until CameraList.MAX).map { camera("cam-$it", "Kamera $it", "192.0.2.${it + 100}") }
        store(*many.toTypedArray(), selected = many.first())
        open()
        // Twenty cameras take a while to read.
        compose.waitUntil(LONG_WAIT_MS) { count("home_choose_camera") > 0 }
        // Read and with two or more cameras: before, the symbol opens the camera in use.
        waitForTag("home_choose_camera")
        compose.onNodeWithTag("home_camera").performClick()
        waitForTag("cameras_screen")
        compose.onNodeWithTag("cameras_add").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("cameras_limit").performScrollTo().assertIsDisplayed()
    }

    /** The list keeps its own button during an alarm, and Android's back leads home. */
    @Test
    fun theListHasTheAcknowledgeButtonInAnAlarmAndBackLeadsHome() {
        store(nursery, grandma, selected = nursery)
        open()
        // Read and with two or more cameras: before, the symbol opens the camera in use.
        waitForTag("home_choose_camera")
        compose.onNodeWithTag("home_camera").performClick()
        waitForTag("cameras_screen")
        instrumentation.runOnMainSync { MonitorMode.alarmSounding = true }
        waitForTag("cameras_acknowledge")
        compose.onNodeWithTag("cameras_acknowledge").assertIsDisplayed()
        instrumentation.runOnMainSync { MonitorMode.alarmSounding = false }
        waitUntilGone("cameras_acknowledge")
        systemBack()
        waitForTag("home_state")
        waitUntilGone("cameras_screen")
    }

    private fun deleteFromList(camera: Camera) {
        compose.onNodeWithTag("cameras_row_${camera.id}").performScrollTo().performClick()
        waitForTag("camera_delete")
        compose.onNodeWithTag("camera_delete").performScrollTo().performClick()
        waitForTag("camera_delete_confirm")
        compose.onNodeWithTag("camera_delete_confirm").performClick()
    }

    private fun titleIs(name: String): Boolean = runCatching {
        compose.onNodeWithTag("home_title", useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsProperties.Text].joinToString("") { it.text } == name
    }.getOrDefault(false)

    private fun inUseText(): String =
        compose.onNodeWithTag("cameras_in_use", useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsProperties.Text].joinToString("") { it.text }

    private fun fieldText(tag: String): String =
        compose.onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    private fun camera(id: String, name: String, host: String) = Camera(
        id = id,
        settings = CameraSettings(name = name, mainUrl = "rtsp://$host:554/stream1"),
        credentials = Credentials("tester", "secret"),
    )

    private fun store(vararg cameras: Camera, selected: Camera) {
        val store = CameraStore(context)
        cameras.forEach { store.save(it) }
        store.selectedId = selected.id
    }

    private fun systemBack() {
        checkNotNull(scenario).onActivity { it.onBackPressedDispatcher.onBackPressed() }
    }

    private fun open() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    private fun count(tag: String): Int =
        runCatching { compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().size }.getOrDefault(0)

    private fun waitForTag(tag: String) {
        compose.waitUntil(UI_WAIT_MS) { count(tag) > 0 }
    }

    private fun waitUntilGone(tag: String) {
        compose.waitUntil(UI_WAIT_MS) { count(tag) == 0 }
    }

    private fun clear() {
        context.getSharedPreferences("cameras", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private companion object {
        const val UI_WAIT_MS = 10_000L
        const val LONG_WAIT_MS = 30_000L
        val READY = DeviceState(
            mediaVolumePercent = 80,
            alarmVolumePercent = 70,
            bluetoothOutput = false,
            batteryOptimized = false,
            batteryPercent = 90,
            charging = true,
            localNetworkAllowed = true,
            notificationsAllowed = true,
        )
    }
}
