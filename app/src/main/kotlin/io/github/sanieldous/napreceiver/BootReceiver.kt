package io.github.sanieldous.napreceiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.sanieldous.napreceiver.playback.RestartNotice

/**
 * Section 14.3: called by Android once the phone has started and has been unlocked for the first
 * time; before that, what the app has stored cannot be read. It only shows the notification that
 * offers the start. It starts no service and opens no connection: Android does not let an app
 * start media playback by itself here.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        RestartNotice.showIfDue(context)
    }
}
