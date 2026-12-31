package io.github.sanieldous.napreceiver

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.camera.ConnectionFailure
import io.github.sanieldous.napreceiver.core.camera.ConnectionTestResult
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.start.DeviceState
import io.github.sanieldous.napreceiver.core.start.SetupSituation
import io.github.sanieldous.napreceiver.core.start.SetupStep
import io.github.sanieldous.napreceiver.ui.NapColors
import io.github.sanieldous.napreceiver.ui.SetupScreen
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Locale

/**
 * Throwaway, never merged (#403): measures the first page of the setup in every language on the
 * screen the phone has right now (its size, density, bars and font size are set from outside) and
 * takes a picture of it. Asserts only that every language was measured.
 */
@RunWith(AndroidJUnit4::class)
class SafetyNoteMeasure {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val args = InstrumentationRegistry.getArguments()

    @get:Rule
    val compose = createEmptyComposeRule()

    @Test
    fun measure() {
        val name = args.getString("case")!!
        // "360x800x1.15": drawn as SetupPagesUiTest draws it, at a density of its own.
        val sized = args.getString("sized")?.split("x")?.map { it.toFloat() }
        val out = File(context.filesDir, "measure").apply { mkdirs() }
        val rows = mutableListOf<String>()
        for (tag in LANGUAGES) {
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                var density = 0f
                var font = 0f
                var window = ""
                scenario.onActivity { activity ->
                    activity.enableEdgeToEdge()
                    activity.setContent {
                        Content(tag, sized) { d, f, w ->
                            density = d
                            font = f
                            window = w
                        }
                    }
                }
                compose.waitUntil(WAIT_MS) { compose.onAllNodesWithTag("safety_note").fetchSemanticsNodes().size == 1 }
                runCatching { compose.waitUntil(SETTLE_MS) { false } }
                compose.waitForIdle()
                val graphic = compose.onAllNodesWithTag("setup_graphic").fetchSemanticsNodes().firstOrNull()
                val page = bounds("setup_page")
                val button = bounds("setup_acknowledge")
                val note = bounds("safety_note")
                val first = if (graphic != null) bounds("setup_graphic") else bounds("setup_title")
                val scroll = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
                    .fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].maxValue()
                val layouts = mutableListOf<TextLayoutResult>()
                compose.onNodeWithTag("safety_note_network").fetchSemanticsNode()
                    .config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
                val text = layouts.firstOrNull()
                val size = graphic?.let { it.size.height / density } ?: 0f
                // What the statements leave: above (less the 16 dp of the page), below (less the 12 dp
                // of the buttons and the line of 1 dp), and the graphic with its gap of 12 dp.
                val free = (first.top - page.top) / density - 16 + (button.top - note.bottom) / density - 13 + if (graphic != null) size + 12 else 0f
                // The statement when there is no alarm, found by its words: the old order has no tag for it.
                val words = context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) })
                    .resources.getString(R.string.setup_safety_no_alarm)
                val alarm = compose.onNodeWithText(words).fetchSemanticsNode().let { it.positionInRoot.y + it.size.height }
                // How far its end stands above the end of what is in view (12 dp of the buttons and the line).
                val spare = (button.top - alarm) / density - 13
                rows += listOf(
                    name, tag, window, density, font, if (graphic != null) 1 else 0, "%.1f".format(Locale.ROOT, size), "%.1f".format(Locale.ROOT, scroll / density),
                    "%.1f".format(Locale.ROOT, free), text?.lineCount, text?.layoutInput?.style?.fontSize?.value,
                    if (note.bottom <= button.top + 1f) 1 else 0, "%.1f".format(Locale.ROOT, spare),
                ).joinToString(";")
                val image = instrumentation.uiAutomation.takeScreenshot()
                File(out, "$name-$tag.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
        File(out, "$name.csv").writeText(rows.joinToString("\n", postfix = "\n"))
        assertEquals(LANGUAGES.size, rows.size)
    }

    @Composable
    private fun Content(tag: String, sized: List<Float>?, seen: (Float, Float, String) -> Unit) {
        val base = LocalContext.current
        val configuration = LocalConfiguration.current
        val resources = remember(configuration) {
            context.createConfigurationContext(Configuration(configuration).apply { setLocale(Locale.forLanguageTag(tag)) }).resources
        }
        val localized = remember(base, resources) {
            object : ContextWrapper(base) {
                override fun getResources(): Resources = resources
            }
        }
        val metrics = context.resources.displayMetrics
        val density = if (sized != null) {
            Density(minOf(metrics.density, metrics.widthPixels / sized[0], metrics.heightPixels * 0.85f / sized[1]), sized[2])
        } else {
            LocalDensity.current
        }
        seen(density.density, density.fontScale, "${configuration.screenWidthDp}x${configuration.screenHeightDp}")
        CompositionLocalProvider(
            LocalDensity provides density,
            LocalContext provides localized,
            LocalConfiguration provides resources.configuration,
            LocalResources provides resources,
        ) {
            NapColors(dark = true) {
                Box(if (sized != null) Modifier.size(sized[0].dp, sized[1].dp) else Modifier.fillMaxSize()) {
                    SetupScreen(
                        step = SetupStep.SAFETY_NOTE,
                        situation = SetupSituation(localNetworkPermission = true),
                        camera = null,
                        settings = AppSettings(),
                        monitoring = false,
                        deviceState = { PHONE },
                        onTest = { ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER) },
                        onFixStartProblem = { },
                        onOpenCamera = { },
                        onNext = { },
                        onBack = null,
                        testAlarmSounding = false,
                        onTestAlarm = { },
                        onAcknowledgeTestAlarm = { },
                    )
                }
            }
        }
    }

    private fun bounds(tag: String): Rect {
        val node = compose.onNodeWithTag(tag).fetchSemanticsNode()
        return Rect(node.positionInRoot, node.size.toSize())
    }

    private companion object {
        const val WAIT_MS = 15_000L
        const val SETTLE_MS = 1_500L
        val LANGUAGES = listOf("de", "en", "es", "fr", "it", "nl", "pl", "pt-BR")
        val PHONE = DeviceState(
            mediaVolumePercent = 80,
            alarmVolumePercent = 70,
            bluetoothOutput = false,
            batteryOptimized = true,
            batteryPercent = 90,
            charging = true,
            localNetworkAllowed = false,
            notificationsAllowed = false,
        )
    }
}
