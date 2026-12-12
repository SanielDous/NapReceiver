package io.github.sanieldous.napreceiver

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.sanieldous.napreceiver.playback.Interruption
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.playback.MonitorService
import kotlinx.coroutines.delay

/**
 * F24: the alarm on the whole screen, also over the lock screen, like an alarm clock. It is
 * opened by the full screen intent of the alarm notification. Sound and vibration come from the
 * service and do not depend on this screen (G3). It closes by itself when the alarm falls silent.
 *
 * F41: it also shows the notice that monitoring ended when no service is left to sound the alarm
 * ([endedIntent]); then the sound is that of the notice, and acknowledging takes the notice away.
 */
class AlarmActivity : ComponentActivity() {

    /** F41: title and text of the notice that monitoring ended, while the screen shows it; else null. */
    private var ended by mutableStateOf<Pair<String, String>?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        ended = endedOf(intent)
        setContent {
            val endedNow = ended
            var cause by remember { mutableStateOf(MonitorMode.causeText) }
            var seconds by remember { mutableLongStateOf(0L) }
            var interruption by remember { mutableStateOf(MonitorMode.alarmOfInterruption) }
            LaunchedEffect(endedNow) {
                while (true) {
                    if (endedNow != null) {
                        // The notice is gone, monitoring runs again, or the service sounds an alarm of
                        // its own: this screen has nothing more to say.
                        val over = MonitorMode.state != WatchdogState.OFF || MonitorMode.alarmSounding ||
                            !Interruption.endedShown(this@AlarmActivity)
                        if (over) {
                            finish()
                            break
                        }
                    } else {
                        if (!MonitorMode.alarmSounding) {
                            finish()
                            break
                        }
                        cause = MonitorMode.causeText
                        interruption = MonitorMode.alarmOfInterruption
                        seconds = (SystemClock.elapsedRealtime() - MonitorMode.outageSinceMs) / 1000
                    }
                    delay(250)
                }
            }
            val shownCause = endedNow?.second ?: cause
            val shownInterruption = endedNow != null || interruption
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.errorContainer) {
                    Column(
                        modifier = Modifier.padding(32.dp),
                        verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterVertically),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        // The app icon and name first, so that it is clear at once who is ringing.
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            Image(
                                painter = painterResource(R.drawable.ic_launcher_foreground),
                                contentDescription = null,
                                modifier = Modifier
                                    .size(72.dp)
                                    .clip(CircleShape)
                                    .background(colorResource(R.color.launcher_background))
                                    // A launcher shows the inner two thirds of the drawing; so does this.
                                    .scale(1.5f),
                            )
                            Text(
                                text = stringResource(R.string.app_name),
                                style = MaterialTheme.typography.headlineSmall,
                            )
                        }
                        Text(
                            // F41: an interruption of monitoring itself has a title of its own.
                            text = endedNow?.first ?: MonitorMode.alarmTitle.ifEmpty { stringResource(R.string.alarm_title) },
                            style = MaterialTheme.typography.headlineLarge,
                            textAlign = TextAlign.Center,
                        )
                        Text(text = shownCause, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                        // F41: an interruption lies in the past; there is no outage to count.
                        if (!shownInterruption) {
                            Text(
                                text = stringResource(R.string.alarm_since, seconds),
                                style = MaterialTheme.typography.titleLarge,
                            )
                        }
                        Button(
                            onClick = {
                                if (endedNow != null) {
                                    // No service rings; the notice does, and goes. The home screen still tells.
                                    Interruption.cancel(this@AlarmActivity)
                                } else {
                                    startService(MonitorService.acknowledgeIntent(this@AlarmActivity))
                                }
                                finish()
                            },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp).testTag("alarm_acknowledge"),
                        ) {
                            Text(
                                text = stringResource(R.string.action_acknowledge),
                                style = MaterialTheme.typography.titleLarge,
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                startActivity(Intent(this@AlarmActivity, MainActivity::class.java))
                                finish()
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.action_open_app))
                        }
                        if (!shownInterruption) {
                            Text(
                                text = stringResource(R.string.alarm_hint, MonitorMode.alarmRepeatMinutes),
                                style = MaterialTheme.typography.bodyMedium,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
        }
    }

    /**
     * The screen is a single instance: an alarm of the service brings an "ended" screen forward, and
     * the other way round. The mode follows the intent that came last.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        follow(intent)
    }

    @VisibleForTesting
    fun follow(intent: Intent) {
        setIntent(intent)
        ended = endedOf(intent)
    }

    private fun endedOf(intent: Intent): Pair<String, String>? {
        val title = intent.getStringExtra(EXTRA_ENDED_TITLE) ?: return null
        return title to intent.getStringExtra(EXTRA_ENDED_TEXT).orEmpty()
    }

    companion object {
        private const val EXTRA_ENDED_TITLE = "endedTitle"
        private const val EXTRA_ENDED_TEXT = "endedText"

        /** F41: the screen for the notice that monitoring ended, without a service behind it. */
        fun endedIntent(context: Context, title: String, text: String): Intent =
            Intent(context, AlarmActivity::class.java)
                .putExtra(EXTRA_ENDED_TITLE, title)
                .putExtra(EXTRA_ENDED_TEXT, text)
    }
}
