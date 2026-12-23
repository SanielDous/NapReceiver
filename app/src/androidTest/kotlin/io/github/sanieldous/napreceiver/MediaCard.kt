package io.github.sanieldous.napreceiver

import android.app.Instrumentation
import android.content.ComponentName
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import io.github.sanieldous.napreceiver.playback.MonitorService
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals

/**
 * Section 8.1, "Medienkarte": what the media card of Android shows and sends, seen through a
 * controller of the app's own package, which may send what the card sends. The controller lives
 * on the main thread, like the one of the card.
 */
@OptIn(UnstableApi::class)
class MediaCard(private val instrumentation: Instrumentation) : AutoCloseable {

    private val context = instrumentation.targetContext
    private val controller: MediaController = onMain {
        MediaController.Builder(context, SessionToken(context, ComponentName(context, MonitorService::class.java))).buildAsync()
    }

    val title: String
        get() = onMainValue { controller.mediaMetadata.title?.toString().orEmpty() }

    val subtitle: String
        get() = onMainValue { controller.mediaMetadata.artist?.toString().orEmpty() }

    /** F11a: the picture of the card, compressed, or null. */
    val artwork: ByteArray?
        get() = onMainValue { controller.mediaMetadata.artworkData }

    /** The size of the picture the player plays, as "widthxheight"; "0x0" before it knows one. */
    val videoSize: String
        get() = onMainValue { controller.videoSize.let { "${it.width}x${it.height}" } }

    /** The commands of the buttons, in the order the card shows them. */
    val buttons: List<String>
        get() = onMainValue { controller.mediaButtonPreferences.map { it.sessionCommand?.customAction.orEmpty() } }

    /** What the buttons say to a screen reader, in the same order. */
    val buttonNames: List<String>
        get() = onMainValue { controller.mediaButtonPreferences.map { it.displayName.toString() } }

    /** The icons of the buttons (CommandButton.ICON_...), in the same order. */
    val buttonIcons: List<Int>
        get() = onMainValue { controller.mediaButtonPreferences.map { it.icon } }

    /** Sends the command of a button and waits until the service has handled it. */
    fun tap(action: String) {
        val result = onMain { controller.sendCustomCommand(SessionCommand(action, Bundle.EMPTY), Bundle.EMPTY) }
        assertEquals("the service accepts $action", SessionResult.RESULT_SUCCESS, result.resultCode)
    }

    override fun close() = instrumentation.runOnMainSync { controller.release() }

    private fun <T> onMainValue(read: () -> T): T {
        val value = AtomicReference<T>()
        instrumentation.runOnMainSync { value.set(read()) }
        return value.get()
    }

    private fun <T> onMain(ask: () -> Future<T>): T {
        val future = AtomicReference<Future<T>>()
        instrumentation.runOnMainSync { future.set(ask()) }
        return future.get().get(TIMEOUT_S, TimeUnit.SECONDS)
    }

    private companion object {
        const val TIMEOUT_S = 10L
    }
}
