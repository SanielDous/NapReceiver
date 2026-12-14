package io.github.sanieldous.napreceiver

import android.Manifest
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.discovery.FoundCamera
import io.github.sanieldous.napreceiver.discovery.FoundStream
import io.github.sanieldous.napreceiver.discovery.SearchState
import io.github.sanieldous.napreceiver.discovery.StreamsResult
import io.github.sanieldous.napreceiver.playback.ConnectionTester
import io.github.sanieldous.napreceiver.playback.LivePreview
import io.github.sanieldous.napreceiver.ui.CameraScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #132, against the test camera: of the streams a camera names, the check takes what it
 * proved, not what was announced. The camera here names three streams, as one did that answered
 * ONVIF with three profiles: the main stream (`/cam`, picture and sound), a stream without sound
 * (`/silent`), and one at an address that does not answer. The last two are skipped and named;
 * the main stream is used in the background as well.
 */
@RunWith(AndroidJUnit4::class)
class StreamProofE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext

    @get:Rule
    val compose = createComposeRule()

    private val checked = mutableListOf<String>()
    private var saved: Camera? = null

    @Before
    fun allow() {
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        }
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
    }

    @Test
    fun streamsThatDoNotPlayAreSkippedAndNamed() {
        compose.setContent {
            val tester = remember { ConnectionTester(context) }
            CameraScreen(
                camera = null,
                newId = { "new" },
                credentialsLost = false,
                monitoring = false,
                busy = false,
                saveFailed = false,
                // On the real main thread: the test rule runs the composition on a dispatcher whose
                // time is virtual, and the waits of the check are real ones.
                onTest = { withContext(Dispatchers.Main) { tester.test(it) } },
                onTestAudioOnly = { withContext(Dispatchers.Main) { tester.testAudioOnly(it) } },
                onAllowLocalNetwork = { },
                onSearch = { flowOf(SearchState(cameras = listOf(TEST_CAMERA), finished = true)) },
                onFindStreams = { _, _, _, _, _ -> StreamsResult.Found(STREAMS) },
                onSave = { saved = it },
                onDelete = { },
                onBack = { },
                onCheck = { url ->
                    checked += url
                    withContext(Dispatchers.Main) { tester.checkLive(url) }
                },
            )
        }
        compose.waitUntil(CAMERA_WAIT_MS) { compose.hasCameraTag("camera_find_next") }
        compose.onNodeWithTag("camera_find_next").inReach().performClick()
        compose.waitUntil(CAMERA_WAIT_MS) { compose.hasCameraTag("camera_user") }
        compose.onNodeWithTag("camera_user").performScrollTo().performTextReplacement("tester")
        compose.onNodeWithTag("camera_password").performScrollTo().performTextReplacement("secret")
        val openBefore = LivePreview.open.get()
        val started = SystemClock.elapsedRealtime()
        compose.tapAfterTyping("camera_signin_next") { compose.hasCameraTag("camera_check") }

        // Which stream is played is shown while it is.
        compose.waitUntil(CHECK_WAIT_MS) { compose.hasCameraTag("camera_check_progress") || compose.hasCameraTag("camera_check_passed") }
        compose.waitUntil(CHECK_WAIT_MS * 2) { compose.hasCameraTag("camera_check_passed") }
        val took = SystemClock.elapsedRealtime() - started
        Log.i("StreamProofE2eTest", "the check of three streams took $took ms")

        // The smallest first for the background: it does not answer; then the one without sound;
        // then the main stream, which passes and is used for both.
        compose.runOnIdle {
            assertEquals(listOf(DEAD, SILENT, MAIN).map { it.withSignIn() }, checked)
        }
        val shown = texts()
        val main = context.getString(
            R.string.camera_check_stream_main,
            "mainStream " + context.getString(R.string.camera_streams_size, 1920, 1080),
            context.getString(R.string.camera_check_proof_picture_sound),
        )
        assertTrue("$main: $shown", main in shown)
        assertTrue(shown.toString(), context.getString(R.string.camera_check_stream_background_none) in shown)
        val dead = context.getString(
            R.string.camera_check_stream_skipped,
            "jpegStream " + context.getString(R.string.camera_streams_size, 640, 360),
            context.getString(R.string.camera_check_skip_no_answer),
        )
        val silent = context.getString(
            R.string.camera_check_stream_skipped,
            "minorStream " + context.getString(R.string.camera_streams_size, 1280, 720),
            context.getString(R.string.camera_check_skip_no_sound),
        )
        assertTrue("$dead: $shown", dead in shown)
        assertTrue("$silent: $shown", silent in shown)
        // Only the player of the main stream is still open, for the page.
        compose.waitUntil(10_000) { LivePreview.open.get() == openBefore + 1 }

        compose.onNodeWithTag("camera_save").inReach().performClick()
        compose.waitUntil(5_000) { saved != null }
        compose.runOnIdle {
            val camera = checkNotNull(saved)
            assertEquals(MAIN, camera.settings.mainUrl)
            assertEquals("", camera.settings.backgroundUrl)
        }
    }

    private fun texts(): List<String> =
        compose.onAllNodes(SemanticsMatcher("any") { true }, useUnmergedTree = true).fetchSemanticsNodes()
            .flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }

    private fun String.withSignIn(): String = replace("rtsp://", "rtsp://tester:secret@")

    private companion object {
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

        // The emulator reaches the test camera on the machine it runs on at 10.0.2.2.
        const val MAIN = "rtsp://10.0.2.2:8554/cam"
        const val SILENT = "rtsp://10.0.2.2:8554/silent"

        // Nothing listens on port 1: an address of the camera that does not answer.
        const val DEAD = "rtsp://10.0.2.2:1/stream8"

        val TEST_CAMERA = FoundCamera(host = "10.0.2.2", model = "Test camera", rtspPorts = listOf(8554), onvif = true)

        // Sizes as announced; the proof does not depend on them.
        val STREAMS = listOf(
            FoundStream("mainStream", 1920, 1080, MAIN),
            FoundStream("minorStream", 1280, 720, SILENT),
            FoundStream("jpegStream", 640, 360, DEAD),
        )
    }
}
