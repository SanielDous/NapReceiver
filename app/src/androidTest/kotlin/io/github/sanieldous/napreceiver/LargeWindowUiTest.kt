package io.github.sanieldous.napreceiver

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.util.Log
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.ConnectionFailure
import io.github.sanieldous.napreceiver.core.camera.ConnectionTestResult
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.discovery.FoundCamera
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.settings.CameraSettings
import io.github.sanieldous.napreceiver.core.settings.SettingsCategory
import io.github.sanieldous.napreceiver.core.settings.SettingsItem
import io.github.sanieldous.napreceiver.core.start.DeviceState
import io.github.sanieldous.napreceiver.core.start.SetupSituation
import io.github.sanieldous.napreceiver.core.start.SetupStep
import io.github.sanieldous.napreceiver.discovery.SearchState
import io.github.sanieldous.napreceiver.discovery.StreamsResult
import io.github.sanieldous.napreceiver.ui.CameraScreen
import io.github.sanieldous.napreceiver.ui.NapTheme
import io.github.sanieldous.napreceiver.ui.SettingsScreen
import io.github.sanieldous.napreceiver.ui.SetupScreen
import io.github.sanieldous.napreceiver.ui.tag
import java.io.File
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #161: on a tablet, upright and in landscape, the setup, the camera assistant and the
 * camera screen stand in a centred column of at most 600 dp, the settings in one of at most 840 dp.
 * A phone in landscape, as wide as a tablet upright, keeps the whole width. The tests save what they
 * see as pictures with the results.
 */
@RunWith(AndroidJUnit4::class)
class LargeWindowUiTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    @get:Rule
    val compose = createComposeRule()

    /** The window under test; its smallest width says whether it is large. */
    private var window by mutableStateOf(TABLET_LANDSCAPE)

    /** Pixels per dp of the window under test, as the forced size shrinks it to fit the emulator. */
    private var density = 1f

    @Test
    fun theCameraAssistantStandsInAColumnOf600OnATablet() {
        show { CameraScreenUnderTest(camera = null) }
        for (size in listOf(TABLET_LANDSCAPE, TABLET_UPRIGHT)) {
            use(size)
            compose.onNodeWithTag("camera_search_result_${FOUND.host}").performClick()
            val column = listOf("camera_sections", "camera_search_result_${FOUND.host}", "camera_find_next", "camera_by_hand").map { tag ->
                bounds(tag).also { assertInColumn("${size.name}: $tag", it, FORM_COLUMN_DP) }
            }
            // The buttons and the list share the edges of one column.
            assertEquals("${size.name}: next and by hand start alike", column[2].left, column[3].left, 2f)
            assertEquals("${size.name}: next and by hand end alike", column[2].right, column[3].right, 2f)
            // The line above the pinned buttons spans the same column, not the whole window.
            assertInColumn("${size.name}: the line above the buttons", bounds("camera_pinned_divider"), FORM_COLUMN_DP)
            save("camera-find-${size.name}")
        }
        use(PHONE_LANDSCAPE)
        assertAcross("phone landscape: by hand", bounds("camera_by_hand"))
        save("camera-find-${PHONE_LANDSCAPE.name}")
    }

    @Test
    fun theCameraScreenStandsInAColumnOf600OnATablet() {
        show { CameraScreenUnderTest(camera = STORED) }
        for (size in listOf(TABLET_LANDSCAPE, TABLET_UPRIGHT)) {
            use(size)
            assertInColumn("${size.name}: the name", bounds("camera_name"), FORM_COLUMN_DP)
            compose.onNodeWithTag("camera_delete").performScrollTo()
            assertInColumn("${size.name}: delete", bounds("camera_delete"), FORM_COLUMN_DP)
            save("camera-edit-${size.name}")
        }
        use(PHONE_LANDSCAPE)
        assertAcross("phone landscape: the name", bounds("camera_name"))
    }

    @Test
    fun theSetupStandsInAColumnOf600WithItsButtonsBelowTheText() {
        show {
            SetupScreen(
                step = SetupStep.CAMERA,
                situation = SetupSituation(localNetworkPermission = false),
                camera = null,
                settings = AppSettings(),
                monitoring = false,
                deviceState = { READY },
                onTest = { ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER) },
                onFixStartProblem = { },
                onOpenCamera = { },
                onNext = { },
                onBack = { },
            )
        }
        // A small tablet in landscape as well: wide enough for buttons beside the text on a phone.
        for (size in listOf(TABLET_LANDSCAPE, TABLET_UPRIGHT, SMALL_TABLET_LANDSCAPE)) {
            use(size)
            val title = bounds("setup_title")
            for (tag in listOf("setup_step_count", "setup_title", "setup_open_camera", "setup_skip")) {
                assertInColumn("${size.name}: $tag", bounds(tag), FORM_COLUMN_DP)
            }
            // Below the text, not beside it in a column that narrow.
            assertTrue("${size.name}: the button below the title $title", bounds("setup_open_camera").top >= title.bottom)
            save("setup-camera-${size.name}")
        }
        use(PHONE_LANDSCAPE)
        assertAcross("phone landscape: the step indicator", bounds("setup_step_count"))
    }

    @Test
    fun theSettingsStandInAColumnOf840OnATablet() {
        show {
            SettingsScreen(
                settings = AppSettings(),
                monitoring = false,
                onChange = { },
                fileNote = null,
                fileNoteNames = "",
                onExport = { },
                onImport = { },
                onShowSetup = { },
                onBack = { },
            )
        }
        val row = SettingsCategory.ALARM.tag
        val privacy = SettingsItem.entries.last { it.category == null }.tag
        // A tablet upright of 720 dp is narrower than the column: there nothing changes.
        for (size in listOf(TABLET_LANDSCAPE, LARGE_UPRIGHT)) {
            use(size)
            val category = bounds(row)
            assertInColumn("${size.name}: the category", category, READING_COLUMN_DP)
            assertEquals("${size.name}: the category $category as wide as the column", READING_COLUMN_DP * density, category.width, 2f)
            compose.onNodeWithTag(privacy).performScrollTo()
            assertInColumn("${size.name}: $privacy", bounds(privacy), READING_COLUMN_DP)
            save("settings-list-${size.name}")
        }
        use(PHONE_LANDSCAPE)
        assertAcross("phone landscape: the category", bounds(row), margin = 0)
        // A page of the settings as well.
        use(TABLET_LANDSCAPE)
        compose.onNodeWithTag(row).performScrollTo().performClick()
        compose.waitForIdle()
        val first = SettingsItem.of(SettingsCategory.ALARM).first { !it.advanced }.tag
        assertInColumn("the first row of the page", bounds(first), READING_COLUMN_DP)
        save("settings-alarm-${TABLET_LANDSCAPE.name}")
    }

    /** [part] lies in a column at most [columnDp] wide in the middle of the window. */
    private fun assertInColumn(what: String, part: Rect, columnDp: Int) {
        val screen = bounds(SCREEN_TAG)
        val column = columnDp * density
        val left = screen.center.x - column / 2
        assertTrue("$what: the window $screen is wider than the column of $columnDp dp", screen.width > column + 2f)
        assertTrue("$what $part within the column of $columnDp dp in the middle of $screen", part.left >= left - 1f && part.right <= left + column + 1f)
    }

    /** [part] takes the whole width of the window, less a margin at each side: no column. */
    private fun assertAcross(what: String, part: Rect, margin: Int = MARGIN_DP) {
        val screen = bounds(SCREEN_TAG)
        assertEquals("$what $part across $screen", screen.width - 2 * margin * density, part.width, 2f)
    }

    /** Where [tag] is, also where it is scrolled out of view. */
    private fun bounds(tag: String): Rect {
        val node = compose.onNodeWithTag(tag).fetchSemanticsNode()
        return Rect(node.positionInRoot, node.size.toSize())
    }

    /** Shows [content] in the window under test, which [use] changes. */
    private fun show(content: @Composable () -> Unit) {
        compose.setContent {
            val now = window
            DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(now.widthDp.dp, now.heightDp.dp))) {
                val base = LocalConfiguration.current
                val configuration = remember(base, now) { Configuration(base).apply { smallestScreenWidthDp = minOf(now.widthDp, now.heightDp) } }
                density = LocalDensity.current.density
                CompositionLocalProvider(LocalConfiguration provides configuration) {
                    NapTheme {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .testTag(SCREEN_TAG),
                        ) { content() }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun use(size: Window) {
        compose.runOnIdle { window = size }
        compose.waitForIdle()
    }

    @Composable
    private fun CameraScreenUnderTest(camera: Camera?) {
        CameraScreen(
            camera = camera,
            newId = { "test" },
            credentialsLost = false,
            monitoring = false,
            busy = false,
            saveFailed = false,
            onTest = { ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER) },
            onTestAudioOnly = { ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER) },
            onAllowLocalNetwork = { },
            onSearch = { flowOf(SearchState(cameras = listOf(FOUND), finished = true)) },
            onFindStreams = { _, _, _, _, _ -> StreamsResult.NoAnswer },
            onSave = { },
            onDelete = { },
            onBack = { },
        )
    }

    /** Saves the window as a PNG with the other output of the run; nothing fails if that is not possible. */
    private fun save(name: String) {
        val dir = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return
        runCatching {
            val image = compose.onNodeWithTag(SCREEN_TAG).captureToImage().asAndroidBitmap()
            val file = File(dir, "large-window/$name.png")
            file.parentFile?.mkdirs()
            file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }
        }.onFailure { Log.w("LargeWindowUiTest", "picture $name not saved: ${it.javaClass.simpleName}") }
    }

    private data class Window(val name: String, val widthDp: Int, val heightDp: Int)

    private companion object {
        const val SCREEN_TAG = "test_window"

        /** The tablet of the store pictures (2560 x 1440 px at 320 dpi), and a phone in landscape. */
        val TABLET_LANDSCAPE = Window("tablet-landscape", 1280, 720)
        val TABLET_UPRIGHT = Window("tablet-upright", 720, 1280)
        val PHONE_LANDSCAPE = Window("phone-landscape", 915, 412)
        val SMALL_TABLET_LANDSCAPE = Window("small-tablet-landscape", 960, 600)
        val LARGE_UPRIGHT = Window("large-upright", 1000, 1500)

        const val FORM_COLUMN_DP = 600
        const val READING_COLUMN_DP = 840

        /** The margin of the pages at each side. */
        const val MARGIN_DP = 16
        const val PNG_QUALITY = 100

        /** A device with nothing to warn about before a start. */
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

        val FOUND = FoundCamera(host = "192.0.2.10", model = "Test model", rtspPorts = listOf(554))

        val STORED = Camera(
            id = "large-window-test",
            settings = CameraSettings(name = "Nursery", mainUrl = "rtsp://192.0.2.10:554/stream1"),
            credentials = Credentials("tester", "secret"),
        )
    }
}
