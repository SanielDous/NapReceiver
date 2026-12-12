package io.github.sanieldous.napreceiver.ui

import android.app.Activity
import android.view.LayoutInflater
import android.view.WindowInsetsController
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.heading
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

/** Section 14.2, "Design": set from the settings as soon as they are read. */
object ThemeChoice {
    var followSystem by mutableStateOf(false)
}

/**
 * F8: the app is dark, the way a phone on a bedside table should be. With "follow the phone" it
 * is light while the phone is (section 14.2, "Design"). The alarm screen stays dark in any case.
 */
@Composable
fun NapTheme(content: @Composable () -> Unit) {
    // One choice for every screen, so that no screen sets the status bar against another.
    val dark = !ThemeChoice.followSystem || isSystemInDarkTheme()
    val view = LocalView.current
    if (!view.isInEditMode) {
        // The symbols of the status bar must stay readable on a light background.
        SideEffect {
            val appearance = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            (view.context as? Activity)?.window?.insetsController?.setSystemBarsAppearance(if (dark) 0 else appearance, appearance)
        }
    }
    MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme(), content = content)
}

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
 */
@OptIn(UnstableApi::class)
@Composable
internal fun VideoView(player: Player?, keepScreenOn: Boolean, modifier: Modifier = Modifier) {
    var zoom by remember { mutableStateOf(Zoom()) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val gestures = rememberTransformableState { zoomBy, pan, _ ->
        zoom = zoom.changedBy(zoomBy, pan.x, pan.y, size.width.toFloat(), size.height.toFloat())
    }
    // In landscape a picture as wide as the screen is taller than the screen. It takes at most half
    // the height of the window, so that state and buttons stay in view beside it.
    val windowHeight = LocalWindowInfo.current.containerSize.height
    val maxHeight = if (windowHeight > 0) with(LocalDensity.current) { (windowHeight / 2).toDp() } else Dp.Infinity
    Box(
        modifier = modifier
            .fillMaxWidth()
            .wrapContentWidth()
            .heightIn(max = maxHeight)
            .aspectRatio(16f / 9f, matchHeightConstraintsFirst = true)
            .clipToBounds()
            .onSizeChanged { new ->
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
                .pointerInput(Unit) {
                    detectTapGestures(
                        onDoubleTap = { tap ->
                            val width = size.width.toFloat()
                            val height = size.height.toFloat()
                            zoom = zoom.toggled(tap.x - width / 2f, tap.y - height / 2f, width, height)
                        },
                    )
                }
                .testTag("video"),
        )
        if (zoom.isZoomed) {
            FilledTonalButton(
                onClick = { zoom = Zoom() },
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp)
                    .testTag("video_zoom_reset"),
            ) {
                Text(stringResource(R.string.action_reset_zoom))
            }
        }
    }
}
