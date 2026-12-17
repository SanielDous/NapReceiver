package io.github.sanieldous.napreceiver.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.github.sanieldous.napreceiver.R
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Issue #142: the diagnostic log, opened from the page "Diagnostics" of the settings, where it can
 * also be shared, saved and cleared. The newest line stands at the bottom and is in view when the
 * screen opens; new lines follow while the end is in view. Only the lines in view are laid out, so
 * a long log scrolls as smoothly as a short one. Text can be selected and copied.
 */
@Composable
fun LogScreen(onBack: () -> Unit) {
    var lines by remember { mutableStateOf(DiagnosticLog.shown()) }
    val state = rememberLazyListState()
    LaunchedEffect(Unit) {
        var seen = DiagnosticLog.version
        while (true) {
            delay(REFRESH_MS)
            val version = DiagnosticLog.version
            if (version == seen) continue
            seen = version
            // Read before the new lines are shown: with the list drawn from the bottom up, the end
            // of the log is where the list begins, and a burst of lines must not leave it behind.
            val atEnd = !state.canScrollBackward
            lines = withContext(Dispatchers.Default) { DiagnosticLog.shown() }
            if (atEnd) state.scrollToItem(0)
        }
    }
    // Newest first, drawn from the bottom up: the end of the log is where the list begins.
    val newestFirst = remember(lines) { lines.asReversed() }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .testTag("log_screen"),
        topBar = { ScreenTopBar(title = stringResource(R.string.log_title), onBack = onBack, backTag = "log_back") },
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        // Issue #161: on a tablet the lines stand in a centred column, as the settings do.
        Column(modifier = Modifier.padding(padding).readingColumn()) {
            Text(
                if (lines.isEmpty()) {
                    stringResource(R.string.setting_diagnostic_log_empty)
                } else {
                    pluralStringResource(R.plurals.log_line_count, lines.size, lines.size)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .testTag("log_count"),
            )
            SelectionContainer {
                LazyColumn(
                    state = state,
                    reverseLayout = true,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("log_lines"),
                ) {
                    items(newestFirst, key = { it.number }) { line ->
                        Text(
                            line.text,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp)
                                .testTag("log_line"),
                        )
                    }
                }
            }
        }
    }
}

private const val REFRESH_MS = 500L
