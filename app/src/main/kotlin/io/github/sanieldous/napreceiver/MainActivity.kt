package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.AppOpsManager
import android.app.PictureInPictureParams
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.gate.AlwaysAllowedGate
import io.github.sanieldous.napreceiver.core.gate.GateDecision
import io.github.sanieldous.napreceiver.core.gate.MonitoringGate
import io.github.sanieldous.napreceiver.core.settings.CameraSettings
import io.github.sanieldous.napreceiver.core.settings.SettingsSpec
import io.github.sanieldous.napreceiver.core.start.LineLimit
import io.github.sanieldous.napreceiver.core.start.PermissionAnswer
import io.github.sanieldous.napreceiver.core.start.StartProblem
import io.github.sanieldous.napreceiver.core.start.StartTicket
import io.github.sanieldous.napreceiver.core.view.PictureInPicture
import io.github.sanieldous.napreceiver.core.view.PictureInPictureSupport
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.CameraStore
import io.github.sanieldous.napreceiver.data.CrashNote
import io.github.sanieldous.napreceiver.data.LogExport
import io.github.sanieldous.napreceiver.data.PermissionMemory
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.StartTicketStore
import io.github.sanieldous.napreceiver.device.DeviceChecks
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.Interruption
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import io.github.sanieldous.napreceiver.playback.NotificationChannels
import io.github.sanieldous.napreceiver.playback.RestartNotice
import io.github.sanieldous.napreceiver.playback.StartedActivities
import io.github.sanieldous.napreceiver.ui.AppScreen
import io.github.sanieldous.napreceiver.ui.PictureInPictureWish
import io.github.sanieldous.napreceiver.ui.appBarStyle

/** The single activity (spec section 4, decision 1). It shows the picture; the service plays. */
class MainActivity : ComponentActivity() {

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller by mutableStateOf<MediaController?>(null)

    private var visible = false

    /** M9: the one place that decides whether monitoring may start. */
    private val gate: MonitoringGate = AlwaysAllowedGate

    /** The permission a start check asked for, until Android answers, and what was known before. */
    private var askedPermission: String? = null
    private var askedAtMs = 0L
    private var askedBefore = false
    private var rationaleBefore = false

    private val permissionRequest =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            val asked = askedPermission ?: return@registerForActivityResult
            askedPermission = null
            // Android no longer asks after two refusals and answers without a prompt. Then only its
            // settings can help. A refusal in a prompt that was shown is an answer (issue #261 (7)).
            val noLongerAsks = PermissionAnswer.androidNoLongerAsks(
                refused = result[asked] == false,
                answeredAfterMs = SystemClock.elapsedRealtime() - askedAtMs,
                askedBefore = askedBefore,
                rationaleBefore = rationaleBefore,
                rationaleAfter = shouldShowRequestPermissionRationale(asked),
                noPromptMs = noPromptMsForTests ?: PermissionAnswer.NO_PROMPT_MS,
            )
            if (result[asked] == false) {
                DiagnosticLog.add("App", "permission ${asked.substringAfterLast('.')} refused, Android no longer asks: $noLongerAsks")
            }
            if (noLongerAsks) openAppSettings()
        }

    private val deviceChecks by lazy { DeviceChecks(this) }


    /** 14.3: a tap on the notification after a restart of the phone, until the app is in front. */
    private var restartTapWaiting = false

    /** 14.3: the screens are asked to start monitoring, the way the start button does. */
    private var startRequested by mutableStateOf(false)

    /**
     * F9a: the app itself opened what comes in front (a settings page of Android, the browser, a
     * file or share dialog). Leaving the app that way gets no hint. Until the app is in front
     * again. (A permission prompt does not hide the app; it gets no hint either way.)
     */
    private var openedByApp = false

    /**
     * F9a: when the user last asked to end monitoring, on the clock of SystemClock.elapsedRealtime().
     * The service ends it within moments; until then the state still says that it runs.
     */
    private var stopAskedAtMs: Long? = null

    /** F8a, issue #242: the activity is shown in the small window of picture-in-picture. */
    private var inPictureInPicture by mutableStateOf(false)

    /** F8a: whether this phone, and Android for this app, offer picture-in-picture; read again on each return. */
    private var pictureInPictureSupport by mutableStateOf(PictureInPictureSupport.AVAILABLE)

    /** F8a: what the screens last said about the small window, and where the picture stands in the window. */
    private var pictureInPictureWish = PictureInPictureWish()
    private var pictureBounds: Rect? = null

    /** F8a: what Android was last told, so that it is told only what changed; null before the first time. */
    private var sentAutoEnter: Boolean? = null
    private var sentBounds: Rect? = null
    private val handler = Handler(Looper.getMainLooper())
    private val sendBounds = Runnable { updatePictureInPicture() }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Issue #316: the process never ends under a started activity (WedgedProcess).
        StartedActivities.register(this)
        // Issue #114, edge to edge: every screen is drawn behind the system bars and keeps clear of
        // them, of a cutout and of the keyboard itself (window insets). The symbols of the bars
        // follow the theme of the app (NapTheme), also after a turn or a change of the phone's
        // dark mode (issue #171), from the first frame on.
        enableEdgeToEdge(statusBarStyle = appBarStyle(), navigationBarStyle = appBarStyle())
        super.onCreate(savedInstanceState)
        // F43: a crash leaves one line behind, also one of the screens while monitoring runs.
        CrashNote.install(this)
        CrashNote.untold(this)?.let { note ->
            DiagnosticLog.add("App", "app ended after an error before this start: ${note.line}")
            // Issue #316: where Android did not start the service again, its last lines are told here.
            note.tail.forEach { DiagnosticLog.add("App", "${MonitorService.BEFORE_THE_END} $it") }
        }
        // N4, issue #142: a log file shared in an earlier run of the app does not stay in its cache.
        val appContext = applicationContext
        Thread { runCatching { LogExport.deleteLeftOver(appContext) } }.start()
        // Issue #93: the channels with their descriptions, so that the check before a start finds
        // the one of the alarm, and an install from before gets the alarm apart from the notices.
        NotificationChannels.ensure(this)
        // A tap counts once: not again when Android builds the activity anew from what it kept.
        if (savedInstanceState == null) takeRestartTap(intent)
        val cameras = CameraStore(this)
        migratePrototypeCamera(cameras)
        pictureInPictureSupport = readPictureInPictureSupport()
        inPictureInPicture = isInPictureInPictureMode
        setContent {
            AppScreen(
                controller = controller,
                cameras = cameras,
                settingsStore = SettingsStore(this),
                deviceState = deviceChecks::state,
                onFixStartProblem = ::fixStartProblem,
                startRequested = startRequested,
                onStartRequestTaken = { startRequested = false },
                onStart = ::startMonitoring,
                onStop = {
                    stopAskedAtMs = SystemClock.elapsedRealtime()
                    startService(MonitorService.stopIntent(this))
                },
                inPictureInPicture = inPictureInPicture,
                pictureInPictureSupport = pictureInPictureSupport,
                onPictureInPictureWish = { wish ->
                    if (wish != pictureInPictureWish) {
                        pictureInPictureWish = wish
                        updatePictureInPicture()
                    }
                },
                onPictureBounds = { bounds ->
                    // Moves with every frame of a scroll; Android hears of it once the picture rests.
                    if (bounds != pictureBounds) {
                        pictureBounds = bounds
                        handler.removeCallbacks(sendBounds)
                        handler.postDelayed(sendBounds, BOUNDS_SETTLE_MS)
                    }
                },
            )
        }
        connectController()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeRestartTap(intent)
    }

    /**
     * The activity handles a change of language itself (configChanges), so it is not built anew.
     * Issue #230: the channels then take the new language at once.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        NotificationChannels.followLanguage(this)
    }

    /**
     * F8a, issue #242: the small window opened or closed. Neither is a leaving of the app: the
     * activity stays started, so the main stream, the picture and the sound go on as they are, and
     * no hint comes (F9a). Closing the window stops the activity, which [onStop] handles as always.
     */
    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPictureInPicture = isInPictureInPictureMode
        logPictureInPicture(isInPictureInPictureMode)
        if (!isInPictureInPictureMode) updatePictureInPicture()
    }

    /**
     * F8a: takes whether the activity is in the window from Android, where the callback may have
     * come late or not at all. A change found here is written to the log as the callback writes it.
     */
    private fun followPictureInPicture() {
        val now = isInPictureInPictureMode
        if (now == inPictureInPicture) return
        inPictureInPicture = now
        logPictureInPicture(now)
    }

    private fun logPictureInPicture(on: Boolean) {
        DiagnosticLog.add("App", if (on) "picture-in-picture on" else "picture-in-picture off")
    }

    override fun onStart() {
        super.onStart()
        visible = true
        applyVideoSelection()
        // F8a: the end of the window may reach a stopped activity late or not at all (closed while
        // it was stopped); in sight again, the activity asks Android itself.
        followPictureInPicture()
        // 14.3: whoever has the app in front of them sees that monitoring is off. The hint after a
        // restart has done its job. F42: a run of this start of the phone that nobody ended is
        // said on the home screen; a marker of an earlier start goes.
        if (MonitorMode.state == WatchdogState.OFF) {
            Interruption.checkOnOpen(this)
            RestartNotice.cancel(this)
        }
    }

    override fun onResume() {
        super.onResume()
        openedByApp = false
        // F8a: the user may have allowed or forbidden picture-in-picture in Android's settings meanwhile.
        pictureInPictureSupport = readPictureInPictureSupport()
        followPictureInPicture()
        updatePictureInPicture()
        // Only now the app is in front, which Android wants for the start of the service.
        if (restartTapWaiting) {
            restartTapWaiting = false
            startRequested = true
        }
    }

    /**
     * 14.3, F41: notes a tap on the notification after a restart, or on "Monitoring ended
     * unexpectedly". It is carried out in [onResume]. Issue #261 (10): the activity is open to
     * every app, so only the ticket of the app's own notification makes it a start; any other
     * request opens the app the usual way.
     */
    private fun takeRestartTap(intent: Intent) {
        // The extras of another app may not even be readable: then it is a request without a ticket.
        val requested = runCatching { intent.hasExtra(RestartNotice.EXTRA_START) }.getOrDefault(true)
        if (!requested) return
        // Read as text only: a request of another type (the "true" of earlier versions) is no ticket.
        val carried = runCatching { intent.getStringExtra(RestartNotice.EXTRA_START) }.getOrNull()
        runCatching { intent.removeExtra(RestartNotice.EXTRA_START) }
        // Opened again from the list of recent apps, Android hands over the intent of the tap once more.
        val fromHistory = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        when (StartTicketStore(this).redeem(requested, carried, fromHistory)) {
            StartTicket.Verdict.ACCEPTED -> restartTapWaiting = true
            // Who sent it is not known here; the line names nothing of it, carries no ticket, and
            // comes at most once a minute, so that an app in front cannot fill the log.
            StartTicket.Verdict.REFUSED -> {
                ForTests.refusals++
                refusalLine.line(REFUSAL_LINE, SystemClock.elapsedRealtime())?.let { DiagnosticLog.add("Restart", it) }
            }
            StartTicket.Verdict.NONE, StartTicket.Verdict.FROM_HISTORY -> Unit
        }
    }

    override fun onStop() {
        // F10: in the background the service changes to the background stream.
        visible = false
        applyVideoSelection()
        // F9a: the app went out of sight. Turns are handled by the activity itself and do not
        // come here; a change Android rebuilds it for does, and says so.
        val stopping = stopAskedAtMs?.let { SystemClock.elapsedRealtime() - it < STOPPING_MS } ?: false
        LeaveNotice.left(this, changingConfiguration = isChangingConfigurations, openedByApp = openedByApp, stopping = stopping)
        super.onStop()
    }

    override fun onDestroy() {
        handler.removeCallbacks(sendBounds)
        controllerFuture?.let(MediaController::releaseFuture)
        controllerFuture = null
        controller = null
        super.onDestroy()
    }

    /**
     * F9a: every start of another activity from here passes this, also [startActivity] and the
     * launchers of activity results (file dialogs).
     */
    @Deprecated("Deprecated in ComponentActivity; overridden only to note that the app opened something.")
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        openedByApp = true
        // F8a: what the app opens itself does not shrink it into the small window. Android must
        // know before the other activity comes.
        updatePictureInPicture()
        try {
            super.startActivityForResult(intent, requestCode, options)
        } catch (failure: RuntimeException) {
            // Nothing opened: leaving the app later is a leaving again.
            openedByApp = false
            updatePictureInPicture()
            throw failure
        }
    }

    /**
     * F8a, issue #242: tells Android whether leaving the app now opens the small window (auto-enter,
     * [PictureInPicture.opensWhenLeaving]), and where the picture stands, so that the window grows
     * out of it. 16:9 like the picture; no actions of the app: Android's own buttons (expand,
     * close) are all the window has. Only what changed, and not while the window is open.
     */
    private fun updatePictureInPicture() {
        if (pictureInPictureSupport == PictureInPictureSupport.NOT_ON_THIS_PHONE || inPictureInPicture) return
        val wish = pictureInPictureWish
        val autoEnter = PictureInPicture.opensWhenLeaving(
            setting = wish.setting,
            support = pictureInPictureSupport,
            homeScreen = wish.homeScreen,
            monitoring = wish.monitoring,
            openedByApp = openedByApp,
        )
        // The place only counts where the window may open; within the window, or none.
        val area = Rect(0, 0, window.decorView.width, window.decorView.height)
        val bounds = pictureBounds?.takeIf { autoEnter && !it.isEmpty && area.contains(it) }
        if (autoEnter == sentAutoEnter && bounds == sentBounds) return
        val params = PictureInPictureParams.Builder()
            .setAspectRatio(Rational(PICTURE_WIDTH, PICTURE_HEIGHT))
            .setSourceRectHint(bounds)
            .setAutoEnterEnabled(autoEnter)
            .setSeamlessResizeEnabled(false)
            .build()
        runCatching { setPictureInPictureParams(params) }
            .onSuccess {
                if (autoEnter != sentAutoEnter) DiagnosticLog.add("App", "picture-in-picture when leaving the app: " + if (autoEnter) "on" else "off")
                sentAutoEnter = autoEnter
                sentBounds = bounds
            }
            .onFailure { DiagnosticLog.add("App", "picture-in-picture not set: ${it.javaClass.simpleName}") }
    }

    /** F8a: whether the phone has picture-in-picture, and whether the user left it on for this app. */
    private fun readPictureInPictureSupport(): PictureInPictureSupport {
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return PictureInPictureSupport.NOT_ON_THIS_PHONE
        val mode = getSystemService(AppOpsManager::class.java)
            ?.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_PICTURE_IN_PICTURE, Process.myUid(), packageName)
        return if (mode == null || mode == AppOpsManager.MODE_ALLOWED) PictureInPictureSupport.AVAILABLE else PictureInPictureSupport.OFF_IN_ANDROID
    }

    /** F27, F29, N5a: opens the way out of a problem that the checks before a start found. */
    private fun fixStartProblem(problem: StartProblem) {
        when (problem) {
            StartProblem.LOCAL_NETWORK_DENIED -> askFor(PERMISSION_LOCAL_NETWORK)
            StartProblem.NOTIFICATIONS_DENIED -> askFor(Manifest.permission.POST_NOTIFICATIONS)
            // Low or at zero, the same way out: to the level that wakes, above the limit of the warning.
            StartProblem.ALARM_VOLUME_OFF, StartProblem.ALARM_VOLUME_LOW -> deviceChecks.raiseAlarmVolume()
            // To the limit of the warning; the home screen offers this also with the warning
            // switched off, when the media volume is at zero during monitoring.
            StartProblem.MEDIA_VOLUME_LOW -> deviceChecks.raiseMediaVolumeTo(
                SettingsStore(this).load().lowMediaVolumePercent
                    ?: SettingsSpec.lowMediaVolumePercent.run { default ?: max },
            )
            // G4: the list of Android, without the permission that asks directly.
            StartProblem.BATTERY_OPTIMIZED ->
                open(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            // G3: the switch of this app in Android's list of full-screen notifications.
            StartProblem.FULL_SCREEN_DENIED -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                open(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.fromParts("package", packageName, null)))
            }
            // The page of the alarm channel in Android's settings, where it is switched on again.
            StartProblem.ALARM_CHANNEL_BLOCKED -> openChannel(NotificationChannels.ALARM)
            // One channel off: its page. Both: the list of the app's channels, where both are.
            StartProblem.NOTICE_CHANNELS_BLOCKED -> NotificationChannels.blockedNoticeChannels(this).singleOrNull()
                ?.let { openChannel(it) }
                ?: open(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
            // Issue #261: the page of "Do not disturb", or the list of modes on Android 15 and later,
            // where alarms are let through or the mode is ended. A phone without it lands on the
            // settings (see open).
            StartProblem.ALARMS_SILENCED_BY_DND -> open(DeviceChecks.doNotDisturbSettings())
            StartProblem.BLUETOOTH_OUTPUT, StartProblem.BATTERY_LOW, StartProblem.ALARM_VOLUME_FIXED -> Unit
        }
    }

    private fun askFor(permission: String) {
        val memory = PermissionMemory(this)
        askedPermission = permission
        askedBefore = memory.askedBefore(permission)
        rationaleBefore = shouldShowRequestPermissionRationale(permission)
        memory.noteAsked(permission)
        askedAtMs = SystemClock.elapsedRealtime()
        permissionRequest.launch(arrayOf(permission))
    }

    private fun openAppSettings() {
        open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    }

    /** The page of one notification channel of the app in Android's settings. */
    private fun openChannel(id: String) {
        open(
            Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                .putExtra(Settings.EXTRA_CHANNEL_ID, id),
        )
    }

    private fun open(intent: Intent) {
        // Not every phone has every settings page.
        runCatching { startActivity(intent) }
            .onFailure { runCatching { startActivity(Intent(Settings.ACTION_SETTINGS)) } }
    }

    private fun startMonitoring(camera: Camera) {
        if (gate.mayStartMonitoring() != GateDecision.Allowed) return
        stopAskedAtMs = null
        ContextCompat.startForegroundService(
            this,
            MonitorService.startIntent(
                this,
                camera.mainStreamUrl,
                camera.backgroundStreamUrl,
                camera.settings.audioOnlyInBackground,
                cameraId = camera.id,
                deviceId = camera.settings.deviceId.orEmpty(),
            ),
        )
    }

    /** Takes over the addresses and user name that the prototype kept, once. It never kept a password. */
    private fun migratePrototypeCamera(cameras: CameraStore) {
        val old = getSharedPreferences(PROTOTYPE_PREFERENCES, Context.MODE_PRIVATE)
        val url = old.getString(KEY_URL, null) ?: return
        if (cameras.isEmpty() && url.isNotBlank()) {
            val camera = Camera(
                id = cameras.newId(),
                settings = CameraSettings(
                    name = getString(R.string.default_camera_name),
                    mainUrl = url,
                    backgroundUrl = old.getString(KEY_BACKGROUND_URL, "").orEmpty(),
                ),
                credentials = Credentials(old.getString(KEY_USER, "").orEmpty(), ""),
            )
            // A keystore that fails may work next time; an address the store refuses never will.
            val failure = runCatching { cameras.save(camera) }.exceptionOrNull()
            if (failure != null && failure !is IllegalArgumentException) return
        }
        deleteSharedPreferences(PROTOTYPE_PREFERENCES)
    }

    private fun connectController() {
        val token = SessionToken(this, ComponentName(this, MonitorService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        controllerFuture = future
        future.addListener(
            {
                controller = runCatching { future.get() }.getOrNull()
                applyVideoSelection()
            },
            ContextCompat.getMainExecutor(this),
        )
    }

    /** The picture is wanted while the app is visible. */
    private fun applyVideoSelection() {
        MonitorMode.set(visible)
    }


    private companion object {
        const val PROTOTYPE_PREFERENCES = "prototype"
        const val KEY_URL = "url"
        const val KEY_USER = "user"
        const val KEY_BACKGROUND_URL = "backgroundUrl"

        /** F9a: how long after the user asked to end monitoring leaving the app gets no hint. */
        const val STOPPING_MS = 10_000L

        /** F8a: the shape of the small window, that of the picture; and how long the picture rests before Android hears where it is. */
        const val PICTURE_WIDTH = 16
        const val PICTURE_HEIGHT = 9
        const val BOUNDS_SETTLE_MS = 200L
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }

    object ForTests {
        /**
         * Issue #261 (7): the stopwatch of [PermissionAnswer] in tests; at zero only the rationale
         * says that Android no longer asks. Honoured in debuggable builds only.
         */
        @Volatile
        var noPromptMs: Long? = null

        /** Refused start requests since the last [resetRefusals], whether logged or not. */
        @Volatile
        var refusals: Int = 0

        fun resetRefusals() {
            refusals = 0
            refusalLine.reset()
        }
    }

    private val noPromptMsForTests: Long?
        get() = if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) ForTests.noPromptMs else null
}

/** Issue #261 (10): the refusal of a start request, at most once a minute (review of #283). */
private val refusalLine = LineLimit()
private const val REFUSAL_LINE = "request to start monitoring without the ticket of a notification: only opened"
