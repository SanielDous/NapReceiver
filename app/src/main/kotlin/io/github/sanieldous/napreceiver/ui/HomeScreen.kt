package io.github.sanieldous.napreceiver.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import io.github.sanieldous.napreceiver.R
import io.github.sanieldous.napreceiver.core.audio.NoiseAlert
import io.github.sanieldous.napreceiver.core.audio.SilenceHint
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.start.StartChecks
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import kotlin.math.max
import kotlin.math.min

/**
 * F8: the screen for the night. Issue #114, home screen A: a card with the state, the picture as
 * large as there is room, the battery and the quiet time as chips, and at the bottom, within reach
 * of the thumb, mute and start or stop. In landscape and on wide screens two columns: the picture
 * on the left, the rest on the right.
 */
@Composable
fun HomeScreen(
    controller: Player?,
    camera: Camera?,
    cameraLoaded: Boolean,
    credentialsLost: Boolean,
    ui: MonitorUi,
    keepScreenOn: Boolean,
    onStart: (Camera) -> Unit,
    onStop: () -> Unit,
    onAcknowledge: () -> Unit,
    onDismissNotice: () -> Unit,
    onDismissEnded: () -> Unit,
    onOpenCamera: () -> Unit,
    onOpenSettings: () -> Unit,
    // F42: the hint is on the screen; a notice that rings has done its job.
    onEndedHintShown: () -> Unit = {},
    onRaiseVolume: () -> Unit = {},
    // F28: the limit of the battery warning, the one the checks before a start use.
    lowBatteryPercent: Int? = AppSettings().lowBatteryPercent,
) {
    // What the service says, not what the controller believes: a call has a word in it (F33).
    val muted = ui.silent
    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .semantics { isTraversalGroup = true },
        // Issue #114, navigation B: the home screen is the one main screen. The camera screen and the
        // settings open above it from the top bar and lead back to it.
        topBar = { HomeTopBar(alarmSounding = ui.alarmSounding, onOpenCamera = onOpenCamera, onOpenSettings = onOpenSettings) },
        // Edge to edge: the bar keeps clear of the system bars and of a cutout itself, the content
        // keeps clear of a cutout at the side through the padding of the scaffold. The buttons at
        // the bottom keep clear of the gesture bar themselves.
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
    ) { padding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                // O11: TalkBack reads the content first, then the buttons at the bottom, and the
                // top bar last (issue #114).
                .semantics {
                    isTraversalGroup = true
                    traversalIndex = -1f
                },
        ) {
            // Issue #114: two columns in landscape and from 600 dp on, as Android's window size
            // classes have it ("medium" and wider).
            val wide = maxWidth >= WIDE_WINDOW_DP.dp || maxWidth > maxHeight
            HomeLayout(
                wide = wide,
                viewportHeight = constraints.maxHeight,
                top = {
                    // Issue #93, decision of 12.12.2026: the state is the one thing this screen is
                    // for. The reasons for not hearing the camera follow right below its card.
                    StateCard(ui, camera?.settings?.name ?: stringResource(R.string.app_name))
                    HearingHints(ui, muted, onRaiseVolume)
                },
                // F7: while the picture is on screen, unless switched off in the settings.
                picture = { Picture(controller, ui, keepScreenOn = ui.running && keepScreenOn) },
                rest = {
                    Chips(ui, lowBatteryPercent)
                    Notices(ui, credentialsLost, onDismissNotice, onDismissEnded, onEndedHintShown)
                },
                disclaimer = { Text(stringResource(R.string.home_disclaimer), style = MaterialTheme.typography.bodySmall) },
                actions = {
                    BottomActions(
                        controller = controller,
                        camera = camera,
                        cameraLoaded = cameraLoaded,
                        ui = ui,
                        muted = muted,
                        onStart = onStart,
                        onStop = onStop,
                        onAcknowledge = onAcknowledge,
                        onOpenCamera = onOpenCamera,
                    )
                },
            )
        }
    }
}

/** The parts of the home screen, as [HomeLayout] places them. */
private enum class Part { TOP, PICTURE, REST, DISCLAIMER, ACTIONS }

/**
 * Issue #114: one layout for both forms of the home screen, so that turning the phone never moves
 * the picture to another place in the composition: its view, and the surface the player draws on,
 * stay as they are (F6). Everything scrolls together when it does not fit (a small phone, a large
 * font), but the buttons at the bottom stay where they are, above the content, and so does the
 * left column in two columns. In portrait the disclaimer stands right above the buttons.
 *
 * Portrait: state, picture, chips and notices one below the other. Two columns: the picture on the
 * left, as large as the column and the window allow, with the disclaimer below it; the rest and
 * the buttons on the right.
 */
@Composable
private fun HomeLayout(
    wide: Boolean,
    viewportHeight: Int,
    top: @Composable () -> Unit,
    picture: @Composable () -> Unit,
    rest: @Composable () -> Unit,
    disclaimer: @Composable () -> Unit,
    actions: @Composable () -> Unit,
) {
    val scroll = rememberScrollState()
    Layout(
        content = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                // O11: the state first, wherever it stands on the screen.
                modifier = Modifier
                    .layoutId(Part.TOP)
                    .semantics {
                        isTraversalGroup = true
                        traversalIndex = -1f
                    },
            ) { top() }
            Box(Modifier.layoutId(Part.PICTURE), propagateMinConstraints = true) { picture() }
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.layoutId(Part.REST)) { rest() }
            Box(Modifier.layoutId(Part.DISCLAIMER)) { disclaimer() }
            // The buttons after the content, before the top bar (O11).
            Box(
                Modifier
                    .layoutId(Part.ACTIONS)
                    .semantics {
                        isTraversalGroup = true
                        traversalIndex = 1f
                    },
            ) { actions() }
        },
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(scroll)
            .testTag("home_content"),
    ) { measurables, constraints ->
        fun part(part: Part) = measurables.first { it.layoutId == part }
        val width = constraints.maxWidth
        val edge = EDGE_DP.dp.roundToPx()
        val gap = GAP_DP.dp.roundToPx()
        val leftWidth = if (wide) ((width - 2 * edge - COLUMN_GAP_DP.dp.roundToPx()) * PICTURE_SHARE).toInt() else 0
        val columnX = if (wide) edge + leftWidth + COLUMN_GAP_DP.dp.roundToPx() else edge
        val columnWidth = (width - edge - columnX).coerceAtLeast(0)
        // The buttons have a margin of their own, and a background as wide as their column.
        val actionsX = columnX - edge
        val actions = part(Part.ACTIONS).measure(Constraints.fixedWidth(width - actionsX))
        val topPart = part(Part.TOP).measure(Constraints.fixedWidth(columnWidth))
        val restPart = part(Part.REST).measure(Constraints.fixedWidth(columnWidth))
        // In two columns the disclaimer stands below the picture, where the left column has room.
        val disclaimerPart = part(Part.DISCLAIMER).measure(Constraints.fixedWidth(if (wide) leftWidth else columnWidth))
        // The picture of the camera is 16:9: as wide as its column, and in two columns no higher
        // than the window leaves beside the disclaimer.
        val pictureWidth = if (wide) {
            val room = (viewportHeight - 2 * edge - disclaimerPart.height - gap).coerceAtLeast(0)
            min(leftWidth, room * PICTURE_WIDTH / PICTURE_HEIGHT)
        } else {
            columnWidth
        }
        val pictureHeight = pictureWidth * PICTURE_HEIGHT / PICTURE_WIDTH
        val picturePart = part(Part.PICTURE).measure(Constraints.fixed(pictureWidth, pictureHeight))

        val topY = edge / 2
        val pictureY = topY + topPart.height + gap
        val restTop = if (wide) topY + topPart.height else pictureY + pictureHeight
        val restY = if (restPart.height > 0) restTop + gap else restTop
        val restBottom = restY + restPart.height
        // Portrait: the disclaimer right above the buttons, or below the rest where that is longer.
        val disclaimerY = max(restBottom + gap, viewportHeight - actions.height - disclaimerPart.height - gap)
        val contentBottom = if (wide) restBottom else disclaimerY + disclaimerPart.height
        val height = max(contentBottom + gap + actions.height, viewportHeight)
        layout(width, height) {
            // Read here, so that scrolling only places the parts again.
            val scrolled = scroll.value
            topPart.place(columnX, topY)
            restPart.place(columnX, restY)
            if (wide) {
                // The left column stays where it is while the right one scrolls.
                val left = pictureHeight + gap + disclaimerPart.height
                val leftY = scrolled + max(topY, (viewportHeight - left) / 2)
                picturePart.place(edge + (leftWidth - pictureWidth) / 2, leftY)
                disclaimerPart.place(edge, leftY + pictureHeight + gap)
            } else {
                picturePart.place(columnX, pictureY)
                disclaimerPart.place(columnX, disclaimerY)
            }
            // Last, so that it stands above what scrolls behind it.
            actions.place(actionsX, scrolled + viewportHeight - actions.height)
        }
    }
}

/**
 * Issue #114, navigation B: the name of the app, and the ways to the camera screen and the settings
 * as symbols at the top right. While an alarm sounds the settings cannot be opened: they have no
 * button to acknowledge it (issue #93). The camera screen has one and stays within reach. With a
 * large font the name gets smaller instead of pushing the symbols off the screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomeTopBar(alarmSounding: Boolean, onOpenCamera: () -> Unit, onOpenSettings: () -> Unit) {
    val titleSize = MaterialTheme.typography.titleLarge.fontSize
    TopAppBar(
        title = {
            Text(
                text = stringResource(R.string.app_name),
                maxLines = 1,
                autoSize = TextAutoSize.StepBased(minFontSize = MIN_TITLE_SP.sp, maxFontSize = titleSize),
                modifier = Modifier
                    .semantics { heading() }
                    .testTag("home_bar_title"),
            )
        },
        actions = {
            BarAction(
                icon = R.drawable.ic_videocam,
                label = stringResource(R.string.action_camera),
                onClick = onOpenCamera,
                tag = "home_camera",
            )
            BarAction(
                icon = R.drawable.ic_settings,
                label = stringResource(R.string.action_settings),
                onClick = onOpenSettings,
                tag = "home_settings",
                enabled = !alarmSounding,
                lockedReason = stringResource(R.string.home_settings_locked),
            )
        },
        // The top of the screen and, in landscape, a cutout at the side.
        windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        // O11: TalkBack reads the state and the rest of the screen first, the bar last.
        modifier = Modifier
            .semantics { traversalIndex = 1f }
            .testTag("home_top_bar"),
    )
}

/**
 * A symbol in the top bar: 48 dp to tap, a name for TalkBack, and the name as a tooltip on a long
 * press. A locked one says why, to TalkBack and in the tooltip.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BarAction(
    icon: Int,
    label: String,
    onClick: () -> Unit,
    tag: String,
    enabled: Boolean = true,
    lockedReason: String? = null,
) {
    val why = lockedReason?.takeIf { !enabled }
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Below),
        tooltip = { PlainTooltip { Text(if (why == null) label else "$label. $why") } },
        state = rememberTooltipState(),
    ) {
        IconButton(
            onClick = onClick,
            enabled = enabled,
            modifier = Modifier
                .semantics { if (why != null) stateDescription = why }
                .testTag(tag),
        ) {
            Icon(painterResource(icon), contentDescription = label)
        }
    }
}

/** How the state line of the home screen looks. */
enum class StateTone {
    /** Monitoring is off: set apart from every state of a running monitor (issue #93). */
    OFF,

    /** Monitoring runs, and nothing is wrong that the user has to know about. */
    CALM,

    /** An alarm, an outage, or a connection the user does not hear (issue #93). */
    WARNING,
}

/**
 * Issue #93: the tone of the state card. Only for tests, which check that "off" looks different
 * from a running monitor; TalkBack reads the words, which differ anyway. It stands on the card,
 * not on the line that TalkBack announces.
 */
val HomeStateTone = SemanticsPropertyKey<StateTone>("HomeStateTone")
var SemanticsPropertyReceiver.homeStateTone by HomeStateTone

/**
 * Issue #114: a chip of the home screen has the warning look. Only for tests; TalkBack reads the
 * words, which say it ("not charging").
 */
val HomeChipWarning = SemanticsPropertyKey<Boolean>("HomeChipWarning")
var SemanticsPropertyReceiver.homeChipWarning by HomeChipWarning

/**
 * F41: a resume before any alarm is said calmly. F22a: so is a start that has not connected yet,
 * "connecting" until its grace period ends, and a change of mode (F22c) is no warning either.
 * Issue #93: a connection the user does not hear is a warning as well. An alarm that sounds after
 * monitoring has ended (F41) is a warning, not "off", and so is "off" after monitoring ended by
 * itself (F42) or a start failed (F22a), until that is dismissed: the hint that says so may be out
 * of view. A notice that only informs (connection back, new address) leaves "off" as it is.
 */
internal fun stateTone(ui: MonitorUi): StateTone = when {
    ui.alarm || ui.alarmSounding -> StateTone.WARNING
    !ui.running && (ui.endedUnexpectedly || (ui.noticeStartFailed && ui.notice.isNotEmpty())) -> StateTone.WARNING
    !ui.running -> StateTone.OFF
    ui.hearingInState || (ui.state == WatchdogState.INTERRUPTED && !ui.resuming && !ui.starting) -> StateTone.WARNING
    else -> StateTone.CALM
}

/** Issue #114: the symbol of the state card, a different one for each kind of state. */
internal enum class StateSymbol(@param:DrawableRes val icon: Int, @param:StringRes val label: Int) {
    CONNECTED(R.drawable.ic_check, R.string.home_icon_connected),
    CONNECTING(R.drawable.ic_sync, R.string.home_icon_connecting),
    INTERRUPTED(R.drawable.ic_link_off, R.string.home_icon_interrupted),
    ALARM(R.drawable.ic_alarm, R.string.home_icon_alarm),
    OFF(R.drawable.ic_power, R.string.home_icon_off),
    NOT_HEARD(R.drawable.ic_volume_off, R.string.home_icon_not_heard),
}

/** The same order as [stateTone]: an alarm first, then "off", then what the user hears. */
internal fun stateSymbol(ui: MonitorUi): StateSymbol = when {
    ui.alarm || ui.alarmSounding -> StateSymbol.ALARM
    !ui.running -> StateSymbol.OFF
    ui.hearingInState -> StateSymbol.NOT_HEARD
    ui.state == WatchdogState.INTERRUPTED && !ui.resuming && !ui.starting -> StateSymbol.INTERRUPTED
    ui.state == WatchdogState.CONNECTED -> StateSymbol.CONNECTED
    else -> StateSymbol.CONNECTING
}

/**
 * Issue #114, home screen A: the state on a card whose colour carries its tone. Calm is a neutral
 * surface, "off" the grey surface it always had (issue #93), a warning the error container, and an
 * alarm the full error colour. Only Material roles, so that another colour scheme changes the theme
 * and nothing here. The level of the sound stands on the card while sound arrives (F30).
 */
@Composable
private fun StateCard(ui: MonitorUi, name: String) {
    val tone = stateTone(ui)
    val symbol = stateSymbol(ui)
    val colors = MaterialTheme.colorScheme
    val alarm = ui.alarm || ui.alarmSounding
    val (container, content) = when {
        alarm -> colors.error to colors.onError
        tone == StateTone.WARNING -> colors.errorContainer to colors.onErrorContainer
        tone == StateTone.OFF -> colors.surfaceVariant to colors.onSurfaceVariant
        else -> colors.surfaceContainer to colors.onSurface
    }
    Card(
        shape = RoundedCornerShape(CARD_RADIUS_DP.dp),
        colors = CardDefaults.cardColors(containerColor = container, contentColor = content),
        modifier = Modifier
            .fillMaxWidth()
            // The tone for the tests stands on the card, so that the line TalkBack announces
            // carries only what TalkBack reads.
            .semantics {
                traversalIndex = -1f
                homeStateTone = tone
            }
            .testTag("home_state_tone"),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(CARD_PADDING_DP.dp),
        ) {
            StateHead(ui, name, tone, symbol, content, container)
            // F30: only while sound really arrives. The last level of a dead stream would lie.
            if (ui.state == WatchdogState.CONNECTED) {
                HorizontalDivider(color = content.copy(alpha = DIVIDER_ALPHA))
                SoundLevel(ui.levelDbfs, warning = tone == StateTone.WARNING, content = content)
            }
        }
    }
}

/**
 * The symbol, the name of the camera small above the state, and the state as the largest text of
 * the screen. Beside each other where the longest word of the state fits beside the symbol, else
 * one below the other; a word that fits no line at all gets a smaller size, and is only then
 * divided (German has long words, and the font may be twice as large).
 */
@Composable
private fun StateHead(ui: MonitorUi, name: String, tone: StateTone, symbol: StateSymbol, content: Color, container: Color) {
    // F22a: "Connecting…" during the grace period of a start names the cause of its failed attempt
    // on a second line. The state stays the largest line; the cause follows smaller, like a reason.
    val text = if (ui.running) ui.stateText else stringResource(R.string.home_monitoring_off)
    val state = text.substringBefore('\n')
    val detail = text.substringAfter('\n', "")
    val large = MaterialTheme.typography.headlineMedium
    val smaller = MaterialTheme.typography.headlineSmall
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val room = constraints.maxWidth
        val besideRoom = room - with(density) { (SYMBOL_DP + SYMBOL_GAP_DP).dp.roundToPx() }
        val word = remember(state, large, measurer) { longestWordWidth(measurer, state, large) }
        // Divided only where a word fits no line even in the smaller size; elsewhere the lines
        // break between words.
        val smallerWord = remember(state, smaller, measurer) { longestWordWidth(measurer, state, smaller) }
        val style = (if (word <= room) large else smaller).copy(
            hyphens = if (word <= room || smallerWord <= room) Hyphens.None else Hyphens.Auto,
            lineBreak = LineBreak.Heading,
        )
        val texts = @Composable {
            Column {
                Text(
                    text = name,
                    style = MaterialTheme.typography.titleSmall,
                    color = if (tone == StateTone.CALM) MaterialTheme.colorScheme.onSurfaceVariant else content,
                    modifier = Modifier.testTag("home_title"),
                )
                // O11: TalkBack hears the cause with the state, in the one announcement of the
                // line. The second line appears and goes with the cause; a live region of its own
                // would not be announced as it appears, or the cause twice.
                StateHeadline(state, style, content, spoken = if (detail.isEmpty()) state else "$state. $detail")
                if (detail.isNotEmpty()) {
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.bodyLarge,
                        color = content,
                        modifier = Modifier
                            .semantics { hideFromAccessibility() }
                            .testTag("home_state_detail"),
                    )
                }
            }
        }
        if (word <= besideRoom) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(SYMBOL_GAP_DP.dp)) {
                StateBadge(symbol, tone, content, container)
                texts()
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                StateBadge(symbol, tone, content, container)
                texts()
            }
        }
    }
}

/**
 * The round symbol of the state. Its shape says the kind of state also to someone who cannot tell
 * the colours apart. TalkBack does not read it: the state beside it says the same in words.
 */
@Composable
private fun StateBadge(symbol: StateSymbol, tone: StateTone, content: Color, container: Color) {
    val colors = MaterialTheme.colorScheme
    val (circle, drawn) = when {
        tone == StateTone.WARNING -> content to container
        symbol == StateSymbol.CONNECTED -> colors.primaryContainer to colors.onPrimaryContainer
        tone == StateTone.OFF -> content.copy(alpha = BADGE_ALPHA) to content
        else -> colors.primary.copy(alpha = BADGE_ALPHA) to colors.primary
    }
    val label = stringResource(symbol.label)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(SYMBOL_DP.dp)
            .clip(CircleShape)
            .background(circle),
    ) {
        Icon(
            painterResource(symbol.icon),
            contentDescription = label,
            tint = drawn,
            modifier = Modifier
                .size(28.dp)
                .semantics { hideFromAccessibility() }
                .testTag("home_state_icon"),
        )
    }
}

@Composable
private fun StateHeadline(text: String, style: TextStyle, color: Color, spoken: String) {
    Text(
        text = text,
        style = style,
        color = color,
        modifier = Modifier
            .fillMaxWidth()
            // O11: TalkBack says when the state changes, also when nobody looks; it reads the
            // state first, before the name of the camera above it.
            .semantics {
                heading()
                liveRegion = LiveRegionMode.Polite
                traversalIndex = -1f
                contentDescription = spoken
            }
            .testTag("home_state"),
    )
}

/** The width of the longest word of [text] in [style], in pixels. */
private fun longestWordWidth(measurer: TextMeasurer, text: String, style: TextStyle): Int =
    text.split(' ', '\n').filter { it.isNotEmpty() }.maxOfOrNull { word ->
        measurer.measure(word, style = style, softWrap = false, maxLines = 1).size.width
    } ?: 0

/**
 * Why the user does not hear the camera, right below the state. The same order as the media card
 * (Hearing): the service sets volumeZero only when neither the user's mute nor a call explains the
 * silence, for example once the user asked for the sound during a call.
 */
@Composable
private fun HearingHints(ui: MonitorUi, muted: Boolean, onRaiseVolume: () -> Unit) {
    if (ui.running && ui.volumeZero) {
        // F11, F33: the media volume of the phone at zero is silence as well, and the app can help
        // with it: the same way out as in the checks before a start (F27).
        Text(
            (stringResource(R.string.home_volume_zero_hint) + " " + ui.noiseHint).trim(),
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.testTag("home_volume_zero_hint"),
        )
        OutlinedButton(
            onClick = onRaiseVolume,
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag("home_raise_volume"),
        ) {
            Text(stringResource(R.string.action_raise_volume))
        }
    } else if (ui.running && ui.callHint.isNotEmpty()) {
        // F33: silence because of a call is said as such; it ends by itself.
        Text(ui.callHint, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("home_call_hint"))
    } else if (ui.running && muted) {
        Text(
            (stringResource(R.string.home_muted_hint) + " " + ui.noiseHint).trim(),
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.testTag("home_muted_hint"),
        )
    }
}

/**
 * F30: shows at a glance that sound arrives, as a thick bar on the card. Issue #93: in words a
 * parent understands at night, without a number in dBFS; the debug screen keeps the number.
 * TalkBack reads its name and, when asked, how loud it is in three steps; it does not follow every
 * change of the level, and the bar is no live region.
 */
@Composable
private fun SoundLevel(levelDbfs: Int, warning: Boolean, content: Color) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(painterResource(R.drawable.ic_graphic_eq), contentDescription = null, modifier = Modifier.size(20.dp))
            Text(
                stringResource(R.string.home_sound_from_camera),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("home_level_label"),
            )
        }
        val description = stringResource(R.string.sound_level_bar)
        val loudness = stringResource(
            when {
                levelDbfs <= SilenceHint.DEFAULT_THRESHOLD_DBFS -> R.string.home_level_quiet
                levelDbfs <= NoiseAlert.DEFAULT_THRESHOLD_DBFS -> R.string.home_level_some
                else -> R.string.home_level_loud
            },
        )
        Box(
            Modifier
                .fillMaxWidth()
                // The tag first: what stands after this is cleared.
                .testTag("home_level_bar")
                .clearAndSetSemantics {
                    contentDescription = description
                    stateDescription = loudness
                },
        ) {
            LinearProgressIndicator(
                progress = { ((levelDbfs - QUIET_DBFS) / -QUIET_DBFS.toFloat()).coerceIn(0f, 1f) },
                color = if (warning) content else MaterialTheme.colorScheme.primary,
                trackColor = content.copy(alpha = TRACK_ALPHA),
                strokeCap = StrokeCap.Round,
                gapSize = 0.dp,
                drawStopIndicator = {},
                modifier = Modifier
                    .fillMaxWidth()
                    .height(LEVEL_BAR_DP.dp),
            )
        }
    }
}

/**
 * The picture of the camera, with rounded corners, as large as its place. Issue #114: while no
 * picture can come (off, connecting, an outage, an alarm), a calm placeholder says so: an old
 * picture left standing would look as if all was well. The picture itself stays below it, so
 * that nothing of its view or of the player changes.
 */
@Composable
private fun Picture(controller: Player?, ui: MonitorUi, keepScreenOn: Boolean) {
    Box(
        propagateMinConstraints = true,
        modifier = Modifier
            .clip(RoundedCornerShape(CARD_RADIUS_DP.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        VideoView(controller, keepScreenOn = keepScreenOn)
        val placeholder = when {
            !ui.running -> R.string.home_no_picture_off to R.drawable.ic_videocam
            ui.state == WatchdogState.CONNECTED -> null
            stateSymbol(ui).let { it == StateSymbol.INTERRUPTED || it == StateSymbol.ALARM } ->
                R.string.home_no_picture_lost to R.drawable.ic_link_off
            else -> R.string.home_no_picture_yet to R.drawable.ic_videocam
        }
        if (placeholder != null) {
            // No pointer input: a gesture on it reaches the picture or scrolls the screen as before.
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .padding(16.dp)
                    .testTag("home_no_picture"),
            ) {
                Icon(
                    painterResource(placeholder.second),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(32.dp),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(placeholder.first),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/**
 * Issue #114: the battery of this phone and how long it has been quiet at the camera, as chips,
 * so that nobody has to open the notification for them. Only while monitoring runs.
 *
 * The battery comes from the same reading as the checks before a start. "Charging" is said while
 * the phone is on the charger, "not charging" when it is below the limit of the battery warning
 * (F28) without one; then the chip has the warning look.
 *
 * The quiet time is the count of the hint after long silence (F29a), in the words of the
 * notification. It stands only while sound data arrive and can be measured: during connecting, an
 * outage or an alarm there is nothing to count, and the chip goes.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Chips(ui: MonitorUi, lowBatteryPercent: Int?) {
    if (!ui.running) return
    val battery = ui.battery?.takeIf { it.percent != null }
    val quietMinutes = ui.quietMinutes.takeIf { ui.state == WatchdogState.CONNECTED && it > 0 }
    if (battery == null && quietMinutes == null) return
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (battery != null) {
            val percent = checkNotNull(battery.percent)
            val low = StartChecks.batteryLow(percent, battery.onCharger, lowBatteryPercent)
            val plain = stringResource(R.string.notification_battery, percent)
            val text = when {
                battery.onCharger -> stringResource(R.string.home_chip_battery_charging, plain)
                low -> stringResource(R.string.home_chip_battery_not_charging, plain)
                else -> plain
            }
            InfoChip(
                icon = if (battery.onCharger) R.drawable.ic_battery_charging else R.drawable.ic_battery,
                text = text,
                warning = low,
                tag = "home_chip_battery",
            )
        }
        if (quietMinutes != null) {
            InfoChip(
                icon = R.drawable.ic_timer,
                text = stringResource(R.string.silence_hint_short, quietMinutes),
                warning = false,
                tag = "home_chip_quiet",
            )
        }
    }
}

/** A chip that only shows something, nothing to tap. TalkBack reads it as one phrase. */
@Composable
private fun InfoChip(@DrawableRes icon: Int, text: String, warning: Boolean, tag: String) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (warning) colors.errorContainer else Color.Transparent,
        contentColor = if (warning) colors.onErrorContainer else colors.onSurfaceVariant,
        border = if (warning) null else BorderStroke(1.dp, colors.outline),
        modifier = Modifier
            .semantics(mergeDescendants = true) { homeChipWarning = warning }
            .testTag(tag),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .heightIn(min = 32.dp)
                .padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
            Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(18.dp))
            Text(text, style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** The quiet hint, the battery warning and the notices, below the picture as before. */
@Composable
private fun Notices(
    ui: MonitorUi,
    credentialsLost: Boolean,
    onDismissNotice: () -> Unit,
    onDismissEnded: () -> Unit,
    onEndedHintShown: () -> Unit,
) {
    // F29a: a quiet hint in the normal text colour, not a warning.
    if (ui.silenceHint.isNotEmpty()) Text(ui.silenceHint)

    // F28: stays until the phone is on the charger or monitoring ends.
    if (ui.batteryWarning.isNotEmpty()) {
        Text(
            text = ui.batteryWarning,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.testTag("home_battery_warning"),
        )
    }

    // F42: monitoring ended without a stop in the app (process died, force stop) and was not resumed.
    if (!ui.running && ui.endedUnexpectedly) {
        LaunchedEffect(Unit) { onEndedHintShown() }
        Text(
            text = stringResource(R.string.home_ended_hint),
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.testTag("home_ended_hint"),
        )
        OutlinedButton(onClick = onDismissEnded, modifier = Modifier.testTag("home_ended_dismiss")) {
            Text(stringResource(R.string.action_dismiss))
        }
    }

    if (ui.notice.isNotEmpty()) {
        Text(
            text = ui.notice,
            // F22a: a failed start is a warning; "connection back" and the like inform.
            color = if (ui.noticeStartFailed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.testTag("home_notice"),
        )
        OutlinedButton(onClick = onDismissNotice) { Text(stringResource(R.string.action_dismiss)) }
    }

    if (credentialsLost) {
        Text(stringResource(R.string.camera_credentials_lost), color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun BottomActions(
    controller: Player?,
    camera: Camera?,
    cameraLoaded: Boolean,
    ui: MonitorUi,
    muted: Boolean,
    onStart: (Camera) -> Unit,
    onStop: () -> Unit,
    onAcknowledge: () -> Unit,
    onOpenCamera: () -> Unit,
) {
    // Issue #114: mute, the confirmed stop and the acknowledge are felt in the dark. Android leaves
    // it out while touch feedback is switched off on the phone.
    val haptics = LocalHapticFeedback.current
    // F12, issue #93: "stop" asks first. A thumb that wanted "mute" must not end the night.
    var askStop by rememberSaveable { mutableStateOf(false) }
    // Nothing to ask once monitoring has ended some other way. And an alarm that begins while the
    // question is open must not hide behind it: its button is the one that matters then. Asked
    // during an alarm, the question stays until it is answered.
    LaunchedEffect(ui.running, ui.alarmSounding) {
        if (!ui.running || ui.alarmSounding) askStop = false
    }
    if (askStop) {
        AlertDialog(
            onDismissRequest = { askStop = false },
            title = { Text(stringResource(R.string.stop_question_title)) },
            text = { Text(stringResource(R.string.stop_question_text)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        askStop = false
                        haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                        onStop()
                    },
                    modifier = Modifier.testTag("home_stop_confirm"),
                ) {
                    Text(stringResource(R.string.action_stop))
                }
            },
            dismissButton = {
                TextButton(onClick = { askStop = false }, modifier = Modifier.testTag("home_stop_keep")) {
                    Text(stringResource(R.string.action_keep_monitoring))
                }
            },
            modifier = Modifier.testTag("home_stop_question"),
        )
    }
    val pill = RoundedCornerShape(PILL_RADIUS_DP.dp)
    val padding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
    val tall = Modifier.heightIn(min = BUTTON_DP.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            // What scrolls behind the buttons does not show through.
            .background(MaterialTheme.colorScheme.background)
            // Edge to edge: the buttons end above the gesture bar or the buttons of Android.
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
            .padding(horizontal = EDGE_DP.dp, vertical = 10.dp)
            .testTag("home_bottom_actions"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // O12: the test alarm is acknowledged with the same button; it is no alarm, so nothing
        // else on this screen gives way to it.
        if (ui.alarmSounding || ui.testAlarmSounding) {
            Button(
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                    onAcknowledge()
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
                shape = pill,
                contentPadding = padding,
                modifier = Modifier
                    .heightIn(min = ACKNOWLEDGE_DP.dp)
                    .fillMaxWidth()
                    .testTag("home_acknowledge"),
            ) {
                ButtonLabel(R.drawable.ic_alarm, stringResource(R.string.action_acknowledge))
            }
        }
        when {
            ui.running -> {
                // Issue #93: the words on the button are what a tap does; its symbol and TalkBack
                // say the state.
                val soundState = stringResource(if (muted) R.string.state_sound_off else R.string.state_sound_on)
                val mute = @Composable { modifier: Modifier ->
                    FilledTonalButton(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                            controller?.volume = if (muted) 1f else 0f
                        },
                        enabled = controller != null,
                        shape = pill,
                        contentPadding = padding,
                        modifier = modifier
                            .then(tall)
                            .semantics { stateDescription = soundState }
                            .testTag("home_mute"),
                    ) {
                        ButtonLabel(
                            if (muted) R.drawable.ic_volume_off else R.drawable.ic_volume_up,
                            stringResource(if (muted) R.string.action_unmute else R.string.action_mute),
                        )
                    }
                }
                // Outlined: while all is well, ending the night is not the action the screen
                // offers first.
                val stop = @Composable { modifier: Modifier ->
                    OutlinedButton(
                        onClick = { askStop = true },
                        shape = pill,
                        contentPadding = padding,
                        modifier = modifier
                            .then(tall)
                            .testTag("home_stop"),
                    ) {
                        ButtonLabel(R.drawable.ic_stop, stringResource(R.string.action_stop))
                    }
                }
                ButtonPair(
                    labels = listOf(
                        stringResource(R.string.action_mute),
                        stringResource(R.string.action_unmute),
                        stringResource(R.string.action_stop),
                    ),
                    first = mute,
                    second = stop,
                )
            }

            !cameraLoaded -> Unit

            camera == null || camera.problems().isNotEmpty() -> Button(
                onClick = onOpenCamera,
                shape = pill,
                contentPadding = padding,
                modifier = tall
                    .fillMaxWidth()
                    .testTag("home_setup_camera"),
            ) {
                ButtonLabel(R.drawable.ic_videocam, stringResource(R.string.action_setup_camera))
            }

            // F41: while the alarm that says monitoring ended sounds, it is acknowledged first.
            // A start would end it unacknowledged, or do nothing at all behind a check.
            else -> Button(
                onClick = { onStart(camera) },
                enabled = !ui.alarmSounding,
                shape = pill,
                contentPadding = padding,
                modifier = tall
                    .fillMaxWidth()
                    .testTag("home_start"),
            ) {
                ButtonLabel(R.drawable.ic_play, stringResource(R.string.action_start))
            }
        }
    }
}

/**
 * Mute and stop side by side, with room between them so that a thumb on its way to one does not
 * hit the other. Where the longest word of their labels would not fit a button (a narrow phone, a
 * large font), they stand one below the other instead of dividing a word. Both labels of the sound
 * button count, so that a tap on it never moves the buttons.
 */
@Composable
private fun ButtonPair(
    labels: List<String>,
    first: @Composable (Modifier) -> Unit,
    second: @Composable (Modifier) -> Unit,
) {
    val style = MaterialTheme.typography.labelLarge
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val apart = with(density) { PAIR_GAP_DP.dp.roundToPx() }
        val word = remember(labels, style, measurer) { labels.maxOf { longestWordWidth(measurer, it, style) } }
        // Symbol, the room beside it and the padding of the button.
        val needed = word + with(density) { (BUTTON_ICON_DP + 8 + 2 * 16).dp.roundToPx() }
        if (needed <= (constraints.maxWidth - apart) / 2) {
            Row(horizontalArrangement = Arrangement.spacedBy(PAIR_GAP_DP.dp)) {
                first(Modifier.weight(1f))
                second(Modifier.weight(1f))
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                first(Modifier.fillMaxWidth())
                second(Modifier.fillMaxWidth())
            }
        }
    }
}

/** A symbol and the words of a button; the words wrap between words rather than being cut. */
@Composable
private fun ButtonLabel(@DrawableRes icon: Int, text: String) {
    Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(BUTTON_ICON_DP.dp))
    Spacer(Modifier.width(8.dp))
    Text(text, textAlign = TextAlign.Center)
}

/** The smallest size of the name in the top bar, with a large font on a narrow phone. */
private const val MIN_TITLE_SP = 12

/** Level at which the bar is empty. The resting level of a camera lies around -70 dBFS. */
private const val QUIET_DBFS = -70

/** Issue #114: from this width on the home screen has two columns (window size class "medium"). */
private const val WIDE_WINDOW_DP = 600

/** The margin at the edges of the screen, the gap between parts, and between the two columns. */
private const val EDGE_DP = 16
private const val GAP_DP = 12
private const val COLUMN_GAP_DP = 24

/** In two columns the picture takes this share of the width. */
private const val PICTURE_SHARE = 0.5f

/** The shape of the picture: 16:9. */
private const val PICTURE_WIDTH = 16
private const val PICTURE_HEIGHT = 9

/** The state card of the mock-ups in issue #114. */
private const val CARD_RADIUS_DP = 16
private const val CARD_PADDING_DP = 18
private const val SYMBOL_DP = 56
private const val SYMBOL_GAP_DP = 16
private const val LEVEL_BAR_DP = 10
private const val BADGE_ALPHA = 0.12f
private const val DIVIDER_ALPHA = 0.2f
private const val TRACK_ALPHA = 0.2f

/** The buttons at the bottom: 64 dp high and round at the ends; acknowledging an alarm 72 dp. */
private const val BUTTON_DP = 64
private const val ACKNOWLEDGE_DP = 72
private const val PILL_RADIUS_DP = 32
private const val BUTTON_ICON_DP = 20
private const val PAIR_GAP_DP = 32
