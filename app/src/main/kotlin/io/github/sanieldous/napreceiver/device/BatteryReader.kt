package io.github.sanieldous.napreceiver.device

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager

/** The battery of the phone as Android last reported it. */
data class BatteryNow(
    /** Null if the phone does not tell. */
    val percent: Int?,
    /** Plugged in, whether or not the level is rising yet (F28: "am Ladegerät"). */
    val onCharger: Boolean,
)

/**
 * Reads the battery from the report Android keeps for every app. `BatteryManager.isCharging` is
 * not used on purpose: after plugging in it can stay false for a quarter of an hour, until the
 * level has risen, and the warning would claim that the phone does not charge.
 */
object BatteryReader {

    fun read(context: Context): BatteryNow {
        val report = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return BatteryNow(percent = null, onCharger = false)
        val level = report.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = report.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val percent = if (level >= 0 && scale > 0) (level * 100 / scale).takeIf { it in 0..100 } else null
        return BatteryNow(percent, onCharger = report.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0)
    }
}
