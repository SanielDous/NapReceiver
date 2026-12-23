package io.github.sanieldous.napreceiver.ui

import android.content.res.AssetManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.github.sanieldous.napreceiver.R
import io.github.sanieldous.napreceiver.playback.DiagnosticLog

/**
 * Issue #262 (question 4), spec O2b: the licence of the app and the libraries it contains, each with
 * the full text of its licence, opened from the list of the settings. Everything comes from the app
 * itself (assets/licences/); the page names no address and opens nothing outside the app (N4). The
 * list is the one the build checks against the release build (task checkLicences).
 */
@Composable
fun LicencesScreen(onBack: () -> Unit, testAlarmSounding: Boolean = false, onAcknowledgeTestAlarm: () -> Unit = {}) {
    val assets = LocalContext.current.assets
    val libraries = remember { Licences.read(assets) }
    // One text open at a time: the texts are long, and the same licence stands under many libraries.
    var open by rememberSaveable { mutableStateOf("") }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .testTag("licences_screen"),
        topBar = {
            Column {
                ScreenTopBar(title = stringResource(R.string.action_licences), onBack = onBack, backTag = "licences_back")
                // Spec 14.1, review of PR 282: the way to end a test alarm stays in view here too.
                if (testAlarmSounding) TestAlarmBar(onAcknowledgeTestAlarm)
            }
        },
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .verticalScroll(rememberScrollState())
                // Issue #161: on a tablet a centred column, as the settings and the log have.
                .readingColumn()
                .padding(bottom = 16.dp),
        ) {
            // The app's own licence. Its name stays English, as the texts of all licences do.
            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .testTag("licences_app"),
            ) {
                Text(
                    stringResource(R.string.app_name),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.semantics { heading() },
                )
                Text(Licences.APP_LICENCE, style = MaterialTheme.typography.bodyLarge)
                Text(Licences.nameOf(Licences.APP_LICENCE), style = MaterialTheme.typography.bodyMedium)
                Text(
                    stringResource(R.string.licences_app_text),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // Its text, English and verbatim as in the repository's LICENSE, below the line that
            // says in the app's language that there is no warranty (GPL section 15).
            val appOpen = open == Licences.APP_LICENCE
            TextToggleRow(appOpen, tag = "licences_app_toggle", onToggle = { open = if (appOpen) "" else Licences.APP_LICENCE }) {
                Text(
                    stringResource(R.string.licences_app_warranty),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("licences_app_warranty"),
                )
            }
            if (appOpen) LicenceText(remember { Licences.text(assets, Licences.APP_LICENCE) }, "licences_text_app")
            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
            Text(
                stringResource(R.string.licences_libraries_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .semantics { heading() },
            )
            Text(
                stringResource(R.string.licences_libraries_text),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            Spacer(Modifier.height(8.dp))
            for (library in libraries) {
                val expanded = open == library.name
                LibraryRow(library, expanded, onToggle = { open = if (expanded) "" else library.name })
                if (expanded) {
                    for (licence in library.licences) {
                        LicenceText(remember(licence) { Licences.text(assets, licence) }, "licences_text_" + library.name)
                    }
                }
            }
        }
    }
}

/** The text of a licence as it came, plain and selectable. */
@Composable
private fun LicenceText(text: String, tag: String) {
    SelectionContainer {
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .testTag(tag),
        )
    }
}

/**
 * A row that shows or hides the text of a licence: for TalkBack one element that says whether it
 * is open, like "Advanced", and what a tap does.
 */
@Composable
private fun TextToggleRow(expanded: Boolean, tag: String, onToggle: () -> Unit, content: @Composable () -> Unit) {
    val state = stringResource(if (expanded) R.string.settings_expanded else R.string.settings_collapsed)
    val action = stringResource(if (expanded) R.string.licences_hide_text else R.string.licences_show_text)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(onClickLabel = action, onClick = onToggle)
            .semantics { stateDescription = state }
            .testTag(tag)
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) { content() }
        Spacer(Modifier.width(16.dp))
        Icon(
            painterResource(R.drawable.ic_expand_more),
            contentDescription = null,
            modifier = Modifier.rotate(if (expanded) 180f else 0f),
        )
    }
}

/**
 * A library: its name, its licence and the modules of the build it stands for. A tap shows or hides
 * the text of its licence.
 */
@Composable
private fun LibraryRow(library: Library, expanded: Boolean, onToggle: () -> Unit) {
    TextToggleRow(expanded, tag = "licences_library_" + library.name, onToggle = onToggle) {
        Text(library.name, style = MaterialTheme.typography.titleMedium)
        Text(
            library.licences.joinToString(", ") { Licences.nameOf(it) },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (library.modules.isNotEmpty()) {
            Text(
                library.modules.joinToString(", "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * One library as the page shows it: the lines of libraries.txt with the same name. [modules] are the
 * modules of the build (group:name); a work copied into the app has none.
 */
@Immutable
data class Library(val name: String, val licences: List<String>, val modules: List<String>)

/** Issue #262: the list of the libraries and the texts of their licences, from the app's assets. */
object Licences {
    const val FOLDER = "licences"
    const val LIST = "$FOLDER/libraries.txt"

    /** The licence of NapReceiver itself (spec O2, M10). */
    const val APP_LICENCE = "GPL-3.0-or-later"

    /** The names of the licences in words, by their SPDX id; they stay English, like the texts. */
    private val NAMES = mapOf(
        "Apache-2.0" to "Apache License 2.0",
        "MIT" to "MIT License",
        "BSD-3-Clause" to "BSD 3-Clause License",
        APP_LICENCE to "GNU General Public License, version 3 or later",
    )

    /** "Apache License 2.0 (Apache-2.0)"; an id without a name stands alone. */
    fun nameOf(licence: String): String = NAMES[licence]?.let { if (licence == APP_LICENCE) it else "$it ($licence)" } ?: licence

    /**
     * The libraries of [text], the content of libraries.txt, in its order: lines "group:name | name |
     * licence"; empty lines and those that begin with # are left out. A line with the wrong number of
     * parts is an error.
     */
    fun parse(text: String): List<Library> {
        val lines = text.lines().map(String::trim).filter { it.isNotEmpty() && !it.startsWith("#") }
        val byName = linkedMapOf<String, Pair<MutableList<String>, MutableList<String>>>()
        for (line in lines) {
            val parts = line.split("|").map(String::trim)
            require(parts.size == 3 && parts.none(String::isEmpty)) { "not 'group:name | name | licence': $line" }
            val (module, name, licence) = parts
            val (licences, modules) = byName.getOrPut(name) { mutableListOf<String>() to mutableListOf() }
            if (licence !in licences) licences += licence
            if (!module.startsWith(BUNDLED)) modules += module
        }
        return byName.map { (name, value) -> Library(name, value.first.toList(), value.second.toList()) }
    }

    /**
     * The libraries of the app; none if the list cannot be read (review of PR 282: the page is in
     * the process that monitors, and a page of texts must never end it).
     */
    fun read(assets: AssetManager): List<Library> =
        runCatching { parse(assets.open(LIST).bufferedReader().use { it.readText() }) }
            .onFailure { DiagnosticLog.add(LOG_TAG, "list of the licences not read: ${it.javaClass.simpleName}") }
            .getOrDefault(emptyList())

    /** The full text of [licence], its SPDX id, as it came with the libraries, or a plain line if it cannot be read. */
    fun text(assets: AssetManager, licence: String): String =
        runCatching { assets.open("$FOLDER/$licence.txt").bufferedReader().use { it.readText() }.trimEnd() }
            .onFailure { DiagnosticLog.add(LOG_TAG, "text of a licence not read: ${it.javaClass.simpleName}") }
            .getOrDefault(nameOf(licence))

    private const val LOG_TAG = "Licences"

    /** The beginning of a line for a work copied into the app rather than a module of the build. */
    private const val BUNDLED = "bundled/"
}
