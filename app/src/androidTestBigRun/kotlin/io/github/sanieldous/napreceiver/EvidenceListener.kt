package io.github.sanieldous.napreceiver

import android.graphics.Bitmap
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import org.junit.runner.notification.Failure
import org.junit.runner.notification.RunListener
import java.io.File

/**
 * The big run (e2e/big-run/README.md) keeps the evidence of every failed test: the app's diagnostic
 * log, which lives in memory only and dies with the process (F43), the state the tests read, and a
 * screenshot of the moment of the failure. The runner calls it through the argument
 * `listener=io.github.sanieldous.napreceiver.EvidenceListener`; it runs in the app's process, as
 * the tests do. The files land in the app's media folder, where the host fetches them with adb
 * (e2e/big-run/suite.sh); the screen recording of the host covers what came before.
 */
class EvidenceListener : RunListener() {

    override fun testFailure(failure: Failure) {
        runCatching { keep(failure) }.onFailure { android.util.Log.w(TAG, "could not keep the evidence", it) }
    }

    private fun keep(failure: Failure) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val description = failure.description
        val name = "${description.className.substringAfterLast('.')}.${description.methodName}"
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
        @Suppress("DEPRECATION")
        val folder = File(instrumentation.targetContext.externalMediaDirs.first(), FOLDER).apply { mkdirs() }
        File(folder, "$name.diagnostic.txt").writeText(
            buildString {
                appendLine("test: ${description.displayName}")
                appendLine("state: ${MonitorMode.state}, watchdog \"${MonitorMode.watchdogText}\", notice \"${MonitorMode.notice}\"")
                appendLine("failure: ${failure.message}")
                appendLine()
                append(DiagnosticLog.text())
            },
        )
        instrumentation.uiAutomation.takeScreenshot()?.let { picture ->
            File(folder, "$name.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }
        }
    }

    private companion object {
        const val TAG = "EvidenceListener"

        /** Below the app's media folder; e2e/big-run/suite.sh fetches it by this name. */
        const val FOLDER = "bigrun-evidence"
        const val PNG_QUALITY = 100
    }
}
