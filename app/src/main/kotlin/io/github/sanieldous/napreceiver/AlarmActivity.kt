package io.github.sanieldous.napreceiver

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.sanieldous.napreceiver.core.view.ElapsedTime
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import kotlinx.coroutines.delay

/**
 * F24: the alarm on the whole screen, also over the lock screen, like an alarm clock. It is
 * opened by the full screen intent of the alarm notification. Sound and vibration come from the
 * service and do not depend on this screen (G3). It closes by itself when the alarm falls silent.
 */
class AlarmActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        setContent {
            var cause by remember { mutableStateOf(MonitorMode.causeText) }
            var seconds by remember { mutableLongStateOf(0L) }
            LaunchedEffect(Unit) {
                while (true) {
                    if (!MonitorMode.alarmSounding) {
                        finish()
                        break
                    }
                    cause = MonitorMode.causeText
                    seconds = (SystemClock.elapsedRealtime() - MonitorMode.outageSinceMs) / 1000
                    delay(250)
                }
            }
            AlarmScreen(
                cause = cause,
                seconds = seconds,
                repeatMinutes = MonitorMode.alarmRepeatMinutes,
                onAcknowledge = {
                    startService(MonitorService.acknowledgeIntent(this@AlarmActivity))
                    finish()
                },
                onOpenApp = {
                    startActivity(Intent(this@AlarmActivity, MainActivity::class.java))
                    finish()
                },
            )
        }
    }
}

/**
 * The content of the alarm screen. The button to acknowledge stays at the bottom of the screen and
 * never scrolls away: in landscape or with a large font the rest scrolls above it (O11).
 */
@Composable
internal fun AlarmScreen(
    cause: String,
    seconds: Long,
    repeatMinutes: Int,
    onAcknowledge: () -> Unit,
    onOpenApp: () -> Unit,
) {
    MaterialTheme(colorScheme = darkColorScheme()) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.errorContainer) {
            Column(
                modifier = Modifier
                    .safeDrawingPadding()
                    // TalkBack reaches the button first, although it stands at the bottom.
                    .semantics { isTraversalGroup = true }
                    .testTag("alarm_screen"),
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 32.dp, vertical = 24.dp)
                        .testTag("alarm_content"),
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
                        text = stringResource(R.string.alarm_title),
                        style = MaterialTheme.typography.headlineLarge,
                        textAlign = TextAlign.Center,
                    )
                    Text(text = cause, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                    Text(
                        text = stringResource(R.string.alarm_since, elapsedText(seconds)),
                        style = MaterialTheme.typography.titleLarge,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.testTag("alarm_since"),
                    )
                    Text(
                        text = stringResource(R.string.alarm_hint, repeatMinutes),
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                    )
                    OutlinedButton(
                        onClick = onOpenApp,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.action_open_app))
                    }
                }
                Button(
                    onClick = onAcknowledge,
                    modifier = Modifier
                        .padding(horizontal = 32.dp, vertical = 16.dp)
                        .fillMaxWidth()
                        .heightIn(min = 72.dp)
                        .semantics { traversalIndex = -1f }
                        .testTag("alarm_acknowledge"),
                ) {
                    Text(
                        text = stringResource(R.string.action_acknowledge),
                        style = MaterialTheme.typography.titleLarge,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

/** "12 min 34 s" instead of "754 s"; the units read the same in English and German. */
@Composable
internal fun elapsedText(seconds: Long): String = when (val time = ElapsedTime.of(seconds)) {
    is ElapsedTime.Seconds -> stringResource(R.string.duration_seconds, time.seconds)
    is ElapsedTime.Minutes -> stringResource(R.string.duration_minutes, time.minutes, time.seconds)
    is ElapsedTime.Hours -> stringResource(R.string.duration_hours, time.hours, time.minutes)
}
