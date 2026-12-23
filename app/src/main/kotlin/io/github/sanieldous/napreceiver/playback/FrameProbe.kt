package io.github.sanieldous.napreceiver.playback

import android.os.SystemClock
import java.util.concurrent.ConcurrentLinkedQueue

/** TEMPORARY probe of a throwaway pull request: per-frame events of the video path, read by a test. */
object FrameProbe {
    @Volatile
    var enabled: Boolean = false

    val events = ConcurrentLinkedQueue<String>()

    fun add(text: String) {
        if (enabled) events += "${SystemClock.elapsedRealtime()} $text"
    }
}
