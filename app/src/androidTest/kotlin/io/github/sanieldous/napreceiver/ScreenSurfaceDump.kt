package io.github.sanieldous.napreceiver

import android.app.Activity
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.ui.PlayerView
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService

/**
 * Where the surface of the screen stands, from the activity to the player of the service: for the
 * message of a test that waits in vain for the picture on the screen. Reads views and fields on
 * the main thread; whatever it cannot read it names as such.
 */
internal object ScreenSurfaceDump {

    fun describe(): String {
        val lines = mutableListOf<String>()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val monitor = ActivityLifecycleMonitorRegistry.getInstance()
            lines += "foreground ${MonitorMode.foreground}, state ${MonitorMode.state}, shown frames ${MonitorService.shownVideoFrames}"
            for (stage in Stage.values()) {
                for (activity in monitor.getActivitiesInStage(stage)) {
                    lines += "activity ${activity.javaClass.simpleName}@${Integer.toHexString(System.identityHashCode(activity))} " +
                        "$stage finishing ${activity.isFinishing} focus ${activity.hasWindowFocus()}"
                    if (activity is MainActivity && stage != Stage.DESTROYED) lines += describe(activity)
                }
            }
        }
        return lines.joinToString("\n")
    }

    private fun describe(activity: Activity): List<String> {
        val lines = mutableListOf<String>()
        val held = runCatching {
            val field = MainActivity::class.java.getDeclaredField("controller\$delegate").apply { isAccessible = true }
            (field.get(activity) as androidx.compose.runtime.State<*>).value
        }.getOrElse { "unreadable: $it" }
        lines += "  activity's controller: ${name(held)} ${(held as? MediaController)?.let(::controller).orEmpty()}"
        val views = mutableListOf<PlayerView>()
        collect(activity.window.decorView, views)
        if (views.isEmpty()) lines += "  no PlayerView in the activity"
        for (view in views) {
            val texture = (view.videoSurfaceView as? TextureView)
            lines += "  PlayerView ${view.width}x${view.height} shown ${view.isShown} attached ${view.isAttachedToWindow} " +
                "window visibility ${view.windowVisibility}, player ${name(view.player)} ${(view.player as? MediaController)?.let(::controller).orEmpty()}"
            if (texture == null) {
                lines += "  surface view ${name(view.videoSurfaceView)}"
            } else {
                lines += "  TextureView ${texture.width}x${texture.height} available ${texture.isAvailable} " +
                    "texture ${name(texture.surfaceTexture)} listener ${name(texture.surfaceTextureListener)}"
            }
        }
        return lines
    }

    private fun controller(controller: MediaController): String {
        val impl = runCatching {
            MediaController::class.java.getDeclaredField("impl").apply { isAccessible = true }.get(controller)
        }.getOrNull()
        val fields = listOf("released", "iSession", "videoTextureView", "videoSurface", "videoSurfaceHolder", "surfaceCallback")
            .joinToString { field -> "$field=${impl?.let { name(read(it, field)) } ?: "?"}" }
        return "connected ${controller.isConnected}, set surface ${controller.isCommandAvailable(Player.COMMAND_SET_VIDEO_SURFACE)}, " +
            "video ${controller.videoSize.width}x${controller.videoSize.height}, impl ${name(impl)} [$fields]"
    }

    private fun read(target: Any, field: String): Any? = runCatching {
        var type: Class<*>? = target.javaClass
        while (type != null) {
            val found = type.declaredFields.firstOrNull { it.name == field }
            if (found != null) return@runCatching found.apply { isAccessible = true }.get(target)
            type = type.superclass
        }
        "no field"
    }.getOrElse { "unreadable" }

    private fun name(value: Any?): String = when (value) {
        null -> "null"
        is Boolean, is Number, is String -> value.toString()
        else -> "${value.javaClass.name.substringAfterLast('.')}@${Integer.toHexString(System.identityHashCode(value))}"
    }

    private fun collect(view: View, into: MutableList<PlayerView>) {
        if (view is PlayerView) into += view
        if (view is ViewGroup) for (i in 0 until view.childCount) collect(view.getChildAt(i), into)
    }
}
