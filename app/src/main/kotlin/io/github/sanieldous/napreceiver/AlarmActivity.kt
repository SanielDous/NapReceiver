package io.github.sanieldous.napreceiver

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.media.AudioManager
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.sanieldous.napreceiver.core.alarm.AlarmToneNote
import io.github.sanieldous.napreceiver.core.view.ElapsedTime
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.device.DeviceChecks
import io.github.sanieldous.napreceiver.playback.Interruption
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import io.github.sanieldous.napreceiver.playback.StartedActivities
import io.github.sanieldous.napreceiver.playback.alarmToneNoteText
import io.github.sanieldous.napreceiver.ui.NapColors
import io.github.sanieldous.napreceiver.ui.longestWordWidth
import kotlinx.coroutines.delay

/**
 * F24: the alarm on the whole screen, also over the lock screen, like an alarm clock. It is
 * opened by the full screen intent of the alarm notification. Sound and vibration come from the
 * service and do not depend on this screen (G3). It closes by itself when the alarm falls silent,
 * but not before its first draw ([FirstDraw]).
 *
 * F41: it also shows the notice that monitoring ended when no service is left to sound the alarm
 * ([endedIntent]); then the sound is that of the notice, and acknowledging takes the notice away.
 *
 * O12: the test alarm of the service opens it the same way, with the title and text of a test.
 */
class AlarmActivity : ComponentActivity() {

    /** F41: title and text of the notice that monitoring ended, while the screen shows it; else null. */
    private var ended by mutableStateOf<Pair<String, String>?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        // Issue #316: the process never ends under a started activity (WedgedProcess).
        StartedActivities.register(this)
        // Edge to edge (issue #114): the screen is drawn behind the system bars, which keep light
        // symbols on its dark colour; the content keeps clear of them (safeDrawingPadding).
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        ended = endedOf(intent)
        val firstDraw = FirstDraw(window.decorView)
        setContent {
            val endedNow = ended
            var cause by remember { mutableStateOf(MonitorMode.causeText) }
            var seconds by remember { mutableLongStateOf(0L) }
            var interruption by remember { mutableStateOf(MonitorMode.alarmOfInterruption) }
            // O12: the test alarm of the service shows on this screen too, said as a test.
            var test by remember { mutableStateOf(!MonitorMode.alarmSounding && MonitorMode.testAlarmSounding) }
            // Issue #261: said honestly when the tone of the alarm (or of the test) does not play.
            var toneMissing by remember { mutableStateOf(MonitorMode.alarmToneMissing) }
            // At an alarm volume of zero Android plays no tone; then the screen says what helps.
            var volumeZero by remember { mutableStateOf(false) }
            // Review of #284, S1: a mode of "Do not disturb" that silences alarms is the cause then,
            // not the alarm volume, which Android reports as zero under it.
            var dnd by remember { mutableStateOf(false) }
            LaunchedEffect(endedNow) {
                // F24: nothing closes the screen by itself before its first draw (issue #425). The
                // buttons finish it themselves and wait for nothing.
                firstDraw.await()
                while (true) {
                    if (endedNow != null) {
                        // The service sounds an alarm of its own: the screen follows that one, whichever
                        // full screen intent came first.
                        if (MonitorMode.alarmSounding) {
                            ended = null
                            break
                        }
                        // The notice is gone, or monitoring runs again: nothing more to say.
                        if (MonitorMode.state != WatchdogState.OFF || !Interruption.endedShown(this@AlarmActivity)) {
                            finish()
                            break
                        }
                    } else {
                        // A real alarm always comes first; a test can only sound without one.
                        test = !MonitorMode.alarmSounding && MonitorMode.testAlarmSounding
                        if (!MonitorMode.alarmSounding && !test) {
                            finish()
                            break
                        }
                        cause = MonitorMode.causeText
                        toneMissing = MonitorMode.alarmToneMissing
                        volumeZero = toneMissing && alarmVolumeIsZero()
                        dnd = alarmsSilencedByDnd()
                        interruption = MonitorMode.alarmOfInterruption
                        seconds = (SystemClock.elapsedRealtime() - MonitorMode.outageSinceMs) / 1000
                    }
                    delay(250)
                }
            }
            val testNow = endedNow == null && test
            AlarmScreen(
                cause = endedNow?.second ?: if (testNow) stringResource(R.string.test_alarm_text) else cause,
                seconds = seconds,
                repeatMinutes = MonitorMode.alarmRepeatMinutes,
                onAcknowledge = {
                    if (endedNow != null) {
                        // No service rings; the notice does, and goes. The home screen still tells.
                        Interruption.cancel(this@AlarmActivity)
                    } else if (testNow) {
                        // O12: the test has an acknowledge of its own, which never resumes anything.
                        startService(MonitorService.acknowledgeTestIntent(this@AlarmActivity))
                    } else {
                        startService(MonitorService.acknowledgeIntent(this@AlarmActivity))
                    }
                    finish()
                },
                onOpenApp = {
                    startActivity(Intent(this@AlarmActivity, MainActivity::class.java))
                    finish()
                },
                // F41: an interruption of monitoring, or its end, has a title of its own. O12: so
                // has the test, which counts no time and promises no other attempt either.
                title = endedNow?.first ?: if (testNow) stringResource(R.string.test_alarm_title) else MonitorMode.alarmTitle,
                interruption = endedNow != null || interruption || testNow,
                // Without a service behind the screen (F41, "ended") the app plays no tone of its own.
                toneMissing = endedNow == null && toneMissing,
                volumeZero = volumeZero,
                dnd = endedNow == null && dnd,
                onOpenDoNotDisturb = { openDoNotDisturb() },
            )
        }
    }

    private fun alarmsSilencedByDnd(): Boolean = runCatching { DeviceChecks(this).alarmsSilencedByDnd() }.getOrDefault(false)

    /** Issue #261: the page of the modes; the alarm screen stays, the alarm runs on. */
    private fun openDoNotDisturb() {
        runCatching { startActivity(DeviceChecks.doNotDisturbSettings()) }
            .recoverCatching { startActivity(Intent(Settings.ACTION_SETTINGS)) }
    }

    private fun alarmVolumeIsZero(): Boolean =
        runCatching { getSystemService(AudioManager::class.java).getStreamVolume(AudioManager.STREAM_ALARM) == 0 }.getOrDefault(false)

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
    // F41: the title of an interruption or of the end of monitoring; empty for the usual one.
    title: String = "",
    // F41: an interruption lies in the past: no time to count, no promise of another attempt.
    interruption: Boolean = false,
    // Issue #261: the tone does not play now; the phone vibrates and the app starts it again.
    toneMissing: Boolean = false,
    // The tone is missing because the alarm volume is at zero: raising it helps.
    volumeZero: Boolean = false,
    // Review of #284, S1: a mode of "Do not disturb" silences the alarm, its tone and its
    // vibration; that is said instead, with the way to the mode.
    dnd: Boolean = false,
    onOpenDoNotDisturb: () -> Unit = {},
) {
    NapColors(dark = true) {
        // Issue #114: acknowledging is felt, unless touch feedback is off on the phone.
        val haptics = LocalHapticFeedback.current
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
                    AppNameHead()
                    Text(
                        text = title.ifEmpty { stringResource(R.string.alarm_title) },
                        style = MaterialTheme.typography.headlineLarge,
                        textAlign = TextAlign.Center,
                        // Issue #261, question 11: a heading for TalkBack, as the state on the
                        // home screen; the button is still read first.
                        modifier = Modifier
                            .semantics { heading() }
                            .testTag("alarm_title"),
                    )
                    Text(text = cause, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                    // Issue #326: one choice of the sentence for every place that says it.
                    AlarmToneNote.of(toneMissing = toneMissing, volumeZero = volumeZero, silencedByMode = dnd)?.let { note ->
                        Text(
                            text = stringResource(alarmToneNoteText(note)),
                            style = MaterialTheme.typography.titleMedium,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.testTag(if (toneMissing) "alarm_tone_missing" else "alarm_dnd"),
                        )
                    }
                    if (dnd) {
                        OutlinedButton(
                            onClick = onOpenDoNotDisturb,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onErrorContainer),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.onErrorContainer),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("alarm_open_dnd"),
                        ) {
                            Text(stringResource(R.string.action_open_setting))
                        }
                    }
                    if (!interruption) {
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
                    }
                    // In the colour of the words on the red, which the primary colour is not.
                    OutlinedButton(
                        onClick = onOpenApp,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onErrorContainer),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onErrorContainer),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.action_open_app))
                    }
                }
                Button(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                        onAcknowledge()
                    },
                    // Issue #114: "Acknowledge alarm" is in the full alarm colour wherever it stands.
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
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

/**
 * The app icon and its name. Issue #264 (screens check, French on a phone 320 dp wide at twice the
 * font): as the state on the home screen (F8), the name stands beside the icon where it fits there,
 * else below it; where it fits no line, a font step smaller, and only then is it divided.
 */
@Composable
private fun AppNameHead() {
    val name = stringResource(R.string.app_name)
    val large = MaterialTheme.typography.headlineSmall
    val smaller = MaterialTheme.typography.titleLarge
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val room = constraints.maxWidth
        val besideRoom = room - with(density) { APP_ICON_DP.dp.roundToPx() + APP_ICON_GAP_DP.dp.roundToPx() }
        val word = remember(name, large, measurer) { longestWordWidth(measurer, name, large) }
        val smallerWord = remember(name, smaller, measurer) { longestWordWidth(measurer, name, smaller) }
        val style = (if (word <= room) large else smaller).copy(
            hyphens = if (word <= room || smallerWord <= room) Hyphens.None else Hyphens.Auto,
            lineBreak = LineBreak.Heading,
        )
        val icon = @Composable {
            Image(
                painter = painterResource(R.drawable.ic_launcher_foreground),
                contentDescription = null,
                modifier = Modifier
                    .size(APP_ICON_DP.dp)
                    .testTag("alarm_app_icon")
                    .clip(CircleShape)
                    .background(colorResource(R.color.launcher_background))
                    // A launcher shows the inner two thirds of the drawing; so does this.
                    .scale(1.5f),
            )
        }
        val text = @Composable {
            Text(text = name, style = style, textAlign = TextAlign.Center)
        }
        if (word <= besideRoom) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(APP_ICON_GAP_DP.dp)) {
                icon()
                text()
            }
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(APP_ICON_GAP_DP.dp)) {
                icon()
                text()
            }
        }
    }
}

private const val APP_ICON_DP = 72
private const val APP_ICON_GAP_DP = 16

/** "12 min 34 s" instead of "754 s"; the units read the same in English and German. */
@Composable
internal fun elapsedText(seconds: Long): String = when (val time = ElapsedTime.of(seconds)) {
    is ElapsedTime.Seconds -> stringResource(R.string.duration_seconds, time.seconds)
    is ElapsedTime.Minutes -> stringResource(R.string.duration_minutes, time.minutes, time.seconds)
    is ElapsedTime.Hours -> stringResource(R.string.duration_hours, time.hours, time.minutes)
}
