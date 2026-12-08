package io.github.sanieldous.napreceiver.playback

/**
 * Tells the service whether the picture is wanted right now. Activity and service live in the
 * same process, so a plain object is enough. Main thread only.
 */
object MonitorMode {

    var foreground: Boolean = false
        private set

    var listener: (() -> Unit)? = null

    /** The level meter of the running service, for the level display on screen. */
    @Volatile
    var levelMeter: LevelMeter? = null

    fun set(foreground: Boolean) {
        if (this.foreground == foreground) return
        this.foreground = foreground
        listener?.invoke()
    }
}
