package io.github.sanieldous.napreceiver.playback

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.TrafficStats
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.text.format.DateFormat
import androidx.annotation.OptIn
import androidx.annotation.VisibleForTesting
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import io.github.sanieldous.napreceiver.AlarmActivity
import io.github.sanieldous.napreceiver.BuildConfig
import io.github.sanieldous.napreceiver.Faults
import io.github.sanieldous.napreceiver.MainActivity
import io.github.sanieldous.napreceiver.R
import io.github.sanieldous.napreceiver.core.alarm.AlarmToneNote
import io.github.sanieldous.napreceiver.core.alarm.TestAlarm
import io.github.sanieldous.napreceiver.core.audio.AudioLevel
import io.github.sanieldous.napreceiver.core.audio.DeviceNote
import io.github.sanieldous.napreceiver.core.audio.DeviceNotes
import io.github.sanieldous.napreceiver.core.audio.Hearing
import io.github.sanieldous.napreceiver.core.audio.MonitorVolume
import io.github.sanieldous.napreceiver.core.audio.NoiseAlert
import io.github.sanieldous.napreceiver.core.audio.NoiseReport
import io.github.sanieldous.napreceiver.core.audio.SilenceHint
import io.github.sanieldous.napreceiver.core.camera.AcceptedCertificate
import io.github.sanieldous.napreceiver.core.camera.RememberedCertificates
import io.github.sanieldous.napreceiver.core.camera.RtspAnswers
import io.github.sanieldous.napreceiver.core.discovery.PickedAddress
import io.github.sanieldous.napreceiver.core.discovery.RelocationPolicy
import io.github.sanieldous.napreceiver.core.picture.PictureAction
import io.github.sanieldous.napreceiver.core.picture.PictureConditions
import io.github.sanieldous.napreceiver.core.picture.PictureSchedule
import io.github.sanieldous.napreceiver.core.reconnect.AttemptTime
import io.github.sanieldous.napreceiver.core.reconnect.CameraRestarts
import io.github.sanieldous.napreceiver.core.reconnect.FailureKind
import io.github.sanieldous.napreceiver.core.reconnect.OutageLines
import io.github.sanieldous.napreceiver.core.reconnect.OutageRecord
import io.github.sanieldous.napreceiver.core.reconnect.ReconnectPolicy
import io.github.sanieldous.napreceiver.core.reconnect.RestartVerdict
import io.github.sanieldous.napreceiver.core.reconnect.ReturnProbe
import io.github.sanieldous.napreceiver.core.reconnect.ScheduledAttempt
import io.github.sanieldous.napreceiver.core.reconnect.SdpOrigin
import io.github.sanieldous.napreceiver.core.resume.PlaybackWedge
import io.github.sanieldous.napreceiver.core.resume.ResumeDecision
import io.github.sanieldous.napreceiver.core.resume.ResumePolicy
import io.github.sanieldous.napreceiver.core.session.SessionAccess
import io.github.sanieldous.napreceiver.core.session.SessionRight
import io.github.sanieldous.napreceiver.core.settings.AlarmVolume
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.settings.CameraSettings
import io.github.sanieldous.napreceiver.core.start.BatteryWatch
import io.github.sanieldous.napreceiver.core.stream.AttemptFailure
import io.github.sanieldous.napreceiver.core.stream.BackgroundFallback
import io.github.sanieldous.napreceiver.core.stream.CameraNetwork
import io.github.sanieldous.napreceiver.core.stream.CameraTls
import io.github.sanieldous.napreceiver.core.stream.CertificateFingerprint
import io.github.sanieldous.napreceiver.core.stream.FailedAttempt
import io.github.sanieldous.napreceiver.core.stream.FallbackStep
import io.github.sanieldous.napreceiver.core.stream.LagControl
import io.github.sanieldous.napreceiver.core.stream.NetworkLoss
import io.github.sanieldous.napreceiver.core.stream.NoWay
import io.github.sanieldous.napreceiver.core.stream.RenewalStep
import io.github.sanieldous.napreceiver.core.stream.RtpInfoEffect
import io.github.sanieldous.napreceiver.core.stream.RtspUrl
import io.github.sanieldous.napreceiver.core.stream.SessionRenewal
import io.github.sanieldous.napreceiver.core.stream.SessionTraffic
import io.github.sanieldous.napreceiver.core.stream.SoundLag
import io.github.sanieldous.napreceiver.core.stream.SourceAddresses
import io.github.sanieldous.napreceiver.core.stream.TimedSocketFactory
import io.github.sanieldous.napreceiver.core.stream.TlsPeer
import io.github.sanieldous.napreceiver.core.stream.VpnHint
import io.github.sanieldous.napreceiver.core.stream.WayKind
import io.github.sanieldous.napreceiver.core.stream.cameraUnreachable
import io.github.sanieldous.napreceiver.core.stream.homeNetworkMissing
import io.github.sanieldous.napreceiver.core.stream.refusedCertificate
import io.github.sanieldous.napreceiver.core.stream.tlsProblem
import io.github.sanieldous.napreceiver.core.stream.vpnBlocksHomeNetwork
import io.github.sanieldous.napreceiver.core.stream.vpnWithoutNameServer
import io.github.sanieldous.napreceiver.core.video.SessionFirstFrame
import io.github.sanieldous.napreceiver.core.view.ElapsedTime
import io.github.sanieldous.napreceiver.core.view.NotificationPacer
import io.github.sanieldous.napreceiver.core.view.StateWords
import io.github.sanieldous.napreceiver.core.view.StatusLine
import io.github.sanieldous.napreceiver.core.watchdog.EarlierOutage
import io.github.sanieldous.napreceiver.core.watchdog.HeldSound
import io.github.sanieldous.napreceiver.core.watchdog.OutageCause
import io.github.sanieldous.napreceiver.core.watchdog.RejectReason
import io.github.sanieldous.napreceiver.core.watchdog.SoundFormats
import io.github.sanieldous.napreceiver.core.watchdog.ThreadProbe
import io.github.sanieldous.napreceiver.core.watchdog.Watchdog
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEffect
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEvent
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogSnapshot
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.CameraStore
import io.github.sanieldous.napreceiver.data.CrashNote
import io.github.sanieldous.napreceiver.data.LogExport
import io.github.sanieldous.napreceiver.data.MonitoringMarker
import io.github.sanieldous.napreceiver.data.PictureZoomStore
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.device.BatteryReader
import io.github.sanieldous.napreceiver.device.DeviceChecks
import io.github.sanieldous.napreceiver.discovery.CameraLocating
import io.github.sanieldous.napreceiver.discovery.CameraLocator
import io.github.sanieldous.napreceiver.discovery.CameraRoutes
import io.github.sanieldous.napreceiver.discovery.HomeNetwork
import io.github.sanieldous.napreceiver.discovery.Located
import io.github.sanieldous.napreceiver.discovery.ThroughVpnOverMobileDataNetwork
import java.io.IOException
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.Socket
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.concurrent.Executors
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The monitoring service (spec section 4, decision 4).
 *
 * The service owns the player, the watchdog and the alarm. The activity only connects a
 * controller to show the picture. The watchdog itself is plain Kotlin in the core module; this
 * class feeds it with what happens on the device and carries out what it decides:
 * reconnecting (F16 to F18), the alarm (F22 to F26) and the notice for a failed start (F22a).
 */
@OptIn(UnstableApi::class)
class MonitorService : MediaSessionService() {

    private lateinit var player: ExoPlayer
    private lateinit var sessionPlayer: SessionPlayer
    private val acknowledgeCommand = SessionCommand(ACTION_ACKNOWLEDGE, Bundle.EMPTY)
    private val muteCommand = SessionCommand(ACTION_MUTE, Bundle.EMPTY)
    private val stopCommand = SessionCommand(ACTION_STOP, Bundle.EMPTY)
    private val confirmCommand = SessionCommand(ACTION_CONFIRM, Bundle.EMPTY)
    private val cancelCommand = SessionCommand(ACTION_CANCEL, Bundle.EMPTY)

    /** Lets the media card of Android send "acknowledge alarm", "mute" and "stop" to the service. */
    private val sessionCallback = object : MediaSession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            // The card of Android connects through the app's own media notification controller.
            // System UI itself only gets here while that one is not connected. It draws the card
            // from the state of the platform session, which does not depend on what it gets here.
            val rights = SessionAccess.rights(controller.uid, Process.myUid())
            val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
            if (SessionRight.ACKNOWLEDGE_ALARM in rights) commands.add(acknowledgeCommand)
            if (SessionRight.MUTE_AND_STOP in rights) {
                commands.add(muteCommand).add(stopCommand).add(confirmCommand).add(cancelCommand)
            }
            if (SessionRight.CHANGE_PLAYBACK !in rights) {
                DiagnosticLog.add(LOG_TAG, "media session: ${controller.packageName} may only watch and acknowledge")
            }
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(commands.build())
                .setAvailablePlayerCommands(playerCommandsFor(rights))
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            when (customCommand.customAction) {
                ACTION_ACKNOWLEDGE -> acknowledgeAlarm()
                ACTION_MUTE -> if (isMuted()) toggleMute() else askOnCard(CardQuestion.MUTE)
                ACTION_STOP -> askOnCard(CardQuestion.STOP)
                ACTION_CONFIRM -> answerOnCard(confirmed = true)
                ACTION_CANCEL -> answerOnCard(confirmed = false)
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }
    }

    private var acknowledgeOffered = false

    /** What the media card is asking to confirm at the moment. */
    private enum class CardQuestion { NONE, MUTE, STOP }

    private var cardQuestion = CardQuestion.NONE
    private var cardLockedUntilMs = 0L
    private val resetCard = Runnable {
        cardQuestion = CardQuestion.NONE
        updateButtons()
        if (monitoring) showState(watchdog.snapshot)
    }

    /** While the alarm sounds, the media card offers a button to acknowledge it, and nothing else. */
    private fun showAcknowledgeButton(show: Boolean) {
        if (acknowledgeOffered && !show) {
            // A finger on its way to "acknowledge" must not land on "mute" or "stop".
            cardLockedUntilMs = clock() + CARD_LOCK_MS
        }
        acknowledgeOffered = show
        cardQuestion = CardQuestion.NONE
        updateButtons()
        // The plain notification follows the card: no "stop" beside the alarm, nor during the lock.
        if (monitoring) showState(watchdog.snapshot)
    }

    /**
     * F11 and F12: the card is reachable from the lock screen and shows icons only. Muting and
     * stopping there take two taps: the first one asks, the second one confirms within a few
     * seconds. Unmuting needs no question.
     */
    private fun askOnCard(question: CardQuestion) {
        if (!monitoring || acknowledgeOffered || clock() < cardLockedUntilMs) return
        cardQuestion = question
        updateButtons()
        showState(watchdog.snapshot)
        handler.removeCallbacks(resetCard)
        handler.postDelayed(resetCard, CARD_QUESTION_MS)
    }

    private fun answerOnCard(confirmed: Boolean) {
        val question = cardQuestion
        // A late tap on an answer button that is already gone, for example during the lock.
        if (question == CardQuestion.NONE) return
        handler.removeCallbacks(resetCard)
        resetCard.run()
        if (!confirmed) return
        when (question) {
            // What was asked counts, not what the sound is now: a call may have paused it since.
            CardQuestion.MUTE -> askSound(on = false)
            CardQuestion.STOP -> {
                DiagnosticLog.add(LOG_TAG, "stopped from the media card")
                stopMonitoring()
            }
            CardQuestion.NONE -> Unit
        }
    }

    private fun cardButton(icon: Int, name: Int, command: SessionCommand): CommandButton =
        CommandButton.Builder(icon).setDisplayName(getString(name)).setSessionCommand(command).build()

    private fun updateButtons() {
        val buttons = ImmutableList.builder<CommandButton>()
        val confirm = cardButton(CommandButton.ICON_CHECK_CIRCLE_FILLED, R.string.action_confirm, confirmCommand)
        val cancel = cardButton(CommandButton.ICON_BLOCK, R.string.action_cancel, cancelCommand)
        when {
            acknowledgeOffered -> buttons.add(
                cardButton(CommandButton.ICON_CHECK_CIRCLE_FILLED, R.string.action_acknowledge, acknowledgeCommand),
            )

            !monitoring -> Unit

            // However the card was drawn during the lock, its buttons come back when the lock ends.
            clock() < cardLockedUntilMs -> {
                handler.removeCallbacks(resetCard)
                handler.postDelayed(resetCard, cardLockedUntilMs - clock())
            }

            // "Confirm" never sits where the first tap went, so a double tap cancels.
            cardQuestion == CardQuestion.MUTE -> buttons.add(cancel).add(confirm)
            cardQuestion == CardQuestion.STOP -> buttons.add(confirm).add(cancel)

            else -> {
                // Decision of 12.12.2026 (issue #93): a toggle shows its state, as in Android's
                // own volume panel: waves while the sound plays, crossed out while it is off. Its
                // name says both, the state and what a tap does, for TalkBack, a watch or a car.
                val muted = isMuted()
                buttons.add(
                    cardButton(
                        if (muted) CommandButton.ICON_VOLUME_OFF else CommandButton.ICON_VOLUME_UP,
                        if (muted) R.string.card_sound_off else R.string.card_sound_on,
                        muteCommand,
                    ),
                )
                buttons.add(cardButton(CommandButton.ICON_STOP, R.string.action_stop, stopCommand))
            }
        }
        session?.setMediaButtonPreferences(buttons.build())
    }

    private fun isMuted(): Boolean = player.volume == 0f

    /** F11, F33: whether the monitor is heard on this phone, and if not, why. */
    private fun hearing(volumeZero: Boolean): Hearing =
        Hearing.of(mutedByUser, inCall && !heardDespiteCall, player.volume, mediaVolumeZero = volumeZero, inCall = inCall)

    /** F11: the user has muted the monitor on this phone. */
    private var mutedByUser = false

    /** F11: mutes the sound of the monitor on this phone. The alarm is not affected. */
    private fun toggleMute() = askSound(on = isMuted())

    /** The user asks for the sound of the monitor or for silence, on the card or in the app. */
    private fun askSound(on: Boolean) {
        if (!monitoring) return
        when {
            !on -> {
                if (!mutedByUser) DiagnosticLog.add(LOG_TAG, "muted")
                mutedByUser = true
            }
            mutedByUser -> {
                DiagnosticLog.add(LOG_TAG, "unmuted")
                mutedByUser = false
            }
            // Silent because of a call, and the user asks for the sound: they get it for this call.
            inCall && !heardDespiteCall -> {
                DiagnosticLog.add(LOG_TAG, "sound switched on during a call")
                heardDespiteCall = true
            }
        }
        applyVolume()
        showState(watchdog.snapshot)
    }

    // --- F33, F33a: calls -----------------------------------------------------------------------

    private var inCall = false
    private var heardDespiteCall = false
    private var noiseAlert = NoiseAlert()
    private var modeListenerRegistered = false

    /** A call, also one that is still ringing or one of another app, is seen in the audio mode. */
    private val modeListener = AudioManager.OnModeChangedListener { callChanged(callNow()) }

    private fun debuggable(): Boolean = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    private fun callNow(): Boolean =
        (if (debuggable()) callForTests else null)
            ?: (getSystemService(AudioManager::class.java).mode != AudioManager.MODE_NORMAL)

    private fun callChanged(now: Boolean) {
        if (!monitoring || now == inCall) return
        inCall = now
        heardDespiteCall = false
        DiagnosticLog.add(LOG_TAG, if (now) "call: sound of the monitor ${settings.callBehavior}" else "call ended, sound back")
        applyVolume()
        showState(watchdog.snapshot)
    }

    /** Sets the volume of the monitor. The watchdog listens to the decoded sound, not to this. */
    private fun applyVolume() {
        val held = inCall && !heardDespiteCall
        val volume = MonitorVolume.of(mutedByUser, held, settings.callBehavior)
        player.volume = volume
        MonitorMode.volume = volume
    }

    /**
     * F33, F33a: the hints of the app about a call and about a noise from the camera. They are
     * written with the state, from the same check as the media card, so that both say the same.
     */
    private fun updateHints(vibrates: Boolean) {
        val noise = getString(if (vibrates) R.string.home_call_noise_on else R.string.home_call_noise_off)
        // Said wherever the app says that the sound is off.
        MonitorMode.noiseText = noise
        MonitorMode.callText = if (!inCall || mutedByUser) {
            ""
        } else {
            val sound = when {
                // Android itself may keep media silent during a phone call, whatever the app sets.
                heardDespiteCall -> R.string.home_call_asked
                isMuted() -> R.string.home_call_paused
                else -> R.string.home_call_quieter
            }
            getString(sound) + " " + noise
        }
    }

    /**
     * F33a: a noise from the camera makes the phone vibrate, always, never, or while the sound of
     * the monitor is not heard: during a call, while muted, or with the media volume at zero.
     */
    private fun reportNoise(loudestDbfs: Double?) {
        // Once a second, before what depends on it: the vibration and the notes (issue #261).
        alarmsSilencedNow = monitoring && runCatching { deviceChecks.alarmsSilencedByDnd() }.getOrDefault(false)
        val volumeZero = mediaVolumeZero()
        val active = noiseVibrationOn(volumeZero)
        if (noiseAlert.update(clock(), active, loudestDbfs ?: Double.NEGATIVE_INFINITY)) {
            DiagnosticLog.add(LOG_TAG, "noise from the camera, vibrating (call=$inCall, muted=$mutedByUser, volume zero=$volumeZero)")
            alarmPlayer.noiseBuzz()
        }
        // What is shown follows, for example once the level can be measured, or when the media
        // volume reached zero or left it, by its keys or because the sound went to another output.
        if (monitoring && (active != vibrationShown || volumeZero != volumeZeroShown || deviceNotes() != notesShown)) {
            showState(watchdog.snapshot)
        }
    }

    /**
     * Issue #261: a mode of "Do not disturb" silences alarms, as read with the last tick of
     * [reportNoise]. A phone that refuses the reading gets no note, never a broken service.
     */
    private var alarmsSilencedNow = false

    /** The notes about the phone that the app and the media card said last (issue #261). */
    private var notesShown: List<DeviceNote> = emptyList()

    private val deviceChecks by lazy { DeviceChecks(this) }

    /**
     * Issue #261, points 2 and 4: "Do not disturb" that silences the alarm, and the sound of the
     * monitor on a Bluetooth device, read as the check before a start reads them, once a second
     * with the media volume (see [reportNoise]). Only notes: the watchdog and the alarm never
     * depend on them. A debug build lets the tests say where the sound goes, since the emulator
     * has no Bluetooth device.
     */
    private fun deviceNotes(): List<DeviceNote> {
        if (!monitoring) return emptyList()
        // A phone that refuses a reading gets no note, never a broken service. With the warning
        // about Bluetooth switched off, the output is not read at all.
        val bluetooth = settings.warnOnBluetoothOutput &&
            ((if (debuggable()) bluetoothOutputForTests else null) ?: runCatching { deviceChecks.soundOnBluetooth() }.getOrDefault(false))
        return DeviceNotes.of(
            alarmSilencedByDnd = alarmsSilencedNow,
            soundOnBluetooth = bluetooth,
            warnOnBluetoothOutput = settings.warnOnBluetoothOutput,
        )
    }

    /**
     * Owner decision of 23.12.2026 (issue #261): whether the notification stands that a mode which
     * silences alarms came on during this run. One per switch-on: it goes when the mode goes off or
     * monitoring stops, and comes again only with the next switch-on. On the channel of the notices,
     * without a sound of its own: a sound would pretend that something gets through the mode, and
     * under total silence nothing does, this notification included.
     */
    private var dndNoticePosted = false

    private fun updateDndNotice(silenced: Boolean) {
        if (silenced == dndNoticePosted) return
        dndNoticePosted = silenced
        if (!silenced) {
            NotificationGroups.cancel(this, NOTIFICATION_DND)
            return
        }
        DiagnosticLog.add(LOG_TAG, "a mode that silences alarms came on: notification posted")
        // A phone that refuses the notification still has the note on the screens.
        runCatching { NotificationGroups.post(this, NOTIFICATION_DND, buildDndNotification()) }
    }

    /**
     * Review of #284, round 3, N1: removes the notification whatever [dndNoticePosted] says. After a
     * process death the notification stands while the flag of the new process is false, and it
     * would go on saying that a mode silences alarms. So: when the service is created, at the start
     * of every run and at every stop.
     */
    private fun cancelDndNotice() {
        dndNoticePosted = false
        runCatching { NotificationGroups.cancel(this, NOTIFICATION_DND) }
    }

    /** The texts of the check before a start, which say the same; "open setting" opens the modes. */
    private fun buildDndNotification(): Notification {
        val text = getString(R.string.start_problem_dnd_text)
        val openSetting = PendingIntent.getActivity(
            this,
            REQUEST_DND_SETTINGS,
            DeviceChecks.doNotDisturbSettings().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_NOTICES)
            .notice()
            .setSmallIcon(R.drawable.ic_stat_monitor)
            .setColor(getColor(R.color.notification_warning))
            .setContentTitle(getString(R.string.start_problem_dnd_title))
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(openApp())
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.action_open_setting), openSetting).build())
            .build()
    }

    /** Whether the app and the media card said last that a noise makes the phone vibrate. */
    private var vibrationShown = false

    /** Whether the media volume was at zero when the app and the media card were last written. */
    private var volumeZeroShown = false

    /**
     * F11, F33: the media volume for the output the sound goes to now, as the check before a start
     * reads it (F27): with headphones or Bluetooth connected, Android reports their volume. It is
     * asked once a second (see [reportNoise]), which follows the volume keys and a change of the
     * output alike.
     */
    private fun mediaVolumeZero(): Boolean {
        val audio = getSystemService(AudioManager::class.java)
        return audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0 || audio.isStreamMute(AudioManager.STREAM_MUSIC)
    }

    /** F33a: whether a noise from the camera makes the phone vibrate in the state of right now. */
    private fun noiseVibrationOn(volumeZero: Boolean = mediaVolumeZero()): Boolean =
        monitoring && NoiseReport.active(
            settings.noiseVibration,
            // A call counts also after the user asked for the sound: Android may keep it silent.
            inCall = inCall,
            mutedByUser = mutedByUser,
            mediaVolumeZero = volumeZero,
            connected = watchdog.snapshot.state == WatchdogState.CONNECTED,
            measurable = levelMeter.measurable,
            alarm = MonitorMode.alarm || MonitorMode.alarmSounding,
            // Review of #284, M1: such a mode drops the vibration of a noise as well.
            vibrationSilenced = alarmsSilencedNow,
        )

    private var batteryWatch = BatteryWatch(null, 0)
    private var batteryTicks = 0

    /** Short form of a battery warning for the ongoing notification, empty if there is none. */
    private var batteryShort = ""

    /**
     * F28: a warning with sound when the phone's own battery runs low off the charger. A phone
     * that switches off cannot raise an alarm, so this has to come while there is time to plug in.
     * The service plays the tone itself on the alarm stream; the notification is silent.
     */
    private fun checkBattery() {
        if (!monitoring || ++batteryTicks < BATTERY_CHECK_SECONDS) return
        batteryTicks = 0
        // The summary of the notices stands exactly while one of them does (NotificationGroups).
        NotificationGroups.tidyLater(this)
        val battery = BatteryReader.read(this)
        // Issue #114: one reading for the warning and for the home screen.
        MonitorMode.battery = battery
        if (battery.onCharger && batteryShort.isNotEmpty()) {
            // On the charger the warning has done its job.
            DiagnosticLog.add(LOG_TAG, "battery warning ended, on the charger")
            NotificationGroups.cancel(this, NOTIFICATION_BATTERY)
            MonitorMode.batteryText = ""
            batteryShort = ""
            showState(watchdog.snapshot)
        }
        val warning = batteryWatch.update(battery.percent, battery.onCharger, clock()) ?: return
        val percent = battery.percent ?: 0
        val text = getString(
            if (warning == BatteryWatch.Warning.NEARLY_EMPTY) R.string.notice_battery_empty else R.string.notice_battery_low,
            percent,
        )
        DiagnosticLog.add(LOG_TAG, "battery warning $warning at $percent %")
        MonitorMode.batteryText = text
        batteryShort = getString(R.string.notification_battery, percent)
        alarmPlayer.warn()
        NotificationGroups.post(
            this,
            NOTIFICATION_BATTERY,
            Notification.Builder(this, CHANNEL_WARNING)
                .notice()
                .setSmallIcon(R.drawable.ic_stat_monitor)
                .setColor(getColor(R.color.notification_warning))
                .setContentTitle(getString(R.string.notice_battery_title))
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setContentIntent(openApp())
                .setCategory(Notification.CATEGORY_STATUS)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
                .build(),
        )
        showState(watchdog.snapshot)
    }

    /** Loudest level since the notification last showed one. */
    private var levelPeakDbfs = AudioLevel.SILENCE_DBFS
    private var levelTicks = 0
    private var levelShown = ""

    /**
     * F30: the level in the notification. It is rewritten every few seconds and only if the text
     * changed, so that a quiet night does not keep the notification busy.
     */
    private fun updateNotificationLevel(loudest: Double?) {
        if (!monitoring) return
        val snapshot = watchdog.snapshot
        if (snapshot.state != WatchdogState.CONNECTED) {
            // A level from before an outage says nothing about the time after it.
            levelPeakDbfs = AudioLevel.SILENCE_DBFS
            levelTicks = 0
            levelShown = ""
            return
        }
        levelPeakDbfs = maxOf(levelPeakDbfs, loudest ?: AudioLevel.SILENCE_DBFS)
        if (++levelTicks < LEVEL_SECONDS) return
        levelTicks = 0
        val peak = levelPeakDbfs
        levelPeakDbfs = AudioLevel.SILENCE_DBFS
        // A format that cannot be measured gets no bar; an empty one would claim silence.
        val text = if (settings.levelInNotification && levelMeter.measurable) {
            getString(R.string.notification_level, AudioLevel.bar(peak, LEVEL_STEPS))
        } else {
            ""
        }
        if (text == levelShown) return
        levelShown = text
        showState(snapshot)
    }
    private var session: MediaSession? = null
    private var monitoring = false
    private var currentItem: MediaItem? = null
    private var mainUrl = ""
    private var backgroundUrl = ""

    /**
     * F4b: the certificates remembered for the main and the background address of this run, read
     * at its start; empty if none. They belong to the role, not to the address: when F38 moves the
     * camera, the run goes on with them at the new address, and a camera there that shows another
     * certificate is refused. Accepting another one happens only while monitoring is off, so they
     * hold for the whole run.
     */
    private var mainPin = ""
    private var backgroundPin = ""

    /**
     * F4b, review of PR #276 (S8): the TLS of the stream in [currentItem], set with it in
     * [useStream]: null for plain RTSP, else the remembered certificate (maybe empty). The item
     * has the scheme taken away, so the TLS never depends on another variable.
     */
    private var currentTlsPin: String? = null

    /** The certificate in use, for the log: that of the stream of the item. */
    private val certificate: String get() = currentTlsPin.orEmpty()

    /** F4b: what the log last said about the TLS of this run, so that a reconnect does not repeat it. */
    private var tlsInLog = ""
    private var activeUrl = ""

    /** F10b: set for cameras that passed the test for audio alone. */
    private var audioOnlyInBackground = false
    private var activeAudioOnly = false

    /** F18b: the background stream failed in this run, and the main stream runs in its place. */
    private var fallback = BackgroundFallback()

    /** F18b: the short note for the media card and the notification, empty without a fallback. */
    private var streamShort = ""
    private val handler = Handler(Looper.getMainLooper())
    private var lastRxBytes = 0L

    private var startedAtMs = 0L

    /**
     * Issue #179: the first tick of the run that counted decoded sound, played or not. Until then
     * that tick made the stream "connected"; the log of the first connection says how much later
     * it is now that the player has to play.
     */
    private var firstSoundTickAtMs = 0L

    /** Issue #179: the session of [sessionId] began to play; see [sessionPlays]. */
    private var sessionPlayed = false

    /** Issue #179: why the session of [sessionId] began, for the log; see [sessionPlays]. */
    private var sessionKind = "start"

    /**
     * Issue #280, F5b: the session of [sessionId] renews one that showed a picture, whose last
     * picture stays on the screen until the new first frame; read on the playback thread.
     */
    @Volatile
    private var renewalKeepsPicture = false

    /**
     * Issue #179: when the renderers of the session were first ready; 0 if not. The same race as
     * [firstFrame]'s: a "ready" of the old session's renderer that reaches the main thread after the
     * next session was set up would count for it. Not guarded: a renderer turns ready at a session's
     * start and again after every wait, so the race is possible whenever a change begins right
     * after the old session waited; worst case one wrong number in the log line "… plays", or a
     * false red in the tests' assertPlayedSoonAfterSound. Nothing else reads these times.
     */
    private var audioReadyAtMs = 0L
    private var videoReadyAtMs = 0L

    /** Review of PR #304: the first frame of each session, never one the old session drew before its stop. */
    private val firstFrame = SessionFirstFrame()

    /**
     * Issue #179: once per session, how long it took from its beginning to the first sound and to
     * playing, and what was ready when, so that the log says what held the player. No addresses.
     */
    private fun sessionPlays() {
        if (sessionPlayed) return
        sessionPlayed = true
        val from = lastAttemptAtMs
        fun after(at: Long) = if (at > 0) "${at - from} ms" else "not yet"
        val sound = levelMeter.firstBufferAtMs.takeIf { levelMeter.session == sessionId } ?: 0
        DiagnosticLog.add(
            LOG_TAG,
            "$sessionKind plays: first sound after ${after(sound)}, plays after ${after(clock())}; ready: audio after " +
                "${after(audioReadyAtMs)}, video after ${after(videoReadyAtMs)}; first video frame after ${after(firstFrame.firstAtMs)}",
        )
    }
    private var batteryAtStart = 0
    private var everReady = false
    private var rebuffers = 0
    private var rebuffersTotal = 0
    private val minuteRates = mutableListOf<Long>()
    private val levelMeter = LevelMeter().also { MonitorMode.levelMeter = it }

    private var watchdog = Watchdog()
    private var reconnectPolicy = ReconnectPolicy()

    /** The settings as they were when monitoring started. Changes apply from the next start. */
    private var settings = AppSettings()
    private lateinit var alarmPlayer: AlarmPlayer
    private var attempt = 0
    private var reconnectPending = false
    private var reconnectsTotal = 0
    private var alarmsTotal = 0
    private var lastAttemptAtMs = 0L
    private var lastAudioAtMs = 0L
    private var networkCallbackRegistered = false

    /**
     * F16: a connect without an answer must not hold up stop() and the next attempt. F19: the
     * connections of the player count what the camera sends, per session. Every attempt gets a
     * socket factory of its own in [connect], before its media source is made: the source keeps
     * that factory, so a socket the playback thread opens late for an earlier attempt still counts
     * for that attempt, never for the current one.
     */
    private val rtspSources = RtspMediaSource.Factory()
    private var traffic: SessionTraffic? = null

    /** Counts the sessions of the player, so that what belongs to an earlier one is recognised. */
    private var sessionId = 0

    /** What the session had received at the last tick at which it was set up. */
    private var tickSessionBytes = 0L

    /** Decoded buffers of the current session at the last tick. */
    private var tickBuffers = 0

    /**
     * Issue #93: a change of mode out of a working connection is under way, to the foreground
     * stream (true) or the background stream (false). Null otherwise; then "connecting" is said.
     */
    private var switchingToForeground: Boolean? = null

    /** When the change of mode under way began, for its log line. */
    private var switchStartedAtMs = 0L

    /**
     * Review of PR 110, item 5: one line per change of mode with its direction and how long it
     * took to the first decoded sound and to the connection, so that a test on the phone shows the
     * real numbers. No addresses.
     */
    private fun switchEnded(foreground: Boolean, snapshot: WatchdogSnapshot) {
        switchingToForeground = null
        val now = clock()
        val direction = if (foreground) "foreground" else "background"
        val firstSound = levelMeter.firstBufferAtMs.takeIf { levelMeter.session == sessionId && it > 0 }
        val sound = firstSound?.let { "first sound after ${it - switchStartedAtMs} ms" } ?: "no sound"
        val end = if (snapshot.state == WatchdogState.CONNECTED) "connected" else "ended as an outage"
        DiagnosticLog.add(LOG_TAG, "mode change to the $direction stream: $sound, $end after ${now - switchStartedAtMs} ms")
    }

    // --- F5b, issue #150: renewing a connection before Media3's video times fall back to 0 -----

    /** F5b: when the connection under way should be renewed; null with the renewal off (tests). */
    private var renewal: SessionRenewal? = SessionRenewal()

    /** F5b: a renewal is under way since then, until the watchdog leaves CONNECTING; null otherwise. */
    private var renewingSinceMs: Long? = null

    /** F5b: the session a renewal began; whatever ends it is no failure of the background stream. */
    private var renewalSessionId = -1

    /** F5b: the sound of the session arrives also in silence (G.711), as the watchdog was told. */
    private var continuousSound = true

    /** F5b: as in the log, to note a change of the switch under Settings, Diagnose, Erweitert. */
    private var sessionRenewalInLog = true

    /** F5b: the loudest measured sound of the last tick, null if none could be measured. */
    private var tickLoudestDbfs: Double? = null

    /**
     * F5b: once a tick. A connection that runs close to the limit of the video's timestamps in
     * Media3 (13 h 15 min 22 s) is renewed the way a change of mode reconnects, in a quiet moment
     * from 12 h on and in any case at 13 h. Never during an alarm, its sound or the test alarm,
     * never out of anything but a working connection, never while a change, a reconnect or a
     * move to a new address is under way. Settings, Diagnose, Erweitert can turn it off, should a
     * camera take a new connection badly; a change shows in the log.
     */
    private fun renewIfDue() {
        val plan = renewal ?: return
        val on = MonitorMode.sessionRenewal
        if (on != sessionRenewalInLog) {
            sessionRenewalInLog = on
            DiagnosticLog.add(LOG_TAG, "renewal of the connection after 12 hours ${if (on) "on" else "off"} from now on")
        }
        if (!on) return
        val snapshot = watchdog.snapshot
        val allowed = monitoring && snapshot.state == WatchdogState.CONNECTED && !snapshot.alarmSounding &&
            !MonitorMode.alarm && !MonitorMode.alarmSounding && !testAlarm && sessionAlive && !reconnectPending &&
            pendingMove == null && switchingToForeground == null && renewingSinceMs == null
        // Data and sound arrived in this tick: a session that stalls for a moment is not replaced by
        // one that would have less than the detection time for its sound.
        val flowing = SessionRenewal.flowing(
            data = clock() - lastSessionDataAtMs < TICK_MS,
            sound = clock() - lastAudioAtMs < TICK_MS,
            continuousSound = continuousSound,
        )
        val step = plan.next(clock(), allowed, tickLoudestDbfs, flowing)
        if (step == RenewalStep.NONE) return
        val age = plan.ageMs(clock()) / 60_000
        val limit = (plan.limitMs + 500) / 1_000
        val moment = when (step) {
            RenewalStep.QUIET -> "in a quiet moment"
            RenewalStep.DUE -> "at its latest time, quiet or not"
            else -> "past the limit, held up until now; the picture may have stood still since"
        }
        DiagnosticLog.add(
            LOG_TAG,
            "renewing the connection after ${age / 60} h ${age % 60} min, $moment: Media3 counts the times of its " +
                "samples from the start of a connection, and they fall back to 0 after " +
                "${limit / 3600} h ${limit / 60 % 60} min ${limit % 60} s; reconnecting to " + streamName(),
        )
        renewingSinceMs = clock()
        // Like a change of mode (F22c): no outage, but the sound must be back in time; an outage
        // that had begun unseen before keeps its beginning.
        feed(WatchdogEvent.RenewalStarted)
        // The session connect() begins, also should it fail at once.
        renewalSessionId = sessionId + 1
        connect()
    }

    /**
     * F5b, O11: a renewal is no change the user needs to hear of. Within the detection time it is
     * shown as the working connection it renews, with what the user hears and the silence hint, so
     * that TalkBack says nothing and a muted monitor stays amber. If it ends as an outage, that is
     * shown and said as any outage.
     */
    private fun shown(snapshot: WatchdogSnapshot): WatchdogSnapshot =
        if (renewingSinceMs != null && snapshot.state == WatchdogState.CONNECTING) {
            snapshot.copy(state = WatchdogState.CONNECTED)
        } else {
            snapshot
        }

    /** F5b: the renewal under way is over, with sound or as an outage; one line, like a change of mode. */
    private fun renewalEnded(snapshot: WatchdogSnapshot) {
        val since = renewingSinceMs ?: return
        renewingSinceMs = null
        val firstSound = levelMeter.firstBufferAtMs.takeIf { levelMeter.session == sessionId && it > 0 }
        val sound = firstSound?.let { "first sound after ${it - since} ms" } ?: "no sound"
        val end = if (snapshot.state == WatchdogState.CONNECTED) "connected" else "ended as an outage"
        DiagnosticLog.add(LOG_TAG, "connection renewed: $sound, $end after ${clock() - since} ms")
    }

    // --- N3, issue #301: sound that fell behind catches up, or the connection is renewed ---------

    /** N3: how far the sound of the current session is behind; a new one with every session ([connect]). */
    private var soundLag = SoundLag()

    /** N3: catching up, reconnecting for lag and its bound, and the notice; for the whole run. */
    private var lagControl = LagControl()

    /** N3: the speed the player was last set to. */
    private var playbackSpeed = LagControl.NORMAL_SPEED

    /**
     * N3, decision of the owner of 24.12.2026 (issue #348): the short form of the delay notice in
     * the line below the state of the ongoing notification and the media card, empty without it.
     * Said quietly: that notification's channel makes no sound and it alerts only once.
     */
    private var delayShort = ""

    /** N3: the session whose measure was written to the log once ([logSessionLag]). */
    private var lagLoggedSession = -1

    /**
     * N3, decision of 23.12.2026 (issue #301): once a tick, after the watchdog. While the stream is
     * connected and the player plays, the lag is measured ([SoundLag]); sound the player holds is
     * caught up by playing 10 % faster, pitch kept; a lag that stays is left behind by a new
     * connection, made as a renewal (F5b): no outage, it is shown as the connection it renews, and
     * an outage that began unseen before it keeps its beginning, so it never raises or delays an
     * alarm. Never during an alarm, its sound or the test alarm, never while a change, a renewal,
     * a reconnect or a move is under way. A link that stays too slow is reconnected at most
     * [LagControl.MAX_RECONNECTS] times in 30 min; then the home screen says the sound is delayed.
     */
    private fun controlLag() {
        val now = clock()
        val snapshot = watchdog.snapshot
        val standing = monitoring && snapshot.state == WatchdogState.CONNECTED && sessionAlive &&
            renewingSinceMs == null && switchingToForeground == null
        val tapSoundMs = levelMeter.sessionSoundMs().takeIf { levelMeter.session == sessionId }
        val measure = if (standing && player.isPlaying) {
            soundLag.measure(now, player.currentPosition, player.totalBufferedDuration, tapSoundMs)
        } else {
            null
        }
        val mayReconnect = standing && !snapshot.alarmSounding && !MonitorMode.alarm && !MonitorMode.alarmSounding &&
            !testAlarm && !reconnectPending && pendingMove == null
        // Review of #309: as F5b's renewal, a reconnect for lag waits for a tick at which data and
        // packets of the sound arrived. Packets, not decoded sound: the player plays what it holds
        // while nothing arrives. The new session must bring its sound within the detection time, so
        // it does not replace one that stalls for a moment, nor one of a camera that sends no sound
        // in silence (F19a), where it would end as an outage and alarm.
        val soundPacketAt = soundLag.lastSoundPacketAtMs()
        val flowing = now - lastSessionDataAtMs < TICK_MS && soundPacketAt != null && now - soundPacketAt < TICK_MS
        if (measure != null) logSessionLag(measure)
        val step = lagControl.update(now, measure, standing, mayReconnect, flowing)
        // A new connection starts at normal speed by itself (connect).
        if (step.speed != playbackSpeed && !step.reconnect) {
            playbackSpeed = step.speed
            player.setPlaybackSpeed(step.speed)
            DiagnosticLog.add(
                LOG_TAG,
                when {
                    step.speed > LagControl.NORMAL_SPEED -> "the sound is behind (${lagText(measure)}), catching up at ${step.speed}x"
                    standing -> "sound caught up (${lagText(measure)}), normal speed"
                    else -> "normal speed again, the connection does not stand"
                },
            )
        }
        val delayed = step.delayed && standing
        val text = if (delayed) getString(R.string.home_sound_delayed) else ""
        if (text != MonitorMode.delayText) {
            MonitorMode.delayText = text
            delayShort = if (delayed) getString(R.string.notification_sound_delayed) else ""
            DiagnosticLog.add(
                LOG_TAG,
                if (delayed) "sound delayed (${lagText(measure)}), no reconnect left for it in 30 min" else "sound delay hint ended",
            )
            // The notification is rewritten only when something in it changes (the level only when
            // its bar does), so the delay is written into it here.
            if (monitoring) showState(watchdog.snapshot)
        }
        if (!step.reconnect) return
        DiagnosticLog.add(
            LOG_TAG,
            "the sound is behind (${lagText(measure)}); reconnecting to the live stream, " +
                "${lagControl.reconnectsLeft} more for this in 30 min",
        )
        // As a renewal (F5b): a change of mode to the same stream, no outage.
        renewingSinceMs = clock()
        if (Faults.lagReconnectRestarts) {
            feed(WatchdogEvent.Stop)
            feed(WatchdogEvent.Start)
        } else {
            feed(WatchdogEvent.RenewalStarted)
        }
        renewalSessionId = sessionId + 1
        connect()
    }

    private fun lagText(measure: SoundLag.Measure?): String =
        measure?.let { "${it.totalMs} ms: ${it.heldMs} ms held by the player, ${it.networkMs} ms by the network" } ?: "not measured"

    /**
     * N3, review of #309: once a session, [SoundLag.ANCHOR_MS] after its first measure, the lag by
     * the player's position beside the sound that waits before the output (the level tap). Where
     * the first is much larger, the output holds or reports sound after the decoder, which playing
     * faster cannot win back (an output whose timestamp lags, or a queue in it).
     */
    private fun logSessionLag(measure: SoundLag.Measure) {
        if (lagLoggedSession == sessionId || measure.ageMs < SoundLag.ANCHOR_MS) return
        lagLoggedSession = sessionId
        val tap = measure.byTapMs
        DiagnosticLog.add(
            LOG_TAG,
            "sound lag of the session: ${measure.byPositionMs} ms by the player's position, " +
                (if (tap != null) "$tap ms waiting before the output (level tap), so ${measure.byPositionMs - tap} ms after it, " else "not counted at the level tap, ") +
                "${measure.networkMs} ms in the network",
        )
    }

    /**
     * N3, review of #309: the player began to wait while it caught up. If the data kept coming,
     * its queue ran dry and what the position counted as held was not ([SoundLag.playerRanDry]);
     * the measure then counts only what comes on top, and catching up ends at the next tick.
     */
    private fun waitedWhileCatchingUp() {
        if (!monitoring || playbackSpeed <= LagControl.NORMAL_SPEED) return
        if (soundLag.playerRanDry(SystemClock.elapsedRealtime())) {
            DiagnosticLog.add(LOG_TAG, "catching up ran the player dry while the data kept coming: the lag by its position was not real, it is not counted for this session")
        }
    }

    /**
     * F5b: the camera's answer to PLAY announced an `rtptime` for [channel] other than the
     * timestamp of its first packet. Media3's readers of sound may count from the announced value,
     * modulo 2^32 ([SessionRenewal.rtpInfo]): a value behind the first packet brings the renewal
     * earlier, one ahead of it is only logged. The values themselves stand in the summary.
     */
    private fun rtpInfoDiffers(session: Int, channel: Int, clockHz: Int?, rtpTime: Long, firstTimestamp: Long) {
        if (session != sessionId) return
        val plan = renewal ?: return
        when (plan.rtpInfo(clockHz, rtpTime, firstTimestamp)) {
            RtpInfoEffect.NONE -> Unit
            RtpInfoEffect.EARLIER -> DiagnosticLog.add(
                LOG_TAG,
                "RTP channel $channel: a count of the sound from the announced rtptime falls back after " +
                    "${duration(plan.limitMs)}; the connection is renewed before that",
            )
            RtpInfoEffect.AHEAD -> {
                val after = SessionRenewal.wrapAfterMs(checkNotNull(clockHz), SessionRenewal.startTicks(rtpTime, firstTimestamp))
                DiagnosticLog.add(
                    LOG_TAG,
                    "RTP channel $channel: the announced rtptime lies ahead of the first packet; a count of the sound " +
                        "from it falls back ${duration(after)} after the start; no renewal for that",
                )
            }
        }
    }

    /**
     * F5b: once per connection, what `RTP-Info` announced against the first packets, so that the
     * log of a real camera says whether the question of the `rtptime` matters there. No addresses.
     */
    private fun rtpInfoSummary(session: Int, entries: Int, matched: Int, laterTicks: Map<Int, Long>) {
        if (session != sessionId) return
        val channels = laterTicks.entries.joinToString("") { (channel, ticks) ->
            "; channel $channel: " + when {
                ticks == 0L -> "equal"
                ticks > 0 -> "first packet $ticks ticks later"
                else -> "first packet ${-ticks} ticks earlier"
            }
        }
        DiagnosticLog.add(LOG_TAG, "RTP-Info: $entries entries, $matched matched$channels")
    }

    /** "1 h 2 min 3 s", or milliseconds below a second. */
    private fun duration(ms: Long): String {
        if (ms < 1_000) return "$ms ms"
        val s = ms / 1_000
        return "${s / 3600} h ${s / 60 % 60} min ${s % 60} s"
    }

    /** F5b: the RTP clocks of the tracks the session plays: 90 kHz for video, the sample rate for sound. */
    private fun rtpClocks(tracks: Tracks): List<Int?> = tracks.groups
        .filter { it.isSelected && (it.type == C.TRACK_TYPE_VIDEO || it.type == C.TRACK_TYPE_AUDIO) }
        .map { group ->
            if (group.type == C.TRACK_TYPE_VIDEO) {
                SessionRenewal.VIDEO_CLOCK_HZ
            } else {
                group.getTrackFormat(0).sampleRate.takeIf { it != Format.NO_VALUE }
            }
        }

    /**
     * Keeps the processor awake for as long as monitoring is on. The player holds its own lock
     * only while it plays. During an outage it stands still, the phone fell asleep with the
     * screen off, and the watchdog and the reconnect attempts ran late (device test in issue #9).
     */
    private lateinit var wakeLock: PowerManager.WakeLock

    private fun clock(): Long = SystemClock.elapsedRealtime()

    /**
     * Once per second: tells the watchdog whether data and decoded audio of the current session
     * arrived since the last tick and lets it evaluate its timeouts. Data flow is what the
     * connection of the player received ([SessionTraffic]), audio progress what the level meter in
     * front of the speaker counted for this session (F19). The outage "no data" counts from the
     * data alone, the last packet from the network; the sound the player still holds after it does
     * not put it off (decision of 23.12.2026, issue #301). The audio progress is the clock of "no
     * sound" for a format sent continuously.
     */
    private val ticker = object : Runnable {
        override fun run() {
            if (!monitoring) return
            countSessionData()
            // F33: the end of a call must never be missed, so it is also asked for, not only awaited.
            callChanged(callNow())
            // Item 8 of the review: only sound of this session is proof of it, see connect().
            val buffers = if (levelMeter.session == sessionId) levelMeter.sessionBuffers else 0
            if (buffers > tickBuffers || Faults.noAudioWatchdog) {
                lastAudioAtMs = clock()
                wedge.soundArrived()
                if (firstSoundTickAtMs == 0L) firstSoundTickAtMs = lastAudioAtMs
                feed(WatchdogEvent.AudioDecoded)
            }
            tickBuffers = buffers
            if (debuggable()) hangPlaybackThreadForTests()
            // Issue #312: whether the player holds sound it does not play, for every format.
            feed(WatchdogEvent.PlayerHeld(if (Faults.noHeldSound) null else playerHeldSinceMs()))
            feed(WatchdogEvent.Tick)
            countVideoFrames()
            updatePicture()
            updateSilenceHint()
            checkBattery()
            reconnectIfStuck()
            endProcessIfWedged()
            if (!monitoring) return
            renewIfDue()
            controlLag()
            writeHeartbeat()
            if (monitoring) handler.postDelayed(this, TICK_MS)
        }
    }

    /**
     * F19: the bytes of the session count as data of the stream only once the camera described its
     * stream: from the moment the player knows the tracks until the next attempt, an error of the
     * player, or the end of the session (the camera ends the connection, or Media3 ends the
     * stream). Media3 1.11.1 learns the tracks from the answer to DESCRIBE, before SETUP and PLAY.
     * An address that refuses the connection or the request never gets that far, so its answer is
     * no data; the bytes received before the tracks were known count with the first tick after.
     */
    private var sessionReady = false

    /** Issue #312: since when the player has sound of the camera it does not play ([HeldSound]). */
    private val heldSound = HeldSound()

    /** Issue #312: whether the playback thread carries out what it is given. */
    private val threadProbe = ThreadProbe(PROBE_LATE_MS)

    /** Issue #312: the probe the playback thread carried out last, by the time it was sent. */
    @Volatile
    private var probeAnsweredMs = 0L

    /**
     * Issue #312 (decision of 23.12.2026): since when the player has sound of the camera it does not
     * play, for [WatchdogEvent.PlayerHeld]; null while it has none, or should not play. Judged by
     * what arrives ([HeldSound]): the camera's sound packets of the session keep arriving
     * ([SoundLag.lastSoundPacketAtMs]; RTCP and the picture's packets do not count), or the playback
     * thread has not carried out a probe for [PROBE_LATE_MS] ([ThreadProbe]). Not by the readiness of the audio
     * renderer: Media3 reports it ready while the output runs dry in a quiet room (review of PR #364).
     * The watchdog counts a hold only while the stream is connected, and from the later of its start
     * and the last decoded sound: a player that plays the sound it gets holds nothing.
     */
    private fun playerHeldSinceMs(): Long? {
        val now = clock()
        val late = threadProbe.tick(now, probeAnsweredMs) { sent ->
            player.createMessage { _, _ -> probeAnsweredMs = sent }.send()
        }
        val since = heldSound.tick(now, soundLag.lastSoundPacketAtMs(), late)
        if (!player.playWhenReady) return null
        return since
    }

    /**
     * Issue #312: which sign of a held player a "no sound" outage came with, for the log: without
     * it a false alarm on a phone could not be explained. A camera whose format is sent
     * continuously has this outage without either, when only its sound stops.
     */
    private fun signsOfHeldPlayer(): String {
        val now = clock()
        return listOf(
            heldSound.arrivingSinceMs?.let { "sound packets of the camera arriving for ${now - it} ms" }
                ?: "no sound packets of the camera seen arriving",
            heldSound.threadLateSinceMs?.let { "the playback thread has not answered for ${now - it} ms" }
                ?: "the playback thread answers",
        ).joinToString(", ", prefix = "no sound played for ${now - lastAudioAtMs} ms: ")
    }

    /** Debug builds: a message that holds the playback thread is under way ([playbackThreadHangsForTests]). */
    @Volatile
    private var playbackHangSent = false

    /** Debug builds, issue #312: makes the playback thread stand still while the tests want it to. */
    private fun hangPlaybackThreadForTests() {
        if (!playbackThreadHangsForTests || playbackHangSent) return
        playbackHangSent = true
        DiagnosticLog.add(LOG_TAG, "the playback thread stands still for tests")
        player.createMessage { _, _ ->
            while (playbackThreadHangsForTests) SystemClock.sleep(HANG_POLL_MS)
            playbackHangSent = false
        }.send()
    }

    /** F19: hands the data of the current session to the watchdog. */
    private fun countSessionData() {
        val session = traffic ?: return
        if (!sessionReady) return
        val bytes = session.bytesReceived
        if (bytes > tickSessionBytes) {
            lastSessionDataAtMs = clock()
            feed(WatchdogEvent.DataReceived)
        }
        tickSessionBytes = bytes
    }

    /**
     * The session is over without an error of the player: the camera ended the connection, which
     * Media3 1.11.1 does not report at all, or Media3 ended the stream. Like an error (F20): the
     * watchdog is told, and the next attempt follows the usual waits (F16).
     */
    private fun sessionEnded(id: Int, what: String) {
        if (!monitoring || id != sessionId || !sessionAlive || id == fellBackFromSession) return
        sessionAlive = false
        val described = sessionReady
        sessionReady = false
        DiagnosticLog.add(LOG_TAG, what + if (described) "" else " before it described its stream")
        attemptFailed(FailureKind.ENDED_BY_CAMERA)
        // F18b: a background stream that ends before its first sound, or soon after it, gives way
        // to the main stream.
        if (backgroundStreamFailed(if (described) AttemptFailure.UNREADABLE else AttemptFailure.NO_ANSWER)) return
        // A device that takes the connection and closes it before it described a stream has not
        // answered; the watchdog says so by itself (F16), as for an attempt that runs out.
        if (described) feed(WatchdogEvent.PlayerError)
        scheduleReconnect()
    }

    /** The current session has not failed or ended yet; see [sessionEnded]. */
    private var sessionAlive = false

    private val marker by lazy { MonitoringMarker(this) }
    private var lastHeartbeatMs = 0L

    /**
     * F41, N7: the sign of life that tells, after the death of the process, since when nothing
     * listened. Every 5 seconds by the clock, so that a late tick cannot stretch it; see
     * [MonitoringMarker.heartbeat] for what a write costs.
     */
    private fun writeHeartbeat() {
        if (!monitoring) return
        val now = clock()
        if (now - lastHeartbeatMs < ResumePolicy.HEARTBEAT_INTERVAL.inWholeMilliseconds) return
        lastHeartbeatMs = now
        marker.heartbeat(now)
    }

    private var silenceHint = SilenceHint(after = null)
    private var silenceMinutesShown = 0

    /**
     * F29a: a quiet hint, never an alarm. The text only changes once a minute, so the
     * notification is not rewritten every second.
     */
    private fun updateSilenceHint() {
        if (!monitoring) return
        // F5b: the hint stays through a renewal, as the connection does for the user.
        val connected = shown(watchdog.snapshot).state == WatchdogState.CONNECTED
        val loudest = levelMeter.takeLoudestDbfs()
        tickLoudestDbfs = loudest.takeIf { levelMeter.measurable }
        reportNoise(loudest)
        updateNotificationLevel(loudest)
        if (!monitoring) return
        // Without a measurable level nothing can be said about silence.
        val measurable = levelMeter.measurable
        if (!measurable) silenceHint.reset()
        val due = measurable && silenceHint.update(clock(), connected, loudest)
        // Issue #114: the home screen says how long it has been quiet, from the same count, also
        // before the hint is due. Nothing while there is no sound to count.
        MonitorMode.quietMinutes = if (measurable && connected) silenceHint.silentFor.inWholeMinutes.toInt() else 0
        val minutes = if (due) silenceHint.silentFor.inWholeMinutes.toInt() else 0
        if (minutes == silenceMinutesShown) return
        // The log gets the beginning and the end only, not every minute.
        if (silenceMinutesShown == 0) DiagnosticLog.add(LOG_TAG, "silence hint: no sound for $minutes min")
        if (minutes == 0) DiagnosticLog.add(LOG_TAG, "silence hint ended")
        silenceMinutesShown = minutes
        // The home screen has room for the question to check; the card and the notification
        // have one line, which the hint must not fill alone.
        MonitorMode.silenceText = if (due) getString(R.string.silence_hint, minutes) else ""
        silenceShort = if (due) getString(R.string.silence_hint_short, minutes) else ""
        showState(watchdog.snapshot)
    }

    /** F29a: the short form of the silence hint, for the media card and the notification. */
    private var silenceShort = ""

    /** The hint belongs to a working connection; during an outage only the outage is shown. */
    private fun silenceHintFor(snapshot: WatchdogSnapshot): String =
        if (snapshot.state == WatchdogState.CONNECTED) silenceShort else ""

    // --- F38: finding the camera again after its address has changed ---------------------------

    /** The stored camera this run belongs to, empty for a start without one (tests). */
    private var cameraId = ""

    /** The id the camera gave in the search; it survives a change of address. Empty if unknown. */
    private var deviceId = ""
    private var relocation = RelocationPolicy()
    private var deviceIdAsked = false
    private var looking = false

    /** An address the camera was found at, until sound has arrived from there. */
    private class PendingMove(
        val oldMain: String,
        val oldBackground: String,
        val oldHost: String,
        val newHost: String,
        val atAttempt: Int,
        val sinceMs: Long,
    )

    private var pendingMove: PendingMove? = null

    /** Counts the runs, so that an answer that arrives after a stop or a new start is ignored. */
    private var runId = 0
    private val worker = Executors.newSingleThreadExecutor()
    private val realLocator by lazy { CameraLocator(this, HomeNetwork(this)) }
    private val locator: CameraLocating
        get() {
            val debuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
            return (if (debuggable) locatorForTests else null) ?: realLocator
        }

    /**
     * After several failed attempts the camera may simply have a new address, for example after
     * the router restarted, or because the phone and the camera went from the home network to the
     * phone's own hotspot (issue #436). One question to the devices there tells; the attempts to
     * connect and the watchdog go on meanwhile, and the alarm comes as it would without this.
     */
    private fun lookForMovedCamera() {
        if (looking || pendingMove != null) return
        val oldHost = PickedAddress.hostOf(mainUrl) ?: return
        // A camera stored by name is found by its name.
        if (!PickedAddress.isIpv4(oldHost)) return
        // The stream that fails is one at another host (background stream): nothing to conclude.
        if (PickedAddress.hostOf(activeUrl).let { it != null && it != oldHost }) return
        // Without a network there is nobody to ask; the look is kept for when it is back. The
        // phone's own hotspot is never the default network, and can be the only one there is.
        if (getSystemService(ConnectivityManager::class.java).activeNetwork == null && !cameraRoutes.hasHotspotNetwork()) return
        val refused = watchdog.snapshot.cause == OutageCause.AUTHENTICATION_FAILED
        if (!relocation.due(deviceId.isNotEmpty(), attempt, refused, clock()) { cameraRoutes.outsideAllNetworks(oldHost) }) return
        // The answers of other devices to the question never reach the connection of the player,
        // so they are no data of the camera (F19).
        looking = true
        val run = runId
        val id = deviceId
        val atAttempt = attempt
        val oldPort = PickedAddress.portOf(mainUrl)
        DiagnosticLog.add(LOG_TAG, "looking for the camera at another address")
        worker.execute {
            val result = runCatching { locator.locate(id, oldHost, oldPort) }.getOrDefault(Located.NotAsked)
            handler.post {
                if (run != runId) return@post
                looking = false
                if (monitoring) cameraLocated(result, oldHost, atAttempt)
            }
        }
    }

    /** [atAttempt]: the attempt the look began at. */
    private fun cameraLocated(result: Located, oldHost: String, atAttempt: Int) {
        if (result == Located.NotAsked) {
            DiagnosticLog.add(LOG_TAG, "no network to look for the camera in")
            return
        }
        relocation.looked(atAttempt, clock())
        if (result !is Located.At) {
            DiagnosticLog.add(LOG_TAG, if (result == Located.StillThere) "camera still answers at its address" else "camera not found at another address")
            return
        }
        // It came back at its old address while the question was out, or is just coming back.
        if (watchdog.snapshot.state == WatchdogState.CONNECTED || clock() - lastSignOfLifeMs() < ScheduledAttempt.RECOVERING_MS) return
        if (PickedAddress.hostOf(mainUrl) != oldHost) return
        DiagnosticLog.add(LOG_TAG, "camera answers at a new address, trying it")
        pendingMove = PendingMove(mainUrl, backgroundUrl, oldHost, result.host, attempt, clock())
        mainUrl = PickedAddress.moved(mainUrl, result.host, emptyList())
        if (PickedAddress.hostOf(backgroundUrl) == oldHost) {
            backgroundUrl = PickedAddress.moved(backgroundUrl, result.host, emptyList())
        }
        // A fresh session at the new address; the watchdog keeps counting until sound arrives.
        activeUrl = ""
        applyMode()
    }

    /** The new address has delivered sound: only now it is stored and the user is told. */
    private fun confirmMove() {
        val move = pendingMove ?: return
        if (watchdog.snapshot.state != WatchdogState.CONNECTED || lastAudioAtMs < move.sinceMs) return
        pendingMove = null
        DiagnosticLog.add(LOG_TAG, "camera found again at a new address")
        val text = getString(R.string.notice_camera_moved, move.oldHost, move.newHost)
        MonitorMode.notice = text
        NotificationGroups.post(this, NOTIFICATION_MOVED, buildNoticeNotification(getString(R.string.notice_camera_moved_title), text))
        updateStoredCamera(expectedHost = move.oldHost) { stored ->
            stored.copy(
                mainUrl = PickedAddress.moved(stored.mainUrl, move.newHost, emptyList()),
                backgroundUrl = if (PickedAddress.hostOf(stored.backgroundUrl) == move.oldHost) {
                    PickedAddress.moved(stored.backgroundUrl, move.newHost, emptyList())
                } else {
                    stored.backgroundUrl
                },
            )
        }
    }

    /** The new address did not deliver: back to the address the user knows. Nothing was stored. */
    private fun revertMove(move: PendingMove) {
        pendingMove = null
        DiagnosticLog.add(LOG_TAG, "no stream at the new address, back to the stored one")
        mainUrl = move.oldMain
        backgroundUrl = move.oldBackground
        activeUrl = ""
        applyMode()
    }

    /**
     * A camera that was set up by hand has no id yet. Once it plays, it is asked for it directly,
     * without a question to other devices, so that it can be found again later.
     */
    private fun learnDeviceId() {
        if (cameraId.isEmpty() || deviceId.isNotEmpty() || deviceIdAsked) return
        val host = PickedAddress.hostOf(mainUrl)?.takeIf(PickedAddress::isIpv4) ?: return
        deviceIdAsked = true
        val run = runId
        worker.execute {
            val id = runCatching { locator.idAt(host) }.getOrNull()
            handler.post {
                if (run != runId || id == null) return@post
                deviceId = id
                DiagnosticLog.add(LOG_TAG, "camera id stored for finding it again")
                updateStoredCamera(expectedHost = host) { it.copy(deviceId = id) }
            }
        }
    }

    /**
     * Changes the stored camera of this run, if it still is at the address this run knows it at.
     * The keystore is slow, so this happens beside the main thread.
     */
    private fun updateStoredCamera(expectedHost: String, change: (CameraSettings) -> CameraSettings) {
        val id = cameraId
        if (id.isEmpty()) return
        val pins = mainPin to backgroundPin
        worker.execute {
            runCatching {
                val store = CameraStore(this)
                val stored = store.get(id) ?: return@runCatching
                // Saving would write empty credentials over ones that only cannot be read right now.
                if (store.credentialsLost(id)) return@runCatching
                if (PickedAddress.hostOf(stored.settings.mainUrl) != expectedHost) return@runCatching
                val changed = stored.copy(settings = change(stored.settings))
                store.save(changed)
                // F4b, F38: the camera that delivered at its new address showed the certificate of
                // this run, so it stays remembered there; saving at a new host took it away.
                if (pins.first.isNotEmpty()) AcceptedCertificate.at(changed.settings.mainUrl, pins.first)?.let { store.rememberCertificate(id, it) }
                if (pins.second.isNotEmpty() && changed.settings.backgroundUrl.isNotBlank()) {
                    AcceptedCertificate.at(changed.settings.backgroundUrl, pins.second)?.let { store.rememberCertificate(id, it) }
                }
                // The screens read the camera again.
                MonitorMode.storedCameraVersion++
            }.onFailure { DiagnosticLog.add(LOG_TAG, "stored camera not updated", it) }
        }
    }

    private val reconnect = Runnable {
        reconnectPending = false
        if (!monitoring) return@Runnable
        // A session that still stands and came back by itself while we were waiting is left alone.
        // One that failed or ended cannot come back: its attempt runs, however recent its last
        // sound (F16). This also covers the attempt to the main stream after a fallback that was
        // told to the watchdog (F18b): it follows a session that ended.
        val connected = watchdog.snapshot.state == WatchdogState.CONNECTED
        // Issue #179: nor is one whose sound waits for the player to begin, within its bound.
        val waitsToPlay = AttemptTime.waitsToPlay(
            described = sessionReady,
            soundArrived = levelMeter.session == sessionId && levelMeter.sessionBuffers > 0,
            played = sessionPlayed,
            dataFlowing = sessionDataFlowing(),
            sinceAttemptMs = clock() - lastAttemptAtMs,
            gracePeriodSeconds = settings.gracePeriodSeconds,
        )
        if (!ScheduledAttempt.runs(sessionAlive, connected, clock() - lastSignOfLifeMs(), waitsToPlay)) return@Runnable
        lookForMovedCamera()
        reconnectsTotal++
        followMode()
        connect()
    }

    /** A change of mode that waited for the connection; a switch to the background keeps its delay. */
    private val modeAfterConnect = Runnable {
        if (monitoring && watchdog.snapshot.state == WatchdogState.CONNECTED && !handler.hasCallbacks(delayedMode)) {
            applyMode()
        }
    }

    /** Switching to the background stream waits a little, so that a short look away costs no gap. */
    private val delayedMode = Runnable {
        if (monitoring) {
            rearmPictures()
            // F11a: the picture surface goes to the renderer between the two sessions (connect).
            updateVideoDecoding(pushTap = false)
            applyMode()
            pushFrameTap()
        }
    }

    /** Read by the video renderer on the playback thread. */
    @Volatile
    private var decodeVideo = true
    private var videoRenderer: Renderer? = null

    /** Issue #180: where the video decoders are set up and released, off the playback thread. */
    private var videoCodecs: OffThreadCodecFactory? = null
    private var lastVideoFrames = 0

    /**
     * F10c: the video decoder is released while the app is not visible. The camera keeps sending
     * both tracks; the video is thrown away unread. F11a: the picture in the notification keeps it
     * running, until a picture fails, and gives it the picture surface in the background.
     * [pushTap] false: a change of stream follows, which hands the surface over (connect).
     */
    private fun updateVideoDecoding(pushTap: Boolean = true) {
        val wanted = MonitorMode.foreground || pictureKeepsDecoder()
        updateFrameTap()
        // The decoder goes before the surface changes, and comes back only after: none is set up
        // in between on an output that is about to change.
        if (!wanted) publishVideoDecoding(false)
        if (pushTap) pushFrameTap()
        if (wanted) publishVideoDecoding(true)
    }

    private fun publishVideoDecoding(wanted: Boolean) {
        if (wanted == decodeVideo) return
        decodeVideo = wanted
        DiagnosticLog.add(LOG_TAG, if (wanted) "video decoder wanted again" else "video decoder switched off")
        if (!wanted) {
            videoRenderer?.let {
                player.createMessage(it).setType(GatedVideoRenderer.MSG_RELEASE_DECODER_IF_UNWANTED).send()
            }
        }
    }

    private var videoFramesInPeriod = 0
    private var shownFramesInPeriod = 0
    private var lastShownFrames = 0
    private var keyFramesAtLastMinute = 0
    private var restartsAtLastMinute = 0

    /**
     * Adds the video frames that left the decoder, shown or not, since the previous call, and
     * those of them that were shown (drawn on the screen or the picture surface). It runs every
     * second, because the player's counters start again at zero with every new session; a count
     * taken once a minute would lose everything before the last reconnect.
     */
    private fun countVideoFrames() {
        val counters = player.videoDecoderCounters
        if (counters == null) {
            lastVideoFrames = 0
            lastShownFrames = 0
            return
        }
        counters.ensureUpdated()
        val total = counters.renderedOutputBufferCount + counters.skippedOutputBufferCount +
            counters.droppedBufferCount
        val newlyOut = if (total >= lastVideoFrames) total - lastVideoFrames else total
        videoFramesInPeriod += newlyOut
        videoFramesOut += newlyOut
        lastVideoFrames = total
        val shown = counters.renderedOutputBufferCount
        val newlyShown = if (shown >= lastShownFrames) shown - lastShownFrames else shown
        shownFramesInPeriod += newlyShown
        shownVideoFrames += newlyShown
        lastShownFrames = shown
    }

    /**
     * F5a, for the minute line: the video frames since the previous call, how many of them were
     * shown, the key frames the decoder was given and the restarts of a picture that stood still.
     */
    private fun takeVideoFrames(): String {
        countVideoFrames()
        val renderer = videoRenderer as? GatedVideoRenderer
        val keyFrames = renderer?.keyFrames?.get() ?: 0
        val restarts = renderer?.restarts?.get() ?: 0
        val text = "video frames $videoFramesInPeriod (shown $shownFramesInPeriod, " +
            "key frames ${keyFrames - keyFramesAtLastMinute}" +
            (if (restarts != restartsAtLastMinute) ", decoder restarts ${restarts - restartsAtLastMinute}" else "") +
            (renderer?.decoderOff?.let { ", decoder off: $it" } ?: "") + ")"
        videoFramesInPeriod = 0
        shownFramesInPeriod = 0
        keyFramesAtLastMinute = keyFrames
        restartsAtLastMinute = restarts
        return text
    }

    // --- F11a: the picture in the notification -------------------------------------------------

    /** The two settings, as they stand during this run. Off, none of this does anything. */
    private var pictureOn = false
    private var pictureOnLockScreen = false
    private var pictureSchedule = PictureSchedule()
    private lateinit var pictureTaker: PictureTaker

    /** The last picture, compressed and in memory only; null once it may no longer be shown. */
    private var picture: ByteArray? = null

    /** "picture from 21:14", for the line below the state. */
    private var pictureTime = ""
    private var pictureShown = false
    private var picturesInPeriod = 0
    private var screenReceiverRegistered = false

    /** Without the lock screen, the picture goes the moment the screen goes off, not a tick later. */
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!monitoring || !pictureOn) return
            pictureTaker.abort()
            showState(watchdog.snapshot)
        }
    }

    /** The decoder runs on in the background for the picture: frames are there whenever one is due. */
    private fun pictureKeepsDecoder(): Boolean = pictureOn && !pictureSchedule.failed && !audioOnlyInBackground

    /** The picture surface the video renderer has in the background, null while it has none. */
    private var frameTap: FrameTap? = null

    /** The latest picture surface, also after it ended, to tell its frames in the log. */
    private var lastFrameTap: FrameTap? = null

    /** The picture surface the renderer was last given (pushFrameTap). */
    private var sentFrameTap: FrameTap? = null

    /**
     * F11a: in the background, with the picture on, the video decoder draws into the picture
     * surface for the whole time, and the video renderer never makes the player wait (see
     * GatedVideoRenderer). This decides whether there is one; pushFrameTap() hands it over. With a
     * change of stream that happens in connect(), between the end of the old session and the start
     * of the new one, so that no decoder is set up on it for the old stream and the decoder of the
     * new session starts on it. With equal addresses it happens at once: the running decoder is
     * released and a new one starts with the next key frame.
     */
    private fun updateFrameTap() {
        val wanted = videoRenderer != null && monitoring && pictureKeepsDecoder() && !MonitorMode.foreground
        val current = frameTap
        if (wanted && current == null) {
            frameTap = pictureTaker.newTap().also { lastFrameTap = it }
            framesAtLastMinute = 0
        } else if (!wanted && current != null) {
            pictureTaker.dropTap()
            frameTap = null
            // Never handed over: nothing draws into it.
            if (current !== sentFrameTap) current.detach()
        }
    }

    /** Gives the renderer the picture surface of now, or takes it back; nothing if it has it. */
    private fun pushFrameTap() {
        val renderer = videoRenderer ?: return
        val tap = frameTap
        val sent = sentFrameTap
        if (tap === sent) return
        sentFrameTap = tap
        player.createMessage(renderer).setType(GatedVideoRenderer.MSG_SET_FRAME_TAP).setPayload(tap).send()
        if (tap != null) {
            // Whether the app's screen still has a surface: one that is only stopped keeps it (8.1).
            val screen = if ((renderer as? GatedVideoRenderer)?.hasScreenOutput == true) "keeps its surface" else "has no surface"
            DiagnosticLog.add(
                LOG_TAG,
                "picture surface for the background: the video decoder draws there, the video never holds the sound; the app's screen $screen",
            )
        } else if (sent != null) {
            DiagnosticLog.add(LOG_TAG, "picture surface ${sent.width}x${sent.height} ended after ${sent.framesSeen.get()} frames")
        }
    }

    /**
     * Since when an allowed picture waits for the video size, null while it does not, and whether
     * the log said so; see updatePicture.
     */
    private var pictureWaitsForSizeSinceMs: Long? = null
    private var pictureWaitsForSize = false

    /** Why no picture was taken, last said in the log; see pictureConditions. */
    private var pictureHeldBackBy: String? = null

    /**
     * Only beside a working connection, never beside "connecting", an outage or an alarm, where an
     * old picture would suggest that all is well; with the app in front, which shows the live
     * picture; and on the lock screen only if the user chose that.
     */
    private fun pictureConditions(snapshot: WatchdogSnapshot = watchdog.snapshot): PictureConditions =
        PictureConditions(
            working = monitoring && snapshot.state == WatchdogState.CONNECTED && !snapshot.alarmSounding &&
                !MonitorMode.alarmSounding,
            inBackground = !MonitorMode.foreground,
            locked = screenLocked(),
            lockScreenAllowed = pictureOnLockScreen,
        )

    /** The screen is off or the lock screen shows. */
    private fun screenLocked(): Boolean =
        (if (debuggable()) screenLockedForTests else null)
            ?: (!getSystemService(PowerManager::class.java).isInteractive ||
                getSystemService(KeyguardManager::class.java).isKeyguardLocked)

    /**
     * The two switches of the picture and the warning about Bluetooth apply at once during a run,
     * in both directions.
     */
    private var settingsListener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    // A save rewrites every key; one reload after them is enough.
    private val settingsChanged = Runnable {
        if (!monitoring) return@Runnable
        val stored = SettingsStore(this).load()
        // Review of #284, S2: the warning about Bluetooth applies during the run as well (14.3).
        val bluetoothWarningChanged = stored.warnOnBluetoothOutput != settings.warnOnBluetoothOutput
        settings = settings.copy(
            notificationPicture = stored.notificationPicture,
            pictureOnLockScreen = stored.pictureOnLockScreen,
            pictureFollowsZoom = stored.pictureFollowsZoom,
            warnOnBluetoothOutput = stored.warnOnBluetoothOutput,
        )
        if (stored.notificationPicture == pictureOn && stored.pictureOnLockScreen == pictureOnLockScreen) {
            if (bluetoothWarningChanged) showState(watchdog.snapshot)
            return@Runnable
        }
        setPictures(stored.notificationPicture, stored.pictureOnLockScreen)
        updateVideoDecoding()
        showState(watchdog.snapshot)
    }

    private fun startPictures() {
        picturesInPeriod = 0
        pictureOn = false
        pictureHeldBackBy = null
        pictureSectionLogged = null
        pictureWaitsForSizeSinceMs = null
        pictureWaitsForSize = false
        backgroundWaitsLogged = 0
        if (settingsListener == null) {
            settingsListener = SettingsStore(this).listen {
                handler.removeCallbacks(settingsChanged)
                handler.post(settingsChanged)
            }
        }
        setPictures(settings.notificationPicture, settings.pictureOnLockScreen)
    }

    /**
     * Applies the two switches, at the start and when they change during a run. Off, the picture
     * goes and none is taken any more; the caller then lets the decoder go (F10c) and redraws.
     */
    private fun setPictures(on: Boolean, onLockScreen: Boolean) {
        val wasOn = pictureOn
        val lockScreenBefore = pictureOnLockScreen
        pictureOnLockScreen = onLockScreen
        if (on && !wasOn) {
            pictureOn = true
            pictureSchedule = (if (debuggable()) pictureIntervalForTestsMs else null)
                ?.let { PictureSchedule(interval = it.milliseconds) } ?: PictureSchedule()
            pictureOffReason = null
            picture = null
            pictureShown = false
            DiagnosticLog.add(
                LOG_TAG,
                "picture in the notification on, lock screen ${if (onLockScreen) "too" else "never"}, " +
                    if (audioOnlyInBackground) {
                        "but the camera sends sound alone in the background, so there is no picture (F10b)"
                    } else {
                        "video decoder stays on in the background"
                    },
            )
        } else if (!on && wasOn) {
            pictureTaker.abort()
            pictureOn = false
            picture = null
            DiagnosticLog.add(LOG_TAG, "picture in the notification switched off")
        } else if (on && onLockScreen != lockScreenBefore) {
            DiagnosticLog.add(LOG_TAG, "picture on the lock screen ${if (onLockScreen) "too" else "never"}")
        }
        val receiverWanted = pictureOn && !pictureOnLockScreen
        if (receiverWanted && !screenReceiverRegistered) {
            registerReceiver(screenReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF), null, handler, RECEIVER_NOT_EXPORTED)
            screenReceiverRegistered = true
        } else if (!receiverWanted && screenReceiverRegistered) {
            unregisterReceiver(screenReceiver)
            screenReceiverRegistered = false
        }
    }

    private fun stopPictures() {
        settingsListener?.let { SettingsStore(this).stopListening(it) }
        settingsListener = null
        handler.removeCallbacks(settingsChanged)
        pictureTaker.abort()
        if (screenReceiverRegistered) {
            unregisterReceiver(screenReceiver)
            screenReceiverRegistered = false
        }
        pictureOn = false
        picture = null
        pictureShown = false
        // The video renderer gets the screen's output back.
        updateFrameTap()
        pushFrameTap()
    }

    /** Once a second: takes a picture when one is due, and drops the one shown when it may not stay. */
    private fun updatePicture() {
        if (!monitoring || !pictureOn) return
        val now = clock()
        val conditions = pictureConditions()
        if (pictureTaker.busy && !conditions.allowed) pictureTaker.abort()
        // Diagnostics: why no picture comes, said once whenever the reason changes.
        val heldBackBy = conditions.heldBackBy
        if (heldBackBy != pictureHeldBackBy) {
            pictureHeldBackBy = heldBackBy
            DiagnosticLog.add(LOG_TAG, if (heldBackBy == null) "pictures allowed now" else "no picture now: $heldBackBy")
        }
        val format = player.videoFormat
        val video = when {
            activeAudioOnly -> PictureSchedule.Video.NOT_EXPECTED
            format != null && format.width > 0 && format.height > 0 -> PictureSchedule.Video.THERE
            // Issue #190: the player may never learn the format of a session (see videoSizeKnown).
            (videoRenderer as? GatedVideoRenderer)?.videoSizeKnown == true -> PictureSchedule.Video.THERE
            else -> PictureSchedule.Video.MISSING
        }
        // Issue #190: a picture that waits for the video size is said once, not only after the 30 s;
        // not in the moment between two sessions (a renewal, a change of stream), which has none.
        val waitsForSize = conditions.allowed && video == PictureSchedule.Video.MISSING && !pictureSchedule.failed
        if (!waitsForSize) {
            pictureWaitsForSizeSinceMs = null
            pictureWaitsForSize = false
        } else {
            val since = pictureWaitsForSizeSinceMs ?: now.also { pictureWaitsForSizeSinceMs = it }
            if (!pictureWaitsForSize && now - since >= SIZE_WAIT_LOG_MS) {
                pictureWaitsForSize = true
                DiagnosticLog.add(LOG_TAG, "no picture yet: the stream has given no video size for ${(now - since) / TICK_MS} s")
            }
        }
        when (pictureSchedule.next(now, conditions, video, pictureTaker.busy)) {
            PictureAction.TAKE ->
                if (pictureTaker.take(PictureSchedule.CAPTURE_TIMEOUT.inWholeMilliseconds, pictureSection())) {
                    pictureSchedule.attempted(now)
                }
            PictureAction.GIVE_UP -> {
                // No video size: the decoder would run all night for nothing.
                pictureFailed("no video for ${PictureSchedule.NO_VIDEO_LIMIT.inWholeSeconds} s")
                return
            }
            PictureAction.NONE -> Unit
        }
        if (pictureSchedule.shows(now, conditions) != pictureShown) showState(watchdog.snapshot)
    }

    /** What the log last said about the section of the picture (issue #241). */
    private var pictureSectionLogged: String? = null

    /**
     * Issue #241: the section the app's picture showed last, if the setting wants it; read for
     * every picture, because the screen writes it whenever the zoom changes, also during a run.
     * Another camera, or a frame of another shape than the video the user zoomed in, gets the
     * whole picture (SavedZoom.cropFor). The log says which, whenever that changes. Issue #250, F6:
     * the section is the one stored for the run's camera, not the one stored last, so a run that
     * Android resumed by itself shows its own camera's section before the home screen opens.
     */
    private fun pictureSection(): Section? {
        val camera = cameraId
        val saved = if (settings.pictureFollowsZoom) PictureZoomStore(this).load(camera) else null
        val tap = frameTap
        val said = when {
            !settings.pictureFollowsZoom -> "whole (the zoom is not followed)"
            saved == null || saved.section.isWhole -> "whole (the app's picture is not zoomed)"
            tap == null || tap.width <= 0 -> null
            else -> saved.cropFor(camera, tap.width, tap.height)
                ?.let { "the app's zoom, ${it.width}x${it.height} of ${tap.width}x${tap.height}" }
                ?: "whole (zoomed for another camera, a video of another shape or a frame too small)"
        }
        if (said != null && said != pictureSectionLogged) {
            pictureSectionLogged = said
            DiagnosticLog.add(LOG_TAG, "picture section: $said")
        }
        if (saved == null || saved.section.isWhole) return null
        return { width, height -> saved.cropFor(camera, width, height) }
    }

    private fun pictureTaken(bytes: ByteArray) {
        if (!monitoring || !pictureOn || !pictureConditions().allowed) return
        picture = bytes
        pictureTime = getString(R.string.notification_picture_time, DateFormat.getTimeFormat(this).format(Date()))
        pictureSchedule.taken(clock())
        picturesInPeriod++
        showState(watchdog.snapshot)
    }

    /** When and why the picture went off in this run, for the minute line; null while it is on. */
    private var pictureOffReason: String? = null

    /**
     * A failure switches the picture off; monitoring goes on as it was. One that [threatensSound]
     * (the player waited for the video, or the decoder's error reached the player) keeps it off for
     * this run; any other lets it come back when the app next goes to the background
     * (rearmPictures), up to PictureSchedule.MAX_FAILED_REARMS times without a picture.
     */
    private fun pictureFailed(reason: String, threatensSound: Boolean = false) {
        if (!pictureOn) return
        if (pictureSchedule.failed) {
            // Off already for a harmless failure; one that touched the sound keeps it off for the run.
            if (threatensSound && !pictureSchedule.offForRun) {
                pictureSchedule.fail(threatensSound = true)
                pictureOffReason = "${LocalTime.now().format(MINUTE_LINE_TIME)} ($reason) for this run"
                DiagnosticLog.add(LOG_TAG, "picture in the notification off for this run: $reason")
            }
            return
        }
        pictureTaker.abort()
        pictureSchedule.fail(threatensSound)
        picture = null
        val forRun = pictureSchedule.offForRun
        val repeated = if (forRun && !threatensSound) {
            ", after ${pictureSchedule.failedRearms} comebacks without a picture"
        } else {
            ""
        }
        val until = if (forRun) "for this run" else "until the app goes to the background again"
        pictureOffReason = "${LocalTime.now().format(MINUTE_LINE_TIME)} ($reason$repeated) $until"
        DiagnosticLog.add(LOG_TAG, "picture in the notification off $until: $reason$repeated")
        updateVideoDecoding()
        showState(watchdog.snapshot)
    }

    /**
     * F11a, issue #116: the app went to the background again. A picture that failed without
     * touching the sound comes back, with the decoder for it; opening and leaving the app is what
     * a parent does who sees no picture.
     */
    private fun rearmPictures() {
        if (!pictureOn || MonitorMode.foreground) return
        val offSince = pictureOffReason
        if (!pictureSchedule.rearm()) return
        pictureOffReason = null
        DiagnosticLog.add(
            LOG_TAG,
            "pictures on again after the failure at $offSince, back in the background " +
                "(comeback ${pictureSchedule.rearms} of this run)",
        )
    }

    /** Lines about waits of the player in the background in this run; see logBackgroundWait. */
    private var backgroundWaitsLogged = 0

    /**
     * F11a, the second line of defence. The player went back to buffering while the picture is
     * on. In the background the video renderer cannot make it wait, by design; if it did all the
     * same, the picture goes at once, at this first wait. A wait that still goes on 1.5 s after
     * the camera's data came back, with the connection standing, is no wait for the network
     * either: the picture goes then too, whatever the cause, since nothing else of the sound
     * changed with it. Any other wait is the network's, and a lost connection the watchdog's.
     */
    private fun checkPictureWait() {
        val renderer = videoRenderer as? GatedVideoRenderer
        val tap = frameTap
        // Only an answer the renderer gave with this very picture surface counts: one from before
        // the surface reached it may be false for reasons of the screen.
        val videoReady = renderer?.readyFor(tap) ?: true
        logBackgroundWait(videoReady)
        if (PictureSchedule.waitIsTheVideos(tap != null, videoReady)) {
            pictureFailed("the player waited for the video", threatensSound = true)
            return
        }
        if (tap != null) watchWait(sessionId)
    }

    /** The looks at a wait in the background; see watchWait. */
    private var waitLook: Runnable? = null

    /**
     * Looks at the camera's data every [PictureSchedule.WAIT_LOOK] for as long as the player waits
     * in this session with the picture surface on, so that the windows of
     * [PictureSchedule.waitWithDataArriving] slide along the wait.
     */
    private fun watchWait(id: Int) {
        waitLook?.let(handler::removeCallbacks)
        val counts = ArrayDeque<Long>()
        val look = object : Runnable {
            override fun run() {
                val bytes = traffic?.bytesReceived
                if (!monitoring || !pictureOn || frameTap == null || id != sessionId || bytes == null ||
                    player.playbackState != Player.STATE_BUFFERING
                ) {
                    if (waitLook === this) waitLook = null
                    return
                }
                counts.addLast(bytes)
                if (counts.size > PictureSchedule.WAIT_SAMPLES) counts.removeFirst()
                val connected = watchdog.snapshot.state == WatchdogState.CONNECTED
                if (PictureSchedule.waitWithDataArriving(stillWaiting = true, connected = connected, bytes = counts.toList())) {
                    waitLook = null
                    val flowMs = PictureSchedule.DATA_FLOW.inWholeMilliseconds
                    pictureFailed("the player still waited $flowMs ms after the data had come in again", threatensSound = true)
                    return
                }
                handler.postDelayed(this, PictureSchedule.WAIT_LOOK.inWholeMilliseconds)
            }
        }
        waitLook = look
        look.run()
    }

    /**
     * Diagnostics for the device test: each wait of the player in the background while the picture
     * is on, with what the video renderer said and how much the player had buffered; at most
     * [MAX_BACKGROUND_WAIT_LINES] lines a run.
     */
    private fun logBackgroundWait(videoReady: Boolean) {
        if (MonitorMode.foreground || backgroundWaitsLogged >= MAX_BACKGROUND_WAIT_LINES) return
        backgroundWaitsLogged++
        val tap = frameTap
        DiagnosticLog.add(
            LOG_TAG,
            "the player waits in the background: video ready $videoReady, " +
                "picture surface ${if (tap == null) "none" else "${tap.width}x${tap.height}, ${tap.framesSeen.get()} frames"}, " +
                "buffered ${player.totalBufferedDuration} ms",
        )
    }

    /** An error of the video renderer, which is mostly its decoder. */
    private fun isVideoRendererError(error: PlaybackException): Boolean {
        val rendererError = (error as? ExoPlaybackException)?.takeIf { it.type == ExoPlaybackException.TYPE_RENDERER }
            ?: return false
        return MimeTypes.isVideo(rendererError.rendererFormat?.sampleMimeType) ||
            rendererError.rendererName == videoRenderer?.name
    }

    /** Turns the picture into the bitmap of the media session; keeps the one shown (F11a). */
    private val bitmapLoader = PictureBitmapLoader()

    /** The picture the notification shows now, if any; see [pictureConditions]. */
    private fun shownPicture(snapshot: WatchdogSnapshot): ByteArray? {
        val shows = pictureOn && pictureSchedule.shows(clock(), pictureConditions(snapshot))
        if (!shows) picture = null
        pictureShown = shows && picture != null
        return picture.takeIf { pictureShown }
    }

    /**
     * F17: a new attempt at once when a home network comes (back). Only Wi-Fi or a network cable
     * counts: mobile data or a VPN taking over is no way to the camera (N4a).
     */
    private fun homeNetworkAvailable() {
        if (!monitoring || !isBroken()) return
        DiagnosticLog.add(LOG_WATCHDOG, "network available, reconnecting at once")
        attempt = 0
        // F38: the camera may have a new address in the network that just came back; an
        // address that was only being tried belongs to the network before.
        relocation.reset()
        pendingMove?.let { move ->
            reconnectsTotal++
            revertMove(move)
            return
        }
        reconnectsTotal++
        followMode()
        connect()
    }

    /**
     * N4a: the way to the camera; it follows the Wi-Fi and cable networks while monitoring runs.
     * The setting for the way through a VPN app over mobile data is read from the store before
     * every attempt (S3, issue #131): switched off or on during a run, it holds from the next
     * connection attempt; a connection that stands is left as it is.
     */
    private val cameraRoutes by lazy { CameraRoutes(this) { vpnOverMobileDataNow() } }

    /** The setting for the VPN over mobile data as the last way was decided with; the texts follow it. */
    @Volatile
    private var vpnAllowed = false

    /** Reads the setting from the store, for one decision of the way. A store that cannot be read is off. */
    private fun vpnOverMobileDataNow(): Boolean =
        runCatching { SettingsStore(this).load().vpnOverMobileData }.getOrDefault(false).also { vpnAllowed = it }

    /** N4a: follows the home networks; asked again before every attempt if Android refused. */
    private fun followHomeNetworks() {
        if (!cameraRoutes.following) cameraRoutes.follow(handler, ::homeNetworkAvailable, ::wayToCameraLost)
    }

    /**
     * F21: the last Wi-Fi or cable network went, or, without one, the phone's own hotspot while
     * the stream is bound to its network, so the stream has. Mobile data or a VPN that takes over
     * is no way to the camera (N4a); every attempt after this fails at once.
     */
    private fun wayToCameraLost() {
        if (!monitoring) return
        DiagnosticLog.add(LOG_WATCHDOG, "network lost")
        feed(WatchdogEvent.NetworkLost)
    }

    /**
     * N4a: the kind of way the last attempt took, for the texts of its cause ([VpnHint]). Set by
     * every attempt, so a hint does not outlast the way it was about.
     */
    @Volatile
    private var wayOfAttempt = WayKind.NONE

    /**
     * N4a: a connection of this run stood on a way through a VPN, so the VPN lets the camera
     * through; a camera that stops answering later is not pointed at the VPN. Reset at each start.
     */
    @Volatile
    private var connectedThroughVpn = false

    /** Whether the text of [cause] names a VPN app ([VpnHint]). */
    private fun vpnHint(cause: OutageCause?): Boolean = VpnHint.applies(cause, wayOfAttempt, connectedThroughVpn)

    /** As [vpnHint], on the way through a VPN app over mobile data that the settings allow. */
    private fun vpnHintOverMobileData(cause: OutageCause?): Boolean =
        VpnHint.appliesOverMobileData(cause, wayOfAttempt, connectedThroughVpn)

    /** N4a: which text tells that the app's own rule sent nothing, or null for any other cause. */
    private fun noWay(cause: OutageCause?): NoWay? = VpnHint.noWay(cause, wayOfAttempt, vpnAllowed)

    /** Any thread. Tests may take every way away from the player alone, or send it through a VPN. */
    private fun cameraRoute(host: String?): CameraNetwork? {
        val way = try {
            val vpnSources = throughVpnOverMobileDataForTests
            when {
                debuggable() && noHomeNetworkForTests -> null
                debuggable() && throughVpnForTests -> ThroughVpnForTests
                // The real way and its check; the default network of the emulator stands in for the VPN.
                debuggable() && vpnSources != null -> getSystemService(ConnectivityManager::class.java).activeNetwork
                    ?.let { ThroughVpnOverMobileDataNetwork(it, vpnSources, hasNameServers = !vpnWithoutNameServerForTests) }
                else -> cameraRoutes.routeFor(host)
            }
        } catch (e: Throwable) {
            wayChanged(WayKind.NONE)
            throw e
        }
        wayChanged(way?.kind ?: WayKind.NONE)
        return way
    }

    /**
     * F16, N4a: the way for a knock at the camera, by the same rule and the same test hooks as
     * [cameraRoute], but kept nowhere: the way of the session, its texts and its log stay those of
     * the last attempt. Any thread.
     */
    private fun knockRoute(host: String?): CameraNetwork? {
        val vpnSources = throughVpnOverMobileDataForTests
        return when {
            debuggable() && noHomeNetworkForTests -> null
            debuggable() && throughVpnForTests -> ThroughVpnForTests
            debuggable() && vpnSources != null -> getSystemService(ConnectivityManager::class.java).activeNetwork
                ?.let { ThroughVpnOverMobileDataNetwork(it, vpnSources, hasNameServers = !vpnWithoutNameServerForTests) }
            else -> cameraRoutes.routeFor(host, remember = false)
        }
    }

    private fun wayChanged(kind: WayKind) {
        if (wayOfAttempt == kind) return
        wayOfAttempt = kind
        // A cause that stays the same over a change of the way gets the text of the new way.
        handler.post {
            val snapshot = watchdog.snapshot
            if (!monitoring || (snapshot.cause != OutageCause.CONNECT_TIMEOUT && snapshot.cause != OutageCause.NETWORK_LOST)) return@post
            publishState(snapshot)
            // F24: an alarm that sounds names the cause of now, as on a change of the cause. The
            // update alerts not again (setOnlyAlertOnce); the sound is the alarm player's and goes on.
            val outage = snapshot.state == WatchdogState.ALARM || snapshot.state == WatchdogState.INTERRUPTED
            if (outage && snapshot.alarmSounding && !snapshot.resumeAlarm && backNotice == null) {
                updateAlarmNotification(
                    buildAlarmNotification(MonitorMode.alarmTitle, causeText(checkNotNull(snapshot.cause)), snapshot.outageSinceMs, update = true),
                )
            }
        }
    }

    /**
     * F21: the default network as a source of a lost network, only while the home networks cannot
     * be followed. Otherwise a Wi-Fi without internet beside mobile data would see an outage when
     * mobile data goes, though the camera is still there.
     */
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onLost(network: Network) {
            val throughVpn = cameraRoutes.vpnOfWay != null
            if (!monitoring || !NetworkLoss.fromDefaultNetwork(cameraRoutes.following, cameraRoutes.overHotspot, throughVpn)) return
            DiagnosticLog.add(LOG_WATCHDOG, "network lost")
            feed(WatchdogEvent.NetworkLost)
        }

        /**
         * N4a: on the way through a VPN app over mobile data, another default network means the
         * VPN went; Android may tell that without a loss of the VPN. On every other way nothing.
         */
        override fun onAvailable(network: Network) {
            // Read once: the way and its VPN belong together.
            val vpn = cameraRoutes.vpnOfWay
            if (!monitoring || !NetworkLoss.fromDefaultChange(vpn != null, network == vpn)) return
            DiagnosticLog.add(LOG_WATCHDOG, "network lost, the VPN is no longer the default network")
            feed(WatchdogEvent.NetworkLost)
        }
    }

    private fun isBroken(): Boolean = when (watchdog.snapshot.state) {
        WatchdogState.INTERRUPTED, WatchdogState.ALARM -> true
        else -> false
    }

    /** Hands an event to the watchdog, logs what changed and carries out the effects. */
    private fun feed(event: WatchdogEvent) {
        if (event == WatchdogEvent.NetworkLost || event == WatchdogEvent.VpnBlocksHomeNetwork || event == WatchdogEvent.VpnWithoutNameServer) {
            wayLostAtMs = clock()
        }
        val before = watchdog.snapshot
        val effects = watchdog.handle(event, clock())
        val after = watchdog.snapshot
        // F41: an outage that goes on is kept in the marker, so that a process that dies during it
        // does not start its clock again. Rare, so it is written right away, and before the state
        // is published: whoever sees "connected" finds the outage over in the marker as well.
        if (monitoring && (after.interruptedSinceMs != before.interruptedSinceMs || after.cause != before.cause)) {
            val since = after.outageSinceMs
            val detected = after.interruptedSinceMs
            marker.outage(
                if (since != null && detected != null) {
                    // F22a: a slow start holds back only "no sound" (the watchdog's startCause);
                    // a process that dies meanwhile resumes with that, as before, and not with
                    // "does not answer" for a camera that answered.
                    EarlierOutage(since, detected, after.cause ?: OutageCause.NO_AUDIO)
                } else {
                    null
                },
            )
        }
        if (after.state != before.state || after.cause != before.cause || after.resumeAlarm != before.resumeAlarm) {
            DiagnosticLog.add(LOG_WATCHDOG, "${before.state} -> ${after.state}" + (after.cause?.let { ", cause ${causeLog(it)}" } ?: ""))
            if (before.state == WatchdogState.CONNECTED && after.state == WatchdogState.INTERRUPTED && after.cause == OutageCause.NO_AUDIO) {
                DiagnosticLog.add(LOG_WATCHDOG, signsOfHeldPlayer())
            }
            if (monitoring) outageChanged(before, after)
            if (after.state == WatchdogState.CONNECTED) {
                if (!before.connectedOnce) {
                    // Issue #179: the first connection of the run, and the tick that would have made it before.
                    val sound = firstSoundTickAtMs.takeIf { it > 0 }?.let { "first sound at a tick after ${it - startedAtMs} ms, " }.orEmpty()
                    DiagnosticLog.add(LOG_TAG, "first connection: ${sound}connected after ${clock() - startedAtMs} ms")
                }
                if (wayOfAttempt == WayKind.THROUGH_VPN || wayOfAttempt == WayKind.THROUGH_VPN_OVER_MOBILE_DATA) connectedThroughVpn = true
                attempt = 0
                relocation.reset()
                // A change of mode that waited for the connection (applyMode), after this event.
                handler.removeCallbacks(modeAfterConnect)
                handler.post(modeAfterConnect)
            }
            publishState(after)
        }
        // F41: an alarm of the interruption that nobody acknowledged sounds again after another death.
        if (monitoring && after.resumeAlarm != before.resumeAlarm) marker.interruptionAlarm = after.resumeAlarm
        effects.forEach(::execute)
        // F24: the alarm notification names the cause of now, like the app and the card. A cause
        // that changes while the alarm sounds (another failure, a camera back without sound) is
        // written into it as well, during the grace period of a new outage too, and so is the cause
        // of an outage that reaches the alarm while the alarm of an earlier one still sounds (with
        // "silence on reconnect" off): no new alarm starts that would write it. Not over
        // "connection is back" (E1) or the alarm of an interruption (F41), which keep their texts.
        val outage = after.state == WatchdogState.ALARM ||
            (after.state == WatchdogState.INTERRUPTED && before.state == WatchdogState.INTERRUPTED)
        val alarmReached = before.state == WatchdogState.INTERRUPTED && after.state == WatchdogState.ALARM
        if (outage && (after.cause != before.cause || alarmReached) &&
            after.alarmSounding && !after.resumeAlarm && backNotice == null &&
            effects.none { it is WatchdogEffect.StartAlarm }
        ) {
            // The alarm screen counts from the outage of now as well.
            if (alarmReached) after.outageSinceMs?.let { MonitorMode.outageSinceMs = it }
            updateAlarmNotification(
                buildAlarmNotification(
                    MonitorMode.alarmTitle,
                    causeText(after.cause ?: OutageCause.CONNECT_TIMEOUT),
                    after.outageSinceMs,
                    update = true,
                ),
            )
        }
        // E1: a new outage while the alarm still sounds after "connection is back": the notification
        // says the outage again, not that the connection is back. A change of mode (CONNECTING) is
        // no outage and leaves the notice as it is, unless it ends in one.
        if (before.state != WatchdogState.INTERRUPTED && after.state == WatchdogState.INTERRUPTED && backNotice != null) {
            backNotice = null
            if (after.alarmSounding && !after.resumeAlarm) {
                // The alarm screen counts from this outage, like the notification below.
                after.outageSinceMs?.let { MonitorMode.outageSinceMs = it }
                updateAlarmNotification(
                    buildAlarmNotification(
                        getString(R.string.alarm_title),
                        causeText(after.cause ?: OutageCause.CONNECT_TIMEOUT),
                        after.outageSinceMs,
                        update = true,
                    ),
                )
            }
        }
        // E1: the stream is back within the grace period of such an outage while the alarm still
        // sounds. No notice comes from the watchdog for that; the notification says it is back.
        if (before.state == WatchdogState.INTERRUPTED && after.state == WatchdogState.CONNECTED &&
            after.alarmSounding && !after.resumeAlarm && backNotice == null
        ) {
            val seconds = (before.outageSinceMs?.let { clock() - it } ?: 0) / 1000
            val text = backText(seconds)
            backNotice = text
            MonitorMode.notice = text
            updateAlarmNotification(
                buildAlarmNotification(getString(R.string.notice_back_title), text, outageSinceMs = null, update = true),
            )
        }
        // F41: "runs again" is said once it is true, at the first connection after the resume, with
        // the time until sound was back.
        if (after.state == WatchdogState.CONNECTED && before.state != WatchdogState.CONNECTED && pendingResumeNotice) {
            pendingResumeNotice = false
            val gapMs = before.outageSinceMs?.let { clock() - it } ?: 0
            MonitorMode.notice = Interruption.notifyResumed(
                this,
                gapMs,
                resumedAfterError,
                alarm = watchdog.snapshot.alarmSounding,
                afterUpdate = resumedAfterUpdate,
                endedBeforeUpdate = resumedEndedBeforeUpdate,
            )
        }
        // After the effects: the notice of the move must not be replaced by "connection is back".
        confirmMove()
    }

    private fun execute(effect: WatchdogEffect) {
        val notifications = getSystemService(NotificationManager::class.java)
        when (effect) {
            is WatchdogEffect.StartAlarm -> {
                alarmsTotal++
                // F41: the alarm of an interruption that was longer than the time to the alarm.
                val interruption = watchdog.snapshot.resumeAlarm
                val sound = alarmPlayer.start(
                    vibrate = settings.alarmVibration,
                    rampSeconds = settings.alarmRampSeconds,
                    alwaysMaximum = settings.alarmVolume == AlarmVolume.ALWAYS_MAXIMUM,
                    soundUri = settings.alarmSoundUri,
                )
                MonitorMode.outageSinceMs = effect.outageSinceMs
                MonitorMode.alarmTitle = getString(if (interruption) R.string.alarm_title_interrupted else R.string.alarm_title)
                MonitorMode.alarmOfInterruption = interruption
                MonitorMode.alarmSounding = true
                showAcknowledgeButton(true)
                // A "connection is back" from before must not stand beside the new alarm.
                NotificationGroups.cancel(this, NOTIFICATION_BACK)
                DiagnosticLog.add(
                    LOG_WATCHDOG,
                    "alarm, cause ${causeLog(effect.cause)}, sound available=$sound, " +
                        "full screen allowed=${fullScreenAllowed(notifications)}",
                )
                postAlarm {
                    notifications.notify(
                        NOTIFICATION_ALARM,
                        buildAlarmNotification(
                            MonitorMode.alarmTitle,
                            if (interruption) getString(R.string.resume_alarm_cause) else causeText(effect.cause),
                            // The time of an interruption lies in the past; nothing to count on.
                            outageSinceMs = if (interruption) null else effect.outageSinceMs,
                        ),
                    )
                }
            }
            WatchdogEffect.StopAlarmSound -> {
                DiagnosticLog.add(LOG_WATCHDOG, "alarm sound stopped")
                forgetAlarmPost()
                MonitorMode.alarmSounding = false
                MonitorMode.alarmOfInterruption = false
                showAcknowledgeButton(false)
                alarmPlayer.stop()
                // A noise vibrates again from now on, and the app and the card say so again.
                showState(watchdog.snapshot)
            }
            is WatchdogEffect.ShowOutageNotice -> {
                val seconds = effect.outageDurationMs / 1000
                DiagnosticLog.add(LOG_WATCHDOG, "connection back after $seconds s")
                val text = backText(seconds)
                MonitorMode.notice = text
                val snapshot = watchdog.snapshot
                backNotice = if (snapshot.alarmSounding) text else null
                when {
                    // F41: the alarm of an interruption keeps its reason until it is acknowledged;
                    // the notice comes after that.
                    snapshot.alarmSounding && snapshot.resumeAlarm -> Unit
                    // E1: the alarm goes on until it is acknowledged; the notice keeps its button.
                    snapshot.alarmSounding -> updateAlarmNotification(
                        buildAlarmNotification(getString(R.string.notice_back_title), text, outageSinceMs = null, update = true),
                    )
                    else -> showBackNotice(text)
                }
            }
            is WatchdogEffect.ReportStartFailure -> {
                DiagnosticLog.add(LOG_WATCHDOG, "monitoring did not start, cause ${causeLog(effect.cause)}")
                val cause = causeText(effect.cause)
                // The app has room for why and what to do; the notification below has not.
                val causeInApp = when {
                    vpnHint(effect.cause) -> getString(R.string.cause_connect_timeout_vpn_long)
                    vpnHintOverMobileData(effect.cause) -> getString(R.string.camera_test_no_answer_vpn_mobile)
                    // N4a: the app's own rule sent nothing; it says so, and why.
                    else -> when (noWay(effect.cause)) {
                        NoWay.VPN_OVER_MOBILE_DATA -> getString(R.string.camera_test_vpn_blocks)
                        NoWay.NO_WIFI -> getString(R.string.camera_test_no_wifi)
                        NoWay.NO_WIFI_OR_VPN -> getString(R.string.camera_test_no_wifi_or_vpn)
                        NoWay.NOT_IN_VPN -> getString(R.string.camera_test_not_in_vpn)
                        null -> if (effect.cause == OutageCause.VPN_WITHOUT_NAME_SERVER) {
                            getString(R.string.camera_test_vpn_without_name_server)
                        } else {
                            cause
                        }
                    }
                }
                val inApp = getString(R.string.notice_start_failed_title) + ": " + causeInApp
                // Issue #250, F22a: the notification names the camera, so that whoever started the
                // camera at home while at the grandparents' sees it at once. Read from the store by
                // the id of the run, on the screen only: N4, a name never goes into the log.
                val cameraName = runCatching { CameraStore(this).name(cameraId) }.getOrDefault("")
                // F22a: said clearly, but without a tone or a vibration: whoever tapped start may
                // still stand in the child's room. The channel of the notices shows it at the top
                // of the screen without a sound; it stays until tapped or swiped away.
                fun tell(textInApp: String, reason: String) {
                    MonitorMode.tellStartFailed(textInApp)
                    NotificationGroups.post(
                        this,
                        NOTIFICATION_START_FAILURE,
                        buildNoticeNotification(
                            getString(R.string.notice_start_failed_title),
                            if (cameraName.isBlank()) {
                                getString(R.string.notice_start_failed_text, reason)
                            } else {
                                getString(R.string.notice_start_failed_text_camera, cameraName, reason)
                            },
                            warning = true,
                        ),
                    )
                }
                // Issue #316: a start cannot work in a process whose playback is wedged. It ends once
                // the app is left (WedgedProcess), so that is what the app says to do. In place of
                // the cause: a stuck player says nothing about the camera. The notification only
                // names it: who reads it outside the app has left it, and a tap is right. A start may
                // fail just before the wedge is certain (both take about 10 s): this then follows,
                // unless another start or notice came in between.
                fun tellWedged() = tell(
                    getString(R.string.notice_start_failed_title) + ": " + getString(R.string.start_failed_wedged),
                    getString(R.string.cause_playback_wedged),
                )
                if (wedge.wedged() || WedgedProcess.seen) {
                    tellWedged()
                } else {
                    tell(inApp, cause)
                    if (wedge.waits()) {
                        WedgedProcess.onSeen = { if (MonitorMode.notice == inApp) tellWedged() }
                    }
                }
                stopMonitoring()
            }
        }
    }

    /** Before Android 14 the permission in the manifest is enough. */
    private fun fullScreenAllowed(notifications: NotificationManager): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || notifications.canUseFullScreenIntent()

    private fun publishState(snapshot: WatchdogSnapshot) {
        // F41: while the alarm of an interruption sounds, every surface keeps its reason.
        val interruption = snapshot.resumeAlarm && snapshot.alarmSounding
        // The text of the state is written in showState(), with what the user hears.
        MonitorMode.state = shown(snapshot).state
        MonitorMode.alarm = snapshot.state == WatchdogState.ALARM || interruption
        MonitorMode.resuming = snapshot.state == WatchdogState.INTERRUPTED && snapshot.cause == OutageCause.MONITORING_INTERRUPTED
        MonitorMode.starting = starting(snapshot)
        MonitorMode.connectedOnce = snapshot.connectedOnce
        // F11a: a picture under way ends with the working connection, before any new session begins.
        if (pictureOn && pictureTaker.busy && !pictureConditions(snapshot).allowed) pictureTaker.abort()
        // Issue #93: the text of a change of mode lasts as long as the change.
        if (snapshot.state != WatchdogState.CONNECTING) switchingToForeground?.let { foreground -> switchEnded(foreground, snapshot) }
        // F5b: and so does the text of a renewal.
        if (snapshot.state != WatchdogState.CONNECTING) renewalEnded(snapshot)
        MonitorMode.causeText = if (interruption) {
            getString(R.string.resume_alarm_cause)
        } else {
            snapshot.cause?.let(::causeText).orEmpty()
        }
        // A hint that is still set belongs to the state before this one.
        if (shown(snapshot).state != WatchdogState.CONNECTED) {
            MonitorMode.silenceText = ""
            MonitorMode.quietMinutes = 0
            silenceShort = ""
        }
        showState(snapshot)
    }

    /**
     * F22a, review item 4: a run that never connected is still starting, also once the watchdog
     * counts its grace period: it is "connecting", never "interrupted", and the cause stands below.
     */
    private fun starting(snapshot: WatchdogSnapshot): Boolean =
        snapshot.state == WatchdogState.INTERRUPTED && !snapshot.connectedOnce

    /**
     * "Connecting", or during a change of mode out of a working connection where it goes (decision
     * of 12.12.2026, issue #93).
     */
    private fun connectingText(): String = getString(
        when (switchingToForeground) {
            true -> R.string.watchdog_switching_foreground
            false -> R.string.watchdog_switching_background
            null -> R.string.watchdog_connecting
        },
    )

    /** The short state on the media card and as the title of the notification. */
    private fun stateTitle(snapshot: WatchdogSnapshot): String = when (snapshot.state) {
        WatchdogState.OFF -> getString(R.string.app_name)
        WatchdogState.CONNECTING -> connectingText()
        WatchdogState.CONNECTED ->
            getString(if (snapshot.resumeAlarm && snapshot.alarmSounding) R.string.card_alarm else R.string.watchdog_connected)
        WatchdogState.INTERRUPTED ->
            getString(if (starting(snapshot)) R.string.watchdog_connecting else R.string.card_interrupted)
        WatchdogState.ALARM -> getString(R.string.card_alarm)
    }

    /** The state of a working connection, which names why the user does not hear the monitor. */
    private fun connectedTitle(heard: Hearing): String = getString(
        when (heard) {
            Hearing.HEARD -> R.string.watchdog_connected
            Hearing.MUTED -> R.string.watchdog_connected_muted
            Hearing.PAUSED_FOR_CALL -> R.string.watchdog_connected_call_paused
            Hearing.QUIETER_FOR_CALL -> R.string.watchdog_connected_call_quieter
            Hearing.VOLUME_ZERO -> R.string.watchdog_connected_volume_zero
            Hearing.SOUND_ON_DURING_CALL -> R.string.watchdog_connected_call_sound_on
        },
    )

    /**
     * Writes the state into the media card and into the notification. Both have the same title,
     * the short state, and the same details below it (section 8.1, "Medienkarte"; F11). A renewal
     * shows as the working connection, see [shown].
     */
    private fun showState(state: WatchdogSnapshot) {
        val snapshot = shown(state)
        // F11, F33: what the user hears. While the monitor is not heard, the line below the state
        // also says what still tells of a noise (F33a), if anything.
        val volumeZero = monitoring && mediaVolumeZero()
        volumeZeroShown = volumeZero
        val heard = if (monitoring) hearing(volumeZero) else Hearing.HEARD
        MonitorMode.mediaVolumeZero = heard == Hearing.VOLUME_ZERO
        // F9a: for the hint when the app is left.
        MonitorMode.hearing = heard
        MonitorMode.inCall = monitoring && inCall
        // Decision of 12.12.2026 (issue #93): while the connection stands, the state says "receiving
        // sound" only if the user hears it; otherwise it names why not, the same everywhere.
        val working = snapshot.state == WatchdogState.CONNECTED && !(snapshot.resumeAlarm && snapshot.alarmSounding)
        val hearingInTitle = StatusLine.hearingInTitle(connected = working, hearing = heard)
        val title = if (hearingInTitle) connectedTitle(heard) else stateTitle(snapshot)
        MonitorMode.stateWords = if (hearingInTitle) StateWords(title) else stateWords(snapshot)
        MonitorMode.hearingInState = hearingInTitle
        val vibrates = noiseVibrationOn(volumeZero)
        vibrationShown = vibrates
        updateHints(vibrates)
        // Issue #261: notes of their own beside what is heard, in amber on the home screen and in
        // the line below the state; no alarm.
        val notes = deviceNotes()
        if (notes != notesShown) DiagnosticLog.add(LOG_TAG, "notes about the phone: " + (if (notes.isEmpty()) "none" else notes.toString()))
        notesShown = notes
        MonitorMode.alarmSilencedByDnd = DeviceNote.ALARM_SILENCED_BY_DND in notes
        updateDndNotice(MonitorMode.alarmSilencedByDnd)
        MonitorMode.soundOnBluetooth = DeviceNote.SOUND_ON_BLUETOOTH in notes
        // Owner decisions of 23.12.2026 (issue #261): total silence, or priority mode without
        // media, mutes the camera; the hint then names the mode instead of offering to turn up.
        MonitorMode.volumeZeroByDnd = MonitorMode.mediaVolumeZero &&
            runCatching { deviceChecks.cameraSilencedByDnd(mediaVolumeZero = true) }.getOrDefault(false)
        val hearingText = when (heard) {
            Hearing.HEARD -> ""
            Hearing.MUTED -> getString(R.string.notification_muted)
            Hearing.PAUSED_FOR_CALL -> getString(R.string.notification_call_paused)
            Hearing.QUIETER_FOR_CALL -> getString(R.string.notification_call_quieter)
            Hearing.VOLUME_ZERO -> getString(R.string.notification_volume_zero)
            Hearing.SOUND_ON_DURING_CALL -> getString(R.string.notification_call_sound_on)
        }
        // F11a: the picture and its time only beside a working connection, see pictureConditions.
        val shownPicture = shownPicture(snapshot)
        // The battery warning also has a notification of its own; the level only stands while
        // sound really arrives.
        val details = StatusLine.join(
            StatusLine.parts(
                cause = MonitorMode.causeText,
                hearing = hearingText,
                vibrates = if (vibrates) getString(R.string.notification_noise_vibrates) else "",
                battery = batteryShort,
                silenceHint = silenceHintFor(snapshot),
                level = if (snapshot.state == WatchdogState.CONNECTED) levelShown else "",
                hearingInTitle = hearingInTitle,
                picture = if (shownPicture != null) pictureTime else "",
                stream = streamShort,
                connected = snapshot.state == WatchdogState.CONNECTED,
                delay = delayShort,
                notes = notes.map {
                    getString(
                        when (it) {
                            DeviceNote.ALARM_SILENCED_BY_DND -> R.string.notification_dnd
                            DeviceNote.SOUND_ON_BLUETOOTH -> R.string.notification_bluetooth
                        },
                    )
                },
            ),
        )
        // The card shows icons only, so a question it asks stands in words below the title.
        val subtitle = when (cardQuestion) {
            CardQuestion.MUTE -> getString(R.string.card_confirm_mute)
            CardQuestion.STOP -> getString(R.string.card_confirm_stop)
            CardQuestion.NONE -> details.ifEmpty { getString(R.string.app_name) }
        }
        sessionPlayer.show(title, subtitle, shownPicture)
        // N4: the bitmap of a picture that is no longer shown does not stay in memory.
        if (shownPicture == null) bitmapLoader.forget()
        if (monitoring) {
            // Where Android shows the plain notification instead of the card, its buttons are
            // words: the question names the one to tap.
            val text = if (cardQuestion == CardQuestion.STOP) getString(R.string.notification_confirm_stop) else details
            writeOngoing(ongoingContent(title, text, shownPicture))
        }
    }

    /** See [writeOngoing]. */
    private val ongoingPacer = NotificationPacer(ONGOING_GAP_MS)
    private var pendingOngoing: OngoingContent? = null

    /** What the last write of the ongoing notification showed. */
    private var ongoingWritten: OngoingContent? = null
    private val writePendingOngoing = Runnable {
        val content = pendingOngoing ?: return@Runnable
        pendingOngoing = null
        if (monitoring) writeOngoing(content)
    }

    /**
     * The state in words: the state alone and its cause apart, for the card of the home screen,
     * and both in one text for the rest (section 8.1).
     */
    private fun stateWords(snapshot: WatchdogSnapshot): StateWords = when (snapshot.state) {
        WatchdogState.OFF -> StateWords.NONE
        WatchdogState.CONNECTING -> StateWords(connectingText())
        // Only while the user hears it; otherwise showState() names why not (issue #93).
        WatchdogState.CONNECTED -> StateWords(
            getString(
                if (snapshot.resumeAlarm && snapshot.alarmSounding) R.string.watchdog_connected_resume_alarm else R.string.watchdog_connected,
            ),
        )
        WatchdogState.INTERRUPTED -> when {
            // F22a: still the start, whose attempt still waits for its first sound: nothing more
            // to say yet (decided by the owner on 23.12.2026).
            starting(snapshot) && snapshot.cause == null -> StateWords(getString(R.string.watchdog_connecting))
            // F22a: still the start; the cause on its own line, as on the card.
            starting(snapshot) -> causeCalled(
                R.string.watchdog_connecting,
                R.string.watchdog_connecting_cause,
                causeText(snapshot.cause ?: OutageCause.CONNECT_TIMEOUT),
            )
            // F41: before any alarm a resume is said calmly.
            snapshot.cause == OutageCause.MONITORING_INTERRUPTED -> StateWords(getString(R.string.watchdog_resuming))
            else -> causeCalled(R.string.card_interrupted, R.string.watchdog_interrupted, causeText(snapshot.cause ?: OutageCause.NO_DATA))
        }
        WatchdogState.ALARM -> causeCalled(
            R.string.card_alarm,
            R.string.watchdog_alarm,
            if (snapshot.resumeAlarm && snapshot.alarmSounding) {
                getString(R.string.resume_alarm_cause)
            } else {
                causeText(snapshot.cause ?: OutageCause.NO_DATA)
            },
        )
    }

    /** A state with its [cause]: [headline] alone for the card, [joined] with the cause for the rest. */
    private fun causeCalled(headline: Int, joined: Int, cause: String): StateWords =
        StateWords(getString(headline), cause, getString(joined, cause))

    /** F24, F25: "The connection was interrupted for 12 min 34 s", as the alarm screen counts. */
    private fun backText(seconds: Long): String {
        val time = when (val elapsed = ElapsedTime.of(seconds)) {
            is ElapsedTime.Seconds -> getString(R.string.duration_seconds, elapsed.seconds.toInt())
            is ElapsedTime.Minutes -> getString(R.string.duration_minutes, elapsed.minutes.toInt(), elapsed.seconds.toInt())
            is ElapsedTime.Hours -> getString(R.string.duration_hours, elapsed.hours.toInt(), elapsed.minutes.toInt())
        }
        return getString(R.string.notice_back_text, time)
    }

    /** The cause for the log, with the way when the text names it. */
    private fun causeLog(cause: OutageCause): String = when {
        vpnHintOverMobileData(cause) || (cause == OutageCause.NETWORK_LOST && wayOfAttempt == WayKind.THROUGH_VPN_OVER_MOBILE_DATA) ->
            "$cause, through the VPN over mobile data"
        vpnHint(cause) || (cause == OutageCause.NETWORK_LOST && VpnHint.overMobileData(cause, wayOfAttempt)) -> "$cause, through a VPN"
        else -> cause.toString()
    }

    /** The short cause, the same on every surface; it names a VPN app the attempt went through ([VpnHint]). */
    private fun causeText(cause: OutageCause): String = getString(
        when (cause) {
            OutageCause.CONNECT_TIMEOUT ->
                if (vpnHint(cause) || vpnHintOverMobileData(cause)) R.string.cause_connect_timeout_vpn else R.string.cause_connect_timeout
            OutageCause.NO_DATA -> R.string.cause_no_data
            OutageCause.NO_AUDIO -> R.string.cause_no_audio
            OutageCause.PLAYBACK_NOT_STARTED -> R.string.cause_playback_not_started
            OutageCause.KEEPALIVE_TIMEOUT -> R.string.cause_no_data
            OutageCause.PLAYER_ERROR -> R.string.cause_player_error
            // N4a: no Wi-Fi, or a VPN app that took the way to mobile data; either way the app's own rule.
            OutageCause.NETWORK_LOST, OutageCause.VPN_BLOCKS_HOME_NETWORK -> when (noWay(cause)) {
                NoWay.VPN_OVER_MOBILE_DATA -> R.string.cause_vpn_blocks
                NoWay.NO_WIFI_OR_VPN -> R.string.cause_no_wifi_or_vpn
                NoWay.NOT_IN_VPN -> R.string.cause_not_in_vpn
                NoWay.NO_WIFI, null -> R.string.cause_network_lost
            }
            // N4a, issue #131: the camera's name is not looked up through a VPN without DNS server.
            OutageCause.VPN_WITHOUT_NAME_SERVER -> R.string.cause_vpn_without_name_server
            OutageCause.AUTHENTICATION_FAILED -> R.string.cause_authentication_failed
            OutageCause.NO_AUDIO_TRACK -> R.string.cause_no_audio_track
            OutageCause.LOCAL_NETWORK_PERMISSION_MISSING -> R.string.cause_local_network_permission
            OutageCause.CERTIFICATE_CHANGED -> R.string.cause_certificate_changed
            OutageCause.CERTIFICATE_NOT_CONFIRMED -> R.string.cause_certificate_not_confirmed
            OutageCause.TLS_FAILED -> R.string.cause_tls_failed
            OutageCause.MONITORING_INTERRUPTED -> R.string.cause_monitoring_interrupted
        },
    )

    /** F16: waits 1, 2, 4, 8 seconds and then the longest wait of the settings, without end. */
    private fun scheduleReconnect() {
        if (reconnectPending || !monitoring || Faults.noReconnect) return
        attempt++
        // F38: a new address that brought nothing in two attempts was not the camera. Back at once.
        pendingMove?.let { move ->
            if (attempt >= move.atAttempt + MOVE_ATTEMPTS) {
                reconnectsTotal++
                revertMove(move)
                return
            }
        }
        val delayMs = reconnectPolicy.delayBefore(attempt).inWholeMilliseconds
        reconnectPending = true
        DiagnosticLog.add(LOG_WATCHDOG, "reconnect attempt $attempt in ${delayMs / 1000} s")
        handler.postDelayed(reconnect, delayMs)
        startKnocking(delayMs)
    }

    // --- F16, issue #116: knocking during the wait, and what an outage looked like -------------

    /** How the last attempt (or the session that played) failed; null once connected. */
    private var lastFailure: FailureKind? = null

    /** When the attempt that waits is due, for the knocks ([ReturnProbe]). */
    private var reconnectAtMs = 0L

    /** Counts the waits and the attempts, so that a knock of an earlier wait is ignored. */
    private var knockRound = 0

    /** A knock is under way; one at a time. */
    private var knocking = false

    /** The knocks block for up to a second each; they get a thread of their own. */
    private val knocker = Executors.newSingleThreadExecutor()

    /** The outage under way, for its summary line; null while connected. */
    private var outage: OutageRecord? = null

    /** The attempt that runs: its number, how it failed so far, and whether it belongs to an outage. */
    private var runningAttempt = 0
    private var attemptKind: FailureKind? = null
    private var attemptInOutage = false

    /** A knock was taken and starts the next attempt; that attempt's wait has no knocks ([ReturnProbe.knocks]). */
    private var knockStarted = false
    private var attemptFromKnock = false

    /** A connection stood in this run; failures before that are of the first connection. */
    private var connectedOnce = false

    /** Which lines of the outage under way are written ([OutageLines]). */
    private var outageLines = OutageLines()

    private var restarts = CameraRestarts()

    /** The origin of the description the camera gave last (SDP `o=`), and for which session. */
    private var lastOrigin: SdpOrigin? = null
    private var originSession = -1

    private val outageSignals by lazy { OutageSignals(this) }

    private fun resetOutageWatch() {
        knockRound++
        knocking = false
        lastFailure = null
        outage = null
        attemptKind = null
        attemptInOutage = false
        knockStarted = false
        attemptFromKnock = false
        connectedOnce = false
        outageLines = OutageLines()
        restarts = CameraRestarts()
        lastOrigin = null
        originSession = -1
        RtspOrigins.listener = { origin ->
            handler.post {
                if (monitoring) {
                    lastOrigin = origin
                    originSession = sessionId
                }
            }
        }
    }

    /**
     * F16, issue #116: an attempt failed, or the session that played. Logged with the Wi-Fi of now;
     * during an outage counted for its summary, once per attempt. An attempt that ran out before its
     * connect gave up learns the real kind a moment later, and that kind counts instead.
     */
    private fun attemptFailed(kind: FailureKind, rtspStatus: Int? = null) {
        if (!monitoring) return
        lastFailure = kind
        val before = attemptKind
        val amends = before == FailureKind.NO_DESCRIPTION && kind != FailureKind.NO_DESCRIPTION
        if (before != null && !amends) return
        attemptKind = kind
        val words = if (kind == FailureKind.RTSP_STATUS && rtspStatus != null) "${kind.words} $rtspStatus" else kind.words
        val wifi = outageSignals.wifi(cameraRoutes.homeOfWay)
        if (!attemptInOutage) {
            val what = if (connectedOnce) "the session failed" else "the first connection failed"
            DiagnosticLog.add(LOG_WATCHDOG, "$what: $words, ${wifi.words()}")
            return
        }
        val record = outage
        if (amends) record?.amend(FailureKind.NO_DESCRIPTION, kind) else record?.attemptFailed(kind)
        // An outage of hours: from the sixth attempt on, a line only when something changed. An
        // attempt that ran out is mostly told its real kind a moment later; that line counts then.
        val writes = if (kind == FailureKind.NO_DESCRIPTION) {
            runningAttempt < OutageLines.FULL_LINES
        } else {
            outageLines.attempt(runningAttempt, kind, wifi.band())
        }
        if (writes) {
            DiagnosticLog.add(LOG_WATCHDOG, "attempt $runningAttempt failed: $words, ${wifi.words()}")
        }
        if (kind == FailureKind.TIMEOUT || kind == FailureKind.NO_ROUTE) checkGateway(runningAttempt)
    }

    /**
     * Issue #116: whether the router of the home network answers, so that the log can tell a Wi-Fi
     * that hiccupped from a camera that is away. Only on the way bound to the home network (N4a),
     * and only to the router on its link (N4). [number] is the attempt it follows, 0 for the
     * beginning of the outage; it goes with the task, so that a late answer (the worker is shared
     * with the search of F38) is written under the attempt it belongs to.
     */
    private fun checkGateway(number: Int) {
        val home = cameraRoutes.homeOfWay ?: return
        if (wayOfAttempt != WayKind.BOUND) return
        val run = runId
        val lines = outageLines
        worker.execute {
            val answer = outageSignals.gateway(home)
            handler.post {
                if (run != runId || !monitoring || !lines.router(number, answer)) return@post
                val moment = if (number == 0) "at the beginning of the outage" else "after attempt $number"
                DiagnosticLog.add(LOG_WATCHDOG, "router $moment: ${answer.words}")
            }
        }
    }

    /** The watchdog changed its state: an outage begins, reaches the alarm or ends. */
    private fun outageChanged(before: WatchdogSnapshot, after: WatchdogSnapshot) {
        val now = clock()
        if (after.state == WatchdogState.INTERRUPTED && before.state != WatchdogState.INTERRUPTED && outage == null) {
            outage = OutageRecord(after.outageSinceMs ?: now, now)
            outageLines = OutageLines()
            val sinceS = (now - (after.outageSinceMs ?: now)) / 1000
            // F22b, round 4 of the review of PR #302: a return whose data stopped again within the
            // detection time keeps the outage's clock; then this is no late detection.
            val kept = before.state == WatchdogState.CONNECTED && (after.interruptedSinceMs ?: now) < after.lastTransitionAtMs
            val began = if (kept) {
                "outage goes on, the return did not hold, it began $sinceS s ago with the last data, "
            } else {
                "outage began $sinceS s after the last data, "
            }
            DiagnosticLog.add(LOG_WATCHDOG, began + outageSignals.wifi(cameraRoutes.homeOfWay).words())
            checkGateway(0)
        }
        if (after.state == WatchdogState.ALARM) outage?.alarmCame()
        if (after.state == WatchdogState.CONNECTED) {
            connectedOnce = true
            attemptInOutage = false
            lastFailure = null
            val origin = lastOrigin.takeIf { originSession == sessionId }
            val restart = if (activeUrl.isEmpty()) RestartVerdict.UNKNOWN else restarts.connected(activeUrl, origin)
            val record = outage ?: return
            outage = null
            DiagnosticLog.add(LOG_WATCHDOG, record.summary(now, restart))
        }
    }

    /** F16: knocks at the camera during the wait of [delayMs] that just began, where they may. */
    private fun startKnocking(delayMs: Long) {
        val round = ++knockRound
        val now = clock()
        reconnectAtMs = now + delayMs
        val at = ReturnProbe.nextKnockAt(now, reconnectAtMs, outageForMs(now)) ?: return
        handler.postDelayed({ knock(round) }, at - now)
    }

    /** How long the outage under way has been seen, 0 without one. */
    private fun outageForMs(now: Long): Long = outage?.let { now - it.detectedAtMs } ?: 0L

    /**
     * One knock: a plain TCP connect to the RTSP port of the stream the attempt will go to, closed
     * at once without a byte sent. Its way is decided by the rule of the attempts ([knockRoute],
     * N4a) but kept nowhere; without a way, or on a way that checks a connection only after its
     * connect (through a VPN app), there is no knock ([ReturnProbe.knocksOn]). The next knock is
     * planned first, so that one whose kind of failure arrives late still knocks.
     */
    private fun knock(round: Int) {
        if (round != knockRound || !reconnectPending || !monitoring) return
        val now = clock()
        ReturnProbe.nextKnockAt(now, reconnectAtMs, outageForMs(now))?.let { at -> handler.postDelayed({ knock(round) }, at - now) }
        if (knocking || !ReturnProbe.knocks(lastFailure, isBroken(), pendingMove != null, attemptFromKnock)) return
        val url = wantedStream().first
        val host = PickedAddress.hostOf(url) ?: return
        val port = PickedAddress.portOf(url)
        knocking = true
        knocker.execute {
            val route = try {
                knockRoute(host)
            } catch (_: Exception) {
                null
            }
            val vpn = route?.kind == WayKind.THROUGH_VPN || route?.kind == WayKind.THROUGH_VPN_OVER_MOBILE_DATA
            if (route == null || !ReturnProbe.knocksOn(hasWay = true, checksAfterConnect = route.checksAfterConnect || vpn)) {
                handler.post {
                    knocking = false
                    // No way, or one a knock must not go: no knock in this wait, nothing was sent.
                    if (round == knockRound) knockRound++
                }
                return@execute
            }
            val error = try {
                TimedSocketFactory(ReturnProbe.TIMEOUT_MS, network = { route }).createSocket(host, port).close()
                null
            } catch (e: Exception) {
                e
            }
            handler.post {
                knocking = false
                // Sent, so counted, also when its wait ended while it ran.
                outage?.knocked()
                knocked(round, error)
            }
        }
    }

    private fun knocked(round: Int, error: Exception?) {
        if (round != knockRound || !reconnectPending || !monitoring) return
        if (error != null) {
            // No way to the camera: nothing was sent, and no knock in this wait sends anything.
            if (FailureKind.of(error) == FailureKind.NO_WAY) knockRound++
            return
        }
        DiagnosticLog.add(LOG_WATCHDOG, "the camera answers again, attempt $attempt now instead of in ${(reconnectAtMs - clock() + 500) / 1000} s")
        // The attempt that waited, with its number: the count and its waits go on as they were.
        // Its own wait, should it fail, has no knocks.
        knockStarted = true
        handler.removeCallbacks(reconnect)
        reconnect.run()
        knockStarted = false
    }

    /** Issue #316: watches the stops of the player for a wedge of the playback in this process. */
    private val wedge = PlaybackWedge { SystemClock.elapsedRealtime() }

    /** Issue #316: the wedge that waits now was written to the log; once. */
    private var wedgeLogged = false

    /** Issue #316: the long wait behind a connect that runs now was written to the log; once. */
    private var connectWaitLogged = false

    /**
     * Issue #316 (decision of 23.12.2026): playback wedged in the process ([PlaybackWedge]): a stop
     * of the player has waited 10 s for the playback thread, outside a connect to the camera, with
     * no sound since. Nothing in the process brings it back, so the app ends its process, and
     * Android starts the service again, which resumes monitoring as after any death (F41): the
     * outage that runs keeps its clock (the marker holds it), and the loop of F41 bounds it (the
     * end is noted as a crash, [CrashNote.noteEndOfProcess]; after the third in a row the alarm
     * "monitoring ended" sounds instead).
     *
     * Only when [PlaybackWedge.mayEndProcess] says so: once the alarm of the outage sounded and was
     * acknowledged. The wedged process sounds the alarm on time (it needs no player), so the alarm
     * never depends on a restart by Android; the new process sounds it again at once (F41: the
     * outage keeps its clock) and can bring back a camera that is there. Until then the app waits
     * and looks again at every tick.
     */
    private fun endProcessIfWedged() {
        if (!monitoring) return
        wedge.tick()
        val behindConnectMs = wedge.behindConnectMs() ?: 0
        if (behindConnectMs < PlaybackWedge.WEDGED_AFTER_MS) {
            connectWaitLogged = false
        } else if (!connectWaitLogged) {
            connectWaitLogged = true
            DiagnosticLog.add(LOG_TAG, "a stop of the player waits ${behindConnectMs / 1000} s behind a connect to the camera, no wedge")
        }
        if (!wedge.wedged()) {
            wedgeLogged = false
            return
        }
        if (!wedgeLogged) {
            wedgeLogged = true
            DiagnosticLog.add(LOG_TAG, "playback wedged: a stop of the player not carried out for ${(wedge.waitingMs() ?: 0) / 1000} s, no sound since")
            // S1: should monitoring end without an alarm (a failed start, a stop), the process
            // ends once the app is left; while monitoring runs, nothing happens there.
            WedgedProcess.watch(this, wedge)
        }
        if (!PlaybackWedge.mayEndProcess(watchdog.snapshot)) return
        val now = clock()
        DiagnosticLog.add(LOG_TAG, "the app ends its process to resume monitoring in a new one (playback wedged)")
        // F41: what the next process needs, on the disk before the end. The outage and its clock
        // are there already (feed); the last sign of life and the note are written now. The log
        // itself stays in memory and dies with the process, as the privacy policy says (N4).
        marker.lastHeartbeat(now)
        CrashNote.noteEndOfProcess(this, WEDGE_NOTE, now)
        // M1: the one trace on the screen should Android not start the service again; the
        // service's own notification goes with the process, this one stays.
        RestartingNotice.post(this)
        val forTests = if (debuggable()) processEndForTests else null
        if (forTests != null) {
            // What the process saw dies with it.
            WedgedProcess.forget()
            endAsIfDeadForTests()
            forTests()
            return
        }
        // SIGKILL, as `kill -9`: nothing more runs in this process, not the wedged release of the
        // player either. Android sees a death, not a crash, and starts the sticky service again.
        Process.killProcess(Process.myPid())
    }

    /**
     * Debug builds: the tests cannot let the process die under them. What a death leaves behind
     * stays (marker, note, outage); the service ends without touching it, as the dead one would
     * have, and the test then starts it the way Android's restart does.
     */
    private fun endAsIfDeadForTests() {
        monitoring = false
        stopWatching()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopUnlessStartedAgain()
    }

    /**
     * An attempt that produced no audio within a few seconds counts as failed, error or not. One
     * whose camera has described its stream (the session is set up, F19) gets longer, because a
     * camera may need several seconds from PLAY to its first sound: at the start, after a change
     * of mode and on a return alike (review item 3). See [AttemptTime.longestMs] for the bound.
     * Only until the first sound of the session: one that played and went silent counts from its
     * last sound, however young it is ([AttemptTime.boundMs]), or from its last packet once its data
     * stopped for the detection time ([lastSignOfLifeMs], issue #301). Issue #179: sound the player only
     * buffers, while it waits for the first key frame, does not end that wait.
     */
    private fun reconnectIfStuck() {
        if (!monitoring || !isBroken() || reconnectPending || sessionId == fellBackFromSession) return
        val now = clock()
        if (now - maxOf(lastAttemptAtMs, lastSignOfLifeMs()) < AttemptTime.USUAL_MS) return
        val soundArrived = levelMeter.session == sessionId && levelMeter.sessionBuffers > 0
        val bound = AttemptTime.boundMs(sessionReady, soundArrived, sessionPlayed, sessionDataFlowing(), settings.gracePeriodSeconds)
        if (now - lastAttemptAtMs < bound) return
        attemptFailed(if (sessionReady) FailureKind.NO_SOUND else FailureKind.NO_DESCRIPTION)
        // F18b: the attempt ran out without sound; on the background stream that may be the stream's fault.
        if (backgroundStreamFailed(if (sessionReady) AttemptFailure.NO_SOUND else AttemptFailure.NO_ANSWER)) return
        scheduleReconnect()
    }

    /**
     * Review of PR #302 (issue #301): the last sound, unless the data of the session stopped for
     * the detection time; then the last packet. The sound the player still holds of a connection
     * that is gone does not put the next attempt off ([AttemptTime.lastSignOfLifeMs]).
     */
    private fun lastSignOfLifeMs(): Long =
        AttemptTime.lastSignOfLifeMs(lastAudioAtMs, lastSessionDataAtMs, clock(), settings.detectionTimeSeconds * 1000L)

    /** Issue #179: data of the current session arrived within the usual time of an attempt; it is not dead. */
    private fun sessionDataFlowing(): Boolean = lastSessionDataAtMs > 0 && clock() - lastSessionDataAtMs < AttemptTime.USUAL_MS

    /**
     * Retrying cannot fix these; the camera answers, but refuses (F22a), or its certificate or TLS
     * is refused (F4b). The attempts go on all the same: a camera whose remembered certificate
     * comes back works again; until then the cause stays and the alarm comes.
     */
    private fun rejectReason(error: Throwable): RejectReason? =
        RejectReason.ofTls(error) ?: RejectReason.AUTHENTICATION_FAILED.takeIf {
            RtspAnswers.refusedLogin(generateSequence(error) { it.cause }.map { it.message })
        }

    /** F4b: one line when the TLS of the run is set up, and again only when it changes. No certificate data but a short fingerprint. */
    private fun tlsSecured(peer: TlsPeer) {
        if (!monitoring) return
        val words = peer.protocol + ", certificate " +
            if (peer.trustedBySystem) "trusted by Android" else "remembered ${CertificateFingerprint.short(peer.fingerprint)}"
        if (words == tlsInLog) return
        tlsInLog = words
        DiagnosticLog.add(LOG_TAG, "encrypted connection: $words")
    }

    private fun localNetworkPermissionMissing(): Boolean =
        Build.VERSION.SDK_INT >= SDK_LOCAL_NETWORK &&
            checkSelfPermission(PERMISSION_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED

    /**
     * Prototype: writes the received data rate into the log, so that a log alone answers P1.
     * In the compact log there is one line per minute with average, range, rebuffers and battery.
     */
    private val rateLogger = object : Runnable {
        override fun run() {
            val now = TrafficStats.getUidRxBytes(Process.myUid())
            val kbit = (now - lastRxBytes) * 8 / 1000 / RATE_LOG_SECONDS
            lastRxBytes = now
            if (DiagnosticLog.verbose) {
                DiagnosticLog.add(LOG_TAG, "receiving $kbit kbit/s, playback state ${player.playbackState}", detail = true)
            }
            minuteRates += kbit
            if (minuteRates.size >= 60 / RATE_LOG_SECONDS) {
                DiagnosticLog.add(
                    LOG_TAG,
                    "1 min: ${minuteRates.average().toLong()} kbit/s (${minuteRates.min()} to ${minuteRates.max()}), " +
                        "rebuffers $rebuffers, state ${player.playbackState}, battery ${batteryPercent()} %, " +
                        "${takeVideoFrames()}, " + takePictures() + audioSummary(),
                )
                minuteRates.clear()
                rebuffers = 0
            }
            handler.postDelayed(this, RATE_LOG_SECONDS * 1000L)
        }
    }

    /**
     * F11a: the pictures taken since the last minute line, said only while the picture is on; once
     * it failed, why and since when, in every line, so that a log that lost the line of the failure
     * still tells.
     */
    private fun takePictures(): String {
        if (!pictureOn) return ""
        pictureOffReason?.let { return "pictures off since $it, " }
        val tap = frameTap
        val frames = tap?.framesSeen?.get() ?: 0
        val surface = if (tap == null) "" else " (picture surface ${tap.width}x${tap.height}, ${frames - framesAtLastMinute} frames)"
        framesAtLastMinute = frames
        return "pictures $picturesInPeriod$surface, ".also { picturesInPeriod = 0 }
    }

    /** The frames of the picture surface at the last minute line. */
    private var framesAtLastMinute = 0

    private fun audioSummary(): String {
        val audio = levelMeter.takeSummary()
        return if (audio.buffers == 0) {
            "no audio decoded"
        } else {
            "audio ${audio.averageDbfs} dBFS (${audio.minDbfs} to ${audio.maxDbfs}), " +
                "samples ${audio.lowestSample} to ${audio.highestSample}, constant ${audio.constantPercent} %"
        }
    }

    private fun batteryPercent(): Int = BatteryReader.read(this).percent ?: -1

    override fun onCreate() {
        super.onCreate()
        // F43: a crash leaves one line behind for the service that Android starts again.
        CrashNote.install(this)
        DiagnosticLog.captureMedia3()
        // N1: no run belongs to this new service yet; a notification about a mode is left over.
        cancelDndNotice()
        // N4, issue #142: also when Android starts the service without the app: no old shared log stays.
        val appContext = applicationContext
        Thread { runCatching { LogExport.deleteLeftOver(appContext) } }.start()
        alarmPlayer = AlarmPlayer(this).apply {
            // Decision of 22.12.2026 (issue #261): the alarm screen says when its tone does not play.
            // So do the home screen, the test alarm in the setup and the settings (they read the
            // flag), and the alarm notification, which gets the line or loses it here.
            onToneMissing = { missing ->
                MonitorMode.alarmToneMissing = missing
                alarmNotificationToneChanged()
            }
        }
        MonitorMode.alarmToneMissing = false
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "napreceiver:monitor")
            .apply { setReferenceCounted(false) }
        // F5, issue #280 (step B of #179): a new session starts on its sound, without waiting until
        // the picture has buffered as well; see SoundFirstLoadControl.
        val loadControl = SoundFirstLoadControl(
            DefaultLoadControl.Builder()
                // Live stream: start quickly and keep little buffered (N3). After a rebuffer the
                // player goes on as soon as its renderers are ready, without waiting for buffered
                // media (issue #290): Media3 counts the buffer as the minimum over all tracks, and
                // its H.264/H.265 readers ignore the rtptime of RTP-Info while the sound readers use
                // it, so when the timestamp of a session's first sound packet is later than the
                // announced rtptime (first packets lost, or an imprecise rtptime; a packet that
                // merely arrives late carries the announced time), the picture's timeline lags the
                // sound's by the difference. The buffer then never reached the half second, and a
                // short stall of the stream became an outage while the sound kept arriving. The
                // sound decides (F11a). SoundFirstLoadControl relies on this 0: it hands every
                // rebuffer to this rule, and a session without a picture (none buffered) would
                // otherwise never end its first rebuffer (review of PR #304, finding 1).
                .setBufferDurationsMs(1_000, 3_000, 250, 0)
                .build(),
            startedWithoutPicture = { bufferedMs ->
                DiagnosticLog.add(LOG_TAG, "the session starts on its sound, without the picture's buffer (buffered $bufferedMs ms over every track)")
            },
        )
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
            .build()
        // The level meter taps the decoded audio on its way to the speaker (F30).
        var audioSink: AudioSink? = null
        val renderersFactory = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink = DecodedOnlyAudioSink(
                DefaultAudioSink.Builder(context)
                    .setAudioProcessors(arrayOf(TeeAudioProcessor(levelMeter)))
                    .build(),
            ).let { sink ->
                if (!debuggable()) {
                    sink
                } else {
                    // Issue #312, review of PR #364: a sink that says it still has sound to play,
                    // as Media3's own does while its output runs dry; the audio renderer stays ready.
                    object : ForwardingAudioSink(sink) {
                        override fun hasPendingData(): Boolean = soundSinkPendingForTests || super.hasPendingData()
                    }
                }
            }.also { audioSink = it }

            // The video decoder can be switched off in the background, see GatedVideoRenderer.
            override fun buildVideoRenderers(
                context: Context,
                extensionRendererMode: Int,
                mediaCodecSelector: MediaCodecSelector,
                enableDecoderFallback: Boolean,
                eventHandler: Handler,
                eventListener: VideoRendererEventListener,
                allowedVideoJoiningTimeMs: Long,
                out: ArrayList<Renderer>,
            ) {
                // Debug builds: tests make the setup of a new video decoder fail, or take long, as a
                // real one can.
                val adapters = if (debuggable()) {
                    val real = codecAdapterFactory
                    MediaCodecAdapter.Factory { configuration ->
                        val startedAt = SystemClock.elapsedRealtime()
                        val delayMs = videoDecoderSetupDelayForTestsMs
                        if (newVideoDecoderFailsForTests) {
                            delayMs?.let { SystemClock.sleep(it) }
                            throw IOException("a new video decoder refused for tests")
                        }
                        real.createAdapter(configuration).also {
                            // The whole set-up takes this long, the decoder's own time included.
                            // Not below zero: a negative sleep throws, and the decoder would be lost unreleased.
                            delayMs?.let { SystemClock.sleep((it - (SystemClock.elapsedRealtime() - startedAt)).coerceAtLeast(0)) }
                        }
                    }
                } else {
                    codecAdapterFactory
                }
                // Issue #180: set up off the playback thread, which feeds the sound.
                val setup = OffThreadCodecFactory(
                    adapters,
                    log = { line -> DiagnosticLog.add(LOG_TAG, line) },
                    detailLog = { line -> DiagnosticLog.add(LOG_TAG, line, detail = true) },
                    releaseDelayForTests = { if (debuggable()) videoDecoderReleaseDelayForTestsMs else null },
                )
                // Issue #323: the same decoders as the camera check; in debug builds tests may take
                // every decoder away from the picture, as on a phone that has none for its format.
                val selector = PictureDecoders.selector(debuggable(), mediaCodecSelector)
                val builder = MediaCodecVideoRenderer.Builder(context)
                    .setCodecAdapterFactory(setup)
                    .setMediaCodecSelector(selector)
                    // Issue #180: no fallback to another decoder. A set-up that goes on off the
                    // playback thread tells Media3 "not yet" by failing (OffThreadCodecFactory);
                    // with a fallback Media3 would try the next decoder at once, on this thread.
                    .setEnableDecoderFallback(false)
                    .setEventHandler(eventHandler)
                    .setEventListener(eventListener)
                    .setAllowedJoiningTimeMs(allowedVideoJoiningTimeMs)
                    .setMaxDroppedFramesToNotify(MAX_DROPPED_VIDEO_FRAMES_TO_NOTIFY)
                // F11a: what the renderer says about the picture surface reaches the main thread by a post only.
                val renderer = GatedVideoRenderer(
                    builder,
                    decodingWanted = { decodeVideo },
                    tapFailed = { reason -> handler.post { if (monitoring) pictureFailed(reason) } },
                    // F5a: from the playback thread; the log takes lines from any thread.
                    log = { line -> DiagnosticLog.add(LOG_TAG, line) },
                    detailLog = { line -> DiagnosticLog.add(LOG_TAG, line, detail = true) },
                    failingChanged = { failing -> MonitorMode.videoDecoderFailing = failing },
                    pictureOldChanged = { old -> MonitorMode.pictureOld = old },
                    // F5b: a renewal goes unnoticed; its first key frame replaces the last picture,
                    // which stays until then instead of "no picture yet".
                    pictureAwaitedChanged = { awaited -> MonitorMode.pictureAwaited = awaited && !renewalKeepsPicture },
                    codecSetup = setup,
                    hooks = if (debuggable()) {
                        GatedVideoRenderer.TestHooks(
                            failDecoder = {
                                failVideoDecoderForTests.also { if (it) failVideoDecoderForTests = false } ||
                                    videoDecoderKeepsFailingForTests
                            },
                            notReady = { videoNotReadyForTests },
                            withholdFrames = { videoWithholdsFramesForTests },
                            holdPlayer = { videoHoldsPlayerForTests },
                        )
                    } else {
                        GatedVideoRenderer.TestHooks()
                    },
                )
                videoCodecs = setup
                if (debuggable()) mostDecoderWaitsForTests = setup::mostWaitsMs
                videoRenderer = renderer
                out.add(renderer)
            }
        }
        player = ExoPlayer.Builder(this, renderersFactory)
            // Decision 5: RTP always over TCP (interleaved); UDP is not offered (E23, #67).
            .setMediaSourceFactory(
                rtspSources
                    .setForceUseRtpTcp(true)
                    .setTimeoutMs(RTP_TIMEOUT_MS)
                    // Prototype: log the RTSP exchange so that SETUP requests can be inspected (P1).
                    .setDebugLoggingEnabled(true),
            )
            .setLoadControl(loadControl)
            // N6: keep WLAN and CPU awake while monitoring.
            .setWakeMode(C.WAKE_MODE_NETWORK)
            // F33: other apps must never stop the monitor, so no automatic audio focus handling.
            .setAudioAttributes(audioAttributes, false)
            // Issue #312, F19a: Media3's own judgement of a stuck player is off, because it takes a
            // quiet camera for one: a player that is ready and whose position stands still for 10 s
            // (30 s on an emulator), or that buffers for 10 min without a change, or that plays a
            // minute past a length the camera announced, gets an error, and the error is an outage
            // with its alarm. What it was for, the app judges itself: sound that arrives and is not
            // played, and a playback thread that stands still (HeldSound), no sound for G.711 and
            // AAC, and no data. The fourth limit (playback suppressed for 10 min) stays: nothing
            // suppresses this player, and a quiet camera does not either.
            .apply {
                if (!Faults.libraryStuckDetector) {
                    setStuckPlayingDetectionTimeoutMs(Int.MAX_VALUE)
                    setStuckBufferingDetectionTimeoutMs(Int.MAX_VALUE)
                    setStuckPlayingNotEndingTimeoutMs(Int.MAX_VALUE)
                }
            }
            .build()
        // Debug builds only: the probe of the player's own position (does nothing in release).
        PlayerProbe.attach(player, audioSink) { levelMeter.sessionSoundMs() }
        // F11a, detailed log: where the first frame of each new decoder or output went.
        player.addAnalyticsListener(
            object : AnalyticsListener {
                override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
                    if (!monitoring) return
                    if (!firstFrame.rendered(renderTimeMs, clock())) return
                    val where = if (lastFrameTap?.owns(output) == true) "the picture surface" else "the screen"
                    DiagnosticLog.add(LOG_TAG, "first video frame on $where")
                }

                // Detailed log: which renderer holds the player when it waits (a wait is an audible gap).
                override fun onRendererReadyChanged(
                    eventTime: AnalyticsListener.EventTime,
                    rendererIndex: Int,
                    rendererTrackType: Int,
                    isRendererReady: Boolean,
                ) {
                    if (!monitoring) return
                    val renderer = when (rendererTrackType) {
                        C.TRACK_TYPE_AUDIO -> "audio"
                        C.TRACK_TYPE_VIDEO -> "video"
                        else -> return
                    }
                    if (isRendererReady && rendererTrackType == C.TRACK_TYPE_AUDIO && audioReadyAtMs == 0L) audioReadyAtMs = clock()
                    if (isRendererReady && rendererTrackType == C.TRACK_TYPE_VIDEO && videoReadyAtMs == 0L) videoReadyAtMs = clock()
                    DiagnosticLog.add(LOG_TAG, "$renderer renderer ${if (isRendererReady) "ready" else "not ready"}", detail = true)
                }

                // Detailed log: the sound output ran dry, a gap of its own or the cause of a wait.
                override fun onAudioUnderrun(
                    eventTime: AnalyticsListener.EventTime,
                    bufferSize: Int,
                    bufferSizeMs: Long,
                    elapsedSinceLastFeedMs: Long,
                ) {
                    if (!monitoring) return
                    DiagnosticLog.add(
                        LOG_TAG,
                        "sound output ran dry (buffer $bufferSizeMs ms, last fed $elapsedSinceLastFeedMs ms before)",
                        detail = true,
                    )
                }
            },
        )
        player.addListener(
            object : Player.Listener {
                override fun onVolumeChanged(volume: Float) {
                    // The app mutes through the media session, the card through the service.
                    updateButtons()
                    if (monitoring) showState(watchdog.snapshot)
                }

                // Issue #179: "connected" only once the player played in the attempt. A muted player plays.
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (!monitoring || !isPlaying) return
                    sessionPlays()
                    feed(WatchdogEvent.PlaybackStarted)
                }

                override fun onPlayerError(error: PlaybackException) {
                    DiagnosticLog.add(LOG_TAG, "player error ${error.errorCodeName}", error)
                    // F18b: whether the camera had described the stream of this attempt.
                    val described = sessionReady
                    sessionReady = false
                    sessionAlive = false
                    if (!monitoring) return
                    // F18b: this session already gave way to the main stream.
                    if (sessionId == fellBackFromSession) return
                    // F11a: an error of the video decoder in the background, which runs there only
                    // for the picture, should never get here (GatedVideoRenderer keeps it from the
                    // player). If one does, the picture is not tried again in this run, and the
                    // decoder goes off. A picture under way ends. The reconnect below runs as always.
                    if (pictureOn) pictureTaker.abort()
                    if (pictureOn && !MonitorMode.foreground && isVideoRendererError(error)) {
                        pictureFailed("error of the video decoder in the background", threatensSound = true)
                    }
                    val reason = rejectReason(error)
                    val status = refusedStatus(error)
                    // F4b: the certificate the camera showed, shortened; never more of it.
                    error.tlsProblem()?.let { problem ->
                        val shown = error.refusedCertificate()?.let { ", shown ${CertificateFingerprint.short(it)}" }.orEmpty()
                        val kept = if (certificate.isEmpty()) "none remembered" else "remembered ${CertificateFingerprint.short(certificate)}"
                        DiagnosticLog.add(LOG_TAG, "TLS: ${problem.words}$shown, $kept")
                    }
                    val loginRefused = reason == RejectReason.AUTHENTICATION_FAILED
                    attemptFailed(FailureKind.of(error, status, loginRefused), status ?: 401.takeIf { loginRefused })
                    // F38: whatever refuses at a new address is not the camera. Back at once,
                    // and the refusal does not count against the camera itself.
                    val move = pendingMove
                    if (reason != null && move != null) {
                        revertMove(move)
                        return
                    }
                    // F18b: a background stream that fails by itself gives way to the main stream.
                    val failure = when {
                        // F4b: a refused certificate is no fault of one stream either: no fallback,
                        // the cause stays and the alarm comes.
                        reason != null -> AttemptFailure.LOGIN_REFUSED
                        error.homeNetworkMissing() || error.vpnBlocksHomeNetwork() || error.vpnWithoutNameServer() ->
                            AttemptFailure.NO_WAY
                        error.cameraUnreachable() -> AttemptFailure.NO_ANSWER
                        else -> refusedStatus(error)?.let { AttemptFailure.ofRefusal(it) }
                            ?: if (described) AttemptFailure.UNREADABLE else AttemptFailure.NO_ANSWER
                    }
                    if (backgroundStreamFailed(failure)) return
                    // N4a: no Wi-Fi and no cable, so the camera was not even tried: the network
                    // is lost (F21), with the clock of the outage as it is.
                    // F16: the camera did not answer the connect within its time limit, refused it
                    // or has no route to it, at one of its addresses at least. That is the attempt
                    // getting no answer, which the watchdog sees by itself: as "the camera does
                    // not answer", whether the attempt or the detection time ends first. It is
                    // told only that this attempt got no answer, so that "sends no sound" of an
                    // earlier one does not stay (D4).
                    when {
                        reason != null -> feed(WatchdogEvent.StreamRejected(reason))
                        error.homeNetworkMissing() -> feed(WatchdogEvent.NetworkLost)
                        error.vpnBlocksHomeNetwork() -> feed(WatchdogEvent.VpnBlocksHomeNetwork)
                        error.vpnWithoutNameServer() -> feed(WatchdogEvent.VpnWithoutNameServer)
                        error.cameraUnreachable() -> feed(WatchdogEvent.AttemptUnanswered)
                        else -> feed(WatchdogEvent.PlayerError)
                    }
                    // After an error the player stands still, so the next attempt is ours (F16).
                    scheduleReconnect()
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    // A return to buffering after playback had started is an audible dropout.
                    val rebuffer = playbackState == Player.STATE_BUFFERING && everReady
                    if (rebuffer) {
                        rebuffers++
                        rebuffersTotal++
                        waitedWhileCatchingUp()
                    }
                    val routine = rebuffer || (playbackState == Player.STATE_READY && everReady)
                    if (playbackState == Player.STATE_READY) {
                        everReady = true
                        if (monitoring) learnDeviceId()
                    }
                    if (playbackState == Player.STATE_IDLE) everReady = false
                    // F11a, second line of defence: a wait the video causes in the background, or
                    // one that goes on while the data comes in, ends the picture at once.
                    if (rebuffer && monitoring && pictureOn) checkPictureWait()
                    DiagnosticLog.add(LOG_TAG, "playback state $playbackState", detail = routine)
                    // Detailed log: what the player had at hand when it began to wait.
                    if (rebuffer) DiagnosticLog.add(LOG_TAG, "at the wait: ${player.totalBufferedDuration} ms buffered", detail = true)
                    // Review item 6: a live stream that ended has no session any more. Treated
                    // like an error, at once, instead of waiting for the watchdog.
                    if (playbackState == Player.STATE_ENDED) sessionEnded(sessionId, "the stream ended")
                }

                override fun onTracksChanged(tracks: Tracks) {
                    val summary = tracks.groups.joinToString { group ->
                        "${group.getTrackFormat(0).sampleMimeType} selected=${group.isSelected} playable=${group.isSupported(true)}"
                    }
                    DiagnosticLog.add(LOG_TAG, "tracks: $summary")
                    // F19: the camera described its stream; see sessionReady.
                    if (!tracks.groups.isEmpty()) sessionReady = true
                    // F5b: the fastest clock decides when the session is renewed.
                    renewal?.tracks(rtpClocks(tracks))
                    // F8, issue #323: no picture track this phone can play, so no picture can come:
                    // none at all, or one in a format no decoder of the phone takes, which Media3
                    // then leaves unselected and no decoder is ever tried. A format a decoder takes
                    // beyond its stated capabilities is tried (exceeding is allowed), and a decoder
                    // that fails then keeps the words of F5a. The camera check judges the same way
                    // (ConnectionTester.read). Between two sessions the tracks are empty: the last
                    // word stays until the next session's.
                    if (!tracks.groups.isEmpty()) {
                        val noPicture = monitoring && !activeAudioOnly &&
                            tracks.groups.none { it.type == C.TRACK_TYPE_VIDEO && it.isSupported(/* allowExceedsCapabilities = */ true) }
                        // Issue #356: told apart, a picture track described but no decoder for it.
                        MonitorMode.pictureUnplayable = noPicture && tracks.groups.any { it.type == C.TRACK_TYPE_VIDEO }
                        MonitorMode.noPictureTrack = noPicture
                    }
                    if (!monitoring || tracks.groups.isEmpty()) return
                    val audio = tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_AUDIO }
                    val move = pendingMove
                    if (audio == null && move != null) {
                        // F38: a device without sound is not the camera.
                        revertMove(move)
                    } else if (audio == null) {
                        // F18b: a background stream without sound says nothing about the main stream.
                        if (sessionId != fellBackFromSession && !backgroundStreamFailed(AttemptFailure.NO_AUDIO_TRACK)) {
                            feed(WatchdogEvent.StreamRejected(RejectReason.NO_AUDIO_TRACK))
                        }
                    } else {
                        // G.711 sends during silence too, and AAC counts the same (issue #261), so
                        // missing audio alone is an outage for them (F19); others keep F19a.
                        val continuous = SoundFormats.sentContinuously(audio.getTrackFormat(0).sampleMimeType)
                        continuousSound = continuous
                        feed(WatchdogEvent.AudioFormatDetected(continuous))
                    }
                }
            },
        )
        pictureTaker = PictureTaker(
            handler = handler,
            session = { sessionId },
            decoderRestarts = { (videoRenderer as? GatedVideoRenderer)?.restarts?.get() ?: 0 },
            onPicture = ::pictureTaken,
            onFailure = ::pictureFailed,
        )
        sessionPlayer = SessionPlayer(player)
        // The app mutes through the session. It must come by here, or a call would undo it.
        sessionPlayer.onVolumeAsked = { volume -> askSound(on = volume > 0f) }
        session = MediaSession.Builder(this, sessionPlayer)
            .setCallback(sessionCallback)
            // F11a: a dropped picture must not come back late; see PictureBitmapLoader.
            .setBitmapLoader(bitmapLoader)
            .build()
        MonitorMode.listener = {
            handler.removeCallbacks(delayedMode)
            if (monitoring) {
                if (MonitorMode.foreground) {
                    // F11a: the app shows the live picture; the one of the notification goes at once.
                    if (pictureOn) {
                        pictureTaker.abort()
                        showState(watchdog.snapshot)
                    }
                    // The picture surface goes back between the two sessions (connect).
                    updateVideoDecoding(pushTap = false)
                    applyMode()
                    pushFrameTap()
                    // F5a, issue #180: a video decoder that rests is tried at once, after the tap went.
                    videoRenderer?.let {
                        player.createMessage(it).setType(GatedVideoRenderer.MSG_RETRY_IF_OFF).send()
                    }
                } else {
                    val delayMs = (if (debuggable()) backgroundDelayForTestsMs else null) ?: BACKGROUND_DELAY_MS
                    handler.postDelayed(delayedMode, delayMs)
                }
            }
        }
        // The alarm has a channel of its own, apart from the notices (issue #93).
        NotificationChannels.ensure(this)
    }

    /** Issue #230: a language chosen for the app while it monitors names the channels anew. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        NotificationChannels.followLanguage(this)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    /** The id of the last start Android handed over; see [stopUnlessStartedAgain]. */
    private var lastStartId = 0

    /**
     * Ends the service unless Android has handed over a start since the last one handled here.
     * Such a start, for example a tap on "start" while a failed start ends, reaches this instance
     * after the stop: a plain stopSelf() would end the service right after that start began
     * monitoring, with the marker saying it runs and nothing running. Android ignores the stop
     * if a newer start is on its way, and that start finds the service as it should.
     */
    private fun stopUnlessStartedAgain() {
        if (!stopSelfResult(lastStartId)) DiagnosticLog.add(LOG_TAG, "another start is on its way, the service stays")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        lastStartId = startId
        val action = intent?.action
        // F41: Android starts a sticky service again after its process died without an intent, or
        // hands over once more a command that was not finished when the process died
        // (START_FLAG_RETRY). A command of the app that finds monitoring off goes to the marker;
        // the old command itself is not carried out. Tests cannot let the process die under them;
        // they send what stands for the restart. The buttons of the plain notification count as
        // well: a "stop" or "confirm" handed over again after a death stops nothing, the run
        // resumes; a run that was stopped properly finds nothing to resume.
        // A test alarm sounds in this very process: nothing died, and its "acknowledge" ends the test.
        val restarted = !monitoring && endedAlarm == null && !testAlarm &&
            (action == null || action == ACTION_ACKNOWLEDGE || action == ACTION_MUTE ||
                action == ACTION_ASK_STOP || action == ACTION_CONFIRM || action == ACTION_CANCEL ||
                (action == ACTION_RESTARTED_FOR_TESTS && debuggable()))
        if (restarted) {
            resumeAfterDeath()
        } else {
            when (intent?.action) {
                ACTION_START -> intent.getStringExtra(EXTRA_URL)?.let { url ->
                    startMonitoring(
                        url,
                        intent.getStringExtra(EXTRA_BACKGROUND_URL).orEmpty(),
                        intent.getBooleanExtra(EXTRA_AUDIO_ONLY, false),
                        intent.getStringExtra(EXTRA_CAMERA_ID).orEmpty(),
                        intent.getStringExtra(EXTRA_DEVICE_ID).orEmpty(),
                    )
                }
                ACTION_STOP -> stopMonitoring()
                ACTION_ACKNOWLEDGE -> acknowledgeAlarm()
                ACTION_TEST_ALARM -> startTestAlarm()
                ACTION_ACKNOWLEDGE_TEST -> acknowledgeTestAlarm()
                ACTION_RESUME_AFTER_UPDATE -> resumeAfterUpdate()
                ACTION_MUTE -> toggleMute()
                // F11: the buttons of the plain notification ask and answer like those of the card.
                ACTION_ASK_STOP -> askOnCard(CardQuestion.STOP)
                ACTION_CONFIRM -> answerOnCard(confirmed = true)
                ACTION_CANCEL -> answerOnCard(confirmed = false)
            }
        }
        // F41: while monitoring runs, Android is asked to start the service again if the process
        // dies. Android keeps the value of the last command, so every command while monitoring
        // runs answers the same. Otherwise, as before, nothing is restarted.
        // The alarm that says monitoring ended is sticky as well: a process that dies under it is
        // started again, finds the same record and sounds it again. Acknowledging ends it.
        val result = if ((monitoring || endedAlarm != null) && !Faults.notSticky) START_STICKY else START_NOT_STICKY
        if (debuggable()) startResultForTests = result
        return result
    }

    /**
     * F41: the process died while monitoring was running, and Android started the service again.
     * Monitoring of the same camera resumes, with the settings as stored; the gap is told once the
     * stream is back, and if it was longer than the time after which an outage alarms, the alarm
     * sounds at once. A start by the user or a run of another start of the phone is left alone.
     * After too many deaths in a row, or without a camera to resume, monitoring stays off and the
     * alarm says so.
     */
    private fun resumeAfterDeath(afterUpdate: Boolean = false) {
        if (Faults.restartingNoticeFirst) RestartingNotice.cancel(this)
        decideAfterDeath(afterUpdate)
        // Issue #316: the restart the old process announced has come, and what was decided has been
        // said (a resumed run, or the alarm that monitoring ended). Not before: where no other
        // notice stands, the summary of the notices would go with this one, and the notice that
        // monitoring ended would have to bring a new one; so it takes over the one that stands,
        // which saves a post. Not in a `finally`: should the decision throw, the process dies, and
        // on a phone that does not start the service again this notice is the one trace.
        RestartingNotice.cancel(this)
    }

    private fun decideAfterDeath(afterUpdate: Boolean) {
        // A start of the user came first: nothing to resume.
        if (monitoring) return
        // The alarm that said monitoring ended was acknowledged; a second tap or a command handed
        // over again finds nothing to do. The hint on the home screen stays (F42).
        if (marker.endedAcknowledged) {
            DiagnosticLog.add(LOG_TAG, "started again after the end of monitoring was acknowledged: nothing to do")
            leaveFront()
            return
        }
        val now = clock()
        val bootCount = marker.bootCount()
        val record = marker.record()
        // Only a crash of the run that died counts, not one of the screens before it started.
        val crash = CrashNote.take(this)?.takeIf { it.bootCount == bootCount && it.atMs in record.heartbeatMs..now }
        // Issue #98: an update ended the process, not the crash.
        val decision = ResumePolicy.decide(record, bootCount, now, crash?.atMs, afterUpdate = afterUpdate)
        DiagnosticLog.add(
            LOG_TAG,
            (if (afterUpdate) "started after an update of the app: " else "started again by Android after the process ended: ") +
                decision.logName + (crash?.let { ", last crash: ${it.line}" } ?: ""),
        )
        // The notices say "after an error in the app" only for a crash the app noted itself.
        val afterError = crash != null && !afterUpdate
        resumedAfterUpdate = afterUpdate
        // Issue #98: a run silent for longer than an update takes had ended before it.
        resumedEndedBeforeUpdate = afterUpdate && ResumePolicy.endedBeforeUpdate(record, now)
        when (decision) {
            // Nothing that was running belongs here: the restart has no job.
            ResumeDecision.NotRunning, ResumeDecision.OtherBoot -> leaveFront()
            is ResumeDecision.GiveUp -> {
                marker.counted(decision.deathsInRow, decision.crashesInRow, now)
                DiagnosticLog.add(
                    LOG_TAG,
                    "process ended ${decision.deathsInRow} times in a row soon after a start " +
                        "(${decision.crashesInRow} after a crash), monitoring stays off",
                )
                // The record was over the limit before this death: the process died again while the
                // alarm said that monitoring ended, perhaps through that alarm. The notice rings by
                // itself from the start, in case it happens once more.
                val again = record.crashesInRow >= ResumePolicy.MAX_CRASHES_IN_ROW ||
                    record.deathsInRow >= ResumePolicy.MAX_DEATHS_IN_ROW
                soundEndedAlarm(Interruption.Ended.REPEATED, afterError, ringFirst = afterError && again)
            }
            is ResumeDecision.Resume -> {
                // On the disk before anything is tried that could end the process again.
                marker.counted(decision.deathsInRow, decision.crashesInRow, now)
                resume(decision, afterError)
            }
        }
    }

    private fun resume(decision: ResumeDecision.Resume, afterError: Boolean) {
        val camera = marker.cameraId.takeIf { it.isNotEmpty() }?.let { id ->
            runCatching { CameraStore(this).get(id) }
                .onFailure { DiagnosticLog.add(LOG_TAG, "camera not read for resuming: ${it.javaClass.simpleName}") }
                .getOrNull()
        }
        if (camera == null || camera.problems().isNotEmpty()) {
            DiagnosticLog.add(LOG_TAG, "no stored camera to resume")
            soundEndedAlarm(Interruption.Ended.NOT_RESUMED, afterError)
            return
        }
        // What the card says once the resumed run has begun, in an outage of the interruption.
        val inFront = goInFrontOngoing(getString(R.string.card_interrupted), getString(R.string.cause_monitoring_interrupted))
        if (!inFront) {
            Interruption.notifyEnded(
                this,
                Interruption.Ended.NOT_RESUMED,
                afterError,
                ringing = true,
                afterUpdate = resumedAfterUpdate,
                endedBeforeUpdate = resumedEndedBeforeUpdate,
            )
            // The alarm notification of the process that died: nothing sounds any more, and its
            // "acknowledge" would resume monitoring. After the notice that rings, never before it.
            NotificationChannels.cancel(this, NOTIFICATION_ALARM)
            stopUnlessStartedAgain()
            return
        }
        // The alarm notification of the process that died would stay next to "receiving sound". As
        // early as possible: an alarm that is due at once waits until it is gone (postAlarm).
        NotificationChannels.cancel(this, NOTIFICATION_ALARM)
        oldAlarmCancelled = true
        DiagnosticLog.add(LOG_TAG, "resuming monitoring after ${decision.gapMs / 1000} s without it")
        // Issue #250, F1a: the camera of the run becomes the chosen one again, should another have
        // been chosen in the gap before Android restarted the service.
        runCatching { CameraStore(this).selectedId = camera.id }
        MonitorMode.storedCameraVersion++
        resumedAfterError = afterError
        startMonitoring(
            camera.mainStreamUrl,
            camera.backgroundStreamUrl,
            camera.settings.audioOnlyInBackground,
            camera.id,
            camera.settings.deviceId.orEmpty(),
            resume = decision,
        )
    }

    /**
     * Android lets a sticky service that was in front go in front again after its restart. If it
     * does not on some phone, the caller tells the user instead of running without being seen.
     */
    private fun goInFront(id: Int, notification: Notification): Boolean {
        val result = runCatching {
            if (debuggable() && refuseForegroundForTests) throw IllegalStateException("refused for tests")
            startForeground(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        }
        result.exceptionOrNull()?.let { DiagnosticLog.add(LOG_TAG, "not allowed to go in front: ${it.javaClass.simpleName}") }
        return result.isSuccess
    }

    /** [goInFront] with the ongoing notification, which counts for its pace (see [writeOngoing]). */
    private fun goInFrontOngoing(title: String, text: String): Boolean {
        val content = ongoingContent(title, text, picture = null)
        val inFront = goInFront(NOTIFICATION_ID, buildNotification(content))
        if (inFront) wroteOngoingInFront(content)
        return inFront
    }

    /**
     * Ends the service when it has nothing to do. A service that the receiver of an update started
     * in front (issue #98) leaves the front first; stopping it alone would be a start in front that
     * never came, which Android punishes with the end of the process.
     */
    private fun leaveFront() {
        forgetPendingOngoing()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopUnlessStartedAgain()
    }

    /**
     * Issue #98: the app was replaced by an update while monitoring ran. Android ended the process
     * like a forced stop and does not start the service again by itself; the receiver of the update
     * did ([io.github.sanieldous.napreceiver.UpdateReceiver]). It was started to go in front, so it
     * goes in front first, whatever follows; then it resumes as after the death of the process,
     * with the gap since the last sign of life and an outage that was going on keeping its clock.
     */
    private fun resumeAfterUpdate() {
        // A start of the user came first, or the alarm that said monitoring ended sounds, or a
        // test alarm: the service stands in front already.
        if (monitoring || endedAlarm != null || testAlarm) return
        val inFront = goInFrontOngoing(getString(R.string.card_interrupted), getString(R.string.cause_monitoring_interrupted))
        if (!inFront) {
            Interruption.notifyEnded(
                this,
                Interruption.Ended.NOT_RESUMED,
                afterError = false,
                ringing = true,
                afterUpdate = true,
                endedBeforeUpdate = ResumePolicy.endedBeforeUpdate(marker.record(), clock()),
            )
            // As in [resume].
            NotificationChannels.cancel(this, NOTIFICATION_ALARM)
            stopUnlessStartedAgain()
            return
        }
        resumeAfterDeath(afterUpdate = true)
    }

    /** F41: why the alarm sounds that says monitoring could not be resumed; null while none does. */
    private var endedAlarm: Interruption.Ended? = null
    private var endedAfterError = false
    private var endedAfterUpdate = false
    private var endedBeforeUpdate = false

    /** F41: "runs again" is said at the first connection after a resume, and whether a crash caused the gap. */
    private var pendingResumeNotice = false

    /** F25, E1: the connection came back while the alarm went on; said again once it is acknowledged. */
    private var backNotice: String? = null
    private var resumedAfterError = false

    /** Issue #98: the run that resumes, or the alarm that it could not, follows an update of the app. */
    private var resumedAfterUpdate = false

    /** Issue #98: the run had ended long before the update; the update is not named as its cause. */
    private var resumedEndedBeforeUpdate = false

    /**
     * F41: monitoring could not be resumed and is off for the rest of the night unless somebody
     * notices. A notification alone could be swallowed by "do not disturb" or a silent phone, so
     * the real alarm sounds, without a stream, until the user acknowledges it. The notification
     * comes with it, without sound, and stays after the acknowledgement. Only if Android does not
     * let the service go in front, the notification is all that is left, and it rings by itself.
     *
     * Issue #370: the service tries to go in front first, and the notification is posted after
     * that, once, quiet or ringing. The gap this leaves: should the process die in the milliseconds
     * between going in front and that post, no notification stands until Android starts the
     * service again (until #370 the quiet one did; it did not ring either). After a crash under
     * this alarm (ringFirst) the notification rings from the start and is posted before the attempt.
     *
     * Issue #395: the alarm notification has an id of its own. A process that died under an alarm of
     * monitoring leaves that alarm's notification, and a post under the same id would be an update,
     * which opens no alarm screen (see [postAlarm]). It is cancelled *before* the service goes in
     * front: two notifications without a group are bundled by Android as soon as the second one is
     * posted (Android 13 to 16; the 3 s of Android 16 are for members of a group), and Android 16
     * makes them silent. Android handles the cancel and the post in this order. The old one goes
     * so before the notice also where Android refuses the foreground; the gap is the one above.
     * An earlier alarm of this kind leaves nothing: Android takes the notification of a service in
     * front away itself when the process dies.
     */
    // The alarm has no fixed end; the lock is released when it is acknowledged.
    @SuppressLint("WakelockTimeout")
    private fun soundEndedAlarm(ended: Interruption.Ended, afterError: Boolean, ringFirst: Boolean = false) {
        // Issue #98: the run that could not be resumed may follow an update.
        val afterUpdate = resumedAfterUpdate
        val late = resumedEndedBeforeUpdate
        // Nothing of the run that ended stands beside this alarm.
        NotificationGroups.cancel(this, NOTIFICATION_BACK)
        val title = getString(R.string.alarm_title_ended)
        val cause = getString(
            if (ended == Interruption.Ended.REPEATED) R.string.cause_ended_repeated else R.string.cause_ended_not_resumed,
        )
        // Issue #370: the notice is posted once, quiet or ringing. Android drops an update of a
        // notification that stands (from Android 15 on also one still queued) while the app posts
        // more than about five a second. A quiet post and a ringing one milliseconds later made the
        // ring such an update: the last resort of F41 could stay silent. The notice may stand
        // already under this number ("runs again" of an earlier resume, or quiet from the run
        // before), so the single post can be an update as well; it gets through because it is the
        // app's first post after the restart: after more than about 0.67 s without a post (1 s on
        // Android 13 and 14) the rate is below the limit, whatever it was before. The summary of the notices (NotificationGroups)
        // is posted before it only when Android does not list it. A notice that stands has its
        // summary (NotificationGroups looks again 1 s after every post), so an update has none in
        // front of it; without a standing notice the ring is a new notification, never dropped.
        // After a crash under this alarm the notice rings from the start, posted before the
        // attempt, in case going in front ends the process once more; it needs no second post.
        if (ringFirst) {
            Interruption.notifyEnded(this, ended, afterError, ringing = true, afterUpdate = afterUpdate, endedBeforeUpdate = late)
        }
        if (!Faults.endedAlarmSameId) NotificationChannels.cancel(this, NOTIFICATION_ALARM)
        val id = if (Faults.endedAlarmSameId) NOTIFICATION_ALARM else NOTIFICATION_ENDED_ALARM
        val inFront = goInFront(id, buildAlarmNotification(title, cause, outageSinceMs = null))
        if (!ringFirst) {
            Interruption.notifyEnded(this, ended, afterError, ringing = !inFront, afterUpdate = afterUpdate, endedBeforeUpdate = late)
        }
        if (!inFront) {
            stopUnlessStartedAgain()
            return
        }
        endedAlarm = ended
        endedAfterError = afterError
        endedAfterUpdate = afterUpdate
        endedBeforeUpdate = late
        wakeLock.acquire()
        val stored = SettingsStore(this).load()
        val sound = alarmPlayer.start(
            vibrate = stored.alarmVibration,
            rampSeconds = stored.alarmRampSeconds,
            alwaysMaximum = stored.alarmVolume == AlarmVolume.ALWAYS_MAXIMUM,
            soundUri = stored.alarmSoundUri,
        )
        DiagnosticLog.add(LOG_WATCHDOG, "alarm, monitoring ended ($ended), sound available=$sound")
        MonitorMode.alarmTitle = title
        MonitorMode.causeText = cause
        MonitorMode.outageSinceMs = clock()
        MonitorMode.alarmOfInterruption = true
        MonitorMode.alarmSounding = true
        showAcknowledgeButton(true)
    }

    /** The user acknowledged the alarm of [soundEndedAlarm], or started monitoring meanwhile. */
    private fun endEndedAlarm(acknowledged: Boolean) {
        val ended = endedAlarm ?: return
        endedAlarm = null
        alarmPlayer.stop()
        if (wakeLock.isHeld) wakeLock.release()
        MonitorMode.alarmSounding = false
        MonitorMode.alarmOfInterruption = false
        MonitorMode.alarmTitle = ""
        MonitorMode.causeText = ""
        showAcknowledgeButton(false)
        // Android takes the notification of a service in front away only with the front: below, or
        // when the start of monitoring puts its own in the place of this one. This cancel is for one
        // that a refused rewrite posted the plain way (alarmNotificationToneChanged).
        NotificationChannels.cancel(this, NOTIFICATION_ENDED_ALARM)
        if (!acknowledged) return
        DiagnosticLog.add(LOG_WATCHDOG, "alarm acknowledged, monitoring stays off")
        marker.endedAcknowledged = true
        // What stays is the notification with the way back to monitoring, posted when the alarm
        // began; again here only if it was swiped away or rings by itself. The marker stays too,
        // for the hint on the home screen (F42).
        Interruption.endedAcknowledged(this, ended, endedAfterError, endedAfterUpdate, endedBeforeUpdate)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopUnlessStartedAgain()
    }

    /** O12: a test alarm sounds through this service; see [startTestAlarm]. */
    private var testAlarm = false

    private val testAlarmOver = Runnable { endTestAlarm(TestAlarm.End.BY_ITSELF) }

    /**
     * O12 (decision of 12.12.2026, issues #92 and #93): the test alarm takes the way of the real
     * one: the alarm player with the alarm settings as stored (sound, volume with "always at full
     * volume", growing louder, vibration), the notification on the alarm channel with the alarm
     * screen over the lock screen, and "acknowledge" to end it. Notification and screen say that it
     * is a test. It is refused while monitoring runs or an alarm of the service sounds, so that it
     * is never taken for a real alarm and never covers one; a start of monitoring ends it first. It
     * ends by itself after [TestAlarm.LIMIT]. It is no state of monitoring: nothing of the
     * watchdog, the marker or the media card changes, and Android does not start it again.
     */
    private fun startTestAlarm() {
        val refusal = TestAlarm.refusal(
            monitoring = monitoring,
            alarmSounding = endedAlarm != null || MonitorMode.alarmSounding,
            testSounding = testAlarm,
        )
        if (refusal != null) {
            DiagnosticLog.add(LOG_TAG, "test alarm refused: $refusal")
            if (refusal != TestAlarm.Refusal.ALREADY_SOUNDING) testAlarmEnded(TestAlarm.End.NOT_STARTED)
            return
        }
        val notification = buildAlarmNotification(
            getString(R.string.test_alarm_title),
            getString(R.string.test_alarm_text),
            outageSinceMs = null,
            test = true,
        )
        // Before the notification: its alarm screen may open at once and asks what sounds.
        testAlarm = true
        MonitorMode.testAlarmSounding = true
        if (!goInFront(NOTIFICATION_ALARM, notification)) {
            testAlarm = false
            MonitorMode.testAlarmSounding = false
            testAlarmEnded(TestAlarm.End.NOT_STARTED)
            stopUnlessStartedAgain()
            return
        }
        val limitMs = (if (debuggable()) testAlarmLimitForTestsMs else null) ?: TestAlarm.LIMIT.inWholeMilliseconds
        // The screen may be off: the test must end on time all the same.
        wakeLock.acquire(limitMs + TEST_ALARM_LOCK_MARGIN_MS)
        val stored = SettingsStore(this).load()
        val sound = alarmPlayer.start(
            vibrate = stored.alarmVibration,
            rampSeconds = stored.alarmRampSeconds,
            alwaysMaximum = stored.alarmVolume == AlarmVolume.ALWAYS_MAXIMUM,
            soundUri = stored.alarmSoundUri,
        )
        handler.postDelayed(testAlarmOver, limitMs)
        DiagnosticLog.add(
            LOG_TAG,
            "test alarm started, sound available=$sound, " +
                "full screen allowed=${fullScreenAllowed(getSystemService(NotificationManager::class.java))}",
        )
    }

    /**
     * Ends a test alarm that sounds. [leaveFront]: the service has nothing else to do and ends; a
     * start of monitoring or a stop takes over the service instead.
     */
    private fun endTestAlarm(how: TestAlarm.End, leaveFront: Boolean = true) {
        if (!testAlarm) return
        testAlarm = false
        handler.removeCallbacks(testAlarmOver)
        val tone = testAlarmTone()
        alarmPlayer.stop()
        if (wakeLock.isHeld) wakeLock.release()
        MonitorMode.testAlarmSounding = false
        testAlarmEnded(how, tone)
        DiagnosticLog.add(LOG_TAG, "test alarm ended: $how")
        NotificationChannels.cancel(this, NOTIFICATION_ALARM)
        if (leaveFront) leaveFront()
    }

    private fun testAlarmEnded(how: TestAlarm.End, tone: TestAlarm.ToneAtEnd = TestAlarm.ToneAtEnd.PLAYING) =
        MonitorMode.testAlarmEndedNow(how, tone)

    /**
     * F23, O12: what the tone of the test alarm did, read before the player stops (which forgets it
     * and puts a raised alarm volume back).
     */
    private fun testAlarmTone(): TestAlarm.ToneAtEnd = TestAlarm.toneAtEnd(
        missing = alarmPlayer.toneMissing,
        playedOnce = alarmPlayer.tonePlayedOnce,
        volumeZero = alarmVolumeIsZero(),
        // Review of PR #284, S1: under such a mode neither tone nor vibration came through.
        silencedByMode = alarmsSilencedByModeNow(),
    )

    /**
     * F23: whether a mode such as "Do not disturb" silences alarms now. Only this reading may fail
     * on some phone; it then counts as no such mode, so that a missing tone is still said (review
     * of PR #344, S1). Logged once per service, without the reason's text.
     */
    private fun alarmsSilencedByModeNow(): Boolean = runCatching { DeviceChecks(this).alarmsSilencedByDnd() }
        .onFailure {
            if (!modeReadingFailureLogged) {
                modeReadingFailureLogged = true
                DiagnosticLog.add(LOG_TAG, "mode for alarms not readable: ${it.javaClass.simpleName}")
            }
        }
        .getOrDefault(false)

    private var modeReadingFailureLogged = false

    private fun alarmVolumeIsZero(): Boolean =
        runCatching { getSystemService(AudioManager::class.java).getStreamVolume(AudioManager.STREAM_ALARM) == 0 }.getOrDefault(false)

    /**
     * O12: "acknowledge" of the test alarm. It never resumes anything: a tap that comes after the
     * test ended (twice, in the app and in the notification, after the minute) finds nothing to do.
     */
    private fun acknowledgeTestAlarm() {
        if (testAlarm) {
            endTestAlarm(TestAlarm.End.ACKNOWLEDGED)
        } else {
            DiagnosticLog.add(LOG_TAG, "test alarm acknowledged after it ended: nothing to do")
            if (!monitoring && endedAlarm == null) stopUnlessStartedAgain()
        }
    }

    // Monitoring has no fixed end, so the lock has none either. It is released in stopWatching().
    @SuppressLint("WakelockTimeout")
    private fun startMonitoring(
        url: String,
        background: String,
        audioOnly: Boolean,
        camera: String,
        device: String,
        resume: ResumeDecision.Resume? = null,
    ) {
        // F4: the credentials of this camera leave the log in every form, before anything is logged.
        DiagnosticLog.protectCredentialsIn(url)
        DiagnosticLog.protectCredentialsIn(background)
        // A mute from an earlier run must never carry over: monitoring always starts audible.
        mutedByUser = false
        heardDespiteCall = false
        player.volume = 1f
        if (monitoring) stopWatching()
        // O12: a test alarm gives way to monitoring, before anything of the run begins.
        endTestAlarm(TestAlarm.End.MONITORING_STARTED, leaveFront = false)
        // F41: a start of the user ends the alarm that said monitoring had ended.
        endEndedAlarm(acknowledged = false)
        // N1: a notification about a mode left by a process that died; the first reading of this run
        // posts it again if the mode is still on.
        cancelDndNotice()
        if (!Faults.noWakeLock) wakeLock.acquire()
        MonitorMode.notice = ""
        val connecting = ongoingContent(getString(R.string.watchdog_connecting), "", picture = null)
        startForeground(NOTIFICATION_ID, buildNotification(connecting), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        wroteOngoingInFront(connecting)
        monitoring = true
        // 14.3: from here on monitoring counts as running until the user stops it or the start fails.
        // F41: a resumed run keeps its record and counts the resume, against a loop.
        // F41: an outage that was going on when the process died keeps its clock.
        val earlierOutage = if (resume == null) null else marker.record().outage
        val interruptionAlarm = resume != null && marker.interruptionAlarm
        // F25: a "connection is back" of an earlier run, also one left by a process that died,
        // does not stand beside this one.
        NotificationGroups.cancel(this, NOTIFICATION_BACK)
        if (resume == null) {
            // A process that died under an alarm, on a phone that did not start the service again,
            // leaves its alarm notification. It would stand beside "receiving sound", and the next
            // alarm would be an update of it, which opens no alarm screen (postAlarm). That alarm
            // comes after the grace period at the earliest, so nothing waits for this cancel.
            NotificationChannels.cancel(this, NOTIFICATION_ALARM)
            oldAlarmCancelled = false
            marker.startRun(camera, clock())
        } else {
            marker.resumed(clock())
        }
        lastHeartbeatMs = clock()
        pendingResumeNotice = resume != null
        if (resume == null) {
            resumedAfterUpdate = false
            resumedEndedBeforeUpdate = false
        }
        RestartNotice.cancel(this)
        // F42: monitoring runs again, the hint that it ended has done its job.
        MonitorMode.endedUnexpectedly = false
        if (resume == null) Interruption.cancel(this)
        settings = SettingsStore(this).load()
        vpnAllowed = settings.vpnOverMobileData
        // Section 14.3, "Diagnose-Log": the stored setting decides, also when no screen is open.
        DiagnosticLog.verbose = settings.diagnosticLog
        // F33: a call that is already going on counts from the start.
        val audioManager = getSystemService(AudioManager::class.java)
        noiseAlert = NoiseAlert()
        // F5b: tests shorten the times; debug builds only.
        renewal = when {
            debuggable() && sessionRenewalOffForTests -> null
            // The emulator tests shorten the hours to seconds, and so the minimum age to nothing.
            debuggable() -> sessionRenewalForTests?.let { timing -> SessionRenewal({ timing }, minimumAgeMs = 0) } ?: SessionRenewal()
            else -> SessionRenewal()
        }
        inCall = callNow()
        audioManager.addOnModeChangedListener({ handler.post(it) }, modeListener)
        modeListenerRegistered = true
        applyVolume()
        levelPeakDbfs = AudioLevel.SILENCE_DBFS
        levelTicks = 0
        levelShown = ""
        batteryWatch = BatteryWatch(settings.lowBatteryPercent, settings.alarmRepeatMinutes * 60_000L)
        batteryShort = ""
        MonitorMode.batteryText = ""
        MonitorMode.battery = null
        // The first look comes right after the start, the next ones at the usual pace.
        batteryTicks = BATTERY_CHECK_SECONDS - BATTERY_FIRST_CHECK_SECONDS
        cardQuestion = CardQuestion.NONE
        cardLockedUntilMs = 0
        // A timer of the earlier run would cut short a question asked in this one.
        handler.removeCallbacks(resetCard)
        updateButtons()
        watchdog = Watchdog(settings.toWatchdogConfig().let { if (Faults.noGracePeriod) it.copy(gracePeriod = Duration.ZERO) else it })
        reconnectPolicy = ReconnectPolicy(settings.maxReconnectDelaySeconds.seconds)
        MonitorMode.alarmRepeatMinutes = settings.alarmRepeatMinutes
        attempt = 0
        reconnectsTotal = 0
        alarmsTotal = 0
        lastAudioAtMs = 0
        NotificationGroups.cancel(this, NOTIFICATION_START_FAILURE)
        // Issue #316: a restart the app announced is over; this run is what follows it.
        RestartingNotice.cancel(this)
        runId++
        looking = false
        pendingMove = null
        cameraId = camera
        val pins = runCatching { CameraStore(this).certificates(camera) }.getOrDefault(RememberedCertificates())
        mainPin = pins.pinFor(url)
        backgroundPin = pins.pinFor(background)
        currentTlsPin = null
        tlsInLog = ""
        // Issue #250: the screens show the camera of the run.
        MonitorMode.runCameraId = camera
        deviceId = device
        deviceIdAsked = false
        relocation = RelocationPolicy()
        resetOutageWatch()
        mainUrl = url
        backgroundUrl = background
        audioOnlyInBackground = audioOnly
        activeAudioOnly = false
        activeUrl = ""
        // F18b: every run tries the background stream again.
        fallback = BackgroundFallback()
        fellBackFromSession = -1
        wayLostAtMs = 0
        streamShort = ""
        MonitorMode.streamText = ""
        MonitorMode.backgroundFallbackCamera = ""
        // N3, issue #301: the bound of reconnects for lag and its notice belong to the run.
        lagControl = LagControl()
        MonitorMode.delayText = ""
        delayShort = ""
        startedAtMs = SystemClock.elapsedRealtime()
        firstSoundTickAtMs = 0
        // The home screen shows the battery from the start on (issue #114), from this reading.
        val batteryNow = BatteryReader.read(this)
        MonitorMode.battery = batteryNow
        batteryAtStart = batteryNow.percent ?: -1
        rebuffers = 0
        rebuffersTotal = 0
        minuteRates.clear()
        levelMeter.takeSummary()
        lastVideoFrames = 0
        videoFramesInPeriod = 0
        lastShownFrames = 0
        shownFramesInPeriod = 0
        (videoRenderer as? GatedVideoRenderer)?.let {
            keyFramesAtLastMinute = it.keyFrames.get()
            restartsAtLastMinute = it.restarts.get()
        }
        silenceHint = SilenceHint(
            after = settings.silenceHintAfter,
        )
        silenceMinutesShown = 0
        MonitorMode.silenceText = ""
        MonitorMode.quietMinutes = 0
        silenceShort = ""
        levelMeter.takeLoudestDbfs()
        DiagnosticLog.add(
            LOG_TAG,
            "start monitoring, own background stream=${background.isNotBlank()}, " +
                "audio only in background=$audioOnly, " +
                "RTP wrap guard=${MonitorMode.rtpWrapGuard.also { rtpWrapGuardInLog = it }}, " +
                "renewal=${MonitorMode.sessionRenewal.also { sessionRenewalInLog = it }}, battery $batteryAtStart %, " +
                "detection ${settings.detectionTimeSeconds} s, grace ${settings.gracePeriodSeconds} s, " +
                "repeat ${settings.alarmRepeatMinutes} min, longest wait ${settings.maxReconnectDelaySeconds} s, " +
                // Issue #142: which build wrote the log; nothing about the phone.
                "app ${BuildConfig.VERSION_NAME} (${BuildConfig.FLAVOR}, ${BuildConfig.VERSION_CODE}, commit ${BuildConfig.GIT_COMMIT})",
            start = true,
        )
        startPictures()
        updateVideoDecoding()
        // F41: a resumed run begins in an outage that began when the process died.
        feed(
            resume?.let { WatchdogEvent.Resume(it.outageSinceMs, earlierOutage, interruptionAlarm) } ?: WatchdogEvent.Start,
        )
        if (localNetworkPermissionMissing()) {
            feed(WatchdogEvent.StreamRejected(RejectReason.LOCAL_NETWORK_PERMISSION_MISSING))
            // A start fails for good (F22a). A resumed run is an outage and goes on to the alarm.
            if (!monitoring) return
        }
        // N4a: followed before the first attempt, beginning with the networks there already.
        followHomeNetworks()
        connectedThroughVpn = false
        applyMode()
        handler.removeCallbacks(rateLogger)
        lastRxBytes = TrafficStats.getUidRxBytes(Process.myUid())
        handler.postDelayed(rateLogger, RATE_LOG_SECONDS * 1000L)
        handler.postDelayed(ticker, TICK_MS)
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(networkCallback, handler)
        networkCallbackRegistered = true
    }

    private fun acknowledgeAlarm() {
        if (testAlarm) {
            endTestAlarm(TestAlarm.End.ACKNOWLEDGED)
            return
        }
        if (endedAlarm != null) {
            endEndedAlarm(acknowledged = true)
            return
        }
        if (!monitoring) return
        DiagnosticLog.add(LOG_WATCHDOG, "alarm acknowledged")
        feed(WatchdogEvent.AlarmAcknowledged)
        val notifications = getSystemService(NotificationManager::class.java)
        // F25: "connection is back", said while the alarm went on, stays without the alarm.
        // A change of mode (CONNECTING) does not undo that the connection was back.
        val back = backNotice.takeIf {
            watchdog.snapshot.state == WatchdogState.CONNECTED || watchdog.snapshot.state == WatchdogState.CONNECTING
        }
        backNotice = null
        // The alarm notification goes in every case. During monitoring the service is in front with
        // its own notification, never with this one.
        NotificationChannels.cancel(this, NOTIFICATION_ALARM)
        if (back != null) showBackNotice(back)
    }

    /**
     * F25: "connection is back" on the channel of the notices, under an id of its own. It does not
     * replace the alarm notification: a post on a channel the user switched off is dropped, and the
     * alarm with its running clock would stay. The alarm notification is cancelled instead.
     */
    private fun showBackNotice(text: String) {
        NotificationChannels.cancel(this, NOTIFICATION_ALARM)
        NotificationGroups.post(this, NOTIFICATION_BACK, buildNoticeNotification(getString(R.string.notice_back_title), text))
    }

    /** Ends everything that belongs to a monitoring run, but leaves the service running. */
    private fun stopWatching() {
        if (modeListenerRegistered) {
            getSystemService(AudioManager::class.java).removeOnModeChangedListener(modeListener)
            modeListenerRegistered = false
        }
        inCall = false
        MonitorMode.callText = ""
        MonitorMode.volume = 1f
        handler.removeCallbacks(ticker)
        handler.removeCallbacks(reconnect)
        handler.removeCallbacks(delayedMode)
        handler.removeCallbacks(modeAfterConnect)
        handler.removeCallbacks(fallBack)
        handler.removeCallbacks(rateLogger)
        reconnectPending = false
        // Answers to questions that are still out belong to the run that ends here.
        runId++
        looking = false
        pendingMove = null
        if (networkCallbackRegistered) {
            getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(networkCallback)
            networkCallbackRegistered = false
        }
        cameraRoutes.stop()
        // F11a: before the state of the stop is shown, which then has no picture.
        stopPictures()
        feed(WatchdogEvent.Stop)
        alarmPlayer.stop()
        if (wakeLock.isHeld) wakeLock.release()
        NotificationChannels.cancel(this, NOTIFICATION_ALARM)
        // Together, so that the summary of the notices goes with the last of them.
        NotificationGroups.cancel(this, NOTIFICATION_MOVED, NOTIFICATION_BACK, NOTIFICATION_BATTERY)
        MonitorMode.batteryText = ""
        MonitorMode.battery = null
        batteryShort = ""
        MonitorMode.alarmSounding = false
        MonitorMode.alarmTitle = ""
        MonitorMode.alarmOfInterruption = false
        MonitorMode.resuming = false
        MonitorMode.starting = false
        switchingToForeground = null
        renewingSinceMs = null
        renewal?.sessionEnded()
        pendingResumeNotice = false
        backNotice = null
        MonitorMode.causeText = ""
        MonitorMode.silenceText = ""
        MonitorMode.videoDecoderFailing = false
        MonitorMode.pictureOld = false
        MonitorMode.noPictureTrack = false
        MonitorMode.pictureAwaited = false
        MonitorMode.pictureUnplayable = false
        MonitorMode.quietMinutes = 0
        silenceShort = ""
        streamShort = ""
        MonitorMode.streamText = ""
        MonitorMode.backgroundFallbackCamera = ""
        MonitorMode.delayText = ""
        delayShort = ""
        // After the state of the stop was shown, which reads the volume once more.
        MonitorMode.mediaVolumeZero = false
        MonitorMode.alarmSilencedByDnd = false
        MonitorMode.soundOnBluetooth = false
        MonitorMode.volumeZeroByDnd = false
        alarmsSilencedNow = false
        cancelDndNotice()
        notesShown = emptyList()
        MonitorMode.hearing = Hearing.HEARD
        MonitorMode.inCall = false
        MonitorMode.connectedOnce = false
        MonitorMode.runCameraId = ""
        MonitorMode.state = WatchdogState.OFF
        MonitorMode.stateWords = StateWords.NONE
        MonitorMode.hearingInState = false
        MonitorMode.alarm = false
    }

    /**
     * F10 as far as the device test (issue #9) allows: the Tapo C110 sends nothing at all when only
     * the audio track is set up, and rejects changes to a running session. So by default both
     * tracks stay selected, and the modes differ only in the stream: main stream while the picture
     * is wanted, background stream (typically a low resolution) otherwise. Without a surface the
     * video is not shown. If both addresses are the same, a mode change does not touch the connection.
     *
     * F10b: a camera that passed the test for sound alone gets a background session without the
     * video track. Then every change of mode opens a fresh session, also with equal addresses.
     */
    private fun applyMode() {
        val foreground = MonitorMode.foreground
        val (target, audioOnly) = wantedStream()
        if (target == activeUrl && audioOnly == activeAudioOnly) return
        val first = activeUrl.isEmpty()
        val changing = switchingToForeground != null || renewingSinceMs != null
        if (!first && watchdog.snapshot.state == WatchdogState.CONNECTING && changing) {
            // Review of PR 110, item 6: a change of mode while the previous one still waits for its
            // sound replaces it at once: one gap, not two. The watchdog keeps the clock of the first
            // change, so a quick back and forth never gets more than the detection time in all.
            // F5b: a renewal under way is replaced the same way; the new session renews as well.
            useStream(target, audioOnly)
            renewingSinceMs?.let { switchStartedAtMs = it }
            renewingSinceMs = null
            switchingToForeground = foreground
            DiagnosticLog.add(LOG_TAG, "mode change replaces the one under way, reconnecting to " + streamName())
            publishState(watchdog.snapshot)
            connect()
            return
        }
        if (!first && watchdog.snapshot.state != WatchdogState.CONNECTED) {
            // Review item 3: no connection stands, so there is nothing to switch. The attempt
            // under way goes on, also a slow first one when the screen is locked right after the
            // start. A failed attempt is followed by one to the stream of the new mode (followMode);
            // a connection that comes about switches then (feed).
            DiagnosticLog.add(LOG_TAG, "mode change waits until the camera is connected")
            return
        }
        useStream(target, audioOnly)
        DiagnosticLog.add(LOG_TAG, (if (first) "connecting to " else "mode change, reconnecting to ") + streamName())
        // F22c: a mode change is no outage, but it must deliver audio again in time.
        if (!first) {
            switchingToForeground = foreground
            switchStartedAtMs = clock()
            feed(WatchdogEvent.ModeSwitchStarted)
        }
        connect()
    }

    /**
     * The stream of the current mode and whether only its audio is wanted. F10b: the track
     * selection only changes together with a fresh session, in connect(). Cameras refuse to drop
     * or add a track in a running one (F10a).
     */
    private fun wantedStream(): Pair<String, Boolean> {
        // F18b: after a fallback the main stream, with both tracks, in every mode.
        val wanted = fallback.wanted(MonitorMode.foreground, mainUrl, backgroundUrl, audioOnlyInBackground)
        return wanted.url to wanted.audioOnly
    }

    /**
     * F18b: an attempt failed, before the first sound of its session or after it. If that was the
     * background stream failing by itself (also a session that ended soon after its first sound,
     * [BackgroundFallback.endedEarly]), the main stream takes its place for the rest of the run, said once
     * and quietly. While the stream does not count as connected, the failure is not told to the
     * watchdog, whose clocks go on as they are (a change of mode counts from its beginning, an
     * outage keeps its grace period), and the attempt to the main stream begins at once: true, and
     * the caller does nothing else about it. While it counts as connected, the caller tells the
     * failure as always (false), and the next attempt goes to the main stream.
     */
    private fun backgroundStreamFailed(failure: AttemptFailure): Boolean {
        // F38: whatever fails at an address that is only being tried says nothing about the stream.
        if (!monitoring || pendingMove != null) return false
        val soundArrived = levelMeter.session == sessionId && levelMeter.sessionBuffers > 0
        val attempt = FailedAttempt(
            url = activeUrl,
            failure = failure,
            soundArrived = soundArrived,
            // F18b: a session that the camera ends soon after its first sound is the stream's fault.
            soundFor = if (soundArrived) (clock() - levelMeter.firstBufferAtMs).coerceAtLeast(0L).milliseconds else Duration.ZERO,
            // A session that stalled after its answers is more likely the network than the stream.
            dataUntilEnd = lastSessionDataAtMs > 0 && clock() - lastSessionDataAtMs < settings.detectionTimeSeconds * 1000L,
            // A read error or no answer after the way to the camera went is the network's.
            wayStood = wayLostAtMs < lastAttemptAtMs,
            // F5b: a renewal of a stream that played for hours says nothing against the stream.
            renewal = sessionId == renewalSessionId,
        )
        val connected = watchdog.snapshot.state == WatchdogState.CONNECTED
        val step = fallback.attemptFailed(attempt, mainUrl, backgroundUrl, connected)
        if (step == FallbackStep.NONE) return false
        // No address: the reason and that it is the background stream say enough.
        DiagnosticLog.add(LOG_TAG, "background stream failed (${fallback.logReason}), the main stream is used for the rest of this run")
        streamShort = getString(R.string.notification_stream_fallback)
        MonitorMode.streamText = getString(R.string.home_stream_fallback)
        MonitorMode.backgroundFallbackCamera = cameraId
        if (step == FallbackStep.REPORTED) {
            showState(watchdog.snapshot)
            return false
        }
        // Later news of the same session (a second report of its tracks, an error behind the one
        // handled here) is about the failure already handled.
        fellBackFromSession = sessionId
        handler.removeCallbacks(reconnect)
        reconnectPending = false
        // Not inside the listener of the player that reported the failure.
        handler.post(fallBack)
        showState(watchdog.snapshot)
        return true
    }

    /** F18b: the session whose failure made the quiet fallback; -1 if none. */
    private var fellBackFromSession = -1

    /** F18b: when the watchdog was last told that the way to the camera went (F21, N4a). */
    private var wayLostAtMs = 0L

    /** F18b: when data of the current session last arrived, 0 before any. */
    private var lastSessionDataAtMs = 0L

    /** F18b: the attempt to the main stream after a fallback; it stops the failed session first (F15). */
    private val fallBack = Runnable {
        // Another connect (the way back, a change of mode) ran in between and already took over.
        if (!monitoring || sessionId != fellBackFromSession) return@Runnable
        followMode()
        connect()
    }

    /** F18b: the status of a request the camera refused, named in the error or one of its causes. */
    private fun refusedStatus(error: Throwable): Int? =
        generateSequence(error) { it.cause }.mapNotNull { it.message }.firstNotNullOfOrNull(RtspAnswers::statusIn)

    private fun useStream(target: String, audioOnly: Boolean) {
        activeUrl = target
        activeAudioOnly = audioOnly
        // F8, issue #323: what the last stream had says nothing about this one, whose tracks follow.
        MonitorMode.noPictureTrack = false
        MonitorMode.pictureUnplayable = false
        currentTlsPin = if (RtspUrl.isSecure(target)) (if (target == mainUrl) mainPin else backgroundPin) else null
        // The card shows the state from the session player (SessionPlayer). The item has no
        // metadata of its own: the player would report it, and the session would put it on the
        // card in place of the state until the state changed.
        // F4b: an rtsps:// address goes to Media3 as rtsp:// with its port; the TLS is the socket factory's.
        currentItem = MediaItem.Builder()
            .setUri(RtspUrl.forPlayer(target))
            .build()
    }

    private fun streamName(): String =
        (if (activeUrl == mainUrl) "main" else "background") + if (activeAudioOnly) " stream (audio only)" else " stream"

    /** A new attempt while no connection stands goes to the stream of the mode of now; see applyMode. */
    private fun followMode() {
        val (target, audioOnly) = wantedStream()
        if (activeUrl.isEmpty() || (target == activeUrl && audioOnly == activeAudioOnly)) return
        useStream(target, audioOnly)
        DiagnosticLog.add(LOG_TAG, "the next attempt goes to the " + streamName())
    }

    /**
     * Opens a fresh RTSP session. The position is reset on purpose: a live stream always starts
     * at zero, and resuming at the old position makes the player wait that long for the picture.
     * Stopping first closes the old connection before the new one opens (F15).
     */
    /** Issue #140: the state of the RTP wrap guard the log last told, at the start or at a connect. */
    private var rtpWrapGuardInLog = true

    private fun connect() {
        val item = currentItem ?: return
        handler.removeCallbacks(reconnect)
        reconnectPending = false
        // F16: the knocks of the wait end with it; issue #116: this attempt counts for the outage.
        knockRound++
        runningAttempt = attempt
        attemptKind = null
        attemptInOutage = isBroken()
        attemptFromKnock = knockStarted
        RtspOrigins.install()
        lastAttemptAtMs = clock()
        lastSessionDataAtMs = 0
        sessionReady = false
        sessionAlive = true
        // F5b: Media3 counts the times of the samples from the first packet of this session.
        renewal?.sessionStarted(lastAttemptAtMs)
        // F19: the new session counts on its own. The old connection is closed on the playback
        // thread after this, and whatever it still receives stays with the old count.
        val id = ++sessionId
        val session = SessionTraffic { handler.post { sessionEnded(id, "the camera ended the connection") } }
        traffic = session
        // N3, issue #301: the lag of the new session is its own, measured from its own packets.
        val lag = SoundLag().also { soundLag = it }
        // N4a: only the way CameraRoutes allows; without one the attempt fails at once. If Android
        // refused to tell about home networks before, it is asked again now.
        followHomeNetworks()
        cameraRoutes.newAttempt()
        // Issue #140: Media3 would lose the packet after sequence number 65535. Settings, Diagnose,
        // Erweitert can turn the guard off, should it ever do harm; a change shows here.
        val guardRtp = MonitorMode.rtpWrapGuard
        if (guardRtp != rtpWrapGuardInLog) {
            rtpWrapGuardInLog = guardRtp
            DiagnosticLog.add(LOG_TAG, "RTP wrap guard ${if (guardRtp) "on" else "off"} from this connection on")
        }
        rtspSources.setSocketFactory(
            TimedSocketFactory(
                connectTimeoutMs = connectTimeoutMsForTests.takeIf { it > 0 && debuggable() }
                    ?: TimedSocketFactory.DEFAULT_CONNECT_TIMEOUT_MS,
                guardRtp = guardRtp,
                onRtpInfo = { channel, clockHz, rtpTime, firstTimestamp ->
                    handler.post { rtpInfoDiffers(id, channel, clockHz, rtpTime, firstTimestamp) }
                },
                onRtpInfoSummary = { entries, matched, laterTicks ->
                    handler.post { rtpInfoSummary(id, entries, matched, laterTicks) }
                },
                onRtpInfoFailed = { e ->
                    handler.post {
                        DiagnosticLog.add(LOG_TAG, "RTP-Info could not be read on this connection, nothing compared: ${e.javaClass.simpleName}")
                    }
                },
                // N3, issue #301: on the thread that reads the connection, as each packet arrives.
                onAudioPacket = { timestamp, clockHz -> lag.audioPacket(SystemClock.elapsedRealtime(), timestamp, clockHz) },
                // Issue #312: such a camera's sound packets cannot be told from its picture's.
                onSharedPayloadType = { type ->
                    handler.post {
                        DiagnosticLog.add(
                            LOG_TAG,
                            "picture and sound share the RTP payload type $type: a player that holds sound shows only " +
                                "by its playback thread, and the lag of the sound is not measured",
                        )
                    }
                },
                // F4b: an rtsps:// stream is encrypted over the socket of the way (N4a), with the
                // remembered certificate or one Android trusts for the host.
                tls = currentTlsPin?.let { pin ->
                    CameraTls(pin, AndroidTrust, onSecured = { peer -> handler.post { tlsSecured(peer) } })
                },
                onRenumbered = { channel, from, to, firstPacket ->
                    DiagnosticLog.add(
                        LOG_TAG,
                        if (firstPacket) {
                            // Media3 has no number of the channel yet: no jump for it. A reader of
                            // video that joined within a frame drops its rest ("Expected: 0").
                            "RTP channel $channel renumbered from $from to $to at its first packet, " +
                                "near the wrap of its sequence numbers"
                        } else {
                            "RTP channel $channel renumbered from $from to $to ahead of the wrap of its sequence numbers"
                        },
                    )
                },
                network = ::cameraRoute,
            ).also {
                it.traffic = session
                // Issue #316: a stop that waits behind a connect is no wedge.
                if (!Faults.connectNotReported) it.onConnecting = wedge::connecting
            },
        )
        tickSessionBytes = 0
        sessionPlayed = false
        // Set before connect() by a renewal or a change of mode; a session keeps its kind also
        // when the change ends as an outage before it plays.
        sessionKind = when {
            renewingSinceMs != null -> "renewal"
            switchingToForeground == true -> "mode change to the foreground stream"
            switchingToForeground == false -> "mode change to the background stream"
            !watchdog.snapshot.connectedOnce -> "start"
            else -> "reconnect"
        }
        // A renewal of a session that showed a picture; read before the times of the new session.
        renewalKeepsPicture = renewingSinceMs != null && firstFrame.firstAtMs != 0L
        audioReadyAtMs = 0
        videoReadyAtMs = 0
        firstFrame.sessionBegins()
        // The answer of an earlier attempt says nothing about this one (D4).
        feed(WatchdogEvent.AttemptStarted)
        if (debuggable()) hangPlaybackThreadForTests()
        // Issue #316: a stop the playback thread does not carry out is the sign of a wedge.
        val stop = wedge.stopOrdered()
        player.stop()
        // F11a: between the two sessions, behind the stop on the playback thread.
        pushFrameTap()
        // Review item 8: stop() works on the playback thread, after this call returns, and the old
        // session may still decode a buffer until then. The level meter starts counting for the
        // new session on that thread, behind the stop, so only sound of the new session is proof
        // of it: of the first connection, of a change of mode and of a return.
        // Review of PR #304: the first frame is judged by the same line between the sessions. The
        // message runs behind the stop, when the old session can draw no more frames, and before
        // the prepare below, before the new one can draw any; a frame drawn before it is the old
        // session's, even if the main thread hears of it after this call ([SessionFirstFrame]).
        // The only emulator test that met this race (a change to the picture surface 0.8 s after
        // the start, before the first frame, big run 51523643807) now waits for the first frame;
        // the rule is covered by SessionFirstFrameTest.
        player.createMessage { _, _ ->
            levelMeter.beginSession(id)
            firstFrame.playbackBegins(clock())
            wedge.stopDone(stop)
        }.send()
        tickBuffers = 0
        // F10b: set between two sessions. On a running session the player would ask the camera to
        // change its tracks, and cameras refuse that (F10a).
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, activeAudioOnly)
            .build()
        // N3: a new session starts at the live edge, at normal speed.
        if (playbackSpeed != LagControl.NORMAL_SPEED) {
            playbackSpeed = LagControl.NORMAL_SPEED
            player.setPlaybackSpeed(LagControl.NORMAL_SPEED)
        }
        player.setMediaItem(item, true)
        player.prepare()
        player.playWhenReady = true
    }

    private fun monitoringWasOn(): Boolean = currentItem != null

    private fun stopMonitoring() {
        // Issue #316: stopped by the user, or a start that failed: no restart is coming.
        RestartingNotice.cancel(this)
        endTestAlarm(TestAlarm.End.STOPPED, leaveFront = false)
        stopWatching()
        monitoring = false
        // 14.3: stopped by the user, or a start that failed for good. Nothing to offer after a restart.
        marker.wasMonitoring = false
        acknowledgeOffered = false
        cardQuestion = CardQuestion.NONE
        cardLockedUntilMs = 0
        handler.removeCallbacks(resetCard)
        updateButtons()
        if (monitoringWasOn()) {
            val minutes = (SystemClock.elapsedRealtime() - startedAtMs) / 60_000
            DiagnosticLog.add(
                LOG_TAG,
                "stop monitoring after $minutes min, rebuffers $rebuffersTotal, " +
                    "reconnects $reconnectsTotal, alarms $alarmsTotal, battery $batteryAtStart % to ${batteryPercent()} %",
            )
        }
        currentItem = null
        currentTlsPin = null
        // Issue #316 (S1): this stop shows a wedge as well as those of the attempts do. Nothing
        // ticks here any more, so it is watched where the service's end does not matter.
        val stop = wedge.stopOrdered()
        player.stop()
        player.createMessage { _, _ -> wedge.stopDone(stop) }.send()
        WedgedProcess.watch(this, wedge)
        player.clearMediaItems()
        forgetPendingOngoing()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopUnlessStartedAgain()
    }

    /**
     * The service keeps its own notification for as long as monitoring is switched on, also while
     * the player is connecting or has failed. The default media notification would let go of the
     * foreground state exactly then.
     */
    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) = Unit

    /** F12: swiping the app away does not end monitoring. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        // F41: nor the alarm that says monitoring ended.
        // Nor a test alarm, which ends by itself (O12).
        if (!monitoring && endedAlarm == null && !testAlarm) stopUnlessStartedAgain()
    }

    override fun onDestroy() {
        MonitorMode.listener = null
        handler.removeCallbacks(testAlarmOver)
        if (testAlarm) {
            testAlarm = false
            MonitorMode.testAlarmSounding = false
            testAlarmEnded(TestAlarm.End.STOPPED, testAlarmTone())
        }
        stopWatching()
        monitoring = false
        handler.removeCallbacks(resetCard)
        forgetPendingOngoing()
        handler.removeCallbacks(alarmToneNoteTick)
        alarmPlayer.stop()
        worker.shutdownNow()
        knocker.shutdownNow()
        RtspOrigins.listener = null
        session?.release()
        session = null
        PlayerProbe.attach(null)
        player.release()
        // F11a: the player handed the release of its decoder to the decoders' worker, and may not
        // have waited for it (issue #217); the picture surface closes behind it there.
        val taps = listOfNotNull(frameTap, sentFrameTap?.takeIf { it !== frameTap })
        taps.forEach { tap -> videoCodecs?.afterReleases { tap.detach() } ?: tap.detach() }
        frameTap = null
        sentFrameTap = null
        super.onDestroy()
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        this,
        0,
        Intent(this, MainActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE,
    )

    /**
     * F24: shows the cause and counts the time since the stream was last healthy. With the screen
     * off or locked the full screen intent opens the alarm screen; while the phone is in use
     * Android shows the notification at the top of the screen instead. The sound does not depend
     * on this notification (G3).
     */
    private fun buildAlarmNotification(
        title: String,
        text: String,
        outageSinceMs: Long?,
        update: Boolean = false,
        test: Boolean = false,
    ): Notification {
        // F23 (issue #326): while the tone of the alarm is not heard, the notification says so with
        // the sentence of the alarm screen, for whoever sees it in place of that screen (phone in
        // use, full screen not allowed). Kept with the words, to write the same notification again
        // when the sentence changes (alarmNotificationToneChanged).
        val note = alarmToneNoteNow()
        val shown = if (note != null) text + "\n" + getString(alarmToneNoteText(note)) else text
        alarmNotificationShown = AlarmNotificationText(title, text, outageSinceMs, test, note, written = shown)
        // The first post of an alarm: what an earlier alarm met does not count for this one.
        if (!update) {
            inFrontRewriteRefused = false
            lostRewrites = 0
        }
        // Follows the sentence while this alarm runs; ends by itself once none runs (see there).
        handler.removeCallbacks(alarmToneNoteTick)
        handler.postDelayed(alarmToneNoteTick, ALARM_TONE_NOTE_TICK_MS)
        // O12: the test alarm has an acknowledge of its own, which never resumes monitoring.
        val acknowledge = PendingIntent.getService(
            this,
            if (test) 10 else 2,
            Intent(this, MonitorService::class.java).setAction(if (test) ACTION_ACKNOWLEDGE_TEST else ACTION_ACKNOWLEDGE),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ALARM)
            // In no group, the app's only notification without one (NotificationGroups): Android
            // 13 to 15 then have nothing to group it with, and SystemUI shows it and opens its
            // screen without the 200 ms it holds back a member of a group.
            .setSmallIcon(R.drawable.ic_stat_monitor)
            // Issue #114: red belongs to the alarm alone.
            .setColor(getColor(R.color.notification_alarm))
            .setContentTitle(title)
            .setContentText(shown)
            .setStyle(Notification.BigTextStyle().bigText(shown))
            .setContentIntent(openApp())
            .setCategory(Notification.CATEGORY_ALARM)
            // A new text for an alarm that goes on does not alert again.
            .setOnlyAlertOnce(update)
            .setFullScreenIntent(
                PendingIntent.getActivity(
                    this,
                    3,
                    Intent(this, AlarmActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE,
                ),
                true,
            )
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .apply {
                // Counts the time since the stream was last healthy, where there is such a time.
                if (outageSinceMs != null) {
                    setShowWhen(true)
                    setUsesChronometer(true)
                    setWhen(System.currentTimeMillis() - (clock() - outageSinceMs))
                }
            }
            .addAction(
                Notification.Action.Builder(null, getString(R.string.action_acknowledge), acknowledge).build(),
            )
            .build()
    }

    /**
     * The words of the alarm notification last built, and the sentence about the tone it carries
     * ([note]), to write it again when only that sentence changes.
     */
    private class AlarmNotificationText(
        val title: String,
        val text: String,
        val outageSinceMs: Long?,
        val test: Boolean,
        val note: AlarmToneNote?,
        /** The text as it stands in the notification: [text], and the sentence of [note] below it. */
        val written: String,
        /** False after a rewrite that did not reach Android: the next tick tries again. */
        val posted: Boolean = true,
    ) {
        fun notPosted() = AlarmNotificationText(title, text, outageSinceMs, test, note, written, posted = false)
    }

    private var alarmNotificationShown: AlarmNotificationText? = null

    /** Android refused a rewrite through startForeground during this alarm; cleared by its first post. */
    private var inFrontRewriteRefused = false

    /** How often in a row this alarm's notification was written again because Android listed older words. */
    private var lostRewrites = 0

    /**
     * F23: the sentence about the tone of the alarm that sounds now, chosen as on the alarm screen
     * ([AlarmToneNote]); null while no alarm of this service runs. Never throws.
     */
    private fun alarmToneNoteNow(): AlarmToneNote? {
        if (!alarmRunsWithNotification()) return null
        val missing = MonitorMode.alarmToneMissing
        // Neither reading throws (both fall back): a missing tone is said whatever else fails.
        return AlarmToneNote.of(
            toneMissing = missing,
            volumeZero = missing && alarmVolumeIsZero(),
            silencedByMode = alarmsSilencedByModeNow(),
        )
    }

    /**
     * An alarm of this service runs and its notification stands: the alarm of an outage, "monitoring
     * ended" (F41) or the test alarm. Each of them clears its mark when it ends, and the player is
     * stopped then as well.
     */
    private fun alarmRunsWithNotification(): Boolean =
        alarmPlayer.isActive && (MonitorMode.alarmSounding || testAlarm || endedAlarm != null)

    /**
     * F23 (issue #326): the sentence about the tone may have changed: the tone went missing or plays
     * again (told by the alarm player), the alarm volume left zero, or a mode such as "Do not
     * disturb" came or went (looked at once a second by [alarmToneNoteTick]). If it did, the alarm
     * notification that stands is written again with the same words and the new sentence, or
     * without one. It alerts not again (setOnlyAlertOnce): no sound, no vibration, no full screen
     * once more. Only while an alarm runs: a notification that was taken away (acknowledged, ended)
     * never comes back from here, since each alarm clears its mark and stops the player first. Not
     * read from Android's list of active notifications: a notification posted a moment ago may not
     * be listed yet. Never throws: it runs inside the check of the alarm tone, whose next check
     * must still be planned.
     *
     * The test alarm and the alarm that says monitoring ended (F41) stand in front with this
     * notification, posted through startForeground, which Android hands on later on a way of its
     * own. A plain notify straight after it could arrive first and be overwritten by the older
     * post (review of PR #344, S2). Their rewrite takes the same way, so the two arrive in order.
     * The sentence counts as shown only once the post that carries it went out.
     *
     * Even then it may not have arrived (issue #414): Android can lose it and says nothing (see
     * [alarmNotificationLost]). So the tick, at the earliest 1 s after the last post, also
     * compares what Android lists with what was written ([checkListed]), and writes it again.
     */
    private fun alarmNotificationToneChanged(checkListed: Boolean = false) {
        runCatching {
            val shown = alarmNotificationShown ?: return
            if (!alarmRunsWithNotification()) return
            val lost = checkListed && !Faults.alarmRewriteLost && alarmNotificationLost(shown)
            if (!lost && shown.posted && alarmToneNoteNow() == shown.note) return
            val notification =
                buildAlarmNotification(shown.title, shown.text, shown.outageSinceMs, update = true, test = shown.test)
            if (debuggable() && loseAlarmRewritesForTests > 0) {
                loseAlarmRewritesForTests--
                return
            }
            // In front already, so going in front again only replaces the notification; should
            // Android refuse it all the same, the plain way still carries the sentence, and for the
            // rest of this alarm it is the only way tried (goInFront logs the refusal once).
            val id = if (endedAlarm != null) NOTIFICATION_ENDED_ALARM else NOTIFICATION_ALARM
            val inFront = (testAlarm || endedAlarm != null) && !inFrontRewriteRefused &&
                goInFront(id, notification).also { if (!it) inFrontRewriteRefused = true }
            if (!inFront) updateAlarmNotification(notification, id)
        }.onFailure {
            alarmNotificationShown = alarmNotificationShown?.notPosted()
            DiagnosticLog.add(LOG_TAG, "alarm notification not rewritten: ${it.javaClass.simpleName}")
        }
    }

    /**
     * Android lists the alarm notification with other words than those last written ([shown]): a
     * rewrite was lost on the way. Two ways are known, and Android reports neither to the app:
     * - Two calls of startForeground within milliseconds (the test alarm and the alarm that says
     *   monitoring ended, whose tone fails at the start). Android's service record keeps the
     *   notification in one field. The post of the first call writes that field back when it is
     *   done, without the lock; if that falls between the two moments in which the second call
     *   sets the field and reads it, Android posts the first notification a second time and the
     *   second never (`ServiceRecord.postNotification`, "save it for amending next time"; read in
     *   the sources of Android 13 and 16, and seen on both: in 3 of 11,196 test alarms of a loop
     *   Android's event log has the first notification twice and the second not at all).
     * - Android drops updates of an app that posts more than about five a second.
     *
     * One that is not listed is not lost in this sense: it was swiped away or taken away, and does
     * not come back from here. While the first post of an alarm waits or its look is still to come
     * ([postAlarm]), that look comes first. At most [LOST_REWRITES_MAX] times in a row: a phone
     * that lists other words than those written, for whatever reason, is not asked every second.
     */
    private fun alarmNotificationLost(shown: AlarmNotificationText): Boolean {
        if (alarmPost != null || alarmPostWaits) return false
        val id = if (endedAlarm != null) NOTIFICATION_ENDED_ALARM else NOTIFICATION_ALARM
        val listed = runCatching {
            getSystemService(NotificationManager::class.java).activeNotifications.firstOrNull { it.id == id }
        }.getOrNull() ?: return false
        val extras = listed.notification.extras
        val same = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() == shown.title &&
            extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() == shown.written
        if (same) {
            lostRewrites = 0
            return false
        }
        if (lostRewrites >= LOST_REWRITES_MAX) return false
        lostRewrites++
        val line = "the alarm notification stands with older words, written again ($lostRewrites)"
        DiagnosticLog.add(LOG_TAG, line)
        // For the big run, which looks for it in logcat: outside the test that loses a rewrite on
        // purpose, several in a row would mean that the comparison itself is wrong.
        if (debuggable()) android.util.Log.w(LOG_TAG, line)
        return true
    }

    /**
     * Once a second while an alarm runs: [alarmNotificationToneChanged]. Ends with the alarm. The
     * next one is planned first: a rewrite plans it anew (buildAlarmNotification), and there is
     * only ever one.
     */
    private val alarmToneNoteTick = object : Runnable {
        override fun run() {
            if (!alarmRunsWithNotification()) return
            handler.postDelayed(this, ALARM_TONE_NOTE_TICK_MS)
            alarmNotificationToneChanged(checkListed = true)
        }
    }

    /** [resume] cancelled the alarm notification of the process that died; Android may still list it. */
    private var oldAlarmCancelled = false

    /** The post of an alarm that waits, or the look after it; see [postAlarm]. */
    private var alarmPost: Runnable? = null

    /** The first post of an alarm waits; until it is out, changes of its text are only kept. */
    private var alarmPostWaits = false

    /**
     * Posts the notification of an alarm that begins, whose sound and vibration run already.
     *
     * At once, except after a restart (F41) while Android still lists the alarm notification of the
     * process that died, which [resume] cancelled. Until Android has handled that cancel, a post
     * under the same id counts as an update; above about five posts a second Android drops it
     * without a word and then carries out the cancel: the alarm would sound without its notification
     * and without its screen; "acknowledge" would be left on the media card and in the app only. So
     * the post waits until the old one is gone, and is a new notification then, which Android never
     * drops. Until then the old one stands, with a working "acknowledge". Posting over the old one
     * instead of cancelling it is no way out: SystemUI opens the alarm screen only for a
     * notification that is added, not for an update (Android 13 to 16, `onEntryAdded`). After
     * [OLD_ALARM_WAIT_MS] it is posted in any case.
     *
     * Then one look after [ALARM_STANDS_MS]: an alarm that sounds without its notification gets it
     * back. One swiped away within that time (possible from Android 14 on) comes back once. After
     * a wait that ran out, the look may still see the old one; then there is one more look, after
     * [ALARM_STANDS_LATE_MS].
     *
     * The end of the alarm, by "acknowledge", a stop or the stream that is back, ends both
     * ([forgetAlarmPost]).
     */
    private fun postAlarm(post: () -> Unit) {
        forgetAlarmPost()
        if (Faults.alarmNoticeLost && oldAlarmCancelled) {
            // A change of the text does not post it either.
            alarmPostWaits = true
            return
        }
        val wait = oldAlarmCancelled && alarmListed()
        oldAlarmCancelled = false
        if (!wait) {
            post()
            lookAfterAlarm()
            return
        }
        // Set again by a change of the text during the wait, which is posted at its end.
        alarmNotificationShown = null
        alarmPostWaits = true
        val until = clock() + ((if (debuggable()) oldAlarmWaitForTestsMs else null) ?: OLD_ALARM_WAIT_MS)
        val look = object : Runnable {
            override fun run() {
                val listed = alarmListed()
                if (listed && clock() < until) {
                    handler.postDelayed(this, OLD_ALARM_LOOK_MS)
                    return
                }
                forgetAlarmPost()
                if (!watchdog.snapshot.alarmSounding) return
                val changed = alarmNotificationShown
                if (changed == null) post() else postAgain(changed)
                // Posted while Android still listed the old one: the next look may see that one.
                lookAfterAlarm(oncePerhapsTooEarly = listed)
            }
        }
        alarmPost = look
        handler.postDelayed(look, OLD_ALARM_LOOK_MS)
    }

    private fun lookAfterAlarm(oncePerhapsTooEarly: Boolean = false, afterMs: Long = ALARM_STANDS_MS) {
        if (Faults.alarmGuardOff) return
        val look = Runnable {
            alarmPost = null
            val shown = alarmNotificationShown ?: return@Runnable
            if (!watchdog.snapshot.alarmSounding) return@Runnable
            if (alarmListed()) {
                if (oncePerhapsTooEarly) lookAfterAlarm(afterMs = ALARM_STANDS_LATE_MS)
                return@Runnable
            }
            DiagnosticLog.add(LOG_TAG, "the notification of the alarm does not stand, posted again")
            postAgain(shown)
        }
        alarmPost = look
        handler.postDelayed(look, (if (debuggable()) alarmStandsForTestsMs else null) ?: afterMs)
    }

    /** The alarm notification with the words of [shown], as an alarm that begins: it alerts and opens the screen. */
    private fun postAgain(shown: AlarmNotificationText) = getSystemService(NotificationManager::class.java)
        .notify(NOTIFICATION_ALARM, buildAlarmNotification(shown.title, shown.text, shown.outageSinceMs))

    /**
     * Writes a change of the alarm notification that stands, [notification] just built by
     * [buildAlarmNotification]. While the first post still waits ([postAlarm]) nothing is posted:
     * it would be the update the wait is there to avoid. The words are kept ([alarmNotificationShown])
     * and go out at the end of the wait.
     */
    private fun updateAlarmNotification(notification: Notification, id: Int = NOTIFICATION_ALARM) {
        if (!alarmPostWaits) getSystemService(NotificationManager::class.java).notify(id, notification)
    }

    private fun forgetAlarmPost() {
        alarmPost?.let(handler::removeCallbacks)
        alarmPost = null
        alarmPostWaits = false
    }

    private fun alarmListed(): Boolean = (debuggable() && oldAlarmListedForTests) || runCatching {
        getSystemService(NotificationManager::class.java).activeNotifications.any { it.id == NOTIFICATION_ALARM }
    }.getOrDefault(false)

    /**
     * A notice that only informs, on a channel of its own: switching it off leaves the alarm alone.
     * [warning]: a failed start (F22a), amber as in the app; the others are indigo.
     */
    private fun buildNoticeNotification(title: String, text: String, warning: Boolean = false): Notification =
        Notification.Builder(this, CHANNEL_NOTICES)
            .notice()
            .setSmallIcon(R.drawable.ic_stat_monitor)
            .setColor(getColor(if (warning) R.color.notification_warning else R.color.notification_accent))
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(openApp())
            .setAutoCancel(true)
            .build()

    /**
     * The ongoing notification. [title] is the short state, the same as on the media card, never a
     * fixed "monitoring is on" that would stand also during an alarm; [text] the details below it.
     */
    private fun buildNotification(content: OngoingContent): Notification =
        buildNotification(content.title, content.text, content.picture, content.buttons, content.pictureOnLockScreen)

    private fun buildNotification(
        title: String,
        text: String,
        picture: ByteArray?,
        buttons: OngoingButtons,
        pictureOnLockScreen: Boolean,
    ): Notification {
        val builder = Notification.Builder(this, CHANNEL_MONITORING).alone(NotificationGroups.MONITORING)
        // Shows the monitor like a music player, so it is obvious where the sound comes from.
        session?.let { builder.setStyle(Notification.MediaStyle().setMediaSession(it.platformToken)) }
        if (picture != null) {
            // F11a: where Android shows the plain notification; the media card takes the picture
            // from the session. Without the lock screen chosen, what the lock screen may show of
            // this notification has no picture either.
            builder.setLargeIcon(Icon.createWithData(picture, 0, picture.size))
            if (!pictureOnLockScreen) builder.setPublicVersion(buildNotification(title, text, null, buttons, pictureOnLockScreen))
        }
        builder
            .setSmallIcon(R.drawable.ic_stat_monitor)
            .setColor(getColor(R.color.notification_accent))
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openApp())
            // Updates never make a sound, whatever the user sets for the channel.
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        // Android takes the buttons of a media card from the session (updateButtons). These are
        // for places that show the plain notification, and they follow the card: "stop" asks
        // first (F11), "confirm" never stands where "stop" was, and during the alarm and the lock
        // after it there is none.
        when (buttons) {
            OngoingButtons.NONE -> Unit
            OngoingButtons.ANSWER_STOP -> builder
                .addAction(notificationAction(R.string.action_cancel, ACTION_CANCEL, REQUEST_CANCEL))
                .addAction(notificationAction(R.string.action_confirm, ACTION_CONFIRM, REQUEST_CONFIRM))
            OngoingButtons.STOP -> builder.addAction(notificationAction(R.string.action_stop, ACTION_ASK_STOP, REQUEST_STOP))
        }
        return builder.build()
    }

    /** The buttons of the plain notification. */
    private enum class OngoingButtons { NONE, ANSWER_STOP, STOP }

    private fun ongoingButtons(): OngoingButtons = when {
        acknowledgeOffered || clock() < cardLockedUntilMs -> OngoingButtons.NONE
        cardQuestion == CardQuestion.STOP -> OngoingButtons.ANSWER_STOP
        else -> OngoingButtons.STOP
    }

    /**
     * What the ongoing notification shows, to tell whether it changed. The picture counts by
     * identity: every new picture is a new array, and comparing the bytes would cost for nothing.
     */
    private class OngoingContent(
        val title: String,
        val text: String,
        val picture: ByteArray?,
        val buttons: OngoingButtons,
        val pictureOnLockScreen: Boolean,
    ) {
        override fun equals(other: Any?): Boolean = other is OngoingContent &&
            title == other.title && text == other.text && picture === other.picture &&
            buttons == other.buttons && pictureOnLockScreen == other.pictureOnLockScreen

        override fun hashCode(): Int = title.hashCode() * 31 + text.hashCode()
    }

    private fun ongoingContent(title: String, text: String, picture: ByteArray?): OngoingContent =
        OngoingContent(title, text, picture, ongoingButtons(), pictureOnLockScreen)

    /**
     * Writes the ongoing notification, paced by [ongoingPacer]: Android sheds an app's updates
     * of notifications above five a second, the alarm's among them. A change within the gap is
     * written at its end, the latest only; the same content is not written again.
     */
    private fun writeOngoing(content: OngoingContent) {
        forgetPendingOngoing()
        // Never later: a change of the picture, so that the notification shows the card's (F11a);
        // above all one that has to go (with an outage, when the screen goes off, N4). And the
        // "stop" button that has no place beside the alarm (F11), also right after going in front.
        // All of them are rare.
        val before = ongoingWritten
        val urgent = before != null && (
            before.picture !== content.picture ||
                (before.buttons != OngoingButtons.NONE && content.buttons == OngoingButtons.NONE)
            )
        val wait = ongoingPacer.waitMs(content, clock(), urgent, ::ongoingStands) ?: return
        if (wait > 0) {
            pendingOngoing = content
            handler.postDelayed(writePendingOngoing, wait)
            return
        }
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(content))
        wroteOngoing(content, unpaced = urgent)
    }

    /**
     * Notes a write of the ongoing notification. One that did not wait for the gap (urgent, or in
     * front) may come right behind other posts and be shed by Android, which the app cannot see:
     * it is written once more at the end of the gap, so that what stands is what was meant.
     */
    private fun wroteOngoing(content: OngoingContent, unpaced: Boolean) {
        ongoingPacer.wrote(content, clock(), unpaced)
        ongoingWritten = content
        if (unpaced) {
            pendingOngoing = content
            handler.postDelayed(writePendingOngoing, ONGOING_GAP_MS)
        }
    }

    /**
     * The service went in front, never delayed, with [content]: that write counts for the pace as
     * well, and one that was due before is overtaken by it.
     */
    private fun wroteOngoingInFront(content: OngoingContent) {
        forgetPendingOngoing()
        wroteOngoing(content, unpaced = true)
    }

    private fun ongoingStands(): Boolean = runCatching {
        getSystemService(NotificationManager::class.java).activeNotifications.any { it.id == NOTIFICATION_ID }
    }.getOrDefault(true)

    /** Nothing written later: the notification went with the front, or a new one came in front. */
    private fun forgetPendingOngoing() {
        handler.removeCallbacks(writePendingOngoing)
        pendingOngoing = null
    }

    private fun notificationAction(name: Int, action: String, request: Int): Notification.Action =
        Notification.Action.Builder(
            null,
            getString(name),
            PendingIntent.getService(
                this,
                request,
                Intent(this, MonitorService::class.java).setAction(action),
                PendingIntent.FLAG_IMMUTABLE,
            ),
        ).build()

    companion object {
        private const val ACTION_START = "io.github.sanieldous.napreceiver.action.START"

        /** The commands of the media card. The tests send them the way the card does. */
        @VisibleForTesting
        const val ACTION_STOP = "io.github.sanieldous.napreceiver.action.STOP"

        private const val EXTRA_URL = "url"
        private const val EXTRA_BACKGROUND_URL = "backgroundUrl"
        private const val EXTRA_AUDIO_ONLY = "audioOnlyInBackground"
        private const val EXTRA_CAMERA_ID = "cameraId"
        private const val EXTRA_DEVICE_ID = "deviceId"
        private const val ACTION_ACKNOWLEDGE = "io.github.sanieldous.napreceiver.action.ACKNOWLEDGE"

        @VisibleForTesting
        const val ACTION_MUTE = "io.github.sanieldous.napreceiver.action.MUTE"

        @VisibleForTesting
        const val ACTION_CONFIRM = "io.github.sanieldous.napreceiver.action.CONFIRM"

        @VisibleForTesting
        const val ACTION_CANCEL = "io.github.sanieldous.napreceiver.action.CANCEL"

        /** F11: "stop" in the plain notification, which asks first like the card. */
        @VisibleForTesting
        const val ACTION_ASK_STOP = "io.github.sanieldous.napreceiver.action.ASK_STOP"

        /** Requests of the service's own pending intents: 0 opens the app, 2 and 3 belong to the alarm. */
        private const val REQUEST_STOP = 1
        private const val REQUEST_CONFIRM = 8
        private const val REQUEST_CANCEL = 9

        /** Issue #261: "open setting" in the notification about a mode that silences alarms. */
        private const val REQUEST_DND_SETTINGS = 11

        /** O12: acknowledges the test alarm only; see [acknowledgeTestAlarm]. */
        private const val ACTION_ACKNOWLEDGE_TEST = "io.github.sanieldous.napreceiver.action.ACKNOWLEDGE_TEST"

        /** O12: the test alarm, through the real alarm of the service. */
        private const val ACTION_TEST_ALARM = "io.github.sanieldous.napreceiver.action.TEST_ALARM"

        /** Issue #98: monitoring was running when the app was updated. */
        private const val ACTION_RESUME_AFTER_UPDATE = "io.github.sanieldous.napreceiver.action.RESUME_AFTER_UPDATE"

        /** F41: stands for the start without an intent with which Android restarts a sticky service. Debug builds only. */
        @VisibleForTesting
        const val ACTION_RESTARTED_FOR_TESTS = "io.github.sanieldous.napreceiver.action.RESTARTED_FOR_TESTS"

        /** How long the card waits for the second tap. */
        @VisibleForTesting
        const val CARD_QUESTION_MS = 5_000L

        private const val CARD_LOCK_MS = 8_000L
        private const val TEST_ALARM_LOCK_MARGIN_MS = 10_000L

        /** F23: how often the alarm notification looks whether its sentence about the tone changed. */
        private const val ALARM_TONE_NOTE_TICK_MS = 1_000L

        /** Issue #414: so often in a row the alarm notification is written again when a rewrite was lost. */
        private const val LOST_REWRITES_MAX = 5

        /** [postAlarm]: how often it looks whether the old alarm notification is gone, and how long at most. */
        private const val OLD_ALARM_LOOK_MS = 20L
        private const val OLD_ALARM_WAIT_MS = 2_000L

        /** [postAlarm]: when it looks whether the notification of the alarm stands. */
        private const val ALARM_STANDS_MS = 1_000L
        private const val ALARM_STANDS_LATE_MS = 5_000L
        private const val LEVEL_SECONDS = 5

        /** F11a: lines about waits of the player in the background, at most this many a run. */
        private const val MAX_BACKGROUND_WAIT_LINES = 30

        /** The time of the picture's failure in the minute line, as the log writes its times. */
        private val MINUTE_LINE_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")

        private const val LEVEL_STEPS = 5
        private const val CHANNEL_MONITORING = NotificationChannels.MONITORING
        private const val CHANNEL_ALARM = NotificationChannels.ALARM
        private const val CHANNEL_NOTICES = NotificationChannels.NOTICES
        private const val CHANNEL_WARNING = NotificationChannels.WARNING
        private const val NOTIFICATION_BATTERY = 4
        private const val NOTIFICATION_MOVED = 5

        private const val MOVE_ATTEMPTS = 2
        private const val BATTERY_CHECK_SECONDS = 30
        private const val BATTERY_FIRST_CHECK_SECONDS = 5
        private const val NOTIFICATION_ID = 1

        /**
         * At least this long between two writes of the ongoing notification, at most two a second:
         * Android sheds an app's updates above five a second, and the alarm's would go with them.
         */
        private const val ONGOING_GAP_MS = 500L

        /** The alarm of monitoring and the test alarm. */
        private const val NOTIFICATION_ALARM = 2

        /** F41, issue #395: the alarm that says monitoring ended, in front; see [soundEndedAlarm]. */
        private const val NOTIFICATION_ENDED_ALARM = 11

        /** F25: "connection is back", apart from the alarm (Interruption uses 7, RestartNotice 6). */
        @VisibleForTesting
        const val NOTIFICATION_BACK = 8
        private const val NOTIFICATION_START_FAILURE = 3

        /** Issue #261: a mode that silences alarms came on during monitoring. */
        @VisibleForTesting
        const val NOTIFICATION_DND = 9
        private const val LOG_TAG = "Monitor"
        private const val LOG_WATCHDOG = "Watchdog"
        private const val MAX_DROPPED_VIDEO_FRAMES_TO_NOTIFY = 50
        private const val TICK_MS = 1_000L

        /**
         * Issue #312: a probe the playback thread has not carried out after this long says that it
         * stands still. More than a tick, so that a probe sent just before a tick is not late at it;
         * the watchdog then needs the detection time (3 s or more) on top of the last sound.
         */
        private const val PROBE_LATE_MS = 1_500L

        /** Debug builds: how often a playback thread held for tests looks whether it may go on. */
        private const val HANG_POLL_MS = 20L

        /**
         * Issue #316: the line the next process writes into its log as "last crash" after the app
         * ended its own process. Fixed: no address, no camera name, no credentials.
         */
        private const val WEDGE_NOTE = "PlaybackWedged: the app ended its process, a stop of the player was not carried out"

        /** Issue #190: a picture that waits this long for the video size is said in the log. */
        private const val SIZE_WAIT_LOG_MS = 3_000L
        /**
         * Media3 ends a track of an RTSP session when no RTP packet of it came for this long
         * (`RtspMediaSource.Factory.setTimeoutMs`, 8 seconds by default), for good: in 1.11.1 the
         * loader of that track is cancelled and nothing of it is read again in this session. That
         * would end the sound of a camera that sends nothing during silence (F19a) after 8 seconds
         * of quiet, and a camera that needs longer than that from PLAY to its first packet would
         * never start (review item 3). The app sees an outage by itself (F19), so Media3 waits
         * for a day.
         */
        private const val RTP_TIMEOUT_MS = 24 * 60 * 60 * 1_000L
        private const val BACKGROUND_DELAY_MS = 10_000L
        private const val SDK_LOCAL_NETWORK = 37
        private const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        private const val RATE_LOG_SECONDS = 5

        /** F41: the value the last command returned to Android. Debug builds only. */
        @Volatile
        @VisibleForTesting
        var startResultForTests: Int? = null

        /** F41: tests let the service be refused going in front, as Android may do after a restart. */
        @Volatile
        @VisibleForTesting
        var refuseForegroundForTests: Boolean = false

        /**
         * Issue #414: so many of the next rewrites of the alarm notification do not arrive, as when
         * Android loses one: the app takes them for posted.
         */
        @Volatile
        @VisibleForTesting
        var loseAlarmRewritesForTests: Int = 0

        /** F41: tests let Android seem slow to carry out a cancel: the alarm notification counts as listed. */
        @Volatile
        @VisibleForTesting
        var oldAlarmListedForTests: Boolean = false

        /** F41: tests set how long the notification of an alarm waits for the old one to go. */
        @Volatile
        @VisibleForTesting
        var oldAlarmWaitForTestsMs: Long? = null

        /** F41: tests set when the service looks whether the notification of an alarm stands. */
        @Volatile
        @VisibleForTesting
        var alarmStandsForTestsMs: Long? = null

        /** F33: tests say whether a call is going on, in the place of the phone. */
        @Volatile
        @VisibleForTesting
        var callForTests: Boolean? = null

        /**
         * Issue #261, point 4: tests say whether the sound goes to a Bluetooth device, in the place
         * of the phone; the emulator has none. Debug builds only.
         */
        @Volatile
        @VisibleForTesting
        var bluetoothOutputForTests: Boolean? = null

        /** O12: tests let the test alarm end by itself sooner. Debug builds only. */
        @Volatile
        @VisibleForTesting
        var testAlarmLimitForTestsMs: Long? = null

        /** F38: tests put their own answers in the place of the questions to the network. */
        @Volatile
        @VisibleForTesting
        var locatorForTests: CameraLocating? = null

        /** N4a: tests let the player find no Wi-Fi and no cable, as on a phone without them. Debug builds only. */
        @Volatile
        @VisibleForTesting
        var noHomeNetworkForTests: Boolean = false

        /** N4a: tests let the player go a way of the kind "through a VPN", unbound. Debug builds only. */
        @Volatile
        @VisibleForTesting
        var throughVpnForTests: Boolean = false

        /**
         * N4a: tests let the player go the way through a VPN app over mobile data, with its real
         * check against these addresses; the default network of the emulator stands in for the
         * VPN. Debug builds only.
         */
        @Volatile
        @VisibleForTesting
        var throughVpnOverMobileDataForTests: SourceAddresses? = null

        /** N4a: on that way, tests let the VPN name no DNS server, so a camera name is not looked up. Debug builds only. */
        @Volatile
        @VisibleForTesting
        var vpnWithoutNameServerForTests: Boolean = false

        /** Unbound and unchecked like the way through a VPN, for [throughVpnForTests]. */
        private object ThroughVpnForTests : CameraNetwork {
            override fun resolve(host: String): List<InetAddress> = InetAddress.getAllByName(host).toList()
            override fun bind(socket: Socket) = Unit
            override fun bind(socket: DatagramSocket) = Unit
            override val kind: WayKind get() = WayKind.THROUGH_VPN
        }

        /** F5b: tests renew the connection after seconds instead of hours. Debug builds only; read at the start. */
        @Volatile
        @VisibleForTesting
        var sessionRenewalForTests: SessionRenewal.Timing? = null

        /** F5b: tests switch the renewal off, to show what happens at the limit without it. Debug builds only; read at the start. */
        @Volatile
        @VisibleForTesting
        var sessionRenewalOffForTests: Boolean = false

        /** F5b: the frames of the video shown on the screen or the picture surface since the process began, for tests. */
        @Volatile
        @VisibleForTesting
        var shownVideoFrames: Long = 0

        /** Issue #280: the frames that left the video decoder, shown, skipped or dropped late, since the process began, for tests. */
        @Volatile
        @VisibleForTesting
        var videoFramesOut: Long = 0

        /** F14: tests may let the change to the background stream follow sooner. Debug builds only. */
        @Volatile
        @VisibleForTesting
        var backgroundDelayForTestsMs: Long? = null

        /** F11a: tests take the picture of the notification more often. Debug builds only; read at the start. */
        @Volatile
        @VisibleForTesting
        var pictureIntervalForTestsMs: Long? = null

        /** F11a: tests say whether the screen is off or locked, in the place of the phone. Debug builds only. */
        @Volatile
        @VisibleForTesting
        var screenLockedForTests: Boolean? = null

        /**
         * F11a: tests make the running video decoder fail once, the way an asynchronous error of
         * MediaCodec reaches the player. Cleared when it is used. Debug builds only.
         */
        @Volatile
        @VisibleForTesting
        var failVideoDecoderForTests = false

        /**
         * F11a: tests report the video renderer not ready, as one that waits for a frame would. In
         * the foreground the player then buffers; with the picture surface in the background it
         * must not. Debug builds only.
         */
        @Volatile
        @VisibleForTesting
        var videoNotReadyForTests = false

        /**
         * F11a: tests keep every decoded frame in the video decoder, a decoder that is stuck. With
         * the picture surface in the background the sound must not notice. Debug builds only.
         */
        @Volatile
        @VisibleForTesting
        var videoWithholdsFramesForTests = false

        /**
         * F11a: tests make the video renderer not ready even with the picture surface, as if that
         * guarantee were broken, to test the second line of defence. Debug builds only.
         */
        @Volatile
        @VisibleForTesting
        var videoHoldsPlayerForTests = false

        /**
         * Issue #312: while true, the playback thread of the player stands still from the next tick
         * on, as one that hangs in a decoder would: nothing is decoded or played, a stop waits, and
         * the camera's packets still arrive on Media3's own reading thread. False lets it go on.
         * Debug builds only: a release build never sends the message that waits.
         */
        @Volatile
        @VisibleForTesting
        var playbackThreadHangsForTests = false

        /**
         * Issue #312, review of PR #364: while true, the audio sink says it has sound to play,
         * whatever it has, so that Media3's audio renderer stays ready during a silence of the
         * camera, as on phones whose output does not run dry in its own eyes. The rule of the stuck
         * player must not take that for a hold. Debug builds only: a release build has no such sink.
         */
        @Volatile
        @VisibleForTesting
        var soundSinkPendingForTests = false

        /**
         * Issue #316: set by tests, the app does not end its process for a wedged playback, which
         * would end the tests too; it ends the service as if the process had died and calls this
         * (while monitoring is off, [WedgedProcess] only calls this). Null, as in every process
         * that a test did not touch, ends the process for real: the lifecycle block of the big run
         * drives that (`am instrument --no-restart`, see the pull request of issue #316).
         * Debug builds only: a release build never asks for it.
         */
        @Volatile
        @VisibleForTesting
        var processEndForTests: (() -> Unit)? = null

        /**
         * Issue #316, tests: the time limit of a connect to the camera in ms, 0 for the app's own
         * (F16). Longer than the 10 s of a wedge it stands for a name that is looked up without an
         * answer: the connect holds the playback thread, and the stops behind it wait. Debug builds only.
         */
        @Volatile
        @VisibleForTesting
        var connectTimeoutMsForTests: Int = 0

        /**
         * F5a, issue #180: tests make every new video decoder fail at its setup, as a real one can
         * (no decoder free, or none for the format), until they lift it. Debug builds only.
         */
        @Volatile
        @VisibleForTesting
        var newVideoDecoderFailsForTests = false

        /**
         * F8, issue #323: tests give the picture no decoder at all, as on a phone without one for
         * the camera's format: Media3 then names the picture track unplayable and selects it not.
         * Read when Media3 selects the tracks of a session. Debug builds only.
         */
        @Volatile
        @VisibleForTesting
        var noVideoDecoderForTests = false

        /**
         * Issue #180: tests make every running video decoder fail, as [failVideoDecoderForTests]
         * does once, until they lift it: each new decoder fails at its first render. Debug builds only.
         */
        @Volatile
        @VisibleForTesting
        var videoDecoderKeepsFailingForTests = false

        /**
         * Issue #180: tests make the setup of each new video decoder take this long, as a slow or
         * busy hardware decoder can; null for none. The decoder's own time counts in (issue #217);
         * one that refuses ([newVideoDecoderFailsForTests]) refuses after this long. Debug builds only.
         */
        @Volatile
        @VisibleForTesting
        var videoDecoderSetupDelayForTestsMs: Long? = null

        /**
         * Issue #180: tests make the release of each video decoder take this long, as a busy
         * hardware decoder's can; null for none. The decoder's own time counts in (issue #217).
         * Debug builds only.
         */
        @Volatile
        @VisibleForTesting
        var videoDecoderReleaseDelayForTestsMs: Long? = null

        /**
         * Issue #217: the most the playback thread of the latest player was granted to wait for
         * video decoders within one window of their shared budget, and the most those waits took.
         * Debug builds only.
         */
        @Volatile
        @VisibleForTesting
        var mostDecoderWaitsForTests: (() -> Pair<Long, Long>)? = null

        /**
         * The player commands a controller of the media session gets. Without the right to change
         * the playback only the commands that read: COMMAND_SET_VOLUME also covers mute() and
         * unmute(), and the player offers no device volume commands at all.
         */
        @VisibleForTesting
        fun playerCommandsFor(rights: Set<SessionRight>): Player.Commands =
            if (SessionRight.CHANGE_PLAYBACK in rights) {
                MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS
            } else {
                MediaSession.ConnectionResult.DEFAULT_UNTRUSTED_PLAYER_COMMANDS
            }

        /** The addresses may contain credentials. They only travel inside the app and are never logged. */
        fun startIntent(
            context: Context,
            url: String,
            backgroundUrl: String,
            audioOnlyInBackground: Boolean = false,
            cameraId: String = "",
            deviceId: String = "",
        ): Intent =
            Intent(context, MonitorService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_URL, url)
                .putExtra(EXTRA_BACKGROUND_URL, backgroundUrl)
                .putExtra(EXTRA_AUDIO_ONLY, audioOnlyInBackground)
                // F38: the stored camera and the id it can be found again by.
                .putExtra(EXTRA_CAMERA_ID, cameraId)
                .putExtra(EXTRA_DEVICE_ID, deviceId)

        /** Mutes the sound of the monitor on this phone, or unmutes it. */
        fun muteIntent(context: Context): Intent =
            Intent(context, MonitorService::class.java).setAction(ACTION_MUTE)

        fun stopIntent(context: Context): Intent =
            Intent(context, MonitorService::class.java).setAction(ACTION_STOP)

        fun acknowledgeIntent(context: Context): Intent =
            Intent(context, MonitorService::class.java).setAction(ACTION_ACKNOWLEDGE)

        /** O12: acknowledges the test alarm, and nothing else. */
        fun acknowledgeTestIntent(context: Context): Intent =
            Intent(context, MonitorService::class.java).setAction(ACTION_ACKNOWLEDGE_TEST)

        /** O12: sounds the test alarm, from the app in front; refused while monitoring runs. */
        fun testAlarmIntent(context: Context): Intent =
            Intent(context, MonitorService::class.java).setAction(ACTION_TEST_ALARM)

        /** Issue #98: started in front by the receiver of an update of the app. */
        fun resumeAfterUpdateIntent(context: Context): Intent =
            Intent(context, MonitorService::class.java).setAction(ACTION_RESUME_AFTER_UPDATE)
    }
}
