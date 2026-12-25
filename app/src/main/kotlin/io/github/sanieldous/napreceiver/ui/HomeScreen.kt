package io.github.sanieldous.napreceiver.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.PredictiveBackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.material3.IconButtonDefaults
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import io.github.sanieldous.napreceiver.R
import io.github.sanieldous.napreceiver.core.audio.NoiseAlert
import io.github.sanieldous.napreceiver.core.audio.SilenceHint
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.CameraList
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.start.StartChecks
import io.github.sanieldous.napreceiver.core.view.PictureInPicture
import io.github.sanieldous.napreceiver.core.view.SavedZoom
import io.github.sanieldous.napreceiver.core.view.StateWords
import io.github.sanieldous.napreceiver.core.view.WindowShape
import io.github.sanieldous.napreceiver.core.view.Zoom
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.PictureZoomStore
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/**
 * F8: the screen for the night. Issue #114, home screen A: a card with the state, the picture as
 * large as there is room, the battery and the quiet time as chips, and at the bottom, within reach
 * of the thumb, mute and start or stop. In landscape and on wide screens two columns: the picture
 * on the left, the rest on the right. Issue #141: a low window (a phone in landscape) gives the
 * picture its whole height, and a button on the picture opens it in full screen.
 *
 * F8a, issue #242: in the small window of picture-in-picture ([pictureInPicture]) the same layout
 * shows the picture alone, with a small badge for a state that is not calm and a red border for an
 * alarm; no button. [onPictureBounds] says where the picture stands in the window, for Android's
 * animation into the small window.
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
    // Issue #261: the page of "Do not disturb" in Android's settings.
    onOpenDoNotDisturb: () -> Unit = {},
    // F28: the limit of the battery warning, the one the checks before a start use.
    lowBatteryPercent: Int? = AppSettings().lowBatteryPercent,
    // F6: the zoom of the picture; one kept above the screen keeps it across a visit to another screen.
    pictureZoom: PictureZoom = remember { PictureZoom() },
    pictureInPicture: Boolean = false,
    onPictureBounds: (android.graphics.Rect?) -> Unit = {},
    // Issue #250, F1a: the stored cameras, for the choice on the state card, and the way to choose.
    cameraChoices: List<CameraChoice> = emptyList(),
    onChooseCamera: (String) -> Unit = {},
    // "Set up camera" of a camera that cannot be started opens the page of that camera, also where
    // the symbol at the top opens the list.
    onSetUpCamera: () -> Unit = onOpenCamera,
) {
    // Issue #250, F1a: with two or more cameras and monitoring off, the name on the state card
    // opens the choice of the camera. It closes when monitoring starts, an alarm sounds or the
    // small window opens: nothing stands in front of "acknowledge alarm" (issue #93).
    val choosable = CameraList.choosable(cameraChoices.size, ui.running) && !pictureInPicture
    var choosing by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(choosable, ui.alarmSounding) {
        if (!choosable || ui.alarmSounding) choosing = false
    }
    if (choosing && choosable && !ui.alarmSounding) {
        CameraChooser(
            cameras = cameraChoices,
            selectedId = camera?.id,
            onChoose = { id ->
                choosing = false
                onChooseCamera(id)
            },
            onDismiss = { choosing = false },
        )
    }
    // What the service says, not what the controller believes: a call has a word in it (F33).
    val muted = ui.silent
    val insets = homeInsets()
    // Issue #114: mute, the confirmed stop and the acknowledge are felt in the dark. Android leaves
    // it out while touch feedback is switched off on the phone.
    val haptics = LocalHapticFeedback.current
    // F12, issue #93: "stop" asks first. A thumb that wanted "mute" must not end the night. The
    // question belongs to the screen, not to the place of the buttons, which changes with the room.
    var askStop by rememberSaveable { mutableStateOf(false) }
    // Nothing to ask once monitoring has ended some other way. And an alarm that begins while the
    // question is open must not hide behind it: its button is the one that matters then. Asked
    // during an alarm, the question stays until it is answered.
    LaunchedEffect(ui.running, ui.alarmSounding) {
        if (!ui.running || ui.alarmSounding) askStop = false
    }
    // F8a: no question in the small window, where nobody can answer it.
    if (askStop && !pictureInPicture) {
        StopQuestion(
            onKeep = { askStop = false },
            onStop = {
                askStop = false
                haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                onStop()
            },
        )
    }
    // Issue #141, full screen 1A: asked for with the button on the picture. An alarm, the test
    // alarm and the end of monitoring end it in the first frame that knows of them, and it stays
    // ended afterwards: the home screen with "acknowledge alarm" stands there.
    var fullScreenAsked by rememberSaveable { mutableStateOf(false) }
    val fullScreenAllowed = ui.running && !ui.alarmSounding && !ui.testAlarmSounding
    // F8a: the small window is no full screen; expanded again, the window is the home screen as usual.
    val fullScreen = fullScreenAsked && fullScreenAllowed && !pictureInPicture
    LaunchedEffect(pictureInPicture) {
        if (pictureInPicture) {
            fullScreenAsked = false
            askStop = false
        }
    }
    // A request that is not allowed is dropped, not kept for later: a tap on the button in the very
    // frame an alarm arrives must not open the full screen after "acknowledge alarm" by itself.
    LaunchedEffect(fullScreen, fullScreenAsked) { if (fullScreenAsked && !fullScreen) fullScreenAsked = false }
    val askFullScreen by rememberUpdatedState<() -> Unit>({ if (fullScreenAllowed) fullScreenAsked = true })
    // Back leaves the full screen, not the app. A gesture that has begun keeps its handler to its
    // end, also when an alarm ends the full screen meanwhile: Android would otherwise take the end
    // of the gesture and send the app to the background during the alarm (see AppScreen).
    var backInFullScreen by remember { mutableStateOf(false) }
    PredictiveBackHandler(enabled = fullScreen || backInFullScreen) { events ->
        backInFullScreen = true
        try {
            events.collect { }
            fullScreenAsked = false
        } finally {
            backInFullScreen = false
        }
    }
    SystemBarsHidden(fullScreen)
    // Mute, stop and the way out of the full screen: a tap, a key or the click of an accessibility
    // service shows them, and they go again after 5 seconds without a touch, or after the time
    // the user chose for actions in the settings of Android if that is longer. Never while any
    // accessibility service is on (TalkBack, Switch Access, Voice Access …), and not while a
    // warning or an alarm is shown: then they stay.
    val controlsStay = accessibilityOn() || stateTone(ui) != StateTone.CALM
    val controlsShownMs = recommendedTimeoutMs(CONTROLS_SHOWN_MS, fullScreen)
    var controlsShown by remember { mutableStateOf(true) }
    var controlsTouched by remember { mutableIntStateOf(0) }
    // They come with the full screen, and with what makes them stay.
    LaunchedEffect(fullScreen, controlsStay) { controlsShown = true }
    LaunchedEffect(fullScreen, controlsShown, controlsTouched, controlsStay) {
        if (fullScreen && controlsShown && !controlsStay) {
            delay(controlsShownMs)
            controlsShown = false
        }
    }
    val showControls by rememberUpdatedState<() -> Unit>(
        {
            controlsShown = true
            controlsTouched++
        },
    )
    val toggleControls by rememberUpdatedState<() -> Unit>(
        { if (controlsShown && !controlsStay) controlsShown = false else showControls() },
    )
    // Keys: the full screen holds the focus while its controls are hidden, so that any key (a
    // keyboard, a D-pad, a switch sending keys) reaches it and brings them back.
    val fullScreenFocus = remember { FocusRequester() }
    LaunchedEffect(fullScreen, controlsShown) {
        if (fullScreen && !controlsShown) runCatching { fullScreenFocus.requestFocus() }
    }
    LaunchedEffect(fullScreen) {
        if (fullScreen) runCatching { fullScreenFocus.requestFocus() }
    }
    // The button "whole picture" keeps clear of the state line where the line covers the picture.
    var stateLineBottom by remember { mutableFloatStateOf(0f) }
    var pictureTop by remember { mutableFloatStateOf(0f) }
    val zoomResetTop = if (fullScreen) with(LocalDensity.current) { (stateLineBottom - pictureTop).coerceAtLeast(0f).toDp() } else 0.dp
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Issue #114: two columns where the window is wider than high and each column still has
        // room. A phone upright in split screen is wider than high as well, but too narrow for two
        // columns. Issue #161: a tablet upright has one column, with the picture across its width,
        // not two with the picture in half of it. Issue #141: a low wide window (a phone in
        // landscape) gives the picture its whole height.
        val density = LocalDensity.current
        val direction = LocalLayoutDirection.current
        val sides = with(density) { (insets.getLeft(density, direction) + insets.getRight(density, direction)).toDp() }
        val windowWidth = maxWidth - sides
        val wide = WindowShape.homeTwoColumns(windowWidth.value, maxHeight.value)
        // Issue #161: the level bar of the full screen grows with the screen; a phone keeps 96 dp.
        val fullLevelWidth = WindowShape.fullScreenLevelDp(
            maxWidth.value,
            maxHeight.value,
            LocalConfiguration.current.smallestScreenWidthDp,
        ).dp
        val arrangement = when {
            pictureInPicture -> HomeArrangement.PIP
            fullScreen -> HomeArrangement.FULL
            wide && maxHeight < LOW_WINDOW_DP.dp -> HomeArrangement.LOW
            wide -> HomeArrangement.SPLIT
            else -> HomeArrangement.SINGLE
        }
        val withTopBar = arrangement == HomeArrangement.SINGLE || arrangement == HomeArrangement.SPLIT
        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .semantics { isTraversalGroup = true },
            // Issue #114, navigation B: the home screen is the one main screen. The camera screen and the
            // settings open above it from the top bar and lead back to it. Issue #141: in a low window
            // the symbols stand in the right column, and the full screen has none.
            topBar = {
                if (withTopBar) {
                    HomeTopBar(alarmSounding = ui.alarmSounding, insets = insets, onOpenCamera = onOpenCamera, onOpenSettings = onOpenSettings, several = cameraChoices.size >= 2)
                }
            },
            // Issue #141: the full screen is black around the picture, also behind a cutout.
            containerColor = if (fullScreen || pictureInPicture) Color.Black else MaterialTheme.colorScheme.background,
            // Edge to edge: the bar keeps clear of the system bars and of a cutout itself, the content
            // keeps clear of a cutout at the side through the padding of the scaffold. The bottom is
            // kept clear of the gesture bar by the layout below.
            contentWindowInsets = insets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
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
                    }
                    // Issue #141: in the full screen a tap beside the picture shows or hides the
                    // controls as well. The picture and the buttons take their own taps first.
                    .pointerInput(fullScreen) {
                        if (fullScreen) detectTapGestures { toggleControls() }
                    }
                    .then(
                        if (fullScreen) {
                            Modifier
                                .focusRequester(fullScreenFocus)
                                .onPreviewKeyEvent {
                                    // Seen, not taken: the key still moves the focus or presses a button.
                                    if (it.type == KeyEventType.KeyDown) showControls()
                                    false
                                }
                                .focusTarget()
                                .testTag("home_fullscreen_keys")
                        } else {
                            Modifier
                        },
                    ),
            ) {
                // A phone in landscape, split screen: less room around the parts, so that the state,
                // the chips and the buttons fit beside the picture.
                val compact = maxHeight < COMPACT_HEIGHT_DP.dp
                // The least the view keeps above the buttons at the bottom: the layout pins mute and
                // stop with "Acknowledge alarm" only while they take at most this share of the room
                // between the top bar and the gesture bar, and lets them scroll otherwise. In a low
                // wide window the card starts below the row of the symbols, which the state card
                // does not measure: there none is counted, and the symbol stays beside the state
                // (review of PR 297, round 3).
                val aboveButtons = if (arrangement == HomeArrangement.LOW) {
                    0
                } else {
                    ((constraints.maxHeight - insets.getBottom(density)).coerceAtLeast(0) * (1 - MAX_PINNED_SHARE)).toInt()
                }
                HomeLayout(
                    arrangement = arrangement,
                    // Issue #161: one column on a large tablet upright stays readable.
                    modifier = Modifier.readingColumn(enabled = arrangement == HomeArrangement.SINGLE),
                    viewportHeight = constraints.maxHeight,
                    bottomInset = insets.getBottom(density),
                    top = {
                        // Issue #93, decision of 12.12.2026: the state is the one thing this screen is
                        // for. The reasons for not hearing the camera follow right below its card.
                        StateCard(ui, camera?.settings?.name ?: stringResource(R.string.app_name), compact, aboveButtons, choosable = choosable && !ui.alarmSounding, onChoose = { choosing = true }, onOpenDoNotDisturb = onOpenDoNotDisturb)
                        HearingHints(ui, muted, onRaiseVolume, onOpenDoNotDisturb)
                        DeviceNoteHints(ui, onOpenDoNotDisturb)
                    },
                    // F7: while the picture is on screen, unless switched off in the settings; in the
                    // full screen as well, which is the same picture.
                    picture = {
                        Picture(
                            controller = controller,
                            cameraId = camera?.id.orEmpty(),
                            zoom = pictureZoom,
                            ui = ui,
                            // F7, F8a: never in the small window.
                            keepScreenOn = PictureInPicture.keepsScreenOn(keepScreenOn, ui.running, pictureInPicture),
                            fullScreen = fullScreen,
                            pictureInPicture = pictureInPicture,
                            onFullScreen = { askFullScreen() },
                            onTap = if (fullScreen) ({ toggleControls() }) else null,
                            tapLabel = stringResource(
                                if (controlsShown || controlsStay) R.string.action_hide_controls else R.string.action_show_controls,
                            ),
                            zoomResetTop = zoomResetTop,
                            modifier = Modifier.onGloballyPositioned {
                                pictureTop = it.boundsInRoot().top
                                val bounds = it.boundsInWindow()
                                onPictureBounds(
                                    android.graphics.Rect(
                                        bounds.left.roundToInt(),
                                        bounds.top.roundToInt(),
                                        bounds.right.roundToInt(),
                                        bounds.bottom.roundToInt(),
                                    ).takeIf { !it.isEmpty },
                                )
                            },
                        )
                    },
                    rest = {
                        Chips(ui, lowBatteryPercent)
                        Notices(ui, credentialsLost, onDismissNotice, onDismissEnded, onEndedHintShown)
                    },
                    disclaimer = { Text(stringResource(R.string.home_disclaimer), style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("home_disclaimer")) },
                    acknowledge = {
                        Acknowledge(ui, compact) {
                            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                            onAcknowledge()
                        }
                    },
                    // The same button, only measured: the room "acknowledge alarm" takes when an
                    // alarm begins, also while none sounds.
                    acknowledgeProbe = { AcknowledgeButton(compact, tagged = false) {} },
                    buttons = {
                        MainButtons(
                            controller = controller,
                            camera = camera,
                            cameraLoaded = cameraLoaded,
                            ui = ui,
                            muted = muted,
                            compact = compact,
                            onStart = onStart,
                            onAskStop = { askStop = true },
                            onOpenCamera = onSetUpCamera,
                        )
                    },
                    bar = {
                        Row(Modifier.testTag("home_bar_actions")) {
                            HomeBarActions(alarmSounding = ui.alarmSounding, onOpenCamera = onOpenCamera, onOpenSettings = onOpenSettings, several = cameraChoices.size >= 2)
                        }
                    },
                    full = {
                        if (arrangement == HomeArrangement.PIP) {
                            PictureInPictureOverlay(ui)
                        } else {
                            FullScreenOverlay(
                                ui = ui,
                                levelWidth = fullLevelWidth,
                                controlsShown = controlsShown || controlsStay,
                                onTouched = { controlsTouched++ },
                                onStateLineBottom = { stateLineBottom = it },
                                onLeave = { fullScreenAsked = false },
                            ) {
                                MainButtons(
                                    controller = controller,
                                    camera = camera,
                                    cameraLoaded = cameraLoaded,
                                    ui = ui,
                                    muted = muted,
                                    compact = true,
                                    onStart = onStart,
                                    onAskStop = { askStop = true },
                                    onOpenCamera = onSetUpCamera,
                                )
                            }
                        }
                    },
                )
            }
        }
    }
}

/**
 * The insets the home screen keeps clear of: the system bars, a cutout, the gesture bar. Tests set
 * their own through [LocalHomeInsets], to see the screen on a phone whose bars they choose.
 */
internal val LocalHomeInsets = staticCompositionLocalOf<WindowInsets?> { null }

@Composable
private fun homeInsets(): WindowInsets = LocalHomeInsets.current ?: WindowInsets.safeDrawing

/** The parts of the home screen, as [HomeLayout] places them. */
private enum class Part { TOP, PICTURE, REST, DISCLAIMER, BAR }

/** The layers of the home screen: the content that scrolls, what stays above it, and the full screen. */
private enum class Layer { CONTENT, OVERLAY, PROBE, FULL, MORE_BELOW }

/**
 * Issue #141: how the home screen arranges its parts. Each is an arrangement of the same parts in
 * the same layout, so that the picture keeps its view and the surface the player draws on (F8).
 */
internal enum class HomeArrangement {
    /** One column below the top bar: a phone upright, a narrow window. */
    SINGLE,

    /** Two columns below the top bar, the picture on the left, 2:1 where the right column keeps its room (2C). */
    SPLIT,

    /** A low wide window, a phone in landscape: the picture as high as the window, no top bar (2A). */
    LOW,

    /** The full screen: the picture alone, with the state line and the controls above it (1A). */
    FULL,

    /** F8a, issue #242: the small window of picture-in-picture: the picture alone, a badge, no button. */
    PIP,
}

/**
 * Issue #114: one layout for every form of the home screen, so that turning the phone never moves
 * the picture to another place in the composition: its view, and the surface the player draws on,
 * stay as they are (F6). Issue #141: the same holds for the full screen and the low window; they
 * are other arrangements ([HomeArrangement]) of the same parts. Everything scrolls together when
 * it does not fit (a small phone, a large font), but the buttons at the bottom stay where they are,
 * above the content, and so does the left column in two columns. In portrait the disclaimer stands
 * right above the buttons.
 *
 * The buttons are not part of what scrolls: a scrolling area takes the first tap during a fling
 * for itself, to stop it, and "acknowledge alarm" must take the first tap (review of PR 119). They
 * lie above the content, on a surface that takes every tap, so that nothing scrolled behind them
 * can be hit through a gap between them, and the content keeps their room free at its end.
 *
 * Mute and stop stay at the bottom where they and the room of "acknowledge alarm" take at most
 * [MAX_PINNED_SHARE] of the window. That room is the button at its real size, measured also while
 * no alarm sounds, so the decision depends on the window, the font and whether monitoring runs
 * (one button to start, or mute and stop), never on an alarm or a tap: a tap on mute changes what
 * stands under the state but does not move buttons that stay at the bottom, an alarm that begins
 * puts its button above them, and acknowledging leaves its place empty. In a smaller window (split
 * screen, a large font) mute and stop follow the content at its end, so that they never cover the
 * state, and the content keeps the room of "acknowledge alarm" free below them, blank while no
 * alarm sounds. There a hint that appears under the state (muted, for one) moves them down with
 * the content. "Acknowledge alarm" stays in every window: it is the one thing to tap during an
 * alarm (issue #93).
 *
 * Portrait: state, picture, chips and notices one below the other. Two columns: the picture on the
 * left, as large as the column and the window allow, with the disclaimer below it; the rest and
 * the buttons on the right. A low window: the picture on the left as high as the window, the
 * symbols of the top bar at the top of the right column, the disclaimer beside them where it fits
 * there, else above the buttons. The full screen: the picture whole in the middle, [full] above it.
 */
@Composable
private fun HomeLayout(
    arrangement: HomeArrangement,
    modifier: Modifier = Modifier,
    viewportHeight: Int,
    bottomInset: Int,
    acknowledgeProbe: @Composable () -> Unit,
    top: @Composable () -> Unit,
    picture: @Composable () -> Unit,
    rest: @Composable () -> Unit,
    disclaimer: @Composable () -> Unit,
    acknowledge: @Composable () -> Unit,
    buttons: @Composable () -> Unit,
    bar: @Composable () -> Unit,
    full: @Composable () -> Unit,
) {
    val scroll = rememberScrollState()
    val background = MaterialTheme.colorScheme.background
    // Where the content leaves room for buttons that scroll with it, in its own coordinates. The
    // content writes it as it is measured, before the buttons are placed.
    val flowAt = remember { mutableIntStateOf(0) }
    val whole = arrangement == HomeArrangement.FULL || arrangement == HomeArrangement.PIP
    // O13, F8: more is below when more than a rounding of the layout is: one pixel left to scroll
    // hides nothing, and a fade over it said otherwise (screens check, foldable inner screen at
    // font 1.3). Derived, so that scrolling changes it only when it flips.
    val slack = with(LocalDensity.current) { max(MORE_BELOW_SLACK_DP.dp.toPx(), 1f) }
    val moreToScroll by remember(slack) { derivedStateOf { scroll.maxValue - scroll.value > slack } }
    SubcomposeLayout(
        modifier
            .fillMaxSize()
            .clipToBounds(),
    ) { constraints ->
        val width = constraints.maxWidth
        val edge = EDGE_DP.dp.roundToPx()
        val columnGap = (if (arrangement == HomeArrangement.LOW) LOW_COLUMN_GAP_DP else COLUMN_GAP_DP).dp.roundToPx()
        // The room between the top bar and the gesture bar.
        val room = (viewportHeight - bottomInset).coerceAtLeast(0)
        val columns = (width - 2 * edge - columnGap).coerceAtLeast(0)
        val leftWidth = when (arrangement) {
            // Issue #141, 2C: two thirds for the picture where the right column keeps its room,
            // never less than half.
            HomeArrangement.SPLIT -> max(columns / 2, min(columns * 2 / 3, columns - SPLIT_RIGHT_DP.dp.roundToPx()))
            // Issue #141, 2A: as wide as the picture is at the height of the window, where the
            // right column keeps its room; never less than half, unless the picture is narrower.
            HomeArrangement.LOW -> {
                val asHigh = (room - edge).coerceAtLeast(0) * PICTURE_WIDTH / PICTURE_HEIGHT
                max(min(asHigh, columns / 2), min(asHigh, columns - LOW_RIGHT_DP.dp.roundToPx()))
            }
            else -> 0
        }
        val columnX = if (leftWidth > 0) edge + leftWidth + columnGap else edge
        // The buttons have a margin of their own, and a background as wide as their column.
        val actionsX = columnX - edge
        val actionsWidth = width - actionsX
        val overlay = subcompose(Layer.OVERLAY) {
            // The surface below what stays at the bottom: what scrolls behind it does not show
            // through, and a tap on it reaches nothing behind it.
            Box(
                Modifier
                    .background(background)
                    .pointerInput(Unit) {}
                    .testTag("home_bottom_actions"),
            )
            // The buttons after the content, before the top bar (O11); acknowledging first. The
            // full screen has its own (and an alarm ends it).
            Box(
                Modifier.semantics {
                    isTraversalGroup = true
                    traversalIndex = ACKNOWLEDGE_ORDER
                },
            ) { if (!whole) acknowledge() }
            Box(
                Modifier.semantics {
                    isTraversalGroup = true
                    traversalIndex = 1f
                },
            ) { if (!whole) buttons() }
        }
        val acknowledgePart = overlay[1].measure(Constraints.fixedWidth(actionsWidth))
        val buttonsPart = overlay[2].measure(Constraints.fixedWidth(actionsWidth))
        // Measured, never placed, and nothing of it reaches TalkBack or the tests.
        val probe = subcompose(Layer.PROBE) {
            Box(Modifier.clearAndSetSemantics {}) { acknowledgeProbe() }
        }.single().measure(Constraints.fixedWidth(actionsWidth))
        val alarmRoom = max(acknowledgePart.height, probe.height)
        val pinButtons = buttonsPart.height + alarmRoom <= room * MAX_PINNED_SHARE
        val pinned = acknowledgePart.height + if (pinButtons) buttonsPart.height else 0
        // The content keeps free at its end what stays; where mute and stop scroll, also the room
        // of "acknowledge alarm", so that it never comes to stand on them.
        val kept = when {
            whole -> 0
            pinButtons -> pinned
            else -> alarmRoom
        }
        val content = subcompose(Layer.CONTENT) {
            HomeContent(
                arrangement = arrangement,
                viewportHeight = viewportHeight,
                room = room,
                leftWidth = leftWidth,
                columnX = columnX,
                kept = kept,
                bottomInset = bottomInset,
                flowHeight = if (pinButtons || whole) 0 else buttonsPart.height,
                // "Acknowledge alarm" stands: an alarm or a test alarm is shown.
                alarm = acknowledgePart.height > 0,
                scroll = scroll,
                flowAt = flowAt,
                top = top,
                picture = picture,
                rest = rest,
                disclaimer = disclaimer,
                bar = bar,
            )
        }.single().measure(Constraints.fixed(width, viewportHeight))
        val shield = overlay[0].measure(Constraints.fixed(actionsWidth, pinned + bottomInset))
        // O13, F8: while more of the content is below what is in view, a fade at the lower edge of
        // the view says so; during an alarm on a small phone or with a large font the safety note
        // would otherwise stay unseen until someone happens to scroll. Still, and nothing for TalkBack,
        // which reads the content whole. Read here, so that only its change measures again.
        val moreBelow = if (!whole && moreToScroll && noteHelpForTests) {
            subcompose(Layer.MORE_BELOW) {
                Box(
                    Modifier
                        .background(Brush.verticalGradient(listOf(background.copy(alpha = 0f), background)))
                        .testTag("home_more_below"),
                )
            }.single().measure(Constraints.fixed(actionsWidth, MORE_BELOW_DP.dp.roundToPx()))
        } else {
            null
        }
        // Issue #141: the state line and the controls of the full screen, above the picture.
        val fullPart = if (whole) subcompose(Layer.FULL) { full() }.single().measure(Constraints.fixed(width, room)) else null
        layout(width, viewportHeight) {
            content.place(0, 0)
            moreBelow?.place(actionsX, viewportHeight - shield.height - moreBelow.height)
            // Read here, so that scrolling only places the buttons again.
            if (!pinButtons) buttonsPart.place(actionsX, flowAt.intValue - scroll.value)
            // Above what scrolls behind them. A button to acknowledge higher than the window
            // starts at its top.
            val pinnedY = max(0, room - pinned)
            if (!whole) shield.place(actionsX, viewportHeight - shield.height)
            acknowledgePart.place(actionsX, pinnedY)
            if (pinButtons) buttonsPart.place(actionsX, pinnedY + acknowledgePart.height)
            fullPart?.place(0, 0)
        }
    }
}

/**
 * What scrolls on the home screen, see [HomeLayout]. It keeps [kept] free at its end above the
 * gesture bar, and [flowHeight] for mute and stop where they scroll with it; [flowAt] says where.
 * In the full screen it holds the picture alone; the other parts are empty then.
 */
@Composable
private fun HomeContent(
    arrangement: HomeArrangement,
    viewportHeight: Int,
    room: Int,
    leftWidth: Int,
    columnX: Int,
    kept: Int,
    bottomInset: Int,
    flowHeight: Int,
    alarm: Boolean,
    scroll: ScrollState,
    flowAt: MutableIntState,
    top: @Composable () -> Unit,
    picture: @Composable () -> Unit,
    rest: @Composable () -> Unit,
    disclaimer: @Composable () -> Unit,
    bar: @Composable () -> Unit,
) {
    val whole = arrangement == HomeArrangement.FULL || arrangement == HomeArrangement.PIP
    val low = arrangement == HomeArrangement.LOW
    // F5a, F8: the words a picture may show instead of the camera's, the longest of them ruling.
    // During an alarm the picture is never made lower than they need (see below).
    val placeholderTexts = PLACEHOLDER_TEXTS.map { stringResource(it) }
    val placeholderStyle = placeholderTextStyle()
    val placeholderMeasurer = rememberTextMeasurer()
    Layout(
        content = {
            // The parts stay in their places of the composition in every arrangement; only what
            // they hold changes. So the picture is never composed anew.
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                // O11: the state first, wherever it stands on the screen.
                modifier = Modifier
                    .layoutId(Part.TOP)
                    .semantics {
                        isTraversalGroup = true
                        traversalIndex = -1f
                    },
            ) { if (!whole) top() }
            Box(Modifier.layoutId(Part.PICTURE), propagateMinConstraints = true) { picture() }
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.layoutId(Part.REST)) { if (!whole) rest() }
            Box(Modifier.layoutId(Part.DISCLAIMER)) { if (!whole) disclaimer() }
            // Issue #141, 2A: the symbols of the top bar; TalkBack reads them last, as the bar (O11).
            Box(
                Modifier
                    .layoutId(Part.BAR)
                    .semantics {
                        isTraversalGroup = true
                        traversalIndex = BAR_ORDER
                    },
            ) { if (low) bar() }
        },
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .testTag("home_content"),
    ) { measurables, constraints ->
        fun part(part: Part) = measurables.first { it.layoutId == part }
        val width = constraints.maxWidth
        val edge = EDGE_DP.dp.roundToPx()
        val gap = GAP_DP.dp.roundToPx()
        if (whole) {
            // The picture whole, as large as the screen allows, in its middle (issue #141: shown
            // whole; a zoom fills the screen where wanted).
            val pictureWidth = min(width, room * PICTURE_WIDTH / PICTURE_HEIGHT)
            val pictureHeight = pictureWidth * PICTURE_HEIGHT / PICTURE_WIDTH
            val picturePart = part(Part.PICTURE).measure(Constraints.fixed(pictureWidth, pictureHeight))
            if (flowAt.intValue != 0) flowAt.intValue = 0
            return@Layout layout(width, viewportHeight) {
                // Read here, as in two columns: the picture stands still.
                picturePart.place((width - pictureWidth) / 2, scroll.value + (room - pictureHeight) / 2)
            }
        }
        val split = arrangement == HomeArrangement.SPLIT
        val columns = arrangement != HomeArrangement.SINGLE
        val columnWidth = (width - edge - columnX).coerceAtLeast(0)
        val topPart = part(Part.TOP).measure(Constraints.fixedWidth(columnWidth))
        val restPart = part(Part.REST).measure(Constraints.fixedWidth(columnWidth))
        // 2A: the symbols at the top of the right column, the disclaimer beside them where it
        // takes hardly more height than they do.
        val barPart = if (low) part(Part.BAR).measure(Constraints(maxWidth = columnWidth)) else null
        val beside = if (barPart != null) (columnWidth - barPart.width - gap).coerceAtLeast(0) else 0
        val disclaimerText = part(Part.DISCLAIMER)
        val disclaimerBeside = barPart != null && beside > 0 &&
            disclaimerText.minIntrinsicHeight(beside) <= barPart.height + BESIDE_SLACK_DP.dp.roundToPx()
        // In two columns the disclaimer stands below the picture, where the left column has room.
        val disclaimerWidth = when {
            disclaimerBeside -> beside
            split -> leftWidth
            else -> columnWidth
        }
        val disclaimerPart = disclaimerText.measure(Constraints.fixedWidth(disclaimerWidth))
        // The picture of the camera is 16:9: as wide as its column, in two columns no higher than
        // the window leaves beside the disclaimer, above the gesture bar, and in a low window as
        // high as the window.
        val pictureWidth = when (arrangement) {
            HomeArrangement.SPLIT -> {
                val high = (room - 2 * edge - disclaimerPart.height - gap).coerceAtLeast(0)
                min(leftWidth, high * PICTURE_WIDTH / PICTURE_HEIGHT)
            }
            HomeArrangement.LOW -> min(leftWidth, (room - edge).coerceAtLeast(0) * PICTURE_WIDTH / PICTURE_HEIGHT)
            else -> {
                // O13, F8: during an alarm the safety note is read whole without scrolling where
                // the picture can make room for it. Upright, the picture as wide as the column
                // pushes the note behind "acknowledge alarm" where the state or its cause takes two
                // lines (Spanish, Italian, Dutch on a phone 731 dp high). Then the picture gets
                // smaller, never below [MIN_PICTURE_SHARE] of its height, and only where that makes
                // everything fit: where it does not (a large font on a small phone), the content
                // scrolls as before and the note comes whole into view at its end. Without an
                // alarm the picture keeps its size and the content scrolls where it must (review of
                // PR 282): the size of the picture changes only when an alarm begins or ends.
                val full = columnWidth
                if (flowHeight > 0 || !alarm || !noteHelpForTests) {
                    full
                } else {
                    val restExtra = if (restPart.height > 0) gap + restPart.height else 0
                    val stateTop = edge / 2
                    val fits = room - kept - (stateTop + topPart.height + gap) - restExtra - 2 * gap - disclaimerPart.height
                    val fullHeight = full * PICTURE_HEIGHT / PICTURE_WIDTH
                    // Also never so low that "whole picture" of a zoomed picture would not fit in it.
                    val base = max((fullHeight * MIN_PICTURE_SHARE).toInt(), MIN_PICTURE_HEIGHT_DP.dp.roundToPx())
                    // Nor so low that the words standing in for the picture (F5a, F8) would not fit
                    // (screens check: "Kein Bild, solange die Überwachung aus ist" cut off in a test
                    // alarm at font 2.0). The longest of them, measured at the width of the lowest
                    // picture allowed so far, which is where they need the most lines: so the size
                    // still changes only when an alarm begins or ends, never when a placeholder
                    // comes or goes during it.
                    val pad = 2 * PLACEHOLDER_TIGHT_DP.dp.roundToPx()
                    val wordsWidth = (base * PICTURE_WIDTH / PICTURE_HEIGHT - pad).coerceAtLeast(1)
                    val words = placeholderTexts.maxOf { text ->
                        placeholderMeasurer.measure(text, placeholderStyle, constraints = Constraints(maxWidth = wordsWidth)).size.height
                    } + pad
                    val least = min(fullHeight, max(base, words))
                    when {
                        fits >= fullHeight -> full
                        fits >= least -> fits * PICTURE_WIDTH / PICTURE_HEIGHT
                        else -> full
                    }
                }
            }
        }
        val pictureHeight = pictureWidth * PICTURE_HEIGHT / PICTURE_WIDTH
        val picturePart = part(Part.PICTURE).measure(Constraints.fixed(pictureWidth, pictureHeight))

        val topY = edge / 2
        // Where the state begins: below the symbols in a low window.
        val barRow = when {
            barPart == null -> 0
            disclaimerBeside -> max(barPart.height, disclaimerPart.height)
            else -> barPart.height
        }
        val headY = if (barPart != null) topY + barRow + BAR_GAP_DP.dp.roundToPx() else topY
        val pictureY = headY + topPart.height + gap
        val restTop = if (columns) headY + topPart.height else pictureY + pictureHeight
        val restY = if (restPart.height > 0) restTop + gap else restTop
        val restBottom = restY + restPart.height
        val flows = flowHeight > 0
        // Portrait, and a low window where the disclaimer is not beside the symbols: the disclaimer
        // right above the buttons, or below the rest where that is longer. Buttons that scroll
        // follow it at the end of the content, right above what stays.
        val disclaimerAbove = !split && !disclaimerBeside
        val disclaimerY = if (flows) restBottom + gap else max(restBottom + gap, room - kept - disclaimerPart.height - gap)
        val flowY = if (disclaimerAbove) disclaimerY + disclaimerPart.height else restBottom
        if (flowAt.intValue != flowY) flowAt.intValue = flowY
        val contentBottom = when {
            flows -> flowY + flowHeight
            disclaimerAbove -> disclaimerY + disclaimerPart.height + gap
            else -> restBottom + gap
        }
        val height = max(contentBottom + kept + bottomInset, viewportHeight)
        layout(width, height) {
            topPart.place(columnX, headY)
            restPart.place(columnX, restY)
            if (barPart != null) barPart.place(columnX + columnWidth - barPart.width, topY + (barRow - barPart.height) / 2)
            if (columns) {
                // The left column stays where it is while the right one scrolls. Read here, so
                // that scrolling only places it again.
                val left = pictureHeight + if (split) gap + disclaimerPart.height else 0
                val leftY = scroll.value + max(topY, (room - left) / 2)
                picturePart.place(edge + (leftWidth - pictureWidth) / 2, leftY)
                when {
                    split -> disclaimerPart.place(edge, leftY + pictureHeight + gap)
                    disclaimerBeside -> disclaimerPart.place(columnX, topY + (barRow - disclaimerPart.height) / 2)
                    else -> disclaimerPart.place(columnX, disclaimerY)
                }
            } else {
                // A picture made smaller for the safety note stands in the middle of the column.
                picturePart.place(columnX + (columnWidth - pictureWidth) / 2, pictureY)
                disclaimerPart.place(columnX, disclaimerY)
            }
        }
    }
}

/**
 * Issue #114, navigation B: the name of the app, and the ways to the camera screen and the settings
 * as symbols at the top right. With a large font the name gets smaller instead of pushing the
 * symbols off the screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomeTopBar(alarmSounding: Boolean, insets: WindowInsets, onOpenCamera: () -> Unit, onOpenSettings: () -> Unit, several: Boolean) {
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
        actions = { HomeBarActions(alarmSounding, onOpenCamera, onOpenSettings, several) },
        // The top of the screen and, in landscape, a cutout at the side.
        windowInsets = insets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        // O11: TalkBack reads the state and the rest of the screen first, the bar last.
        modifier = Modifier
            .semantics { traversalIndex = 1f }
            .testTag("home_top_bar"),
    )
}

/**
 * The symbols of the top bar, also in the right column of a low window (issue #141). While an
 * alarm sounds the settings cannot be opened: they have no button to acknowledge it (issue #93).
 * The camera screen has one and stays within reach.
 */
@Composable
private fun HomeBarActions(alarmSounding: Boolean, onOpenCamera: () -> Unit, onOpenSettings: () -> Unit, several: Boolean) {
    BarAction(
        icon = R.drawable.ic_videocam,
        // Issue #250: with two or more cameras the symbol opens their list, and is named so.
        label = stringResource(if (several) R.string.action_cameras else R.string.action_camera),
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
    // Issue #261: "Do not disturb" that silences the alarm, or the sound on a Bluetooth device.
    ui.deviceNote -> StateTone.WARNING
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
 * surface, "off" the grey surface it always had (issue #93), a warning the amber warning container
 * and an alarm the red error container: red belongs to the alarm alone. An alarm has a thick
 * border and a bell in the full error colour as well, which also tell it from a warning without
 * the colours; the full error colour itself belongs to the button that acknowledges it, the one
 * thing to tap. Only roles of the theme, so that another colour scheme changes the theme and
 * nothing here. The level of the sound stands on the card while sound arrives (F30). In a
 * [compact] window there is less room around it.
 */
@Composable
private fun StateCard(
    ui: MonitorUi,
    name: String,
    compact: Boolean,
    aboveButtons: Int,
    choosable: Boolean = false,
    onChoose: () -> Unit = {},
    onOpenDoNotDisturb: () -> Unit = {},
) {
    val tone = stateTone(ui)
    val symbol = stateSymbol(ui)
    val colors = MaterialTheme.colorScheme
    val extended = NapTheme.extended
    val alarm = ui.alarm || ui.alarmSounding
    val (container, content) = when {
        alarm -> colors.errorContainer to colors.onErrorContainer
        tone == StateTone.WARNING -> extended.warningContainer to extended.onWarningContainer
        tone == StateTone.OFF -> colors.surfaceVariant to colors.onSurfaceVariant
        else -> colors.surfaceContainer to colors.onSurface
    }
    val spacing = if (compact) COMPACT_SPACING_DP.dp else 12.dp
    Card(
        shape = RoundedCornerShape(CARD_RADIUS_DP.dp),
        colors = CardDefaults.cardColors(containerColor = container, contentColor = content),
        border = if (alarm) BorderStroke(ALARM_BORDER_DP.dp, colors.error) else null,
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
            verticalArrangement = Arrangement.spacedBy(spacing),
            modifier = Modifier.padding(if (compact) COMPACT_CARD_PADDING_DP.dp else CARD_PADDING_DP.dp),
        ) {
            StateHead(ui, name, tone, symbol, content, container, compact, aboveButtons, choosable, onChoose)
            // F23 (issue #326): the tone of the alarm or of the test alarm is not heard; the same
            // sentence as on the alarm screen, below the state and its cause as there. On the red
            // card of an alarm in its colours, as there; the test is no alarm, and its card keeps
            // the warning colour for it (F8).
            if (ui.alarmSounding || ui.testAlarmSounding) {
                AlarmToneMissingNote(
                    tag = "home_alarm_tone_missing",
                    color = if (alarm) content else NapTheme.extended.warning,
                    style = MaterialTheme.typography.titleMedium,
                    // Review of PR #357: the way to the mode's page below its sentence, only while
                    // monitoring is off (test alarm, the alarm that says monitoring ended). While
                    // monitoring runs, the button of the notes below the card is that way
                    // (DeviceNoteHints), and there is never a second one.
                    onOpenSetting = if (ui.running) null else onOpenDoNotDisturb,
                )
            }
            // F30: only while sound really arrives. The last level of a dead stream would lie.
            if (ui.state == WatchdogState.CONNECTED) {
                if (!compact) HorizontalDivider(color = content.copy(alpha = DIVIDER_ALPHA))
                SoundLevel(ui.levelDbfs, warning = tone == StateTone.WARNING, content = content, compact = compact)
            }
        }
    }
}

/**
 * The symbol, the name of the camera small above the state, and the state as the largest text of
 * the screen. Beside each other where the longest word of the state fits beside the symbol, else
 * one below the other; a word that fits no line at all gets a smaller size, and is only then
 * divided (German has long words, and the font may be twice as large).
 *
 * The cause below the state moves the symbol above the texts too where its longest word does not
 * fit beside it, but only where the symbol, the camera's name and the first line of the state then
 * still stand above the buttons at the bottom ([aboveButtons], in pixels, the least view the layout
 * keeps above them): the first line of the state in view above "Acknowledge alarm" (F8) outranks
 * an undivided cause. Elsewhere the symbol stays beside and the cause is divided by syllables.
 *
 * One layout places the symbol beside or above the words: the line TalkBack announces stays the
 * same node when the state changes from one form to the other, so that its change is announced.
 */
@Composable
private fun StateHead(
    ui: MonitorUi,
    name: String,
    tone: StateTone,
    symbol: StateSymbol,
    content: Color,
    container: Color,
    compact: Boolean,
    aboveButtons: Int,
    choosable: Boolean,
    onChoose: () -> Unit,
) {
    // Section 8.1: the state alone is the largest line; its cause, of every state that has one
    // ("Interrupted", "Alarm", and "Connecting…" of a start whose first attempt failed, F22a),
    // follows on a second line, smaller, like a reason.
    val state = if (ui.running) ui.stateText else stringResource(R.string.home_monitoring_off)
    val detail = if (ui.running) ui.stateCause else ""
    val large = MaterialTheme.typography.headlineMedium
    val smaller = MaterialTheme.typography.headlineSmall
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val badge = if (compact) COMPACT_SYMBOL_DP else SYMBOL_DP
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val room = constraints.maxWidth
        // Each part rounded as the layout rounds it, so that a word exactly as wide as the room
        // beside the symbol is not divided by one pixel.
        val besideRoom = room - with(density) { badge.dp.roundToPx() + SYMBOL_GAP_DP.dp.roundToPx() }
        val word = remember(state, large, measurer) { longestWordWidth(measurer, state, large) }
        // Divided only where a word fits no line even in the smaller size; elsewhere the lines
        // break between words.
        val smallerWord = remember(state, smaller, measurer) { longestWordWidth(measurer, state, smaller) }
        val style = (if (word <= room) large else smaller).copy(
            hyphens = if (word <= room || smallerWord <= room) Hyphens.None else Hyphens.Auto,
            lineBreak = LineBreak.Heading,
        )
        // The cause below the state stands in the same column: beside only where its longest word
        // fits there too (issue #264, screens check: "fehlgeschlagen" divided beside the symbol in
        // German on a phone 320 dp wide at twice the font), and only where the window is high
        // enough that the first line of the state stays in view (see above).
        val detailStyle = MaterialTheme.typography.bodyLarge
        val detailWord = remember(detail, detailStyle, measurer) { if (detail.isEmpty()) 0 else longestWordWidth(measurer, detail, detailStyle) }
        // Measured as it would stand with the symbol above: from the top of the content to the end
        // of the first line of the state (issue #264, review of PR 297), the camera's name with
        // as many lines as it takes, and a choosable name at least as high as its arrow (issue
        // #329: the rest of its row of 48 dp lies over the gap above it and the state below it).
        val nameStyle = MaterialTheme.typography.titleSmall
        val aboveNeed = remember(name, state, nameStyle, style, room, compact, choosable, measurer, density) {
            with(density) {
                val nameHeight = measurer.measure(name, nameStyle, constraints = Constraints(maxWidth = room)).size.height
                    .let { if (choosable) max(it, ARROW_DP.dp.roundToPx()) else it }
                val firstLine = measurer.measure(state, style, constraints = Constraints(maxWidth = room)).getLineBottom(0).toInt()
                val cardPadding = (if (compact) COMPACT_CARD_PADDING_DP else CARD_PADDING_DP).dp.roundToPx()
                (EDGE_DP / 2).dp.roundToPx() + cardPadding + badge.dp.roundToPx() + 12.dp.roundToPx() + nameHeight + firstLine
            }
        }
        val causeMayMoveSymbol = aboveNeed <= aboveButtons
        val beside = word <= besideRoom && (detailWord <= besideRoom || !causeMayMoveSymbol)
        val detailRoom = if (beside) besideRoom else room
        // Issue #329: how far the row of a choosable name may reach above the texts, into the
        // padding of the card, without being cut by its edge.
        val reach = with(density) { (if (compact) COMPACT_CARD_PADDING_DP else CARD_PADDING_DP).dp.roundToPx() }
        val span = remember { NameSpan() }
        Layout(
            content = {
                StateBadge(symbol, tone, content, container, alarm = ui.alarm || ui.alarmSounding, size = badge)
                StateTexts(name, tone, state, detail, style, detailStyle.copy(hyphens = if (detailWord <= detailRoom) Hyphens.None else Hyphens.Auto), content, choosable, onChoose, span)
            },
        ) { measurables, constraints ->
            val symbolPart = measurables[0].measure(Constraints())
            val apart = (if (beside) SYMBOL_GAP_DP else 12).dp.roundToPx()
            val textRoom = if (beside) (constraints.maxWidth - symbolPart.width - apart).coerceAtLeast(0) else constraints.maxWidth
            val texts = measurables[1].measure(Constraints(maxWidth = textRoom))
            // Issue #329: the words are placed, not the row of 48 dp to tap a choosable name. Its
            // room above the name ([seenTop]) lies in the card's padding or over the symbol's
            // gap, so that the name stands as close to the edge of the card, or to the symbol,
            // as a name that cannot be tapped.
            val seenTop = span.seenTop
            val seen = texts.height - seenTop
            var height = if (beside) max(symbolPart.height, seen) else symbolPart.height + apart + seen
            val textsAt = if (beside) {
                val centred = (height - seen) / 2 - seenTop
                if (centred < -reach) {
                    height = max(height, texts.height - reach)
                    -reach
                } else {
                    centred
                }
            } else {
                symbolPart.height + apart - seenTop
            }
            layout(constraints.maxWidth, height) {
                if (beside) {
                    symbolPart.place(0, (height - symbolPart.height) / 2)
                    texts.place(symbolPart.width + apart, textsAt)
                } else {
                    symbolPart.place(0, 0)
                    texts.place(0, textsAt)
                }
            }
        }
    }
}

/**
 * The name of the camera, the state, and the cause of a failed first attempt below it.
 *
 * Issue #329: the row of a choosable name is 48 dp high to tap (F1a), much higher than its words.
 * The state follows the words of the name, not the row, so that the name and the state read as one,
 * as they do where the name cannot be tapped; the lower part of the row lies over the top of the
 * state, which takes no taps, and a tap there still opens the choice. The texts leave in [span]
 * where the words of the name begin, so that [StateHead] places the words, not the row.
 */
@Composable
private fun StateTexts(
    name: String,
    tone: StateTone,
    state: String,
    detail: String,
    style: TextStyle,
    detailStyle: TextStyle,
    content: Color,
    choosable: Boolean,
    onChoose: () -> Unit,
    span: NameSpan,
) {
    Layout(
        content = {
            StateName(name, tone, content, choosable, onChoose, span)
            Column {
                // O11: TalkBack hears the cause with the state, in the one announcement of the line. The
                // second line appears and goes with the cause; a live region of its own would not be
                // announced as it appears, or the cause twice.
                StateHeadline(state, style, content, spoken = StateWords(state, detail).spoken)
                if (detail.isNotEmpty()) {
                    Text(
                        text = detail,
                        style = detailStyle,
                        color = content,
                        modifier = Modifier
                            .semantics { hideFromAccessibility() }
                            .testTag("home_state_detail"),
                    )
                }
            }
        },
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val head = measurables[0].measure(loose)
        val asBefore = nameRowAsBeforeForTests
        // The row centres the words and the arrow: what is seen of it is as high as the higher.
        val seen = if (choosable && !asBefore) min(max(span.words, span.arrow), head.height) else head.height
        val top = (head.height - seen) / 2
        val bottom = top + seen
        span.seenTop = top
        val rest = measurables[1].measure(loose)
        val width = max(head.width, rest.width).coerceIn(constraints.minWidth, constraints.maxWidth)
        val height = (bottom + rest.height).coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(width, height) {
            head.place(0, 0)
            rest.place(0, bottom)
        }
    }
}

/**
 * Issue #329: what the measurement of the camera's name leaves for the layouts around it, in
 * pixels: the height of its words and of its arrow, as the row measured them, and how far below
 * the top of [StateTexts] the words begin. Plain fields, written while measuring and read right
 * after by the layout that measured: no state to observe, and no alignment line, whose query
 * would lay out the texts during the measurement of [StateHead]. An intrinsic query of this part
 * of the layout would write wrong values into it; none can come, as it stands in the
 * BoxWithConstraints of [StateHead], which answers no intrinsic query.
 */
private class NameSpan {
    var words = 0
    var arrow = 0
    var seenTop = 0
}

/** Passes the height of what it modifies to [into] each time that is measured. */
private fun Modifier.heightInto(into: (Int) -> Unit): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    into(placeable.height)
    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
}

/** The name of the camera, small above the state; a button to choose the camera where [choosable]. */
@Composable
private fun StateName(name: String, tone: StateTone, content: Color, choosable: Boolean, onChoose: () -> Unit, span: NameSpan) {
    val nameColor = if (tone == StateTone.CALM) MaterialTheme.colorScheme.onSurfaceVariant else content
    if (choosable) {
        // Issue #250, F1a: the name is the way to the choice of the camera; 48 dp to tap, with
        // a small arrow, and TalkBack hears what a tap does.
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .heightIn(min = MIN_TOUCH_DP.dp)
                .clickable(role = Role.Button, onClickLabel = stringResource(R.string.home_choose_camera), onClick = onChoose)
                .testTag("home_choose_camera"),
        ) {
            Text(
                text = name,
                style = MaterialTheme.typography.titleSmall,
                color = nameColor,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .heightInto { span.words = it }
                    .testTag("home_title"),
            )
            Icon(
                painterResource(R.drawable.ic_expand_more),
                contentDescription = null,
                tint = nameColor,
                modifier = Modifier
                    .padding(start = 4.dp)
                    .size(ARROW_DP.dp)
                    .heightInto { span.arrow = it },
            )
        }
    } else {
        Text(
            text = name,
            style = MaterialTheme.typography.titleSmall,
            color = nameColor,
            modifier = Modifier.testTag("home_title"),
        )
    }
}

/**
 * The round symbol of the state. Its shape says the kind of state also to someone who cannot tell
 * the colours apart. TalkBack does not read it: the state beside it says the same in words. An
 * alarm has its bell in the full error colour, an outage its broken link on the warning container.
 */
@Composable
private fun StateBadge(symbol: StateSymbol, tone: StateTone, content: Color, container: Color, alarm: Boolean, size: Int) {
    val colors = MaterialTheme.colorScheme
    val (circle, drawn) = when {
        alarm -> colors.error to colors.onError
        tone == StateTone.WARNING -> content to container
        symbol == StateSymbol.CONNECTED -> colors.primaryContainer to colors.onPrimaryContainer
        tone == StateTone.OFF -> content.copy(alpha = BADGE_ALPHA) to content
        else -> colors.primary.copy(alpha = BADGE_ALPHA) to colors.primary
    }
    val label = stringResource(symbol.label)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size.dp)
            .clip(CircleShape)
            .background(circle),
    ) {
        Icon(
            painterResource(symbol.icon),
            contentDescription = label,
            tint = drawn,
            modifier = Modifier
                .size((size / 2).dp)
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
internal fun longestWordWidth(measurer: TextMeasurer, text: String, style: TextStyle): Int =
    text.split(' ', '\n').filter { it.isNotEmpty() }.maxOfOrNull { word ->
        measurer.measure(word, style = style, softWrap = false, maxLines = 1).size.width
    } ?: 0

/**
 * Why the user does not hear the camera, right below the state. The same order as the media card
 * (Hearing): the service sets volumeZero only when neither the user's mute nor a call explains the
 * silence, for example once the user asked for the sound during a call.
 */
@Composable
private fun HearingHints(ui: MonitorUi, muted: Boolean, onRaiseVolume: () -> Unit, onOpenDoNotDisturb: () -> Unit) {
    if (ui.running && ui.volumeZero && ui.volumeZeroByDnd) {
        // Owner decisions of 23.12.2026 (issue #261): a mode of "Do not disturb" mutes the camera
        // (total silence, or priority mode without media), and turning up cannot help: Android
        // refuses it. The hint names the cause. Its way out is the button of the note about the
        // alarm right below (DeviceNoteHints); a mode that lets alarms through has no such note,
        // so the hint brings its own then.
        Text(
            (stringResource(R.string.home_volume_zero_dnd_hint) + " " + ui.noiseHint).trim(),
            color = NapTheme.extended.warning,
            modifier = Modifier
                .semantics { liveRegion = LiveRegionMode.Polite }
                .testTag("home_volume_zero_dnd_hint"),
        )
        if (!ui.alarmSilencedByDnd) {
            OutlinedButton(
                onClick = onOpenDoNotDisturb,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("home_volume_zero_open_dnd"),
            ) {
                Text(stringResource(R.string.action_open_setting))
            }
        }
    } else if (ui.running && ui.volumeZero) {
        // F11, F33: the media volume of the phone at zero is silence as well, and the app can help
        // with it: the same way out as in the checks before a start (F27).
        Text(
            (stringResource(R.string.home_volume_zero_hint) + " " + ui.noiseHint).trim(),
            color = NapTheme.extended.warning,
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
        Text(ui.callHint, color = NapTheme.extended.warning, modifier = Modifier.testTag("home_call_hint"))
    } else if (ui.running && muted) {
        Text(
            (stringResource(R.string.home_muted_hint) + " " + ui.noiseHint).trim(),
            color = NapTheme.extended.warning,
            modifier = Modifier.testTag("home_muted_hint"),
        )
    }
}

/**
 * Issue #261, points 2 and 4: notes about the phone, below the reasons for not hearing the camera
 * and in the same warning colour. They stand beside those, not instead of them: the camera may be
 * heard while "Do not disturb" would silence the alarm. "Do not disturb" has its way out, the page
 * of Android's settings; Bluetooth has none the app could open.
 */
@Composable
private fun DeviceNoteHints(ui: MonitorUi, onOpenDoNotDisturb: () -> Unit) {
    if (!ui.running) return
    if (ui.alarmSilencedByDnd) {
        // F23, F27 (owner decision of 24.12.2026 on PR #344): while an alarm sounds, the card says
        // already that the mode silences it (AlarmToneMissingNote); the note, which speaks of an
        // outage still to come, is left out, and only its way out stays, as on the alarm screen.
        if (!ui.alarmSounding) {
            Text(
                stringResource(R.string.home_dnd_hint),
                color = NapTheme.extended.warning,
                // Review of #284, L4: the state's words do not change for a note, so TalkBack is told here.
                modifier = Modifier
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag("home_dnd_hint"),
            )
        }
        OutlinedButton(
            onClick = onOpenDoNotDisturb,
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag("home_open_dnd"),
        ) {
            Text(stringResource(R.string.action_open_setting))
        }
    }
    if (ui.soundOnBluetooth) {
        Text(
            stringResource(R.string.home_bluetooth_hint),
            color = NapTheme.extended.warning,
            modifier = Modifier
                .semantics { liveRegion = LiveRegionMode.Polite }
                .testTag("home_bluetooth_hint"),
        )
    }
}

/**
 * F30: shows at a glance that sound arrives, as a thick bar on the card. Issue #93: in words a
 * parent understands at night, without a number in dBFS; the minute lines of the log keep the number.
 * TalkBack reads its name and, when asked, how loud it is in three steps; it does not follow every
 * change of the level, and the bar is no live region. In a [compact] window the words stand beside
 * the bar.
 */
@Composable
private fun SoundLevel(levelDbfs: Int, warning: Boolean, content: Color, compact: Boolean) {
    val label = @Composable {
        Icon(painterResource(R.drawable.ic_graphic_eq), contentDescription = null, modifier = Modifier.size(20.dp))
        Text(
            stringResource(R.string.home_sound_from_camera),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag("home_level_label"),
        )
    }
    val bar = @Composable { modifier: Modifier -> LevelBar(levelDbfs, warning, content, modifier) }
    if (compact) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            label()
            bar(Modifier.weight(1f).widthIn(min = MIN_LEVEL_BAR_DP.dp))
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { label() }
            bar(Modifier.fillMaxWidth())
        }
    }
}

/** The bar of the level, with its name and, when asked, how loud it is in three steps for TalkBack. */
@Composable
private fun LevelBar(levelDbfs: Int, warning: Boolean, content: Color, modifier: Modifier = Modifier) {
    val description = stringResource(R.string.sound_level_bar)
    val loudness = stringResource(
        when {
            levelDbfs <= SilenceHint.DEFAULT_THRESHOLD_DBFS -> R.string.home_level_quiet
            levelDbfs <= NoiseAlert.DEFAULT_THRESHOLD_DBFS -> R.string.home_level_some
            else -> R.string.home_level_loud
        },
    )
    Box(
        modifier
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

/**
 * The picture of the camera, with rounded corners, as large as its place. Issue #114: while no
 * picture can come (off, connecting, an outage, an alarm), a calm placeholder says so: an old
 * picture left standing would look as if all was well. The picture itself stays below it, so
 * that nothing of its view or of the player changes.
 *
 * Issue #141: while monitoring runs, a button in its corner opens the full screen. There the
 * picture has square corners on black, and a single tap on it ([onTap]) shows or hides the controls.
 */
/**
 * Issue #241: the size of the video the screen shows, zero until one is known. Only while the
 * screen is in front: in the background the service may play another stream, and between two
 * sessions the player says zero; neither is what the user zoomed in.
 */
@Composable
private fun rememberVideoSize(player: Player?): IntSize {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var known by remember(player) {
        mutableStateOf(player?.videoSize?.takeIf { it.width > 0 && it.height > 0 }?.let { IntSize(it.width, it.height) } ?: IntSize.Zero)
    }
    DisposableEffect(player, lifecycle) {
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0 && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    known = IntSize(videoSize.width, videoSize.height)
                }
            }
        }
        // Back in front without a change of stream there is no event: the size is read then.
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) {
                player?.videoSize?.takeIf { it.width > 0 && it.height > 0 }?.let { known = IntSize(it.width, it.height) }
            }
        }
        player?.addListener(listener)
        lifecycle.addObserver(observer)
        onDispose {
            player?.removeListener(listener)
            lifecycle.removeObserver(observer)
        }
    }
    return known
}

@Composable
private fun Picture(
    controller: Player?,
    cameraId: String,
    zoom: PictureZoom,
    ui: MonitorUi,
    keepScreenOn: Boolean,
    fullScreen: Boolean,
    onFullScreen: () -> Unit,
    onTap: (() -> Unit)?,
    tapLabel: String,
    zoomResetTop: Dp,
    modifier: Modifier = Modifier,
    pictureInPicture: Boolean = false,
) {
    val edgeToEdge = fullScreen || pictureInPicture
    val surface = if (edgeToEdge) Color.Black else MaterialTheme.colorScheme.surfaceContainerLow
    Box(
        propagateMinConstraints = true,
        modifier = modifier
            .clip(if (edgeToEdge) RectangleShape else RoundedCornerShape(CARD_RADIUS_DP.dp))
            .background(surface)
            .testTag("home_picture"),
    ) {
        // Issue #241: the section in view, for the picture in the notification, with the camera and
        // the size of the video it belongs to.
        // Told again when either changes, so that a zoom made before the video size was known
        // does not stay "whole" for the notification.
        val context = LocalContext.current
        val zoomStore = remember(context) { PictureZoomStore(context) }
        val video = rememberVideoSize(controller)
        // The layout gives the picture its size, also in the full screen and in landscape.
        VideoView(
            controller,
            keepScreenOn = keepScreenOn,
            capHeight = false,
            onTap = onTap,
            tapLabel = tapLabel,
            zoomResetTop = zoomResetTop,
            onSection = { section -> zoomStore.save(SavedZoom(cameraId, section, video.width, video.height)) },
            sectionKey = cameraId to video,
            state = zoom,
            // F8a: the zoom stays as it was in the app; the small window has no button to undo it.
            zoomReset = !pictureInPicture,
        )
        val placeholder = when {
            !ui.running -> R.string.home_no_picture_off to R.drawable.ic_videocam
            // F8, issue #323: the stream has no picture track this phone can play; a dark, empty
            // picture beside "Connected" would look like a dark room or a fault. Issue #356: for one
            // that no decoder of this phone takes (ui.pictureUnplayable), words of its own.
            ui.state == WatchdogState.CONNECTED && ui.noPictureTrack ->
                (if (ui.pictureUnplayable) R.string.home_picture_unplayable else R.string.home_picture_none) to R.drawable.ic_graphic_eq
            // F5a: no new frame for a while; an old picture must not pass for a live one. Issue #180:
            // the decoder failed and the app keeps trying, or the camera sends no new picture.
            ui.state == WatchdogState.CONNECTED && ui.pictureOld && ui.videoOff -> R.string.home_picture_stuck to R.drawable.ic_videocam
            ui.state == WatchdogState.CONNECTED && ui.pictureOld -> R.string.home_picture_old to R.drawable.ic_videocam
            // Issue #280: the sound plays before the first frame; an empty picture must not pass
            // for a dark room.
            ui.state == WatchdogState.CONNECTED && ui.pictureAwaited -> R.string.home_no_picture_yet to R.drawable.ic_videocam
            ui.state == WatchdogState.CONNECTED -> null
            stateSymbol(ui).let { it == StateSymbol.INTERRUPTED || it == StateSymbol.ALARM } ->
                R.string.home_no_picture_lost to R.drawable.ic_link_off
            else -> R.string.home_no_picture_yet to R.drawable.ic_videocam
        }
        if (placeholder != null) {
            val words = stringResource(placeholder.first)
            val style = placeholderTextStyle()
            val measurer = rememberTextMeasurer()
            // No pointer input: a gesture on it reaches the picture or scrolls the screen as before.
            BoxWithConstraints(
                modifier = Modifier
                    .background(surface)
                    .testTag("home_no_picture"),
            ) {
                // The words first (F5a, F8): where they do not fit beside the symbol with the usual
                // margins, the symbol goes and the margins get smaller. The picture leaves them
                // that room (see HomeContent); only where even the whole picture is too low for
                // them (twice the font in a picture as wide as a small phone) do they get smaller,
                // down to a least size, rather than be cut off.
                val roomy = pictureInPicture || with(LocalDensity.current) {
                    val margin = 2 * PLACEHOLDER_MARGIN_DP.dp.roundToPx()
                    val need = measurer.measure(words, style, constraints = Constraints(maxWidth = (constraints.maxWidth - margin).coerceAtLeast(1))).size.height
                    need + margin + (PLACEHOLDER_ICON_DP + PLACEHOLDER_GAP_DP).dp.roundToPx() <= constraints.maxHeight
                }
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding((if (roomy) PLACEHOLDER_MARGIN_DP else PLACEHOLDER_TIGHT_DP).dp),
                ) {
                    if (roomy) {
                        Icon(
                            painterResource(placeholder.second),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .size(PLACEHOLDER_ICON_DP.dp)
                                .testTag("home_no_picture_symbol"),
                        )
                    }
                    // F8a: in the small window the badge says the state in a word; no room for more.
                    if (!pictureInPicture) {
                        if (roomy) Spacer(Modifier.height(PLACEHOLDER_GAP_DP.dp))
                        Text(
                            words,
                            style = style,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            autoSize = TextAutoSize.StepBased(minFontSize = MIN_PLACEHOLDER_SP.sp, maxFontSize = style.fontSize),
                        )
                    }
                }
            }
        }
        if (ui.running && !edgeToEdge && !ui.alarmSounding && !ui.testAlarmSounding) {
            // As large as the picture, so that the button stands in its corner; it takes no tap
            // beside the button. During an alarm there is no full screen, so there is no button.
            Box(contentAlignment = Alignment.BottomEnd) {
                PictureButton(
                    icon = R.drawable.ic_fullscreen,
                    label = stringResource(R.string.action_full_screen),
                    onClick = onFullScreen,
                    tag = "home_fullscreen",
                )
            }
        }
    }
}

/** Issue #141: a symbol of 48 dp on a dark round ground, to be seen on any picture. */
@Composable
private fun PictureButton(@DrawableRes icon: Int, label: String, onClick: () -> Unit, tag: String) {
    IconButton(
        onClick = onClick,
        colors = IconButtonDefaults.iconButtonColors(
            containerColor = Color.Black.copy(alpha = SCRIM_ALPHA),
            contentColor = Color.White,
        ),
        modifier = Modifier
            .padding(PICTURE_BUTTON_MARGIN_DP.dp)
            .size(PICTURE_BUTTON_DP.dp)
            .testTag(tag),
    ) {
        Icon(painterResource(icon), contentDescription = label)
    }
}

/**
 * Issue #141, full screen 1A: above the picture, the slim state line always, and at the bottom
 * mute, stop and the way out while [controlsShown]. A touch on the controls counts as a touch
 * ([onTouched]), so that they do not go while used. The words of the state are a live region, as
 * on the card (O11).
 */
@Composable
private fun FullScreenOverlay(
    ui: MonitorUi,
    levelWidth: Dp,
    controlsShown: Boolean,
    onTouched: () -> Unit,
    onStateLineBottom: (Float) -> Unit,
    onLeave: () -> Unit,
    buttons: @Composable () -> Unit,
) {
    Box(Modifier.fillMaxSize()) {
        FullScreenStateLine(
            ui,
            levelWidth,
            Modifier
                .align(Alignment.TopCenter)
                .onGloballyPositioned { onStateLineBottom(it.boundsInRoot().bottom) },
        )
        if (controlsShown) {
            // A double tap's time after they appear, the buttons take no tap: the second tap of a
            // double tap that brought them must not mute or stop (as in the setup, SWAP_GUARD_MS).
            // Accessibility services click through semantics and are not held up.
            var settled by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) {
                val start = withFrameMillis { it }
                while (withFrameMillis { it } - start < SWAP_GUARD_MS) Unit
                settled = true
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = SCRIM_ALPHA))
                    // Seen before the buttons take it, and never taken from them.
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            onTouched()
                        }
                    }
                    // A tap beside the buttons hides nothing.
                    .pointerInput(Unit) { detectTapGestures { } }
                    .semantics {
                        isTraversalGroup = true
                        traversalIndex = 1f
                    }
                    .testTag("home_fullscreen_controls"),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.widthIn(max = FULL_CONTROLS_MAX_DP.dp),
                ) {
                    Box(Modifier.weight(1f)) { buttons() }
                    PictureButton(
                        icon = R.drawable.ic_fullscreen_exit,
                        label = stringResource(R.string.action_leave_full_screen),
                        onClick = onLeave,
                        tag = "home_fullscreen_exit",
                    )
                    Spacer(Modifier.width(PICTURE_BUTTON_MARGIN_DP.dp))
                }
                if (!settled) {
                    // Above the buttons, it takes the touch from them; it has no semantics.
                    Box(
                        Modifier
                            .matchParentSize()
                            .pointerInput(Unit) { detectTapGestures { } }
                            .testTag("home_fullscreen_guard"),
                    )
                }
            }
        }
    }
}

/**
 * Issue #141: the state in the full screen, in one slim line: its symbol, its words and, while
 * sound arrives, the level (F8). Calm on a dark ground; a warning in the amber of the card, an
 * alarm that was acknowledged in its red. TalkBack announces a change, as on the card.
 */
@Composable
private fun FullScreenStateLine(ui: MonitorUi, levelWidth: Dp, modifier: Modifier = Modifier) {
    val tone = stateTone(ui)
    val symbol = stateSymbol(ui)
    val colors = MaterialTheme.colorScheme
    val extended = NapTheme.extended
    val alarm = ui.alarm || ui.alarmSounding
    val (container, content) = when {
        alarm -> colors.errorContainer to colors.onErrorContainer
        tone == StateTone.WARNING -> extended.warningContainer to extended.onWarningContainer
        else -> Color.Black.copy(alpha = SCRIM_ALPHA) to Color.White
    }
    val state = ui.stateText
    val detail = ui.stateCause
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier
            .fillMaxWidth()
            .background(container)
            .padding(horizontal = EDGE_DP.dp, vertical = 8.dp)
            .semantics {
                isTraversalGroup = true
                traversalIndex = -1f
                homeStateTone = tone
            }
            .testTag("home_fullscreen_state_line"),
    ) {
        StateBadge(symbol, tone, content, container, alarm = alarm, size = FULL_SYMBOL_DP)
        Column(Modifier.weight(1f)) {
            Text(
                text = state,
                style = MaterialTheme.typography.titleMedium,
                color = content,
                modifier = Modifier
                    .semantics {
                        heading()
                        liveRegion = LiveRegionMode.Polite
                        contentDescription = StateWords(state, detail).spoken
                    }
                    .testTag("home_fullscreen_state"),
            )
            if (detail.isNotEmpty()) {
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = content,
                    modifier = Modifier.semantics { hideFromAccessibility() },
                )
            }
        }
        // F30: only while sound really arrives.
        if (ui.state == WatchdogState.CONNECTED) {
            LevelBar(ui.levelDbfs, warning = tone == StateTone.WARNING, content = content, modifier = Modifier.width(levelWidth))
        }
    }
}

/**
 * F8a, issue #242: above the picture in the small window of picture-in-picture. While all is calm
 * (connected and heard) nothing; else a small badge in the top corner with the symbol and the short
 * word of the state (muted or not heard, connecting, no connection, alarm, off), in the colours of
 * the state card. An alarm has a red border round the whole window as well, and the badge says
 * "Alarm". Nothing to tap: the window has Android's own buttons only, and an alarm is acknowledged
 * in the app, on the alarm screen or in its notification.
 */
@Composable
private fun PictureInPictureOverlay(ui: MonitorUi) {
    val colors = MaterialTheme.colorScheme
    val extended = NapTheme.extended
    val symbol = stateSymbol(ui)
    val tone = stateTone(ui)
    val alarm = ui.alarm || ui.alarmSounding
    Box(
        Modifier
            .fillMaxSize()
            .then(if (alarm) Modifier.border(PIP_ALARM_BORDER_DP.dp, colors.error).testTag("home_pip_alarm") else Modifier)
            .testTag("home_pip"),
    ) {
        if (symbol != StateSymbol.CONNECTED) {
            val (container, content) = when {
                alarm -> colors.error to colors.onError
                tone == StateTone.WARNING -> extended.warningContainer to extended.onWarningContainer
                else -> Color.Black.copy(alpha = SCRIM_ALPHA) to Color.White
            }
            val style = MaterialTheme.typography.labelMedium
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(PIP_EDGE_DP.dp)
                    .clip(RoundedCornerShape(PIP_BADGE_RADIUS_DP.dp))
                    .background(container)
                    .padding(horizontal = PIP_BADGE_PADDING_DP.dp, vertical = 2.dp)
                    .semantics(mergeDescendants = true) {
                        liveRegion = LiveRegionMode.Polite
                        homeStateTone = tone
                    }
                    .testTag("home_pip_badge"),
            ) {
                Icon(painterResource(symbol.icon), contentDescription = null, tint = content, modifier = Modifier.size(PIP_ICON_DP.dp))
                Spacer(Modifier.width(4.dp))
                // A short word, whole: with twice the font size it gets smaller rather than cut.
                Text(
                    stringResource(symbol.label),
                    style = style,
                    color = content,
                    maxLines = 2,
                    autoSize = TextAutoSize.StepBased(minFontSize = MIN_PIP_SP.sp, maxFontSize = style.fontSize),
                    modifier = Modifier.testTag("home_pip_state"),
                )
            }
        }
    }
}

/** Issue #141: hides the status and the navigation bar while [hidden]; a swipe from the edge brings them for a moment. */
@Composable
private fun SystemBarsHidden(hidden: Boolean) {
    val view = LocalView.current
    DisposableEffect(hidden, view) {
        val window = view.context.activity()?.window
        if (!hidden || window == null) return@DisposableEffect onDispose { }
        val bars = WindowCompat.getInsetsController(window, view)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { bars.show(WindowInsetsCompat.Type.systemBars()) }
    }
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

/**
 * Issue #141: whether any accessibility service is on (TalkBack, Switch Access, Voice Access …).
 * Conservative on purpose: Android does not say which of them needs the controls to stay, so
 * all count. Tests set it in [Accessibility].
 */
@Composable
private fun accessibilityOn(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    var on by remember(manager) { mutableStateOf(manager?.isEnabled == true) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.AccessibilityStateChangeListener { on = it }
        manager?.addAccessibilityStateChangeListener(listener)
        onDispose { manager?.removeAccessibilityStateChangeListener(listener) }
    }
    return Accessibility.forTests ?: on
}

/** Issue #141: [ms], or the longer time the user chose for actions in the accessibility settings of Android. */
@Composable
private fun recommendedTimeoutMs(ms: Long, key: Any): Long {
    val context = LocalContext.current
    return remember(context, key) {
        val manager = context.getSystemService(AccessibilityManager::class.java)
        val flags = AccessibilityManager.FLAG_CONTENT_CONTROLS or
            AccessibilityManager.FLAG_CONTENT_ICONS or
            AccessibilityManager.FLAG_CONTENT_TEXT
        maxOf(ms, manager?.getRecommendedTimeoutMillis(ms.toInt(), flags)?.toLong() ?: ms)
    }
}

/** Issue #141: for tests, whether an accessibility service counts as on; null follows the phone. */
internal object Accessibility {
    var forTests: Boolean? by mutableStateOf(null)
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
    val extended = NapTheme.extended
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (warning) extended.warningContainer else Color.Transparent,
        contentColor = if (warning) extended.onWarningContainer else colors.onSurfaceVariant,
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

    // F18b: quiet as well: monitoring goes on, only on the main stream.
    if (ui.running && ui.streamHint.isNotEmpty()) {
        Text(ui.streamHint, modifier = Modifier.testTag("home_stream_hint"))
    }

    // N3, issue #301: quiet as well; monitoring and the alarm go on, the sound only comes late.
    if (ui.running && ui.delayHint.isNotEmpty()) {
        Text(ui.delayHint, modifier = Modifier.testTag("home_delay_hint"))
    }

    // F28: stays until the phone is on the charger or monitoring ends.
    if (ui.batteryWarning.isNotEmpty()) {
        Text(
            text = ui.batteryWarning,
            color = NapTheme.extended.warning,
            modifier = Modifier.testTag("home_battery_warning"),
        )
    }

    // F42: monitoring ended without a stop in the app (process died, force stop) and was not resumed.
    if (!ui.running && ui.endedUnexpectedly) {
        LaunchedEffect(Unit) { onEndedHintShown() }
        Text(
            text = stringResource(R.string.home_ended_hint),
            color = NapTheme.extended.warning,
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
            color = if (ui.noticeStartFailed) NapTheme.extended.warning else MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.testTag("home_notice"),
        )
        OutlinedButton(onClick = onDismissNotice, modifier = Modifier.testTag("home_notice_dismiss")) {
            Text(stringResource(R.string.action_dismiss))
        }
    }

    if (credentialsLost) {
        Text(stringResource(R.string.camera_credentials_lost), color = NapTheme.extended.warning)
    }
}

/** F12, issue #93: the question before "stop". */
@Composable
private fun StopQuestion(onKeep: () -> Unit, onStop: () -> Unit) {
    AlertDialog(
        onDismissRequest = onKeep,
        title = { Text(stringResource(R.string.stop_question_title)) },
        text = { Text(stringResource(R.string.stop_question_text)) },
        confirmButton = {
            TextButton(onClick = onStop, modifier = Modifier.testTag("home_stop_confirm")) {
                Text(stringResource(R.string.action_stop))
            }
        },
        dismissButton = {
            TextButton(onClick = onKeep, modifier = Modifier.testTag("home_stop_keep")) {
                Text(stringResource(R.string.action_keep_monitoring))
            }
        },
        modifier = Modifier.testTag("home_stop_question"),
    )
}

/**
 * "Acknowledge alarm" during an alarm and the test alarm (O12): the one thing to tap, in the full
 * error colour, with larger words than any other button. The test alarm is acknowledged with the
 * same button; it is no alarm, so nothing else on this screen gives way to it. Nothing while no
 * alarm sounds.
 */
@Composable
private fun Acknowledge(ui: MonitorUi, compact: Boolean, onAcknowledge: () -> Unit) {
    if (ui.alarmSounding || ui.testAlarmSounding) AcknowledgeButton(compact, tagged = true, onAcknowledge)
}

/** The button of [Acknowledge] with its margin; [tagged] for the one that is shown. */
@Composable
private fun AcknowledgeButton(compact: Boolean, tagged: Boolean, onAcknowledge: () -> Unit) {
    val text = stringResource(R.string.action_acknowledge)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val large = MaterialTheme.typography.titleLarge
    val medium = MaterialTheme.typography.titleMedium
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = EDGE_DP.dp, vertical = (if (compact) COMPACT_ACTIONS_PADDING_DP else ACTIONS_PADDING_DP).dp),
    ) {
        // The larger words where their longest one fits beside the bell; else a step smaller, and
        // where even that does not fit (a tiny window, twice the font size, German) as small as it
        // has to be, one line per word at most, so that no word is divided.
        val room = (constraints.maxWidth - with(density) { (ACKNOWLEDGE_ICON_DP + 8 + 2 * BUTTON_PADDING_DP).dp.roundToPx() })
            .coerceAtLeast(1)
        val word = remember(text, large, measurer) { longestWordWidth(measurer, text, large) }
        val mediumWord = remember(text, medium, measurer) { longestWordWidth(measurer, text, medium) }
        val style = if (word <= room) large else medium
        Button(
            onClick = onAcknowledge,
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.error,
                contentColor = MaterialTheme.colorScheme.onError,
            ),
            shape = RoundedCornerShape(PILL_RADIUS_DP.dp),
            contentPadding = PaddingValues(horizontal = BUTTON_PADDING_DP.dp, vertical = 8.dp),
            modifier = Modifier
                .heightIn(min = ACKNOWLEDGE_DP.dp)
                .fillMaxWidth()
                .then(if (tagged) Modifier.testTag("home_acknowledge") else Modifier),
        ) {
            if (mediumWord <= room) {
                ButtonLabel(R.drawable.ic_alarm, text, style = style, iconSize = ACKNOWLEDGE_ICON_DP)
            } else {
                // One line per word at most: a smaller size until no word has to be divided.
                Icon(painterResource(R.drawable.ic_alarm), contentDescription = null, modifier = Modifier.size(ACKNOWLEDGE_ICON_DP.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text,
                    textAlign = TextAlign.Center,
                    style = medium,
                    maxLines = text.split(' ').count { it.isNotEmpty() },
                    autoSize = TextAutoSize.StepBased(minFontSize = MIN_ACKNOWLEDGE_SP.sp, maxFontSize = medium.fontSize),
                )
            }
        }
    }
}

/**
 * Mute and the confirmed stop while monitoring runs, else the start or the way to the camera.
 * "Stop" only asks; [onAskStop] opens the question.
 */
@Composable
private fun MainButtons(
    controller: Player?,
    camera: Camera?,
    cameraLoaded: Boolean,
    ui: MonitorUi,
    muted: Boolean,
    compact: Boolean,
    onStart: (Camera) -> Unit,
    onAskStop: () -> Unit,
    onOpenCamera: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val pill = RoundedCornerShape(PILL_RADIUS_DP.dp)
    val padding = PaddingValues(horizontal = BUTTON_PADDING_DP.dp, vertical = 8.dp)
    val tall = Modifier.heightIn(min = BUTTON_DP.dp)
    // Padding only around buttons that are there: without any, the part takes no room.
    val around = Modifier
        .fillMaxWidth()
        .padding(horizontal = EDGE_DP.dp, vertical = (if (compact) COMPACT_ACTIONS_PADDING_DP else ACTIONS_PADDING_DP).dp)
    when {
        ui.running -> Box(around) {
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
            // Outlined: while all is well, ending the night is not the action the screen offers
            // first.
            val stop = @Composable { modifier: Modifier ->
                OutlinedButton(
                    onClick = onAskStop,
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

        camera == null || camera.problems().isNotEmpty() -> Box(around) {
            Button(
                onClick = onOpenCamera,
                shape = pill,
                contentPadding = padding,
                modifier = tall
                    .fillMaxWidth()
                    .testTag("home_setup_camera"),
            ) {
                ButtonLabel(R.drawable.ic_videocam, stringResource(R.string.action_setup_camera))
            }
        }

        // F41: while the alarm that says monitoring ended sounds, it is acknowledged first. A start
        // would end it unacknowledged, or do nothing at all behind a check.
        else -> Box(around) {
            Button(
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
private fun ButtonLabel(@DrawableRes icon: Int, text: String, style: TextStyle? = null, iconSize: Int = BUTTON_ICON_DP) {
    Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(iconSize.dp))
    Spacer(Modifier.width(8.dp))
    if (style == null) Text(text, textAlign = TextAlign.Center) else Text(text, textAlign = TextAlign.Center, style = style)
}

/** The smallest size of the name in the top bar, with a large font on a narrow phone. */
private const val MIN_TITLE_SP = 12

/** Level at which the bar is empty. The resting level of a camera lies around -70 dBFS. */
private const val QUIET_DBFS = -70

/**
 * Below this height of the content (a phone in landscape, split screen) the card and the buttons
 * have less room around them. A phone in landscape with its bars leaves about 320 dp.
 */
private const val COMPACT_HEIGHT_DP = 400

/** What stays at the bottom takes at most this share of the window; more scrolls with the rest. */
private const val MAX_PINNED_SHARE = 0.6f

/** The margin at the edges of the screen, the gap between parts, and between the two columns. */
private const val EDGE_DP = 16
private const val GAP_DP = 12
private const val COLUMN_GAP_DP = 24

/**
 * Issue #141: below this height a wide window has no top bar and the picture takes its whole height
 * (2A). The right column keeps at least this width there, and in two columns below the top bar (2C).
 */
private const val LOW_WINDOW_DP = 480
private const val LOW_RIGHT_DP = 300
private const val LOW_COLUMN_GAP_DP = 16
private const val SPLIT_RIGHT_DP = 300

/**
 * Between the symbols at the top of the right column and the state below them, and how much higher
 * than the symbols the disclaimer beside them may be (four short lines of it are).
 */
private const val BAR_GAP_DP = 4
private const val BESIDE_SLACK_DP = 20

/** O11: the symbols of a low window are read last, after the buttons, as the top bar is. */
private const val BAR_ORDER = 2f

/** Issue #141: how long the controls of the full screen stay without a touch. */
private const val CONTROLS_SHOWN_MS = 5_000L

/** Issue #141: the full screen: the dark ground of its lines, the symbol of the state, the most its controls take. */
private const val SCRIM_ALPHA = 0.6f
private const val FULL_SYMBOL_DP = 32
private const val FULL_CONTROLS_MAX_DP = 640

/**
 * F8a, issue #242: the small window: the red border of an alarm, the badge's distance from the edge,
 * its corners, its padding, its symbol and the smallest size of its word.
 */
private const val PIP_ALARM_BORDER_DP = 4
private const val PIP_EDGE_DP = 6
private const val PIP_BADGE_RADIUS_DP = 8
private const val PIP_BADGE_PADDING_DP = 6
private const val PIP_ICON_DP = 14
private const val MIN_PIP_SP = 8

/** Issue #141: the buttons on the picture: 48 dp to tap, a little away from its edge. */
private const val PICTURE_BUTTON_DP = 48
private const val PICTURE_BUTTON_MARGIN_DP = 4

/** The shape of the picture: 16:9, the one the crop for the notification counts with (issue #241). */
private const val PICTURE_WIDTH = Zoom.AREA_WIDTH
private const val PICTURE_HEIGHT = Zoom.AREA_HEIGHT

/**
 * O13: how small the picture of a phone upright may get, as a share of its height across the
 * column, so that the safety note stands whole above the buttons without scrolling. Below half the
 * picture and the words in it are too small; there the content scrolls instead (German during an
 * alarm on a phone 320 dp wide, for one), and the note comes whole into view at its end.
 */
internal const val MIN_PICTURE_SHARE = 0.5f

/** F5a, F8: every text that may stand in a picture instead of the camera's. */
private val PLACEHOLDER_TEXTS = listOf(
    R.string.home_no_picture_off,
    R.string.home_no_picture_yet,
    R.string.home_no_picture_lost,
    R.string.home_picture_old,
    R.string.home_picture_stuck,
    R.string.home_picture_none,
    R.string.home_picture_unplayable,
)

/** The placeholder of the picture: its symbol, the gap below it, and its margins, with and without room. */
private const val PLACEHOLDER_ICON_DP = 32
private const val PLACEHOLDER_GAP_DP = 8
private const val PLACEHOLDER_MARGIN_DP = 16
private const val PLACEHOLDER_TIGHT_DP = 8

/**
 * The style of the words in place of the picture: bodyMedium, with its line height in em, so that
 * it follows the font when the words get smaller (Material's 20 sp stayed 20 sp at 10 sp type, and
 * the lines did not get lower). At the full size it is the same 20 sp.
 */
@Composable
private fun placeholderTextStyle(): TextStyle {
    val body = MaterialTheme.typography.bodyMedium
    return remember(body) {
        if (body.lineHeight.isSp && body.fontSize.isSp) body.copy(lineHeight = (body.lineHeight.value / body.fontSize.value).em) else body
    }
}

/** The least size of the placeholder's words, only where even the whole picture is too low for them. */
internal const val MIN_PLACEHOLDER_SP = 10

/** O13, F8: how high the fade is that says more of the home screen is below. */
private const val MORE_BELOW_DP = 32

/** O13, F8: what may be left to scroll without the fade (and at least a pixel): a rounding, no content. */
private const val MORE_BELOW_SLACK_DP = 1

/**
 * Review of PR 282: and never lower than this, so that "whole picture" (two lines of a large label
 * with its margins) stands whole in a zoomed picture during an alarm.
 */
internal const val MIN_PICTURE_HEIGHT_DP = 112

/**
 * Issue #264: off only in the counter-proof of the screens check (`ScreenMatrixTest`), which
 * draws the home screen as it was before PR 282 (the picture does not make room for the safety
 * note, no fade says more is below) and expects the check to find the note cut off. Always on in
 * the app.
 */
@Volatile
internal var noteHelpForTests = true

/**
 * Issue #329, counter-proof of HomeLayoutUiTest: places the state below the whole row of 48 dp of
 * a choosable camera name, as before the fix, and expects the test to find the gap too large.
 * Always off in the app.
 */
@Volatile
internal var nameRowAsBeforeForTests = false

/** The state card of the mock-ups in issue #114. */
private const val CARD_RADIUS_DP = 16
private const val CARD_PADDING_DP = 18
private const val SYMBOL_DP = 56
private const val SYMBOL_GAP_DP = 16

/** A choosable camera name: its row to tap (F1a), and the arrow beside the name. */
private const val MIN_TOUCH_DP = 48
private const val ARROW_DP = 24
private const val LEVEL_BAR_DP = 10
private const val MIN_LEVEL_BAR_DP = 48
private const val ALARM_BORDER_DP = 3

/** The same card in a compact window. */
private const val COMPACT_CARD_PADDING_DP = 12
private const val COMPACT_SPACING_DP = 8
private const val COMPACT_SYMBOL_DP = 44
private const val BADGE_ALPHA = 0.12f
private const val DIVIDER_ALPHA = 0.2f
private const val TRACK_ALPHA = 0.2f

/** The buttons at the bottom: 64 dp high and round at the ends; acknowledging an alarm 72 dp. */
private const val BUTTON_DP = 64
private const val ACKNOWLEDGE_DP = 72
private const val PILL_RADIUS_DP = 32
private const val BUTTON_ICON_DP = 20
private const val ACKNOWLEDGE_ICON_DP = 28

/** The smallest size of the words of "acknowledge alarm", in a tiny window with a large font. */
private const val MIN_ACKNOWLEDGE_SP = 8
private const val BUTTON_PADDING_DP = 16
private const val ACTIONS_PADDING_DP = 8
private const val COMPACT_ACTIONS_PADDING_DP = 6

/** O11: TalkBack reaches "acknowledge alarm" before mute and stop. */
private const val ACKNOWLEDGE_ORDER = 0.5f
private const val PAIR_GAP_DP = 32
