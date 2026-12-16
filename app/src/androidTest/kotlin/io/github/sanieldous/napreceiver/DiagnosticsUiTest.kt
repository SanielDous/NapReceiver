package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.stream.LogFile
import io.github.sanieldous.napreceiver.core.stream.RtspUrl
import io.github.sanieldous.napreceiver.data.LogExport
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

/**
 * N4, F4, issue #142: the page "Diagnostics" of the settings shows the log, clears it after asking,
 * and hands the whole log over as a file, without the credentials of the camera.
 */
@RunWith(AndroidJUnit4::class)
class DiagnosticsUiTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private val credentials = checkNotNull(RtspUrl.credentialsIn(cameraUrl))

    @get:Rule(order = 0)
    val prepared = object : ExternalResource() {
        override fun before() {
            val automation = instrumentation.uiAutomation
            automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
            if (Build.VERSION.SDK_INT >= ANDROID_17) {
                automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
            }
            SetupMarker(context).finished = true
            DiagnosticLog.clear()
        }
    }

    /** The v2 rule, like the other UI tests: the old rules crash (see `CameraSetupUiTest`). */
    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    @After
    fun tearDown() {
        DiagnosticLog.clear()
        File(context.cacheDir, "logs").deleteRecursively()
    }

    @Test
    fun theLogShowsItsNewestLinesAndClearingEmptiesItAndSaysSo() {
        repeat(LINES) { DiagnosticLog.add("Test", "log view check $it") }
        compose.openSetting("settings_log_view").performClick()
        waitForTag("log_screen")
        // The newest line is in view when the screen opens; only lines in view are laid out.
        compose.waitUntil(UI_WAIT_MS) { has(hasText("log view check ${LINES - 1}", substring = true)) }
        assertFalse("an old line is not laid out", has(hasText("log view check 0", substring = true)))
        assertTrue("fewer lines laid out than there are", count("log_line") < LINES)

        // New lines show while the end is in view, also a burst of them between two looks at the log.
        for (burst in 1..2) {
            repeat(BURST) { DiagnosticLog.add("Test", "burst $burst line $it") }
            compose.waitUntil(UI_WAIT_MS) { has(hasText("burst $burst line ${BURST - 1}", substring = true)) }
        }

        compose.onNodeWithTag("log_back").performClick()
        compose.openSetting("settings_log_clear").performClick()
        waitForTag("settings_log_clear_dialog")
        // Cancelled, nothing is lost.
        compose.onNodeWithTag("settings_log_clear_cancel").performClick()
        assertTrue("log view check 1" in DiagnosticLog.text())

        compose.onNodeWithTag("settings_log_clear").performClick()
        waitForTag("settings_log_clear_confirm")
        compose.onNodeWithTag("settings_log_clear_confirm").performClick()
        waitForTag("settings_log_clear_note")
        val log = DiagnosticLog.text()
        assertFalse(log, "log view check" in log)
        assertTrue(log, log.lines().first().endsWith("Log: ${DiagnosticLog.CLEARED_LINE}"))

        compose.openSetting("settings_log_view").performClick()
        waitForTag("log_screen")
        compose.waitUntil(UI_WAIT_MS) { has(hasText(DiagnosticLog.CLEARED_LINE, substring = true)) }
        assertFalse(has(hasText("log view check", substring = true)))
    }

    /**
     * "Share log as file": the share sheet gets a content address of the app's own provider with a
     * grant to read it, and behind it the whole log, more than the shortened text holds, without
     * the user name and password of the test camera.
     */
    @Test
    fun sharingTheLogAsAFileHandsOverTheWholeLogWithoutCredentials() {
        val (user, password) = credentials
        DiagnosticLog.protectCredentialsIn(cameraUrl)
        DiagnosticLog.add("Test", "file check: connecting to $cameraUrl")
        DiagnosticLog.add("Test", "file check: the camera repeats $password as $user")
        // Far more than the text to share may hold.
        repeat(LINES) { DiagnosticLog.add("Test", "file check line $it " + "x".repeat(LONG)) }
        val shared = DiagnosticLog.sharedText()

        val started = catchStart(Intent.ACTION_CHOOSER) { compose.openSetting("settings_log_share").performClick() }

        val send = checkNotNull(IntentCompat.getParcelableExtra(started, Intent.EXTRA_INTENT, Intent::class.java))
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("text/plain", send.type)
        val uri = checkNotNull(IntentCompat.getParcelableExtra(send, Intent.EXTRA_STREAM, Uri::class.java))
        assertEquals(LogExport.authority(context), uri.authority)
        // The grant travels with the intent and its clip, so that the chosen app may read it.
        assertTrue("send grants reading", send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertTrue("the chooser grants reading", started.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals(0, send.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        assertEquals(uri, checkNotNull(send.clipData).getItemAt(0).uri)

        val name = displayName(uri)
        assertTrue(name, Regex("""napreceiver-log-\d{4}-\d{2}-\d{2}-\d{6}-[A-Za-z0-9.-]+\.txt""").matches(name))
        val text = read(uri)
        checkFile(text, shared, "file check")
        // The file stays in the cache of the app; clearing the log deletes it.
        assertEquals(1, File(context.cacheDir, "logs").listFiles()?.size)
    }

    /** "Save log as file": the file picker of Android is asked for a text file, and the whole log goes there. */
    @Test
    fun savingTheLogWritesTheWholeLogWhereTheUserChose() {
        val (user, password) = credentials
        DiagnosticLog.protectCredentialsIn(cameraUrl)
        DiagnosticLog.add("Test", "save check: connecting to $cameraUrl")
        DiagnosticLog.add("Test", "save check: the camera repeats $password as $user")
        repeat(LINES) { DiagnosticLog.add("Test", "save check line $it " + "x".repeat(LONG)) }
        val shared = DiagnosticLog.sharedText()

        // The place the user "chose": a file of the app's own provider that the test can read back.
        val target = File(context.cacheDir, "logs/chosen-by-test.txt").apply {
            parentFile?.mkdirs()
            writeText("")
        }
        val chosen = FileProvider.getUriForFile(context, LogExport.authority(context), target)
        val asked = catchStart(Intent.ACTION_CREATE_DOCUMENT, Intent().setData(chosen)) {
            compose.openSetting("settings_log_save").performClick()
        }
        assertEquals("text/plain", asked.type)
        val title = checkNotNull(asked.getStringExtra(Intent.EXTRA_TITLE))
        assertTrue(title, title.startsWith("napreceiver-log-") && title.endsWith(".txt"))

        waitForTag("settings_log_save_note")
        compose.onNodeWithTag("settings_log_save_note").assert(hasText(context.getString(R.string.settings_log_saved)))
        checkFile(target.readText(), shared, "save check")
    }

    /**
     * Issue #142: once the ring lets lines go, a line in front says how many, and the newest start
     * of a monitoring follows it with its settings; the shortened text keeps it right after its note.
     */
    @Test
    fun theNewestStartOfAMonitoringStaysWhenOlderLinesGo() {
        DiagnosticLog.add("Monitor", "start monitoring, first test run", start = true)
        DiagnosticLog.add("Monitor", "start monitoring, second test run", start = true)
        repeat(RING_OVERFLOW) { DiagnosticLog.add("Test", "minute $it " + "x".repeat(LONG)) }
        val lines = DiagnosticLog.text().lines()
        assertTrue(lines[0], lines[0].startsWith("[") && "older lines no longer fit" in lines[0])
        assertTrue(lines[1], lines[1].endsWith("Monitor: start monitoring, second test run"))
        assertFalse("first test run" in DiagnosticLog.text())
        assertTrue(lines.last().contains("minute ${RING_OVERFLOW - 1} "))

        val shared = DiagnosticLog.sharedText().lines()
        assertTrue(shared[0], "older lines were left out" in shared[0])
        // The note of the shared text counts the lines the log let go as well.
        val inLog = checkNotNull(Regex("""^\[(\d+) older""").find(lines[0])).groupValues[1].toLong()
        val inShared = checkNotNull(Regex("""^\[(\d+) older""").find(shared[0])).groupValues[1].toLong()
        assertTrue("$inShared >= $inLog", inShared >= inLog)
        assertTrue(shared[1], shared[1].endsWith("Monitor: start monitoring, second test run"))
        assertTrue(shared.last().contains("minute ${RING_OVERFLOW - 1} "))
    }

    /** Issue #142: cleared while monitoring runs, the log goes on with the marker, then the start line of that run as it was. */
    @Test
    fun clearingWhileMonitoringRunsKeepsItsStartLineAfterTheMarker() {
        DiagnosticLog.add("Monitor", "start monitoring, the run that goes on", start = true)
        val original = DiagnosticLog.text().lines().last { "start monitoring, the run that goes on" in it }
        repeat(10) { DiagnosticLog.add("Test", "before the clear $it") }

        DiagnosticLog.clearByUser(monitoring = true)
        val lines = DiagnosticLog.text().lines()
        assertTrue(lines[0], lines[0].endsWith("Log: ${DiagnosticLog.CLEARED_LINE}"))
        assertEquals("the start line with its text and time", original, lines[1])
        assertFalse("before the clear" in DiagnosticLog.text())

        // Without a running monitoring only the marker stays.
        DiagnosticLog.clearByUser(monitoring = false)
        val after = DiagnosticLog.text()
        assertTrue(after, after.lines()[0].endsWith("Log: ${DiagnosticLog.CLEARED_LINE}"))
        assertFalse(after, "start monitoring" in after)
    }

    /** N4: a second share replaces the file of the first; clearing the log deletes the one left. */
    @Test
    fun theSharedFileIsReplacedByTheNextShareAndGoesWithTheLog() {
        DiagnosticLog.add("Test", "a line to share")
        val first = LogExport.writeForSharing(context)
        // The name holds the second: the next file has another one.
        Thread.sleep(NEXT_SECOND_MS)
        val second = LogExport.writeForSharing(context)
        val dir = File(context.cacheDir, "logs")
        assertEquals(listOf(second.lastPathSegment), dir.listFiles()?.map { it.name })
        assertFalse(first.lastPathSegment == second.lastPathSegment)

        compose.openSetting("settings_log_clear").performClick()
        waitForTag("settings_log_clear_confirm")
        compose.onNodeWithTag("settings_log_clear_confirm").performClick()
        waitForTag("settings_log_clear_note")
        compose.waitUntil(UI_WAIT_MS) { dir.listFiles().isNullOrEmpty() }
    }

    private fun checkFile(text: String, shared: String, mark: String) {
        val (user, password) = credentials
        assertTrue(text.startsWith(LogFile.FIRST_LINE + "\n"))
        assertTrue("the log is in it", "$mark: connecting to rtsp://" in text)
        assertTrue("the line with the credentials is in it", "$mark: the camera repeats " in text)
        assertTrue("the oldest line is in it", "$mark line 0 " in text)
        assertTrue("the newest line is in it", "$mark line ${LINES - 1} " in text)
        assertTrue("more lines than the shortened text", text.lines().size > shared.lines().size)
        assertFalse("the shortened text left lines out", "$mark line 0 " in shared)
        assertFalse("no password", password in text)
        assertFalse("no user name", Regex("(?<![\\p{L}\\p{N}])${Regex.escape(user)}(?![\\p{L}\\p{N}])").containsMatchIn(text))
    }

    /** Catches the first activity started with [action] and answers it with [data], or cancels. */
    private fun catchStart(action: String, data: Intent? = null, tap: () -> Unit): Intent {
        val started = AtomicReference<Intent>()
        val catcher = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != action) return null
                started.compareAndSet(null, Intent(intent))
                return if (data != null) {
                    Instrumentation.ActivityResult(Activity.RESULT_OK, data)
                } else {
                    Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
                }
            }
        }
        instrumentation.addMonitor(catcher)
        try {
            tap()
            compose.waitUntil(UI_WAIT_MS) { started.get() != null }
        } finally {
            instrumentation.removeMonitor(catcher)
        }
        return started.get()
    }

    private fun displayName(uri: Uri): String =
        checkNotNull(context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)).use {
            assertTrue(it.moveToFirst())
            it.getString(0)
        }

    private fun read(uri: Uri): String {
        val stream = context.contentResolver.openInputStream(uri)
        assertNotNull(stream)
        return checkNotNull(stream).use { String(it.readBytes(), Charsets.UTF_8) }
    }

    private fun count(tag: String): Int =
        runCatching { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size }.getOrDefault(0)

    private fun has(matcher: SemanticsMatcher): Boolean =
        runCatching { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)

    private fun waitForTag(tag: String) {
        compose.waitUntil(UI_WAIT_MS) { count(tag) > 0 }
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"

        /** 1500 lines of about 130 characters: well over the 100 000 characters of the shared text. */
        const val LINES = 1_500
        const val LONG = 100
        const val BURST = 5
        const val NEXT_SECOND_MS = 1_100L

        /** More events than the log keeps (3000). */
        const val RING_OVERFLOW = 3_200
        const val UI_WAIT_MS = 10_000L
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
