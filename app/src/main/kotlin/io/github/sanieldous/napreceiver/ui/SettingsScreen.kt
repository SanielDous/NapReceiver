package io.github.sanieldous.napreceiver.ui

import android.app.Activity
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import io.github.sanieldous.napreceiver.BuildConfig
import io.github.sanieldous.napreceiver.R
import io.github.sanieldous.napreceiver.core.alarm.AlarmSound
import io.github.sanieldous.napreceiver.core.camera.CameraList
import io.github.sanieldous.napreceiver.core.settings.AlarmVolume
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.settings.CallBehavior
import io.github.sanieldous.napreceiver.core.settings.NoiseVibration
import io.github.sanieldous.napreceiver.core.settings.SearchWords
import io.github.sanieldous.napreceiver.core.settings.SettingsCategory
import io.github.sanieldous.napreceiver.core.settings.SettingsItem
import io.github.sanieldous.napreceiver.core.settings.SettingsSearch
import io.github.sanieldous.napreceiver.core.settings.SettingsSpec
import io.github.sanieldous.napreceiver.core.settings.Theme
import io.github.sanieldous.napreceiver.core.view.PictureInPictureSupport
import io.github.sanieldous.napreceiver.data.LogExport
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Spec section 14, S3, issue #114 (settings A): a short list of categories, like the settings of
 * Android. Each row names the most important values of its category and opens its own page; what
 * is needed rarely stands under "Advanced" at the end of a page. The magnifier searches all of
 * them. Each setting explains itself, shows its default and can be put back to it (S4). A value
 * that makes monitoring less safe shows what follows from it (S5).
 *
 * One list, [SettingsItem], says which rows there are and where they stand; the list, the pages and
 * the search are built from it, so that no setting can be missing from one of them.
 *
 * [nav] holds where the settings stand; [page] is the page this call draws (in a transition, the
 * one that comes and the one that goes are drawn at once). A page that is [leaving] stays as it was
 * and changes nothing more: its rows, its arrow, the test alarm and the pickers it would open no
 * longer act.
 */
@Composable
fun SettingsScreen(
    settings: AppSettings,
    monitoring: Boolean,
    onChange: ((AppSettings) -> AppSettings) -> Unit,
    fileNote: FileNote?,
    fileNoteNames: String,
    // Issue #250: what reading a file with several cameras did besides.
    fileNoteDetail: FileNoteDetail = FileNoteDetail(),
    onExport: (Uri) -> Unit,
    onImport: (Uri) -> Unit,
    onShowSetup: () -> Unit,
    onBack: () -> Unit,
    // Issue #142: the log opens from here, under "Diagnostics".
    onOpenLog: () -> Unit = {},
    testAlarmSounding: Boolean = false,
    testAlarmEnded: MonitorMode.TestAlarmEnded? = null,
    onTestAlarm: () -> Unit = {},
    onAcknowledgeTestAlarm: () -> Unit = {},
    nav: SettingsNav = rememberSettingsNav(),
    page: SettingsPage = nav.page,
    leaving: Boolean = false,
    // F8a, issue #242: whether the phone, and Android for this app, offer picture-in-picture.
    pictureInPictureSupport: PictureInPictureSupport = PictureInPictureSupport.AVAILABLE,
    // O2b, issue #262: the page of the licences, a screen of its own above the settings.
    onOpenLicences: () -> Unit = {},
) {
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) onExport(uri)
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onImport(uri)
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Issue #142: what the last action on the log did, under the row it was started from.
    var logNote by remember { mutableStateOf<LogNote?>(null) }
    var confirmClearLog by rememberSaveable { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(false) }
    val logSubject = stringResource(R.string.setting_diagnostic_log_subject)
    // The file picker of Android, for a place such as "Downloads"; no permission for storage.
    val logSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) {
            scope.launch {
                val saved = withContext(Dispatchers.IO) {
                    runCatching { LogExport.saveTo(context, uri) }
                        .onFailure { DiagnosticLog.add("Log", "log file not saved: ${it.javaClass.simpleName}") }
                        .isSuccess
                }
                logNote = LogNote(SettingsItem.LOG_SAVE, if (saved) R.string.settings_log_saved else R.string.settings_log_not_saved)
            }
        }
    }
    val default = remember { AppSettings() }
    var confirmReset by remember { mutableStateOf(false) }
    var safetyNote by rememberSaveable { mutableStateOf(false) }
    var confirmVpnOverMobileData by rememberSaveable { mutableStateOf(false) }

    // The page that goes stays as it was and does nothing more.
    val go: (() -> Unit) -> Unit = { action -> if (!leaving) action() }
    val rows = Rows(
        settings = settings,
        default = default,
        monitoring = monitoring,
        leaving = leaving,
        onChange = { change -> go { onChange(change) } },
        fileNote = fileNote,
        fileNoteNames = fileNoteNames,
        fileNoteDetail = fileNoteDetail,
        onExport = { go { exporter.launch(EXPORT_FILE_NAME) } },
        onImport = { go { importer.launch(arrayOf("text/*", "application/octet-stream")) } },
        onResetAll = { go { confirmReset = true } },
        onOpenLog = { go(onOpenLog) },
        logNote = logNote,
        onShareLogFile = {
            // A second tap while the share sheet opens would replace the file the first one hands over.
            if (!sharing) go {
                sharing = true
                logNote = null
                scope.launch {
                    try {
                        val uri = withContext(Dispatchers.IO) {
                            runCatching { LogExport.writeForSharing(context) }
                                .onFailure { DiagnosticLog.add("Log", "log file not written: ${it.javaClass.simpleName}") }
                                .getOrNull()
                        }
                        val shown = uri != null &&
                            runCatching { context.startActivity(LogExport.shareIntent(context, uri, logSubject)) }.isSuccess
                        if (!shown) logNote = LogNote(SettingsItem.LOG_SHARE, R.string.setting_diagnostic_log_not_shared)
                        delay(SHARE_GUARD_MS)
                    } finally {
                        sharing = false
                    }
                }
            }
        },
        onSaveLogFile = {
            go {
                logNote = null
                logSaver.launch(LogExport.fileName())
            }
        },
        onClearLog = { go { confirmClearLog = true } },
        onShowSetup = { go(onShowSetup) },
        onSafetyNote = { go { safetyNote = true } },
        testAlarmSounding = testAlarmSounding,
        testAlarmEnded = testAlarmEnded,
        onTestAlarm = { go(onTestAlarm) },
        onAcknowledgeTestAlarm = { go(onAcknowledgeTestAlarm) },
        onAskVpnOverMobileData = { go { confirmVpnOverMobileData = true } },
        pictureInPictureSupport = pictureInPictureSupport,
        onOpenLicences = { go(onOpenLicences) },
    )

    val category = page.category
    when {
        category != null -> CategoryPage(category, rows, nav, leaving, onBack = { go { nav.back() } })
        page.search -> SearchPage(nav, rows, leaving, onBack = { go { nav.back() } }, onOpen = { item -> go { nav.openResult(item) } })
        else -> ListPage(
            rows = rows,
            nav = nav,
            leaving = leaving,
            onBack = { go(onBack) },
            onSearch = { go { nav.openSearch() } },
            onOpen = { opened -> go { nav.open(opened) } },
        )
    }

    if (safetyNote) {
        AlertDialog(
            onDismissRequest = { safetyNote = false },
            title = { Text(stringResource(R.string.setup_safety_title)) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) { SafetyNoteText(vpnOverMobileData = settings.vpnOverMobileData) }
            },
            confirmButton = {
                TextButton(onClick = { safetyNote = false }, modifier = Modifier.testTag("settings_safety_note_close")) {
                    Text(stringResource(R.string.action_close))
                }
            },
        )
    }

    if (confirmVpnOverMobileData) {
        AlertDialog(
            onDismissRequest = { confirmVpnOverMobileData = false },
            modifier = Modifier.testTag("settings_vpn_mobile_dialog"),
            title = { Text(stringResource(R.string.setting_vpn_mobile_confirm_title)) },
            text = { Text(stringResource(R.string.setting_vpn_mobile_confirm_text), modifier = Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmVpnOverMobileData = false
                        onChange { current -> current.copy(vpnOverMobileData = true) }
                    },
                    modifier = Modifier.testTag("settings_vpn_mobile_confirm"),
                ) {
                    Text(stringResource(R.string.action_allow))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmVpnOverMobileData = false }, modifier = Modifier.testTag("settings_vpn_mobile_cancel")) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    // Issue #142: clearing cannot be undone, so it asks first. Monitoring goes on untouched.
    if (confirmClearLog) {
        AlertDialog(
            onDismissRequest = { confirmClearLog = false },
            modifier = Modifier.testTag("settings_log_clear_dialog"),
            title = { Text(stringResource(R.string.settings_log_clear_title)) },
            text = { Text(stringResource(R.string.settings_log_clear_confirm_text)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClearLog = false
                        DiagnosticLog.clearByUser()
                        // The shared copy goes with the log it was written from.
                        scope.launch(Dispatchers.IO) { runCatching { LogExport.deleteShared(context) } }
                        logNote = LogNote(SettingsItem.LOG_CLEAR, R.string.settings_log_cleared)
                    },
                    modifier = Modifier.testTag("settings_log_clear_confirm"),
                ) {
                    Text(stringResource(R.string.action_clear_log), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearLog = false }, modifier = Modifier.testTag("settings_log_clear_cancel")) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text(stringResource(R.string.settings_reset_title)) },
            text = { Text(stringResource(R.string.settings_reset_text)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmReset = false
                        onChange { default }
                    },
                    modifier = Modifier.testTag("settings_reset_confirm"),
                ) {
                    // Cannot be undone: red, like "Delete camera".
                    Text(stringResource(R.string.action_reset_all), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmReset = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}

/**
 * Issue #114: a page of the settings. [category] null: the list, or the search with [search]. From
 * the search, the page of a category stands above it, so that back leads to the results.
 */
@Immutable
data class SettingsPage(val category: SettingsCategory? = null, val search: Boolean = false) {
    /** How far above the list the page stands: deeper pages open above the ones before. */
    val depth: Int get() = (if (search) 1 else 0) + (if (category != null) 1 else 0)
}

/**
 * Issue #114: where the settings stand while they are open: the page, the words searched for, which
 * "Advanced" parts are open and where the list was scrolled to. Kept through a recreate and the
 * death of the process; put back by [reset] once the settings are closed.
 */
@Stable
class SettingsNav internal constructor(
    category: SettingsCategory? = null,
    searching: Boolean = false,
    query: String = "",
    open: Collection<SettingsCategory> = emptyList(),
    listScroll: Int = 0,
    searchScroll: Int = 0,
    pageScrollValues: List<Int> = SettingsCategory.entries.map { 0 },
) {
    var category by mutableStateOf(category)
        private set
    var searching by mutableStateOf(searching)
        private set
    var query by mutableStateOf(query)
    private val expanded = mutableStateListOf<SettingsCategory>().apply { addAll(open) }

    /** Back on the list it stands where it was left; so do the results and a page back from the log. */
    val listScroll = ScrollState(listScroll)
    val searchScroll = ScrollState(searchScroll)
    private val pageScrolls = SettingsCategory.entries.associateWith { ScrollState(pageScrollValues.getOrElse(it.ordinal) { 0 }) }

    fun pageScroll(category: SettingsCategory): ScrollState = checkNotNull(pageScrolls[category])

    /** The row a result of the search leads to: it is brought into view and lit up once. */
    var target by mutableStateOf<SettingsItem?>(null)
        internal set

    val page: SettingsPage get() = SettingsPage(category, searching)

    fun isExpanded(category: SettingsCategory): Boolean = category in expanded

    fun toggle(category: SettingsCategory) {
        if (category in expanded) expanded.remove(category) else expanded.add(category)
    }

    /** Opens the page of [category] at its top. */
    fun open(category: SettingsCategory) {
        target = null
        pageScroll(category).toTop()
        this.category = category
    }

    /** Opens the search, empty. The words of the one before stay until it is gone. */
    fun openSearch() {
        target = null
        query = ""
        searchScroll.toTop()
        searching = true
    }

    /** Opens the page of [item], with "Advanced" open if it stands there, and brings it into view. */
    fun openResult(item: SettingsItem) {
        val at = item.category
        if (item.advanced && at != null && at !in expanded) expanded.add(at)
        if (at != null) pageScroll(at).toTop()
        target = item
        if (at == null) searching = false else category = at
    }

    /** One page back; false on the list, where back leaves the settings. */
    fun back(): Boolean {
        // A row the search led to is lit once, on the way there only.
        target = null
        return when {
            category != null -> {
                category = null
                true
            }
            searching -> {
                // The words stay until the search is gone; the next search begins empty.
                searching = false
                true
            }
            else -> false
        }
    }

    /** The settings were closed: the next visit begins at the top of the list. */
    suspend fun reset() {
        category = null
        searching = false
        query = ""
        expanded.clear()
        target = null
        listScroll.scrollTo(0)
        searchScroll.scrollTo(0)
        for (scroll in pageScrolls.values) scroll.scrollTo(0)
    }

    companion object {
        val Saver: Saver<SettingsNav, Any> = listSaver(
            save = { nav ->
                listOf(
                    nav.category?.name.orEmpty(),
                    nav.searching,
                    nav.query,
                    nav.expanded.joinToString(",") { it.name },
                    nav.listScroll.value,
                    nav.searchScroll.value,
                    nav.pageScrolls.values.joinToString(",") { it.value.toString() },
                )
            },
            restore = { saved ->
                SettingsNav(
                    category = (saved[0] as String).takeIf { it.isNotEmpty() }?.let(SettingsCategory::valueOf),
                    searching = saved[1] as Boolean,
                    query = saved[2] as String,
                    open = (saved[3] as String).split(',').filter { it.isNotEmpty() }.map(SettingsCategory::valueOf),
                    listScroll = saved[4] as Int,
                    searchScroll = saved[5] as Int,
                    pageScrollValues = (saved[6] as String).split(',').map { it.toInt() },
                )
            },
        )
    }
}

/** At once, without a frame of its own: the page that opens stands at its top from its first frame. */
private fun ScrollState.toTop() {
    dispatchRawDelta(-value.toFloat())
}

@Composable
fun rememberSettingsNav(): SettingsNav = rememberSaveable(saver = SettingsNav.Saver) { SettingsNav() }

/** What the rows of the settings show and do; the same on every page. */
private class Rows(
    val settings: AppSettings,
    val default: AppSettings,
    val monitoring: Boolean,
    val leaving: Boolean,
    val onChange: ((AppSettings) -> AppSettings) -> Unit,
    val fileNote: FileNote?,
    val fileNoteNames: String,
    val fileNoteDetail: FileNoteDetail,
    val onExport: () -> Unit,
    val onImport: () -> Unit,
    val onResetAll: () -> Unit,
    val onOpenLog: () -> Unit,
    val logNote: LogNote?,
    val onShareLogFile: () -> Unit,
    val onSaveLogFile: () -> Unit,
    val onClearLog: () -> Unit,
    val onShowSetup: () -> Unit,
    val onSafetyNote: () -> Unit,
    val testAlarmSounding: Boolean,
    val testAlarmEnded: MonitorMode.TestAlarmEnded?,
    val onTestAlarm: () -> Unit,
    val onAcknowledgeTestAlarm: () -> Unit,
    // N4a: switching the way through a VPN app over mobile data on asks first (S5).
    val onAskVpnOverMobileData: () -> Unit,
    val pictureInPictureSupport: PictureInPictureSupport,
    val onOpenLicences: () -> Unit,
)

/** The first page: the categories with their values, then the setup and the safety note. */
@Composable
private fun ListPage(
    rows: Rows,
    nav: SettingsNav,
    leaving: Boolean,
    onBack: () -> Unit,
    onSearch: () -> Unit,
    onOpen: (SettingsCategory) -> Unit,
) {
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            Column {
                SettingsTopBar(title = stringResource(R.string.settings_title), onBack = onBack, backTag = "settings_back") {
                    IconButton(onClick = onSearch, modifier = Modifier.testTag("settings_search")) {
                        Icon(painterResource(R.drawable.ic_search), contentDescription = stringResource(R.string.settings_search))
                    }
                }
                if (rows.testAlarmSounding) TestAlarmBar(rows.onAcknowledgeTestAlarm)
            }
        },
        // Edge to edge: clear of the system bars, a cutout and the keyboard.
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .verticalScroll(nav.listScroll)
                // Issue #161: on a tablet a centred column; the page scrolls in its whole width.
                .readingColumn()
                .padding(bottom = 8.dp),
        ) {
            if (rows.monitoring) NextStartNote()
            for (category in SettingsCategory.entries) {
                CategoryRow(category, summary(category, rows.settings, rows.pictureInPictureSupport), onClick = { onOpen(category) })
            }
            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
            // O8, O13: the guided first start and the safety note stay within reach; G6: so do the
            // privacy policy and the legal notice.
            for (item in SettingsItem.entries.filter { it.category == null }) {
                Lit(item, nav, nav.listScroll, leaving) { ItemContent(item, rows) }
            }
            // N4: the same version as the start line of the log, to name when asking for help.
            Text(
                stringResource(R.string.settings_version, BuildConfig.VERSION_NAME, BuildConfig.FLAVOR, BuildConfig.VERSION_CODE, BuildConfig.GIT_COMMIT),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .testTag("settings_version"),
            )
        }
    }
}

/** The page of one category: its rows, then "Advanced", closed until it is opened. */
@Composable
private fun CategoryPage(category: SettingsCategory, rows: Rows, nav: SettingsNav, leaving: Boolean, onBack: () -> Unit) {
    val scroll = nav.pageScroll(category)
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            Column {
                SettingsTopBar(title = stringResource(category.title), onBack = onBack, backTag = "settings_page_back")
                // Also on "Alarm": its row may be scrolled away, under "Advanced" or after a search
                // result. The row says it there for TalkBack, so the bar does not say it again.
                if (rows.testAlarmSounding) {
                    TestAlarmBar(rows.onAcknowledgeTestAlarm, announce = SettingsItem.TEST_ALARM !in SettingsItem.of(category))
                }
            }
        },
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .verticalScroll(scroll)
                .readingColumn()
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (rows.monitoring) NextStartNote()
            val all = SettingsItem.of(category)
            for (item in all.filter { !it.advanced }) {
                Lit(item, nav, scroll, leaving) { ItemContent(item, rows) }
            }
            val advanced = all.filter { it.advanced }
            if (advanced.isNotEmpty()) {
                val expanded = nav.isExpanded(category)
                AdvancedRow(
                    category = category,
                    names = advanced.map { stringResource(it.title) },
                    expanded = expanded,
                    onToggle = { if (!leaving) nav.toggle(category) },
                )
                if (expanded) {
                    for (item in advanced) {
                        Lit(item, nav, scroll, leaving) { ItemContent(item, rows) }
                    }
                }
            }
        }
    }
}

/**
 * Issue #114: the search over every row, by the words it shows in the language of the app. A result
 * names its category and opens its page there.
 */
@Composable
private fun SearchPage(nav: SettingsNav, rows: Rows, leaving: Boolean, onBack: () -> Unit, onOpen: (SettingsItem) -> Unit) {
    // The resources of the language shown, also after it changes.
    val resources = LocalResources.current
    val words = remember(resources) {
        { item: SettingsItem -> searchWords(item) { id -> resources.getString(id) } }
    }
    val found = remember(nav.query, words) { SettingsSearch.find(nav.query, words) }
    val focus = remember { FocusRequester() }
    val searchName = stringResource(R.string.settings_search)
    val keyboard = LocalSoftwareKeyboardController.current
    // The keyboard comes with the field; it goes with the page, also when an alarm takes it away.
    LaunchedEffect(Unit) {
        if (!leaving && nav.query.isEmpty()) runCatching { focus.requestFocus() }
    }
    DisposableEffect(Unit) {
        onDispose { keyboard?.hide() }
    }
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            Column {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                        .heightIn(min = 64.dp)
                        .padding(horizontal = 4.dp),
                ) {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("settings_search_back")) {
                        Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = stringResource(R.string.action_back))
                    }
                    TextField(
                        value = nav.query,
                        onValueChange = { if (!leaving) nav.query = it },
                        singleLine = true,
                        placeholder = { Text(stringResource(R.string.settings_search_hint), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        trailingIcon = if (nav.query.isEmpty()) {
                            null
                        } else {
                            {
                                IconButton(onClick = { if (!leaving) nav.query = "" }, modifier = Modifier.testTag("settings_search_clear")) {
                                    Icon(painterResource(R.drawable.ic_close), contentDescription = stringResource(R.string.settings_search_clear))
                                }
                            }
                        },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(focus)
                            // The name stays for TalkBack once words are typed and the hint is gone.
                            .semantics { contentDescription = searchName }
                            .testTag("settings_search_field"),
                    )
                }
                if (rows.testAlarmSounding) TestAlarmBar(rows.onAcknowledgeTestAlarm)
            }
        },
        // Clear of the keyboard as well: the results stand above it.
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .verticalScroll(nav.searchScroll)
                .readingColumn(),
        ) {
            if (nav.query.isNotBlank() && found.isEmpty()) {
                Text(
                    stringResource(R.string.settings_search_empty),
                    modifier = Modifier
                        .padding(16.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag("settings_search_empty"),
                )
            }
            for (item in found) {
                ActionRow(
                    title = stringResource(item.title),
                    text = stringResource(item.category?.title ?: R.string.settings_title),
                    tag = "settings_search_result_" + item.name.lowercase(),
                    onClick = { onOpen(item) },
                )
            }
        }
    }
}

/** What the search looks at for a row: its title, its texts and the name of its category. */
fun searchWords(item: SettingsItem, text: (Int) -> String): SearchWords =
    SearchWords(text(item.title), (item.texts + (item.category?.title ?: R.string.settings_title)).map(text))

/** Issue #114: the bar at the top of the settings, like that of the other screens, with room for a symbol. */
@Composable
private fun SettingsTopBar(title: String, onBack: () -> Unit, backTag: String, action: @Composable () -> Unit = {}) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            // The screens are drawn behind the status bar; the bar keeps clear of it.
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .heightIn(min = 64.dp)
            .padding(horizontal = 4.dp),
    ) {
        IconButton(onClick = onBack, modifier = Modifier.testTag(backTag)) {
            Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = stringResource(R.string.action_back))
        }
        Text(
            title,
            // Long German words break at a syllable, not anywhere.
            style = MaterialTheme.typography.titleLarge.copy(hyphens = Hyphens.Auto),
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 8.dp, vertical = 12.dp)
                .semantics { heading() }
                .testTag("screen_title"),
        )
        action()
    }
}

@Composable
private fun NextStartNote() {
    Text(
        stringResource(R.string.settings_apply_on_next_start),
        color = NapTheme.extended.warning,
        modifier = Modifier
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag("settings_next_start"),
    )
}

/**
 * O12, issue #114: while the test alarm sounds, a bar under the top of the list, the search and
 * every page says so and acknowledges it, the way of the button of a real alarm; wherever the user
 * scrolls or goes in the settings, a way to stop it stays in view. [announce] is false on "Alarm",
 * whose row of the test alarm already tells TalkBack. The setup shows the same bar on its pages
 * before the last while the test alarm sounds; [tag] begins its test tags.
 *
 * The bar is amber, the colour of a warning: a test is no alarm, and the red surface belongs to a
 * real one. Its button is red like "Acknowledge alarm" everywhere, the one thing to tap, and stands
 * out of the amber bar as it would not out of a red one.
 */
@Composable
internal fun TestAlarmBar(onAcknowledge: () -> Unit, announce: Boolean = true, tag: String = "settings_test_alarm_bar") {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .background(NapTheme.extended.warningContainer)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag(tag),
    ) {
        Text(
            stringResource(R.string.settings_test_alarm_bar),
            style = MaterialTheme.typography.titleSmall,
            color = NapTheme.extended.onWarningContainer,
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp)
                .semantics { if (announce) liveRegion = LiveRegionMode.Polite },
        )
        AcknowledgeTestAlarmButton(tag = "${tag}_acknowledge", compact = true, onAcknowledge = onAcknowledge)
    }
}

/** A category on the list: one element for TalkBack with its name and its values, opening its page. */
@Composable
private fun CategoryRow(category: SettingsCategory, summary: String, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .clickable(onClick = onClick)
            .testTag(category.tag)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Icon(
            painterResource(category.icon),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(24.dp),
        )
        Spacer(Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(stringResource(category.title), style = MaterialTheme.typography.titleMedium.copy(hyphens = Hyphens.Auto))
            Text(
                summary,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag(category.tag + "_value"),
            )
        }
    }
}

/**
 * A row that does something when tapped: a title, a line under it, and an optional symbol. A row
 * that leaves the app shows [trailing] at its end and tells TalkBack where it goes in [onClickLabel].
 */
@Composable
private fun ActionRow(
    title: String,
    text: String?,
    tag: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    icon: Int? = null,
    trailing: Int? = null,
    onClickLabel: String? = null,
) {
    val alpha = if (enabled) 1f else DISABLED_ALPHA
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(enabled = enabled, onClickLabel = onClickLabel, role = Role.Button.takeIf { onClickLabel != null }, onClick = onClick)
            .testTag(tag)
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        icon?.let {
            Icon(
                painterResource(it),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha),
                modifier = Modifier.size(24.dp),
            )
            Spacer(Modifier.width(16.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            // Long German words such as "Datenschutzerklärung" break at a syllable with a large font,
            // not anywhere: by the rules of the language shown, also where the phone has another one.
            Text(
                title,
                style = MaterialTheme.typography.titleMedium.copy(
                    hyphens = Hyphens.Auto,
                    localeList = LocaleList(LocalConfiguration.current.locales.toLanguageTags()),
                ),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha),
            )
            text?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha))
            }
        }
        trailing?.let {
            Spacer(Modifier.width(16.dp))
            Icon(
                painterResource(it),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha),
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/**
 * Issue #114: "Advanced" at the end of a page, closed at first; it names what it holds. One element
 * for TalkBack that says whether it is open.
 */
@Composable
private fun AdvancedRow(category: SettingsCategory, names: List<String>, expanded: Boolean, onToggle: () -> Unit) {
    val state = stringResource(if (expanded) R.string.settings_expanded else R.string.settings_collapsed)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(onClick = onToggle)
            .semantics { stateDescription = state }
            .testTag("settings_advanced_" + category.name.lowercase())
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                stringResource(R.string.settings_advanced),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.semantics { heading() },
            )
            // Whole, in as many lines as it takes: it is what tells what "Advanced" holds (S3). Cut
            // after two lines it lost names in Polish at font 1.3 (issue #264, screens check).
            // Long words ("Verbindungsversuchen") break at a syllable, by the rules of the language
            // shown, as the titles of the rows do.
            Text(
                names.joinToString(", "),
                style = MaterialTheme.typography.bodyMedium.copy(
                    hyphens = Hyphens.Auto,
                    localeList = LocaleList(LocalConfiguration.current.locales.toLanguageTags()),
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("settings_advanced_" + category.name.lowercase() + "_names"),
            )
        }
        Icon(
            painterResource(R.drawable.ic_expand_more),
            contentDescription = null,
            modifier = Modifier.rotate(if (expanded) 180f else 0f),
        )
    }
}

/**
 * Issue #114: a row that a result of the search can lead to. Once its page is there it is scrolled
 * into view and lit up for a moment.
 */
@Composable
private fun Lit(item: SettingsItem, nav: SettingsNav, scroll: ScrollState, leaving: Boolean, content: @Composable () -> Unit) {
    var top by remember { mutableFloatStateOf(0f) }
    val light = remember { Animatable(0f) }
    val color = MaterialTheme.colorScheme.secondaryContainer
    val margin = with(LocalDensity.current) { LIT_MARGIN_DP.dp.toPx() }
    val wanted = nav.target == item && !leaving
    LaunchedEffect(wanted) {
        if (!wanted) return@LaunchedEffect
        try {
            // Laid out once, so that its place is known.
            withFrameNanos { }
            scroll.animateScrollTo((top - margin).roundToInt().coerceAtLeast(0))
            light.snapTo(1f)
            light.animateTo(0f, tween(LIT_MS))
        } finally {
            // Once only, also when the page goes or a finger stops the scroll: the next normal
            // visit of the page begins at its top.
            if (nav.target == item) nav.target = null
        }
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .onGloballyPositioned { top = it.positionInParent().y }
            // Lit only while it fades: a fade that was cut off leaves nothing behind.
            .drawBehind { if (light.isRunning && light.value > 0f) drawRect(color.copy(alpha = light.value)) },
    ) {
        content()
    }
}

/** A row with the padding of the page, for the settings that are more than one line. */
@Composable
private fun Padded(content: @Composable () -> Unit) {
    Box(modifier = Modifier.padding(horizontal = 16.dp)) { content() }
}

/** The row of one setting. */
@Composable
private fun ItemContent(item: SettingsItem, rows: Rows) {
    val settings = rows.settings
    val default = rows.default
    val onChange = rows.onChange
    when (item) {
        SettingsItem.GRACE -> Padded {
            NumberSetting(
                tag = item.tag,
                title = R.string.setting_grace_title,
                description = R.string.setting_grace_text,
                unit = SettingUnit.SECONDS,
                value = settings.gracePeriodSeconds,
                default = SettingsSpec.gracePeriodSeconds.default,
                min = SettingsSpec.gracePeriodSeconds.min,
                max = SettingsSpec.gracePeriodSeconds.max,
                warning = R.string.setting_grace_warning
                    .takeIf { settings.gracePeriodSeconds > SettingsSpec.gracePeriodSeconds.default },
                onChange = { onChange { current -> current.copy(gracePeriodSeconds = it) } },
            )
        }
        SettingsItem.ALARM_SOUND -> Padded {
            AlarmSoundSetting(
                soundUri = settings.alarmSoundUri,
                active = !rows.leaving,
                onChange = { uri -> onChange { current -> current.copy(alarmSoundUri = uri) } },
            )
        }
        SettingsItem.VIBRATION -> Padded {
            SwitchSetting(
                tag = item.tag,
                title = R.string.setting_vibration_title,
                description = R.string.setting_vibration_text,
                checked = settings.alarmVibration,
                default = default.alarmVibration,
                warning = R.string.setting_vibration_warning.takeIf { !settings.alarmVibration },
                onChange = { onChange { current -> current.copy(alarmVibration = it) } },
            )
        }
        SettingsItem.ALARM_MAXIMUM -> Padded {
            SwitchSetting(
                tag = item.tag,
                title = R.string.setting_alarm_maximum_title,
                description = R.string.setting_alarm_maximum_text,
                checked = settings.alarmVolume == AlarmVolume.ALWAYS_MAXIMUM,
                default = default.alarmVolume == AlarmVolume.ALWAYS_MAXIMUM,
                onChange = { on ->
                    onChange { current -> current.copy(alarmVolume = if (on) AlarmVolume.ALWAYS_MAXIMUM else AlarmVolume.SYSTEM) }
                },
            )
        }
        // O12: hear what was just chosen, the way of a real alarm; the page stays open.
        SettingsItem.TEST_ALARM -> Padded {
            TestAlarmControls(
                sounding = rows.testAlarmSounding,
                ended = rows.testAlarmEnded,
                monitoring = rows.monitoring,
                repeatMinutes = settings.alarmRepeatMinutes,
                primary = false,
                tag = item.tag,
                onStart = rows.onTestAlarm,
                onAcknowledge = rows.onAcknowledgeTestAlarm,
            )
        }
        SettingsItem.DETECTION -> Padded {
            NumberSetting(
                tag = item.tag,
                title = R.string.setting_detection_title,
                description = R.string.setting_detection_text,
                unit = SettingUnit.SECONDS,
                value = settings.detectionTimeSeconds,
                default = SettingsSpec.detectionTimeSeconds.default,
                min = SettingsSpec.detectionTimeSeconds.min,
                max = SettingsSpec.detectionTimeSeconds.max,
                warning = R.string.setting_detection_warning
                    .takeIf { settings.detectionTimeSeconds > SettingsSpec.detectionTimeSeconds.default },
                onChange = { onChange { current -> current.copy(detectionTimeSeconds = it) } },
            )
        }
        SettingsItem.SILENCE_ON_RECONNECT -> Padded {
            SwitchSetting(
                tag = item.tag,
                title = R.string.setting_silence_on_reconnect_title,
                description = R.string.setting_silence_on_reconnect_text,
                checked = settings.silenceAlarmOnReconnect,
                default = default.silenceAlarmOnReconnect,
                onChange = { onChange { current -> current.copy(silenceAlarmOnReconnect = it) } },
            )
        }
        SettingsItem.RAMP -> Padded {
            val rampSpec = SettingsSpec.alarmRampSeconds
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                SwitchSetting(
                    tag = item.tag,
                    title = R.string.setting_ramp_title,
                    description = R.string.setting_ramp_text,
                    checked = settings.alarmRampSeconds != null,
                    default = rampSpec.default != null,
                    onChange = { on -> onChange { current -> current.copy(alarmRampSeconds = if (on) rampSpec.default else null) } },
                )
                settings.alarmRampSeconds?.let { seconds ->
                    NumberSetting(
                        tag = "settings_ramp_seconds",
                        title = R.string.setting_ramp_seconds_title,
                        description = null,
                        unit = SettingUnit.SECONDS,
                        value = seconds,
                        default = rampSpec.default ?: rampSpec.min,
                        min = rampSpec.min,
                        max = rampSpec.max,
                        warning = R.string.setting_ramp_warning.takeIf { seconds > (rampSpec.default ?: rampSpec.min) },
                        onChange = { onChange { current -> current.copy(alarmRampSeconds = it) } },
                    )
                }
            }
        }
        SettingsItem.REPEAT -> Padded {
            NumberSetting(
                tag = item.tag,
                title = R.string.setting_repeat_title,
                description = R.string.setting_repeat_text,
                unit = SettingUnit.MINUTES,
                value = settings.alarmRepeatMinutes,
                default = SettingsSpec.alarmRepeatMinutes.default,
                min = SettingsSpec.alarmRepeatMinutes.min,
                max = SettingsSpec.alarmRepeatMinutes.max,
                warning = R.string.setting_repeat_warning
                    .takeIf { settings.alarmRepeatMinutes > SettingsSpec.alarmRepeatMinutes.default },
                onChange = { onChange { current -> current.copy(alarmRepeatMinutes = it) } },
            )
        }
        SettingsItem.RECONNECT_DELAY -> Padded {
            NumberSetting(
                tag = item.tag,
                title = R.string.setting_reconnect_delay_title,
                description = R.string.setting_reconnect_delay_text,
                unit = SettingUnit.SECONDS,
                value = settings.maxReconnectDelaySeconds,
                default = SettingsSpec.maxReconnectDelaySeconds.default,
                min = SettingsSpec.maxReconnectDelaySeconds.min,
                max = SettingsSpec.maxReconnectDelaySeconds.max,
                warning = R.string.setting_reconnect_delay_warning
                    .takeIf { settings.maxReconnectDelaySeconds > SettingsSpec.maxReconnectDelaySeconds.default },
                onChange = { onChange { current -> current.copy(maxReconnectDelaySeconds = it) } },
            )
        }
        SettingsItem.CALL_QUIETER -> Padded {
            SwitchSetting(
                tag = item.tag,
                title = R.string.setting_call_quieter_title,
                description = R.string.setting_call_quieter_text,
                checked = settings.callBehavior == CallBehavior.DUCK,
                default = default.callBehavior == CallBehavior.DUCK,
                onChange = { on ->
                    onChange { current -> current.copy(callBehavior = if (on) CallBehavior.DUCK else CallBehavior.PAUSE_AND_RESUME) }
                },
            )
        }
        SettingsItem.NOISE_VIBRATION -> Padded {
            NoiseVibrationSetting(
                value = settings.noiseVibration,
                default = default.noiseVibration,
                onChange = { choice -> onChange { current -> current.copy(noiseVibration = choice) } },
            )
        }
        SettingsItem.SILENCE_HINT -> Padded {
            val hintSpec = SettingsSpec.silenceHintMinutes
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                SwitchSetting(
                    tag = item.tag,
                    title = R.string.setting_silence_hint_title,
                    description = R.string.setting_silence_hint_text,
                    checked = settings.silenceHintMinutes != null,
                    default = hintSpec.default != null,
                    onChange = { on -> onChange { current -> current.copy(silenceHintMinutes = if (on) hintSpec.default else null) } },
                )
                settings.silenceHintMinutes?.let { minutes ->
                    NumberSetting(
                        tag = "settings_silence_hint_minutes",
                        title = R.string.setting_silence_hint_minutes_title,
                        description = null,
                        unit = SettingUnit.MINUTES,
                        value = minutes,
                        default = hintSpec.default ?: hintSpec.min,
                        min = hintSpec.min,
                        max = hintSpec.max,
                        warning = null,
                        onChange = { onChange { current -> current.copy(silenceHintMinutes = it) } },
                    )
                }
            }
        }
        SettingsItem.BATTERY_WARNING -> Padded {
            val batterySpec = SettingsSpec.lowBatteryPercent
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                SwitchSetting(
                    tag = item.tag,
                    title = R.string.setting_battery_warning_title,
                    description = R.string.setting_battery_warning_text,
                    checked = settings.lowBatteryPercent != null,
                    default = batterySpec.default != null,
                    warning = R.string.setting_battery_warning_off.takeIf { settings.lowBatteryPercent == null },
                    onChange = { on -> onChange { current -> current.copy(lowBatteryPercent = if (on) batterySpec.default else null) } },
                )
                settings.lowBatteryPercent?.let { percent ->
                    NumberSetting(
                        tag = "settings_battery_warning_percent",
                        title = R.string.setting_battery_warning_percent_title,
                        description = null,
                        unit = SettingUnit.PERCENT,
                        value = percent,
                        default = batterySpec.default ?: batterySpec.min,
                        min = batterySpec.min,
                        max = batterySpec.max,
                        warning = R.string.setting_battery_warning_lowered
                            .takeIf { percent < (batterySpec.default ?: batterySpec.min) },
                        onChange = { onChange { current -> current.copy(lowBatteryPercent = it) } },
                    )
                }
            }
        }
        SettingsItem.ALARM_VOLUME_WARNING -> Padded {
            SwitchSetting(
                tag = item.tag,
                title = R.string.setting_alarm_volume_warning_title,
                description = R.string.setting_alarm_volume_warning_text,
                checked = settings.warnOnLowAlarmVolume,
                default = default.warnOnLowAlarmVolume,
                warning = R.string.setting_alarm_volume_warning_off.takeIf { !settings.warnOnLowAlarmVolume },
                onChange = { onChange { current -> current.copy(warnOnLowAlarmVolume = it) } },
            )
        }
        SettingsItem.VOLUME_WARNING -> Padded {
            val volumeSpec = SettingsSpec.lowMediaVolumePercent
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                SwitchSetting(
                    tag = item.tag,
                    title = R.string.setting_volume_warning_title,
                    description = R.string.setting_volume_warning_text,
                    checked = settings.lowMediaVolumePercent != null,
                    default = volumeSpec.default != null,
                    warning = R.string.setting_volume_warning_off.takeIf { settings.lowMediaVolumePercent == null },
                    onChange = { on -> onChange { current -> current.copy(lowMediaVolumePercent = if (on) volumeSpec.default else null) } },
                )
                settings.lowMediaVolumePercent?.let { percent ->
                    NumberSetting(
                        tag = "settings_volume_warning_percent",
                        title = R.string.setting_volume_warning_percent_title,
                        description = null,
                        unit = SettingUnit.PERCENT,
                        value = percent,
                        default = volumeSpec.default ?: volumeSpec.min,
                        min = volumeSpec.min,
                        max = volumeSpec.max,
                        warning = null,
                        onChange = { onChange { current -> current.copy(lowMediaVolumePercent = it) } },
                    )
                }
            }
        }
        SettingsItem.BLUETOOTH_WARNING -> Padded {
            SwitchSetting(
                tag = item.tag,
                title = R.string.setting_bluetooth_warning_title,
                description = R.string.setting_bluetooth_warning_text,
                checked = settings.warnOnBluetoothOutput,
                default = default.warnOnBluetoothOutput,
                warning = R.string.setting_bluetooth_warning_off.takeIf { !settings.warnOnBluetoothOutput },
                onChange = { onChange { current -> current.copy(warnOnBluetoothOutput = it) } },
            )
        }
        SettingsItem.THEME -> Padded {
            SwitchSetting(
                tag = item.tag,
                title = R.string.setting_theme_title,
                description = R.string.setting_theme_text,
                checked = settings.theme == Theme.FOLLOW_SYSTEM,
                default = default.theme == Theme.FOLLOW_SYSTEM,
                onChange = { on -> onChange { current -> current.copy(theme = if (on) Theme.FOLLOW_SYSTEM else Theme.DARK) } },
            )
        }
        SettingsItem.KEEP_SCREEN_ON -> Padded {
            SwitchSetting(
                tag = item.tag,
                title = R.string.setting_keep_screen_on_title,
                description = R.string.setting_keep_screen_on_text,
                checked = settings.keepScreenOnWithVideo,
                default = default.keepScreenOnWithVideo,
                onChange = { onChange { current -> current.copy(keepScreenOnWithVideo = it) } },
            )
        }
        // F8a, issue #242: what the window costs, before it is switched on. Where the phone has no
        // picture-in-picture it cannot be switched on; where Android forbids it for the app, it can,
        // and the line below says why nothing happens until Android allows it.
        SettingsItem.PICTURE_IN_PICTURE -> Padded {
            val support = rows.pictureInPictureSupport
            SwitchSetting(
                tag = item.tag,
                title = R.string.setting_pip_title,
                description = R.string.setting_pip_text,
                // A phone without the window shows it off, also when a file from another phone
                // brought it in as on: it does nothing here, and it could not be switched off.
                checked = settings.pictureInPicture && support != PictureInPictureSupport.NOT_ON_THIS_PHONE,
                default = default.pictureInPicture,
                warning = when (support) {
                    PictureInPictureSupport.NOT_ON_THIS_PHONE -> R.string.setting_pip_not_on_this_phone
                    PictureInPictureSupport.OFF_IN_ANDROID -> R.string.setting_pip_off_in_android
                    PictureInPictureSupport.AVAILABLE -> null
                },
                enabled = support != PictureInPictureSupport.NOT_ON_THIS_PHONE,
                onChange = { onChange { current -> current.copy(pictureInPicture = it) } },
            )
        }
        SettingsItem.LEVEL_IN_NOTIFICATION -> Padded {
            SwitchSetting(
                tag = item.tag,
                title = R.string.setting_level_notification_title,
                description = R.string.setting_level_notification_text,
                checked = settings.levelInNotification,
                default = default.levelInNotification,
                onChange = { onChange { current -> current.copy(levelInNotification = it) } },
            )
        }
        // F11a: what the picture shows, where, and what it costs, before it is switched on.
        SettingsItem.NOTIFICATION_PICTURE -> Padded {
            SwitchSetting(
                tag = item.tag,
                title = R.string.setting_notification_picture_title,
                description = R.string.setting_notification_picture_text,
                checked = settings.notificationPicture,
                default = default.notificationPicture,
                warning = R.string.setting_notification_picture_warning.takeIf { settings.notificationPicture },
                onChange = { onChange { current -> current.copy(notificationPicture = it) } },
            )
        }
        // Only with the picture on; it keeps its value while that is off.
        SettingsItem.PICTURE_LOCK_SCREEN -> Padded {
            SwitchSetting(
                tag = item.tag,
                title = R.string.setting_picture_lock_screen_title,
                description = R.string.setting_picture_lock_screen_text,
                checked = settings.pictureOnLockScreen,
                default = default.pictureOnLockScreen,
                warning = R.string.setting_picture_lock_screen_warning
                    .takeIf { settings.notificationPicture && settings.pictureOnLockScreen },
                enabled = settings.notificationPicture,
                onChange = { onChange { current -> current.copy(pictureOnLockScreen = it) } },
            )
        }
        // Issue #241: likewise only with the picture on.
        SettingsItem.PICTURE_ZOOM -> Padded {
            SwitchSetting(
                tag = item.tag,
                title = R.string.setting_picture_zoom_title,
                description = R.string.setting_picture_zoom_text,
                checked = settings.pictureFollowsZoom,
                default = default.pictureFollowsZoom,
                enabled = settings.notificationPicture,
                onChange = { onChange { current -> current.copy(pictureFollowsZoom = it) } },
            )
        }
        SettingsItem.START_AFTER_RESTART -> Padded {
            SwitchSetting(
                tag = item.tag,
                title = R.string.setting_start_after_restart_title,
                description = R.string.setting_start_after_restart_text,
                checked = settings.startAfterBoot,
                default = default.startAfterBoot,
                onChange = { onChange { current -> current.copy(startAfterBoot = it) } },
            )
        }
        // N4a, issue #131: on only after the confirmation; off at once. Unlike the other settings it
        // holds for a running monitoring as well, from its next connection attempt (S3).
        SettingsItem.VPN_OVER_MOBILE_DATA -> Padded {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SwitchSetting(
                    tag = item.tag,
                    title = R.string.setting_vpn_mobile_title,
                    description = R.string.setting_vpn_mobile_text,
                    checked = settings.vpnOverMobileData,
                    default = default.vpnOverMobileData,
                    warning = R.string.setting_vpn_mobile_warning.takeIf { settings.vpnOverMobileData },
                    onChange = { on ->
                        if (on) rows.onAskVpnOverMobileData() else onChange { current -> current.copy(vpnOverMobileData = false) }
                    },
                )
                if (rows.monitoring) {
                    Text(
                        stringResource(R.string.setting_vpn_mobile_running),
                        style = MaterialTheme.typography.bodySmall,
                        color = NapTheme.extended.warning,
                        modifier = Modifier.testTag("settings_vpn_mobile_running"),
                    )
                }
            }
        }
        // Issue #142: the log, and what can be done with it. N4: what it holds is said first.
        SettingsItem.LOG_VIEW -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Padded { Text(stringResource(R.string.settings_log_hint), style = MaterialTheme.typography.bodyMedium) }
            ActionRow(title = stringResource(item.title), text = null, tag = item.tag, onClick = rows.onOpenLog, icon = R.drawable.ic_visibility)
        }
        SettingsItem.LOG_SHARE -> LogActionRow(item, rows, R.string.settings_log_share_text, R.drawable.ic_open_in_new, rows.onShareLogFile)
        SettingsItem.LOG_SAVE -> LogActionRow(item, rows, R.string.settings_log_save_text, R.drawable.ic_file_download, rows.onSaveLogFile)
        SettingsItem.LOG_CLEAR -> LogActionRow(item, rows, R.string.settings_log_clear_text, R.drawable.ic_close, rows.onClearLog)
        SettingsItem.SHARE_LOG -> ShareLogRow(tag = item.tag)
        // Section 14.3, "Diagnose-Log".
        SettingsItem.DIAGNOSTIC_LOG -> Padded {
            SwitchSetting(
                tag = item.tag,
                title = R.string.setting_diagnostic_log_title,
                description = R.string.setting_diagnostic_log_text,
                checked = settings.diagnosticLog,
                default = default.diagnosticLog,
                onChange = { onChange { current -> current.copy(diagnosticLog = it) } },
            )
        }
        // F5a, issue #140: the kill switch of the RTP wrap guard, read by the service at each connect.
        // Not a stored setting: it is on again with each start of the app.
        SettingsItem.RTP_WRAP_GUARD -> Padded {
            var on by remember { mutableStateOf(MonitorMode.rtpWrapGuard) }
            SwitchSetting(
                tag = item.tag,
                title = R.string.setting_rtp_wrap_guard_title,
                description = R.string.setting_rtp_wrap_guard_text,
                checked = on,
                default = true,
                onChange = {
                    on = it
                    MonitorMode.rtpWrapGuard = it
                },
            )
        }
        // F5b, issue #150: the kill switch of the renewal after 12 hours, read by the service at each
        // tick. Not a stored setting: it is on again with each start of the app.
        SettingsItem.SESSION_RENEWAL -> Padded {
            var on by remember { mutableStateOf(MonitorMode.sessionRenewal) }
            SwitchSetting(
                tag = item.tag,
                title = R.string.setting_session_renewal_title,
                description = R.string.setting_session_renewal_text,
                checked = on,
                default = true,
                onChange = {
                    on = it
                    MonitorMode.sessionRenewal = it
                },
            )
        }
        // S7: settings and cameras as a file, without passwords.
        SettingsItem.EXPORT -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Padded { Text(stringResource(R.string.settings_file_hint), style = MaterialTheme.typography.bodyMedium) }
            ActionRow(title = stringResource(item.title), text = null, tag = item.tag, onClick = rows.onExport, icon = R.drawable.ic_file_download)
        }
        SettingsItem.IMPORT -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // The service works with the stored camera while it runs.
            ActionRow(
                title = stringResource(item.title),
                text = null,
                tag = item.tag,
                onClick = rows.onImport,
                enabled = !rows.monitoring,
                icon = R.drawable.ic_file_upload,
            )
            if (rows.monitoring) {
                Padded { Text(stringResource(R.string.settings_file_not_while_monitoring), style = MaterialTheme.typography.bodySmall) }
            }
            rows.fileNote?.let { note -> Padded { FileNoteText(note, rows.fileNoteNames, rows.fileNoteDetail) } }
        }
        // Greyed while there is nothing to reset, and then says why.
        SettingsItem.RESET_ALL -> ActionRow(
            title = stringResource(item.title),
            text = stringResource(R.string.settings_reset_text) +
                if (settings == default) "\n" + stringResource(R.string.settings_reset_at_default) else "",
            tag = item.tag,
            onClick = rows.onResetAll,
            enabled = settings != default,
            icon = R.drawable.ic_restart,
        )
        SettingsItem.SHOW_SETUP -> ActionRow(
            title = stringResource(item.title),
            text = stringResource(R.string.settings_setup_text),
            tag = item.tag,
            onClick = rows.onShowSetup,
            icon = R.drawable.ic_replay,
        )
        SettingsItem.SAFETY_NOTE -> ActionRow(
            title = stringResource(item.title),
            text = null,
            tag = item.tag,
            onClick = rows.onSafetyNote,
            icon = R.drawable.ic_shield,
        )
        SettingsItem.PRIVACY_POLICY -> BrowserRow(item, rows, R.string.url_privacy_policy, R.drawable.ic_lock)
        SettingsItem.LEGAL_NOTICE -> BrowserRow(item, rows, R.string.url_legal_notice, R.drawable.ic_info)
        // O2b: a page in the app, not the browser; nothing on it goes online (N4).
        SettingsItem.LICENCES -> ActionRow(
            title = stringResource(item.title),
            text = stringResource(R.string.settings_licences_text),
            tag = item.tag,
            onClick = rows.onOpenLicences,
            icon = R.drawable.ic_info,
        )
    }
}

/**
 * G6: a page of the project site, in the language of the app. The app never loads it itself (N4):
 * the address goes to the browser of the phone, and the row says so. Without an app for web pages
 * the address stands under the row as text, to be typed or copied elsewhere.
 */
@Composable
private fun BrowserRow(item: SettingsItem, rows: Rows, url: Int, icon: Int) {
    val context = LocalContext.current
    val address = stringResource(url)
    var noBrowser by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        ActionRow(
            title = stringResource(item.title),
            text = stringResource(R.string.settings_opens_in_browser),
            tag = item.tag,
            onClick = {
                if (!rows.leaving) {
                    // In a task of its own, so that the browser does not stand in the task of the app.
                    val view = Intent(Intent.ACTION_VIEW, Uri.parse(address))
                        .addCategory(Intent.CATEGORY_BROWSABLE)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    // No <queries> needed: startActivity does not depend on package visibility. No
                    // browser, or one Android does not let us start: the address is shown instead,
                    // and nothing that goes wrong here ends the app or the monitoring with it.
                    noBrowser = runCatching { context.startActivity(view) }
                        .onFailure { DiagnosticLog.add("Settings", "${item.name.lowercase()} not shown in a browser: ${it.javaClass.simpleName}") }
                        .isFailure
                }
            },
            icon = icon,
            trailing = R.drawable.ic_open_in_new,
            onClickLabel = stringResource(R.string.settings_open_in_browser),
        )
        if (noBrowser) {
            Padded {
                SelectionContainer {
                    Text(
                        stringResource(R.string.settings_no_browser, address),
                        style = MaterialTheme.typography.bodySmall,
                        // Nothing opened and this is the only answer; TalkBack reads it.
                        modifier = Modifier
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag(item.tag + "_note"),
                    )
                }
            }
        }
    }
}

/** S7: what the last saving or reading of a settings file did. */
@Composable
private fun FileNoteText(note: FileNote, names: String, detail: FileNoteDetail) {
    // Issue #250: what reading several cameras did, after what was read.
    val read = stringResource(R.string.settings_file_read)
    val cameras = if (detail.read.isEmpty()) "" else " " + stringResource(R.string.settings_file_cameras_read, detail.read)
    val passwords = if (detail.withoutPassword.isEmpty()) "" else " " + stringResource(R.string.settings_file_passwords, detail.withoutPassword)
    val overLimit = if (detail.overLimit.isEmpty()) "" else " " + stringResource(R.string.settings_file_over_limit, CameraList.MAX, detail.overLimit)
    val someFailed = if (detail.someFailed) " " + stringResource(R.string.settings_file_some_failed) else ""
    val text = when (note) {
        FileNote.SAVED -> stringResource(R.string.settings_file_saved)
        FileNote.SAVED_SOME_LEFT_OUT ->
            stringResource(R.string.settings_file_saved) + " " + stringResource(R.string.settings_file_left_out, names)
        FileNote.NOT_SAVED -> stringResource(R.string.settings_file_not_saved)
        FileNote.NOT_READ -> stringResource(R.string.settings_file_not_read)
        FileNote.NOT_WHILE_MONITORING -> stringResource(R.string.settings_file_not_while_monitoring)
        FileNote.CAMERA_FAILED -> stringResource(R.string.settings_file_camera_failed) + overLimit
        FileNote.READ -> read + cameras + passwords + overLimit + someFailed
        FileNote.READ_CAMERA ->
            read + cameras + " " + stringResource(R.string.settings_file_camera, names) + passwords + overLimit + someFailed
        FileNote.READ_CAMERA_WITHOUT_PASSWORD ->
            read + cameras + " " + stringResource(R.string.settings_file_camera, names) +
                " " + stringResource(R.string.settings_file_password) + passwords + overLimit + someFailed
    }
    Text(
        text,
        color = if (note.failed) NapTheme.extended.warning else MaterialTheme.colorScheme.onSurface,
        // The file picker closes and this is the only answer; TalkBack reads it.
        modifier = Modifier
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag("settings_file_note"),
    )
}

/** Issue #142: what the last action on the log did, and under which row it says so. */
@Immutable
private data class LogNote(val item: SettingsItem, val text: Int)

/** Issue #142: a row that does something with the log, and under it what that did. */
@Composable
private fun LogActionRow(item: SettingsItem, rows: Rows, text: Int, icon: Int, onClick: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        ActionRow(title = stringResource(item.title), text = stringResource(text), tag = item.tag, onClick = onClick, icon = icon)
        rows.logNote?.takeIf { it.item == item }?.let { note ->
            Padded {
                Text(
                    stringResource(note.text),
                    style = MaterialTheme.typography.bodySmall,
                    // The picker or the dialog closes and this is the only answer; TalkBack reads it.
                    modifier = Modifier
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag(item.tag + "_note"),
                )
            }
        }
    }
}

/**
 * N4: the newest part of the log as text, to paste somewhere. The text goes to the share sheet of
 * Android; where it goes from there is the choice of the user. Credentials were removed where they
 * were recognised (F4). The whole log goes as a file (issue #142).
 */
@Composable
private fun ShareLogRow(tag: String) {
    val context = LocalContext.current
    val subject = stringResource(R.string.setting_diagnostic_log_subject)
    var note by remember { mutableStateOf<Int?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        ActionRow(
            title = stringResource(SettingsItem.SHARE_LOG.title),
            text = stringResource(R.string.settings_share_log_text),
            tag = tag,
            onClick = {
                // Limited to what Android passes between apps in one piece.
                val text = DiagnosticLog.sharedText()
                note = if (text.isEmpty()) {
                    R.string.setting_diagnostic_log_empty
                } else {
                    val send = Intent(Intent.ACTION_SEND)
                        .setType("text/plain")
                        .putExtra(Intent.EXTRA_SUBJECT, subject)
                        .putExtra(Intent.EXTRA_TEXT, text)
                    val shown = runCatching { context.startActivity(Intent.createChooser(send, null)) }.isSuccess
                    R.string.setting_diagnostic_log_not_shared.takeIf { !shown }
                }
            },
        )
        note?.let {
            Padded {
                // UI review O4: said by TalkBack when it appears, as the notes beside it.
                Text(
                    stringResource(it),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag("settings_share_log_note"),
                )
            }
        }
    }
}

/** The values a category names under its title on the list, the most important first. */
@Composable
private fun summary(
    category: SettingsCategory,
    settings: AppSettings,
    pictureInPictureSupport: PictureInPictureSupport = PictureInPictureSupport.AVAILABLE,
): String {
    val parts = when (category) {
        SettingsCategory.ALARM -> listOfNotNull(
            stringResource(R.string.settings_summary_grace, settings.gracePeriodSeconds),
            stringResource(if (settings.alarmSoundUri == null) R.string.settings_summary_sound_phone else R.string.settings_summary_sound_own),
            stringResource(if (settings.alarmVibration) R.string.settings_summary_vibration_on else R.string.settings_summary_vibration_off),
            stringResource(R.string.settings_summary_full_volume).takeIf { settings.alarmVolume == AlarmVolume.ALWAYS_MAXIMUM },
        )
        SettingsCategory.SOUND -> listOf(
            stringResource(
                if (settings.callBehavior == CallBehavior.DUCK) R.string.settings_summary_calls_quieter else R.string.settings_summary_calls_pause,
            ),
            stringResource(
                when (settings.noiseVibration) {
                    NoiseVibration.ALWAYS -> R.string.settings_summary_noise_always
                    NoiseVibration.WHEN_INAUDIBLE -> R.string.settings_summary_noise_inaudible
                    NoiseVibration.NEVER -> R.string.settings_summary_noise_never
                },
            ),
            settings.silenceHintMinutes?.let { stringResource(R.string.settings_summary_silence_hint, it) }
                ?: stringResource(R.string.settings_summary_silence_hint_off),
        )
        SettingsCategory.WARNINGS -> listOfNotNull(
            settings.lowBatteryPercent?.let { stringResource(R.string.settings_summary_battery, it) }
                ?: stringResource(R.string.settings_summary_battery_off),
            // S5: a warning that is off is named, so that it shows on the list.
            stringResource(if (settings.warnOnLowAlarmVolume) R.string.settings_summary_alarm_volume else R.string.settings_summary_alarm_volume_off),
            stringResource(if (settings.lowMediaVolumePercent != null) R.string.settings_summary_media_volume else R.string.settings_summary_media_volume_off),
            stringResource(if (settings.warnOnBluetoothOutput) R.string.settings_summary_bluetooth else R.string.settings_summary_bluetooth_off),
        )
        SettingsCategory.DISPLAY -> listOfNotNull(
            stringResource(if (settings.theme == Theme.FOLLOW_SYSTEM) R.string.settings_summary_follow_system else R.string.settings_summary_dark),
            stringResource(R.string.settings_summary_screen_on).takeIf { settings.keepScreenOnWithVideo },
            stringResource(R.string.settings_summary_pip)
                .takeIf { settings.pictureInPicture && pictureInPictureSupport != PictureInPictureSupport.NOT_ON_THIS_PHONE },
            stringResource(R.string.settings_summary_picture).takeIf { settings.notificationPicture },
            stringResource(R.string.settings_summary_restart).takeIf { settings.startAfterBoot },
        )
        SettingsCategory.CONNECTION -> listOf(
            stringResource(if (settings.vpnOverMobileData) R.string.settings_summary_vpn_mobile else R.string.settings_summary_wifi_only),
        )
        SettingsCategory.DIAGNOSTICS -> listOf(
            stringResource(if (settings.diagnosticLog) R.string.settings_summary_detailed_log else R.string.settings_summary_short_log),
            stringResource(R.string.settings_summary_log),
        )
        SettingsCategory.FILE -> listOf(stringResource(R.string.settings_summary_file))
    }
    return parts.joinToString(" · ")
}

val SettingsCategory.title: Int
    get() = when (this) {
        SettingsCategory.ALARM -> R.string.settings_group_alarm
        SettingsCategory.SOUND -> R.string.settings_group_sound
        SettingsCategory.WARNINGS -> R.string.settings_group_warnings
        SettingsCategory.DISPLAY -> R.string.settings_group_display
        SettingsCategory.CONNECTION -> R.string.settings_group_connection
        SettingsCategory.DIAGNOSTICS -> R.string.settings_group_diagnostics
        SettingsCategory.FILE -> R.string.settings_group_file
    }

private val SettingsCategory.icon: Int
    get() = when (this) {
        SettingsCategory.ALARM -> R.drawable.ic_alarm_bell
        SettingsCategory.SOUND -> R.drawable.ic_call
        SettingsCategory.WARNINGS -> R.drawable.ic_warning
        SettingsCategory.DISPLAY -> R.drawable.ic_dark_mode
        SettingsCategory.CONNECTION -> R.drawable.ic_wifi
        SettingsCategory.DIAGNOSTICS -> R.drawable.ic_bug_report
        SettingsCategory.FILE -> R.drawable.ic_save_file
    }

/** The test tag of the row of a category on the list. */
val SettingsCategory.tag: String get() = "settings_group_" + name.lowercase()

/** The title a row shows; the search finds it by these words. */
val SettingsItem.title: Int
    get() = when (this) {
        SettingsItem.GRACE -> R.string.setting_grace_title
        SettingsItem.ALARM_SOUND -> R.string.setting_alarm_sound_title
        SettingsItem.VIBRATION -> R.string.setting_vibration_title
        SettingsItem.ALARM_MAXIMUM -> R.string.setting_alarm_maximum_title
        SettingsItem.TEST_ALARM -> R.string.action_start_test_alarm
        SettingsItem.DETECTION -> R.string.setting_detection_title
        SettingsItem.SILENCE_ON_RECONNECT -> R.string.setting_silence_on_reconnect_title
        SettingsItem.RAMP -> R.string.setting_ramp_title
        SettingsItem.REPEAT -> R.string.setting_repeat_title
        SettingsItem.RECONNECT_DELAY -> R.string.setting_reconnect_delay_title
        SettingsItem.CALL_QUIETER -> R.string.setting_call_quieter_title
        SettingsItem.NOISE_VIBRATION -> R.string.setting_noise_vibration_title
        SettingsItem.SILENCE_HINT -> R.string.setting_silence_hint_title
        SettingsItem.BATTERY_WARNING -> R.string.setting_battery_warning_title
        SettingsItem.ALARM_VOLUME_WARNING -> R.string.setting_alarm_volume_warning_title
        SettingsItem.VOLUME_WARNING -> R.string.setting_volume_warning_title
        SettingsItem.BLUETOOTH_WARNING -> R.string.setting_bluetooth_warning_title
        SettingsItem.THEME -> R.string.setting_theme_title
        SettingsItem.KEEP_SCREEN_ON -> R.string.setting_keep_screen_on_title
        SettingsItem.PICTURE_IN_PICTURE -> R.string.setting_pip_title
        SettingsItem.LEVEL_IN_NOTIFICATION -> R.string.setting_level_notification_title
        SettingsItem.NOTIFICATION_PICTURE -> R.string.setting_notification_picture_title
        SettingsItem.PICTURE_LOCK_SCREEN -> R.string.setting_picture_lock_screen_title
        SettingsItem.PICTURE_ZOOM -> R.string.setting_picture_zoom_title
        SettingsItem.START_AFTER_RESTART -> R.string.setting_start_after_restart_title
        SettingsItem.VPN_OVER_MOBILE_DATA -> R.string.setting_vpn_mobile_title
        SettingsItem.LOG_VIEW -> R.string.action_show_log
        SettingsItem.LOG_SHARE -> R.string.action_share_log_file
        SettingsItem.LOG_SAVE -> R.string.action_save_log_file
        SettingsItem.LOG_CLEAR -> R.string.action_clear_log
        SettingsItem.SHARE_LOG -> R.string.action_share_log
        SettingsItem.DIAGNOSTIC_LOG -> R.string.setting_diagnostic_log_title
        SettingsItem.RTP_WRAP_GUARD -> R.string.setting_rtp_wrap_guard_title
        SettingsItem.SESSION_RENEWAL -> R.string.setting_session_renewal_title
        SettingsItem.EXPORT -> R.string.action_save_settings_file
        SettingsItem.IMPORT -> R.string.action_read_settings_file
        SettingsItem.RESET_ALL -> R.string.action_reset_all
        SettingsItem.SHOW_SETUP -> R.string.action_show_setup
        SettingsItem.SAFETY_NOTE -> R.string.action_safety_note
        SettingsItem.PRIVACY_POLICY -> R.string.action_privacy_policy
        SettingsItem.LEGAL_NOTICE -> R.string.action_legal_notice
        SettingsItem.LICENCES -> R.string.action_licences
    }

/** The other texts a row shows under its title. */
val SettingsItem.texts: List<Int>
    get() = when (this) {
        SettingsItem.GRACE -> listOf(R.string.setting_grace_text)
        SettingsItem.ALARM_SOUND -> listOf(R.string.setting_alarm_sound_text)
        SettingsItem.VIBRATION -> listOf(R.string.setting_vibration_text)
        SettingsItem.ALARM_MAXIMUM -> listOf(R.string.setting_alarm_maximum_text)
        SettingsItem.TEST_ALARM -> emptyList()
        SettingsItem.DETECTION -> listOf(R.string.setting_detection_text)
        SettingsItem.SILENCE_ON_RECONNECT -> listOf(R.string.setting_silence_on_reconnect_text)
        SettingsItem.RAMP -> listOf(R.string.setting_ramp_text, R.string.setting_ramp_seconds_title)
        SettingsItem.REPEAT -> listOf(R.string.setting_repeat_text)
        SettingsItem.RECONNECT_DELAY -> listOf(R.string.setting_reconnect_delay_text)
        SettingsItem.CALL_QUIETER -> listOf(R.string.setting_call_quieter_text)
        SettingsItem.NOISE_VIBRATION -> listOf(
            R.string.setting_noise_vibration_text,
            R.string.setting_noise_vibration_always,
            R.string.setting_noise_vibration_inaudible,
            R.string.setting_noise_vibration_never,
        )
        SettingsItem.SILENCE_HINT -> listOf(R.string.setting_silence_hint_text, R.string.setting_silence_hint_minutes_title)
        SettingsItem.BATTERY_WARNING -> listOf(R.string.setting_battery_warning_text, R.string.setting_battery_warning_percent_title)
        SettingsItem.ALARM_VOLUME_WARNING -> listOf(R.string.setting_alarm_volume_warning_text)
        SettingsItem.VOLUME_WARNING -> listOf(R.string.setting_volume_warning_text, R.string.setting_volume_warning_percent_title)
        SettingsItem.BLUETOOTH_WARNING -> listOf(R.string.setting_bluetooth_warning_text)
        SettingsItem.THEME -> listOf(R.string.setting_theme_text)
        SettingsItem.KEEP_SCREEN_ON -> listOf(R.string.setting_keep_screen_on_text)
        SettingsItem.PICTURE_IN_PICTURE -> listOf(R.string.setting_pip_text)
        SettingsItem.LEVEL_IN_NOTIFICATION -> listOf(R.string.setting_level_notification_text)
        SettingsItem.NOTIFICATION_PICTURE -> listOf(R.string.setting_notification_picture_text)
        SettingsItem.PICTURE_LOCK_SCREEN -> listOf(R.string.setting_picture_lock_screen_text)
        SettingsItem.PICTURE_ZOOM -> listOf(R.string.setting_picture_zoom_text)
        SettingsItem.START_AFTER_RESTART -> listOf(R.string.setting_start_after_restart_text)
        SettingsItem.VPN_OVER_MOBILE_DATA -> listOf(R.string.setting_vpn_mobile_text, R.string.setting_vpn_mobile_confirm_title)
        SettingsItem.LOG_VIEW -> listOf(R.string.settings_log_hint)
        SettingsItem.LOG_SHARE -> listOf(R.string.settings_log_share_text)
        SettingsItem.LOG_SAVE -> listOf(R.string.settings_log_save_text)
        SettingsItem.LOG_CLEAR -> listOf(R.string.settings_log_clear_text)
        SettingsItem.SHARE_LOG -> listOf(R.string.settings_share_log_text)
        SettingsItem.DIAGNOSTIC_LOG -> listOf(R.string.setting_diagnostic_log_text)
        SettingsItem.RTP_WRAP_GUARD -> listOf(R.string.setting_rtp_wrap_guard_text)
        SettingsItem.SESSION_RENEWAL -> listOf(R.string.setting_session_renewal_text)
        SettingsItem.EXPORT -> listOf(R.string.settings_file_title, R.string.settings_file_hint)
        SettingsItem.IMPORT -> listOf(R.string.settings_file_title, R.string.settings_file_hint)
        SettingsItem.RESET_ALL -> listOf(R.string.settings_reset_text)
        SettingsItem.SHOW_SETUP -> listOf(R.string.settings_setup_title, R.string.settings_setup_text)
        SettingsItem.SAFETY_NOTE -> emptyList()
        SettingsItem.PRIVACY_POLICY, SettingsItem.LEGAL_NOTICE -> listOf(R.string.settings_opens_in_browser)
        SettingsItem.LICENCES -> listOf(R.string.settings_licences_text)
    }

/** The test tag of a row; the parts of a row begin with it (for example `settings_ramp_seconds`). */
val SettingsItem.tag: String
    get() = when (this) {
        SettingsItem.THEME -> "settings_theme_system"
        SettingsItem.VPN_OVER_MOBILE_DATA -> "settings_vpn_mobile"
        else -> "settings_" + name.lowercase()
    }

private const val DISABLED_ALPHA = 0.38f

/** Issue #114: how long a row found by the search stays lit, and how much room it keeps above it. */
private const val LIT_MS = 1_500
private const val LIT_MARGIN_DP = 24

private const val EXPORT_FILE_NAME = "napreceiver-settings.txt"

/** Issue #142: how long after the share sheet was asked for a new tap on "Share log as file" waits. */
private const val SHARE_GUARD_MS = 1_500L

/**
 * Issue #250, S7: what reading a file with several cameras did besides, names joined for the text:
 * the cameras read (only where more than one was), those whose password is to be entered (where it
 * is not just the one camera in use), those not read because 20 are stored, and whether some
 * camera could not be stored.
 */
@Immutable
data class FileNoteDetail(
    val read: String = "",
    val withoutPassword: String = "",
    val overLimit: String = "",
    val someFailed: Boolean = false,
)

/** S7: what the last saving or reading of a settings file did. */
enum class FileNote(val failed: Boolean = false) {
    SAVED,
    SAVED_SOME_LEFT_OUT,
    NOT_SAVED(failed = true),
    NOT_READ(failed = true),
    NOT_WHILE_MONITORING(failed = true),
    CAMERA_FAILED(failed = true),
    READ,
    READ_CAMERA,
    READ_CAMERA_WITHOUT_PASSWORD,
}

/**
 * Section 14.2, "Alarmton": the sound of the alarm, chosen from the sounds of the phone with the
 * picker of the system. Without a choice the alarm sound set on the phone is used.
 */
@Composable
private fun AlarmSoundSetting(soundUri: String?, active: Boolean, onChange: (String?) -> Unit) {
    val context = LocalContext.current
    var notUsable by rememberSaveable { mutableStateOf(false) }
    val title by produceState<String?>(initialValue = null, soundUri) {
        value = soundUri?.let { uri ->
            withContext(Dispatchers.IO) {
                runCatching {
                    val tone = RingtoneManager.getRingtone(context, Uri.parse(uri))
                    // Asking for the name prepares a player; it is given back at once.
                    tone?.getTitle(context).also { tone?.stop() }
                }.getOrNull()
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val picked = runCatching {
            result.data?.let { IntentCompat.getParcelableExtra(it, RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java) }
        }.getOrNull() ?: return@rememberLauncherForActivityResult
        when {
            // "Default" in the picker means: whatever is set on the phone, also after it changes.
            picked == Settings.System.DEFAULT_ALARM_ALERT_URI -> {
                notUsable = false
                onChange(null)
            }
            // A sound the alarm would not play is not stored: the screen must not promise it.
            AlarmSound.isPlayable(picked.toString()) -> {
                notUsable = false
                onChange(picked.toString())
            }
            else -> notUsable = true
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.setting_alarm_sound_title), style = settingTitleStyle())
        Text(
            if (soundUri == null) stringResource(R.string.setting_alarm_sound_default) else title ?: stringResource(R.string.setting_alarm_sound_own),
            modifier = Modifier.testTag("settings_alarm_sound_value"),
        )
        Text(stringResource(R.string.setting_alarm_sound_text), style = MaterialTheme.typography.bodySmall)
        if (notUsable) {
            Text(
                stringResource(R.string.setting_alarm_sound_not_usable),
                color = NapTheme.extended.warning,
                modifier = Modifier.testTag("settings_alarm_sound_not_usable"),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(
                onClick = onClick@{
                    // A page that goes opens nothing more.
                    if (!active) return@onClick
                    val intent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                        .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
                        .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                        .putExtra(RingtoneManager.EXTRA_RINGTONE_DEFAULT_URI, Settings.System.DEFAULT_ALARM_ALERT_URI)
                        // S5: an alarm without a sound cannot be chosen.
                        .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
                        .putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, soundUri?.let(Uri::parse) ?: Settings.System.DEFAULT_ALARM_ALERT_URI)
                    // Not every phone has a picker for sounds.
                    notUsable = runCatching { picker.launch(intent) }.isFailure
                },
                modifier = Modifier.testTag("settings_alarm_sound"),
            ) {
                Text(stringResource(R.string.action_choose_alarm_sound))
            }
            if (soundUri != null) {
                TextButton(onClick = { onChange(null) }, modifier = Modifier.testTag("settings_alarm_sound_reset")) {
                    Text(stringResource(R.string.action_reset))
                }
            }
        }
    }
}

/** F33a: three choices, each with what it means in words. */
@Composable
private fun NoiseVibrationSetting(value: NoiseVibration, default: NoiseVibration, onChange: (NoiseVibration) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.selectableGroup()) {
        Text(stringResource(R.string.setting_noise_vibration_title), style = settingTitleStyle())
        Text(stringResource(R.string.setting_noise_vibration_text), style = MaterialTheme.typography.bodySmall)
        NoiseVibration.entries.forEach { choice ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .selectable(selected = value == choice, role = Role.RadioButton, onClick = { onChange(choice) })
                    .testTag("settings_noise_vibration_" + choice.name.lowercase()),
            ) {
                RadioButton(selected = value == choice, onClick = null)
                Text(stringResource(noiseVibrationLabel(choice)), modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp))
            }
        }
        if (value == NoiseVibration.NEVER) {
            Text(
                stringResource(R.string.setting_noise_vibration_warning),
                style = MaterialTheme.typography.bodySmall,
                color = NapTheme.extended.warning,
            )
        }
        DefaultLine(
            text = stringResource(R.string.setting_noise_vibration_default),
            isDefault = value == default,
            onReset = { onChange(default) },
        )
    }
}

private fun noiseVibrationLabel(choice: NoiseVibration): Int = when (choice) {
    NoiseVibration.ALWAYS -> R.string.setting_noise_vibration_always
    NoiseVibration.WHEN_INAUDIBLE -> R.string.setting_noise_vibration_inaudible
    NoiseVibration.NEVER -> R.string.setting_noise_vibration_never
}

@Composable
private fun SwitchSetting(
    tag: String,
    title: Int,
    description: Int,
    checked: Boolean,
    default: Boolean,
    onChange: (Boolean) -> Unit,
    warning: Int? = null,
    enabled: Boolean = true,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        // O11: title and switch are one element, so that TalkBack says which switch it is.
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
                .testTag(tag),
        ) {
            Text(stringResource(title), style = settingTitleStyle(), modifier = Modifier.weight(1f))
            Switch(checked = checked, onCheckedChange = null, enabled = enabled)
        }
        Text(stringResource(description), style = MaterialTheme.typography.bodySmall)
        warning?.let {
            Text(stringResource(it), style = MaterialTheme.typography.bodySmall, color = NapTheme.extended.warning)
        }
        DefaultLine(
            text = stringResource(if (default) R.string.value_on else R.string.value_off),
            isDefault = checked == default,
            onReset = { onChange(default) },
        )
    }
}

/**
 * The title of a setting on its page. Long words ("Verbindungsversuchen", "verbindingspogingen")
 * break at a syllable with a large font, by the rules of the language shown (screens check, #320).
 */
@Composable
private fun settingTitleStyle(): TextStyle = MaterialTheme.typography.titleSmall.copy(
    hyphens = Hyphens.Auto,
    localeList = LocaleList(LocalConfiguration.current.locales.toLanguageTags()),
)

/** The unit of a number setting: short on screen, spelled out for TalkBack. */
private enum class SettingUnit(val short: Int, val spoken: Int) {
    SECONDS(R.string.unit_seconds, R.plurals.spoken_seconds),
    MINUTES(R.string.unit_minutes, R.plurals.spoken_minutes),
    PERCENT(R.string.unit_percent, R.plurals.spoken_percent),
}

@Composable
private fun NumberSetting(
    tag: String,
    title: Int,
    description: Int?,
    unit: SettingUnit,
    value: Int,
    default: Int,
    min: Int,
    max: Int,
    warning: Int?,
    onChange: (Int) -> Unit,
) {
    // The slider moves freely; the setting changes when the finger lifts.
    var position by remember(value) { mutableFloatStateOf(value.toFloat()) }
    val name = stringResource(title)
    val shown = position.roundToInt()
    val spoken = pluralStringResource(unit.spoken, shown, shown)
    val less = stringResource(R.string.setting_less, name)
    val more = stringResource(R.string.setting_more, name)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(name, style = settingTitleStyle(), modifier = Modifier.weight(1f))
            Text(
                stringResource(unit.short, shown),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier
                    .testTag(tag + "_value")
                    // The slider says the value; read once is enough.
                    .clearAndSetSemantics { },
            )
        }
        description?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall) }
        // O11: a long range is hard to hit with a finger or with TalkBack's steps; the buttons
        // change the value by one.
        Row(verticalAlignment = Alignment.CenterVertically) {
            // From what is shown and at once, so that two quick taps count twice.
            fun step(by: Int) {
                val next = (position.roundToInt() + by).coerceIn(min, max)
                position = next.toFloat()
                onChange(next)
            }
            TextButton(
                onClick = { step(-1) },
                enabled = shown > min,
                modifier = Modifier
                    .semantics { contentDescription = less }
                    .testTag(tag + "_less"),
            ) {
                Text("−", style = MaterialTheme.typography.titleLarge, modifier = Modifier.clearAndSetSemantics { })
            }
            Slider(
                value = position,
                // Whole numbers only, so that the thumb always stands where the value is.
                onValueChange = { position = it.roundToInt().toFloat() },
                onValueChangeFinished = { onChange(position.roundToInt().coerceIn(min, max)) },
                valueRange = min.toFloat()..max.toFloat(),
                modifier = Modifier
                    .weight(1f)
                    .semantics {
                        contentDescription = name
                        stateDescription = spoken
                    }
                    .testTag(tag),
            )
            TextButton(
                onClick = { step(1) },
                enabled = shown < max,
                modifier = Modifier
                    .semantics { contentDescription = more }
                    .testTag(tag + "_more"),
            ) {
                Text("+", style = MaterialTheme.typography.titleLarge, modifier = Modifier.clearAndSetSemantics { })
            }
        }
        warning?.let {
            Text(stringResource(it), style = MaterialTheme.typography.bodySmall, color = NapTheme.extended.warning)
        }
        DefaultLine(
            text = stringResource(unit.short, default),
            isDefault = value == default,
            onReset = { onChange(default) },
        )
    }
}

/** S4: the default of a setting and the way back to it. */
@Composable
private fun DefaultLine(text: String, isDefault: Boolean, onReset: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.settings_default, text),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f),
        )
        if (!isDefault) {
            TextButton(onClick = onReset) { Text(stringResource(R.string.action_reset)) }
        }
    }
}
