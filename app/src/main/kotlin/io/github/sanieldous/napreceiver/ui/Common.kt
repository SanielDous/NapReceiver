package io.github.sanieldous.napreceiver.ui

import androidx.annotation.OptIn
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView

/** F8: the app is dark. Following the system comes with the settings (section 14.2). */
@Composable
fun NapTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = darkColorScheme(), content = content)
}

/** The picture of the camera. F7: the screen stays on while the picture is shown and wanted. */
@OptIn(UnstableApi::class)
@Composable
internal fun VideoView(player: Player?, keepScreenOn: Boolean, modifier: Modifier = Modifier) {
    AndroidView(
        factory = { context ->
            PlayerView(context).apply { useController = false }
        },
        update = {
            it.player = player
            it.keepScreenOn = keepScreenOn
        },
        onRelease = { it.player = null },
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(16f / 9f),
    )
}
