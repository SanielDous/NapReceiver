package io.github.sanieldous.napreceiver.ui

import android.view.LayoutInflater
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import io.github.sanieldous.napreceiver.R
import io.github.sanieldous.napreceiver.core.view.Zoom
import io.github.sanieldous.napreceiver.core.view.ZoomSection
import kotlinx.coroutines.delay

/**
 * Issue #93: whether a button is the filled one of its screen. Only for tests, which check that
 * a screen has one filled button and that it is the right one; TalkBack does not read it.
 */
val FilledButton = SemanticsPropertyKey<Boolean>("FilledButton")
var SemanticsPropertyReceiver.filledButton by FilledButton

/**
 * The top of the camera screen, the settings and the setup: the way back at the top left, where
 * Android apps have it, and the title of the screen as a heading. Without [onBack] there is no way
 * back (the safety note of a first start, O13). The title wraps instead of being cut off with a
 * large font on a narrow phone, which the top bar of Material would do.
 */
@Composable
internal fun ScreenTopBar(title: String, onBack: (() -> Unit)?, backTag: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            // The screens are drawn behind the status bar; the bar keeps clear of it.
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .heightIn(min = 64.dp)
            .padding(horizontal = 4.dp),
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack, modifier = Modifier.testTag(backTag)) {
                Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = stringResource(R.string.action_back))
            }
        } else {
            Spacer(Modifier.width(12.dp))
        }
        Text(
            title,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 8.dp, vertical = 12.dp)
                .semantics { heading() }
                .testTag("screen_title"),
        )
    }
}

/**
 * The picture of the camera. F7: the screen stays on while the picture is shown and wanted.
 * F6: two fingers zoom, one finger moves the enlarged picture. F8: a double tap zooms in on the
 * tapped point with one hand, the next one or the button shows the whole picture again.
 *
 * Issue #141: [onTap] is a single tap, where one is wanted (the controls of the full screen). It
 * comes only once no second tap followed, so it never takes the double tap. Where the layout gives
 * the picture its size ([capHeight] false), the picture does not limit its own height.
 *
 * Issue #241: [onSection] gets the part of the picture in view whenever it changed and rests, and
 * once when the picture appears, for the picture in the notification; also when [sectionKey]
 * changes (what else the section is stored with). [state] holds the zoom; one kept above a screen
 * that comes and goes keeps the zoom when the screen comes back.
 *
 * F8a: without [zoomReset] a zoomed picture stays zoomed and has no button "whole picture" (the
 * small window of picture-in-picture, where nothing can be tapped).
 */
@OptIn(UnstableApi::class)
@Composable
internal fun VideoView(
    player: Player?,
    keepScreenOn: Boolean,
    modifier: Modifier = Modifier,
    capHeight: Boolean = true,
    onTap: (() -> Unit)? = null,
    tapLabel: String? = null,
    zoomResetTop: Dp = 0.dp,
    onSection: ((ZoomSection) -> Unit)? = null,
    sectionKey: Any? = null,
    state: PictureZoom = remember { PictureZoom() },
    zoomReset: Boolean = true,
) {
    var zoom by state::zoom
    // The size the zoom was made for: a screen that comes back in another size keeps the same part.
    var size by state::size
    val reportSection by rememberUpdatedState(onSection)
    if (onSection != null) {
        LaunchedEffect(zoom, size, sectionKey) {
            if (size == IntSize.Zero) return@LaunchedEffect
            // A gesture changes the zoom with every frame; the section is told once it rests.
            delay(SECTION_REST_MS)
            reportSection?.invoke(zoom.section(size.width.toFloat(), size.height.toFloat()))
        }
    }
    val gestures = rememberTransformableState { zoomBy, pan, _ ->
        zoom = zoom.changedBy(zoomBy, pan.x, pan.y, size.width.toFloat(), size.height.toFloat())
    }
    // In landscape a picture as wide as the screen is taller than the screen. It takes at most half
    // the height of the window, so that state and buttons stay in view beside it.
    val windowHeight = LocalWindowInfo.current.containerSize.height
    val maxHeight = if (capHeight && windowHeight > 0) with(LocalDensity.current) { (windowHeight / 2).toDp() } else Dp.Infinity
    val tap by rememberUpdatedState(onTap)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .wrapContentWidth()
            .heightIn(max = maxHeight)
            .aspectRatio(Zoom.AREA_ASPECT, matchHeightConstraintsFirst = true)
            .clipToBounds()
            .onSizeChanged { new ->
                // A size with a zero side shows nothing; taken, it would centre the zoom and that
                // section would be stored. The next real size scales from the last real one.
                if (new.width == 0 || new.height == 0) return@onSizeChanged
                // Issue #250, F6: the section stored for this camera, once the size is known.
                state.restore?.let { section ->
                    state.restore = null
                    if (!zoom.isZoomed) zoom = Zoom.fromSection(section, new.width.toFloat(), new.height.toFloat())
                }
                // Rotation and resizing keep the same part of the picture in view.
                if (size != IntSize.Zero) {
                    zoom = zoom.resizedTo(
                        size.width.toFloat(),
                        size.height.toFloat(),
                        new.width.toFloat(),
                        new.height.toFloat(),
                    )
                }
                size = new
            },
    ) {
        AndroidView(
            factory = { context ->
                LayoutInflater.from(context).inflate(R.layout.video_view, FrameLayout(context), false) as PlayerView
            },
            update = {
                it.player = player
                it.keepScreenOn = keepScreenOn
            },
            onRelease = { it.player = null },
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = zoom.scale
                    scaleY = zoom.scale
                    translationX = zoom.offsetX
                    translationY = zoom.offsetY
                },
        )
        // The gestures live on a layer above the picture, so that the view below cannot swallow them.
        Box(
            modifier = Modifier
                .fillMaxSize()
                // One finger only moves a zoomed picture that can still move that way; otherwise
                // it scrolls the screen as usual.
                .transformable(
                    gestures,
                    canPan = { pan -> zoom.canMoveBy(pan.x, pan.y, size.width.toFloat(), size.height.toFloat()) },
                    lockRotationOnZoomPan = true,
                )
                // Without a single tap the detector reports none, and nothing waits for one.
                // Keyed on the holder too: a new one (another camera) must get the double taps.
                .pointerInput(onTap != null, state) {
                    detectTapGestures(
                        onDoubleTap = { point ->
                            val width = size.width.toFloat()
                            val height = size.height.toFloat()
                            zoom = zoom.toggled(point.x - width / 2f, point.y - height / 2f, width, height)
                        },
                        onTap = if (onTap != null) { _: Offset -> tap?.invoke() } else null,
                    )
                }
                // Issue #141: the single tap as a click for accessibility services (Switch Access,
                // Voice Access), with what it does as its label.
                .then(
                    if (onTap != null) {
                        Modifier.semantics {
                            onClick(label = tapLabel) {
                                tap?.invoke()
                                true
                            }
                        }
                    } else {
                        Modifier
                    },
                )
                .testTag("video"),
        )
        if (zoomReset && zoom.isZoomed) {
            FilledTonalButton(
                onClick = { zoom = Zoom() },
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    // Issue #141: below whatever covers the top of the picture (the state line of
                    // the full screen in landscape).
                    .padding(start = 8.dp, end = 8.dp, bottom = 8.dp, top = 8.dp + zoomResetTop)
                    .testTag("video_zoom_reset"),
            ) {
                Text(stringResource(R.string.action_reset_zoom))
            }
        }
    }
}

/**
 * F6: the zoom of a picture, and the size of the area it was made for (zero before the first
 * layout). In memory only.
 */
@Stable
class PictureZoom() {
    var zoom: Zoom by mutableStateOf(Zoom())
        internal set
    var size: IntSize by mutableStateOf(IntSize.Zero)
        internal set

    /**
     * Issue #250, F6: a section stored for the camera, taken as the zoom once the picture has its
     * size (the zoom counts in pixels of the area). Null once taken, or when the user zoomed first.
     */
    var restore: ZoomSection? = null
        internal set

    /** A holder that shows [section] as soon as the picture has a size. */
    constructor(section: ZoomSection?) : this() {
        restore = section?.takeUnless { it.isWhole }
    }
}

/** Issue #241: how long the zoom rests before the section is told (see VideoView). */
private const val SECTION_REST_MS = 300L
