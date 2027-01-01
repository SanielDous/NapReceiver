package io.github.sanieldous.napreceiver

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.alarm.AlarmToneNote
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.ConnectionFailure
import io.github.sanieldous.napreceiver.core.camera.ConnectionTestResult
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.camera.StreamTrack
import io.github.sanieldous.napreceiver.core.camera.TrackKind
import io.github.sanieldous.napreceiver.core.discovery.FoundCamera
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.settings.CameraSettings
import io.github.sanieldous.napreceiver.core.settings.SettingsCategory
import io.github.sanieldous.napreceiver.core.start.DeviceState
import io.github.sanieldous.napreceiver.core.start.SetupSituation
import io.github.sanieldous.napreceiver.core.start.SetupStep
import io.github.sanieldous.napreceiver.core.start.StartProblem
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.LastCheck
import io.github.sanieldous.napreceiver.device.BatteryNow
import io.github.sanieldous.napreceiver.discovery.FoundStream
import io.github.sanieldous.napreceiver.discovery.SearchState
import io.github.sanieldous.napreceiver.discovery.StreamsResult
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.LiveCheck
import io.github.sanieldous.napreceiver.ui.AlarmToneNotes
import io.github.sanieldous.napreceiver.ui.CameraChoice
import io.github.sanieldous.napreceiver.ui.CameraScreen
import io.github.sanieldous.napreceiver.ui.CameraSearchDialog
import io.github.sanieldous.napreceiver.ui.CamerasScreen
import io.github.sanieldous.napreceiver.ui.HomeScreen
import io.github.sanieldous.napreceiver.ui.LocalHomeInsets
import io.github.sanieldous.napreceiver.ui.LogScreen
import io.github.sanieldous.napreceiver.ui.MonitorUi
import io.github.sanieldous.napreceiver.ui.NapTheme
import io.github.sanieldous.napreceiver.ui.SettingsNav
import io.github.sanieldous.napreceiver.ui.SettingsScreen
import io.github.sanieldous.napreceiver.ui.SetupScreen
import io.github.sanieldous.napreceiver.ui.StartCheckDialog
import io.github.sanieldous.napreceiver.ui.StreamPickDialog
import io.github.sanieldous.napreceiver.ui.noteHelpForTests
import java.util.Locale
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Issue #264, block 6 of the big run: every screen of the app in the eight languages, at three font
 * scales and in the window sizes of small and usual phones, tablets and foldables, checked with
 * [ScreenChecks]: no text cut off, overlapped or hidden behind a pinned button, the safety notes,
 * the state and "Acknowledge alarm" in view, touch targets of 48 dp, a label on whatever can be
 * tapped. One test per language, size and font scale; it shows the screens one after the other
 * with made-up states (no camera, no network) and fails once with every finding of them.
 *
 * The pipeline has one emulator (an upright phone), so every size is simulated, as in
 * [HomeLayoutUiTest]: the screen is drawn in a box of the size in dp at a density that fits it on
 * the emulator, with that font scale, in that language ([LocalContext], [LocalResources],
 * [LocalConfiguration] with the window's width, height and smallest width, which decides on a large
 * screen), and with the bars of a phone: a status bar of 24 dp and a navigation bar of 48 dp, for
 * the home screen through [LocalHomeInsets] (it draws behind the bottom bar), for the others as
 * padding. The bars of the emulator itself are taken off. What the simulation cannot give: dialogs
 * open in a window of the emulator's own width (only their density and font scale are those of the
 * look), and the keyboard is never shown.
 *
 * Without arguments only [SMOKE] runs, in every pull request (shard 6), in about a minute. With the
 * instrumentation argument `screens=all` the whole matrix runs (block 6 of the big run). A slice of
 * it runs with any of `screensLanguages` (for example `es,it`), `screensSizes` (names of [LOOKS]),
 * `screensFonts` (`1.0,2.0`) and `screensCases` (ids of [Case]), each a comma-separated list.
 */
@RunWith(Parameterized::class)
class ScreenMatrixTest(private val run: Run) {

    /** A window: its name, its size in dp. */
    class Look(val name: String, val widthDp: Int, val heightDp: Int)

    /** One test: a language, a window and a font scale, and the screens shown in it. */
    class Run(
        val language: String,
        val look: Look,
        val fontScale: Float,
        val cases: List<Case>,
        private val subset: Boolean,
        /**
         * The counter-proof: the home screen drawn as before the picture made room for the safety
         * note and no fade says more is below ([noteHelpForTests] off); the check must find the note cut off.
         */
        val counterProof: Boolean = false,
    ) {
        override fun toString(): String =
            "$language-${look.name}-${look.widthDp}x${look.heightDp}-font$fontScale" +
                (if (subset) "-" + cases.joinToString("+") { it.id } else "") +
                if (counterProof) "-counter-proof" else ""
    }

    /** The screens and states shown, by the id the argument `screensCases` names them with. */
    enum class Case(val id: String) {
        HOME_NO_CAMERA("home-no-camera"),
        HOME_OFF("home-off"),
        HOME_CONNECTING("home-connecting"),
        HOME_CONNECTED("home-connected"),
        /** F5a: connected, but no new picture for a while ("Bild ist alt"), the longest words in place of the picture. */
        HOME_PICTURE_OLD("home-picture-old"),
        /** F5a, issue #180: and the decoder is off as well ("Bild hängt"). */
        HOME_PICTURE_STUCK("home-picture-stuck"),
        /** F8, issue #323: connected to a camera that sends sound only ("Diese Kamera sendet kein Bild"). */
        HOME_PICTURE_NONE("home-picture-none"),
        /** F8, issue #356: connected, and no decoder of this phone takes the picture ("Dieses Handy kann das Bild … nicht zeigen"). */
        HOME_PICTURE_UNPLAYABLE("home-picture-unplayable"),
        /**
         * #284: "Do not disturb" would silence the alarm and mutes the camera, and the sound goes
         * to Bluetooth; one way out, the button of the note about the alarm.
         */
        HOME_DEVICE_NOTES("home-device-notes"),
        /** #284: a mode of "Do not disturb" that lets alarms through mutes the camera; its own way out. */
        HOME_DND_VOLUME("home-dnd-volume"),
        HOME_INTERRUPTED("home-interrupted"),
        HOME_ALARM("home-alarm"),
        HOME_TEST_ALARM("home-test-alarm"),
        /** F23, issue #326: an alarm whose tone does not play, with the longest sentence (alarm volume zero). */
        HOME_ALARM_TONE_MISSING("home-alarm-tone-missing"),
        /** F23, issue #326: a test alarm silenced by a mode such as "Do not disturb", which is named. */
        HOME_TEST_ALARM_TONE_MISSING("home-test-alarm-tone-missing"),
        /**
         * F23, #284 (review of PR #344, S4): the fullest home screen of an alarm. A real alarm under
         * a mode that silences alarms: the sentence naming the mode on the card, and below it the
         * button of #284 to Android's page (its note is left out during an alarm).
         */
        HOME_ALARM_UNDER_MODE("home-alarm-under-mode"),
        HOME_ENDED("home-ended"),
        HOME_CAMERA_CHOICE("home-camera-choice"),
        START_CHECK("start-check"),
        ALARM_SCREEN("alarm-screen"),
        ALARM_SCREEN_TEST("alarm-screen-test"),
        SETUP_SAFETY_NOTE("setup-safety-note"),
        SETUP_LOCAL_NETWORK("setup-local-network"),
        SETUP_CAMERA("setup-camera"),
        SETUP_CONNECTION_TEST("setup-connection-test"),
        SETUP_NOTIFICATIONS("setup-notifications"),
        SETUP_BATTERY("setup-battery"),
        SETUP_TEST_ALARM("setup-test-alarm"),
        SETUP_TEST_ALARM_SOUNDING("setup-test-alarm-sounding"),
        /** F23, issue #326: the test alarm of the setup sounds, and its tone does not play. */
        SETUP_TEST_ALARM_TONE_MISSING("setup-test-alarm-tone-missing"),
        CAMERAS("cameras"),
        CAMERAS_LOCKED("cameras-locked-alarm"),
        CAMERA_FIND("camera-find"),
        CAMERA_SEARCH_DIALOG("camera-search-dialog"),
        CAMERA_SIGN_IN("camera-sign-in"),
        CAMERA_CHECK("camera-check"),
        /** F1, issue #356: the check of a main stream whose picture no decoder of this phone takes, with the hint to another stream. */
        CAMERA_CHECK_UNPLAYABLE("camera-check-unplayable"),
        STREAM_PICK("stream-pick-dialog"),
        CAMERA_EDIT("camera-edit"),
        CAMERA_EDIT_LOCKED("camera-edit-locked"),
        SETTINGS_LIST("settings-list"),
        SETTINGS_ALARM("settings-alarm"),
        SETTINGS_SOUND("settings-sound"),
        SETTINGS_WARNINGS("settings-warnings"),
        SETTINGS_DISPLAY("settings-display"),
        SETTINGS_CONNECTION("settings-connection"),
        SETTINGS_DIAGNOSTICS("settings-diagnostics"),
        SETTINGS_FILE("settings-file"),
        SETTINGS_SAFETY_NOTE("settings-safety-note"),
        LOG("log"),
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext

    /** The v2 rule, like the other UI tests: the old rules crash (see `CameraSetupUiTest`). */
    @get:Rule
    val compose = createComposeRule()

    /** The app's texts in the language of the run. */
    private val words: Resources = context.createConfigurationContext(
        Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag(run.language)) },
    ).resources

    private var shown by mutableStateOf<Case?>(null)
    private var focus: FocusManager? = null
    private var hostView: View? = null

    @Test
    fun everyScreenIsWholeAndInReach() {
        if (Case.LOG in run.cases) {
            DiagnosticLog.add(LOG_TAG, "screens check: a line of the log")
            DiagnosticLog.add(LOG_TAG, "screens check: a longer line of the log, which wraps on a narrow phone at a large font scale")
        }
        // The sentence about the alarm tone can be set by a test in the debug build only.
        val cases = run.cases.filter { BuildConfig.DEBUG || toneNote(it) == null }
        assumeTrue("Only the debug build lets a test set the sentence about the alarm tone (AlarmToneNotes)", cases.isNotEmpty())
        (run.cases - cases.toSet()).forEach { Log.i(LOG_TAG, "not looked at, this is no debug build: ${it.id} in ${run.language}, ${run.look.name}") }
        val checks = ScreenChecks(compose)
        val findings = ScreenFindings()
        if (run.counterProof) noteHelpForTests = false
        try {
            compose.setContent { Frame { shown?.let { case -> key(case) { Screen(case) } } } }
            for (case in cases) {
                val where = "${case.id} in ${run.language}, ${run.look.name} ${run.look.widthDp}x${run.look.heightDp} dp, font ${run.fontScale}"
                findings += runCatching {
                    // F23: the sentence about the tone, as the phone would have it during this case.
                    AlarmToneNotes.fixedForTests = toneNote(case)
                    compose.runOnIdle { shown = case }
                    compose.waitForIdle()
                    prepare(case)
                    checks.check(where, rules(case))
                }.getOrElse { listOf("$where: not shown: ${it.javaClass.simpleName}: ${it.message?.lineSequence()?.firstOrNull()}") }
            }
            compose.runOnIdle { shown = null }
        } finally {
            noteHelpForTests = true
            AlarmToneNotes.fixedForTests = null
        }
        if (run.counterProof) {
            // The check must be able to fail: the layout of main before PR 282 cut the note off.
            val note = words.getString(R.string.home_disclaimer).take(NOTE_START)
            assertTrue(
                "the check finds the safety note cut off in the layout before PR 282; it found: ${findings.list}",
                // A line of the note half behind the bottom of the screen, not any finding about it.
                findings.list.any { note in it && "home_bottom_actions" in it },
            )
            return
        }
        findings.assertNone(run.toString())
    }

    // ---- What each case shows ----

    @Composable
    private fun Screen(case: Case) {
        when (case) {
            Case.HOME_NO_CAMERA -> Home(MonitorUi(), camera = null)
            Case.HOME_OFF -> Home(MonitorUi())
            Case.HOME_CONNECTING -> Home(
                MonitorUi(
                    state = WatchdogState.INTERRUPTED,
                    starting = true,
                    stateText = words.getString(R.string.watchdog_connecting),
                    stateCause = words.getString(R.string.cause_no_data),
                    battery = BATTERY,
                ),
            )
            Case.HOME_CONNECTED -> Home(
                MonitorUi(
                    state = WatchdogState.CONNECTED,
                    stateText = words.getString(R.string.watchdog_connected),
                    levelDbfs = LEVEL_DBFS,
                    battery = BATTERY,
                    quietMinutes = QUIET_MINUTES,
                ),
            )
            Case.HOME_PICTURE_OLD, Case.HOME_PICTURE_STUCK -> Home(
                MonitorUi(
                    state = WatchdogState.CONNECTED,
                    stateText = words.getString(R.string.watchdog_connected),
                    levelDbfs = LEVEL_DBFS,
                    battery = BATTERY,
                    quietMinutes = QUIET_MINUTES,
                    pictureOld = true,
                    videoOff = case == Case.HOME_PICTURE_STUCK,
                ),
            )
            Case.HOME_PICTURE_NONE -> Home(
                MonitorUi(
                    state = WatchdogState.CONNECTED,
                    stateText = words.getString(R.string.watchdog_connected),
                    levelDbfs = LEVEL_DBFS,
                    battery = BATTERY,
                    quietMinutes = QUIET_MINUTES,
                    noPictureTrack = true,
                ),
            )
            Case.HOME_PICTURE_UNPLAYABLE -> Home(
                MonitorUi(
                    state = WatchdogState.CONNECTED,
                    stateText = words.getString(R.string.watchdog_connected),
                    levelDbfs = LEVEL_DBFS,
                    battery = BATTERY,
                    quietMinutes = QUIET_MINUTES,
                    noPictureTrack = true,
                    pictureUnplayable = true,
                ),
            )
            Case.HOME_DEVICE_NOTES -> Home(
                MonitorUi(
                    state = WatchdogState.CONNECTED,
                    stateText = words.getString(R.string.watchdog_connected),
                    levelDbfs = LEVEL_DBFS,
                    battery = BATTERY,
                    quietMinutes = QUIET_MINUTES,
                    volumeZero = true,
                    volumeZeroByDnd = true,
                    alarmSilencedByDnd = true,
                    soundOnBluetooth = true,
                ),
            )
            Case.HOME_DND_VOLUME -> Home(
                MonitorUi(
                    state = WatchdogState.CONNECTED,
                    stateText = words.getString(R.string.watchdog_connected),
                    levelDbfs = LEVEL_DBFS,
                    battery = BATTERY,
                    quietMinutes = QUIET_MINUTES,
                    volumeZero = true,
                    volumeZeroByDnd = true,
                ),
            )
            Case.HOME_INTERRUPTED -> Home(
                MonitorUi(
                    state = WatchdogState.INTERRUPTED,
                    stateText = words.getString(R.string.card_interrupted),
                    stateCause = words.getString(R.string.cause_no_data),
                    battery = BATTERY,
                ),
            )
            Case.HOME_ALARM, Case.HOME_ALARM_TONE_MISSING, Case.HOME_ALARM_UNDER_MODE -> Home(
                MonitorUi(
                    state = WatchdogState.ALARM,
                    stateText = words.getString(R.string.card_alarm),
                    // The longer cause of the store pictures (#256), in which the note stood behind
                    // "Acknowledge alarm" in Spanish, Italian and Dutch.
                    stateCause = words.getString(R.string.cause_player_error),
                    alarm = true,
                    alarmSounding = true,
                    battery = BATTERY,
                    alarmSilencedByDnd = case == Case.HOME_ALARM_UNDER_MODE,
                ),
            )
            Case.HOME_TEST_ALARM, Case.HOME_TEST_ALARM_TONE_MISSING -> Home(MonitorUi(testAlarmSounding = true))
            Case.HOME_ENDED -> Home(MonitorUi(endedUnexpectedly = true))
            Case.HOME_CAMERA_CHOICE -> Home(MonitorUi(), choices = CHOICES)
            Case.START_CHECK -> StartCheckDialog(problems = StartProblem.entries, onFix = { }, onStart = { }, onCancel = { })
            Case.ALARM_SCREEN -> Bars { AlarmScreen(cause = words.getString(R.string.cause_no_data), seconds = ALARM_SECONDS, repeatMinutes = REPEAT_MINUTES, onAcknowledge = { }, onOpenApp = { }) }
            Case.ALARM_SCREEN_TEST -> Bars {
                AlarmScreen(
                    cause = words.getString(R.string.cause_no_data),
                    seconds = ALARM_SECONDS,
                    repeatMinutes = REPEAT_MINUTES,
                    onAcknowledge = { },
                    onOpenApp = { },
                    title = words.getString(R.string.test_alarm_title),
                )
            }
            Case.SETUP_SAFETY_NOTE -> Setup(SetupStep.SAFETY_NOTE)
            Case.SETUP_LOCAL_NETWORK -> Setup(SetupStep.LOCAL_NETWORK)
            Case.SETUP_CAMERA -> Setup(SetupStep.CAMERA)
            Case.SETUP_CONNECTION_TEST -> Setup(SetupStep.CONNECTION_TEST)
            Case.SETUP_NOTIFICATIONS -> Setup(SetupStep.NOTIFICATIONS)
            Case.SETUP_BATTERY -> Setup(SetupStep.BATTERY)
            Case.SETUP_TEST_ALARM -> Setup(SetupStep.TEST_ALARM)
            Case.SETUP_TEST_ALARM_SOUNDING, Case.SETUP_TEST_ALARM_TONE_MISSING -> Setup(SetupStep.TEST_ALARM, sounding = true)
            Case.CAMERAS -> Bars { CamerasScreen(cameras = CHOICES, inUseId = CHOICES.first().id, monitoring = false, onOpen = { }, onAdd = { }, onBack = { }) }
            Case.CAMERAS_LOCKED -> Bars {
                CamerasScreen(cameras = CHOICES, inUseId = CHOICES.first().id, monitoring = true, onOpen = { }, onAdd = { }, onBack = { }, alarmSounding = true)
            }
            Case.CAMERA_FIND, Case.CAMERA_SIGN_IN, Case.CAMERA_CHECK -> CameraPage(stored = null)
            // The main stream's picture is one no decoder takes; the other streams show theirs.
            Case.CAMERA_CHECK_UNPLAYABLE -> CameraPage(stored = null) { url ->
                LiveCheck(if (url.endsWith("/stream1")) UNPLAYABLE_PICTURE else PICTURE_AND_SOUND, soundArrived = true, preview = null)
            }
            Case.CAMERA_SEARCH_DIALOG -> CameraSearchDialog(
                search = { flowOf(SearchState(cameras = FOUND, finished = true)) },
                onPick = { },
                onAllowLocalNetwork = { },
                onClose = { },
            )
            Case.STREAM_PICK -> StreamPickDialog(
                load = { StreamsResult.Found(STREAMS) },
                currentMain = STREAMS.first().url,
                currentBackground = STREAMS.last().url,
                onApply = { _, _ -> },
                onAllowLocalNetwork = { },
                onClose = { },
            )
            Case.CAMERA_EDIT -> CameraPage(stored = CAMERA)
            Case.CAMERA_EDIT_LOCKED -> CameraPage(stored = CAMERA, monitoring = true)
            Case.SETTINGS_LIST, Case.SETTINGS_SAFETY_NOTE -> Settings(null)
            Case.SETTINGS_ALARM -> Settings(SettingsCategory.ALARM)
            Case.SETTINGS_SOUND -> Settings(SettingsCategory.SOUND)
            Case.SETTINGS_WARNINGS -> Settings(SettingsCategory.WARNINGS)
            Case.SETTINGS_DISPLAY -> Settings(SettingsCategory.DISPLAY)
            Case.SETTINGS_CONNECTION -> Settings(SettingsCategory.CONNECTION)
            Case.SETTINGS_DIAGNOSTICS -> Settings(SettingsCategory.DIAGNOSTICS)
            Case.SETTINGS_FILE -> Settings(SettingsCategory.FILE)
            Case.LOG -> Bars { LogScreen(onBack = { }) }
        }
    }

    /** The way to the state a case shows, after it is on the screen. */
    private fun prepare(case: Case) {
        when (case) {
            Case.HOME_CAMERA_CHOICE -> {
                click("home_choose_camera")
                waitFor("home_camera_chooser")
            }
            Case.START_CHECK -> waitFor("start_check")
            Case.SETUP_SAFETY_NOTE, Case.SETUP_LOCAL_NETWORK, Case.SETUP_CAMERA, Case.SETUP_CONNECTION_TEST,
            Case.SETUP_NOTIFICATIONS, Case.SETUP_BATTERY, Case.SETUP_TEST_ALARM,
            -> waitFor("setup_page")
            Case.SETUP_TEST_ALARM_SOUNDING -> waitFor("setup_alarm_acknowledge")
            Case.SETUP_TEST_ALARM_TONE_MISSING -> waitFor("setup_alarm_tone_missing")
            Case.HOME_ALARM_TONE_MISSING, Case.HOME_TEST_ALARM_TONE_MISSING, Case.HOME_ALARM_UNDER_MODE,
            -> waitFor("home_alarm_tone_missing")
            Case.CAMERAS_LOCKED -> waitFor("cameras_acknowledge")
            Case.CAMERA_FIND -> waitFor("camera_find_again")
            Case.CAMERA_SEARCH_DIALOG -> waitFor("camera_search_result_${TAPO.host}")
            Case.CAMERA_SIGN_IN -> {
                pickTapo()
                click("camera_find_next")
                waitFor("camera_signin_found")
            }
            Case.CAMERA_CHECK -> {
                pickTapo()
                click("camera_find_next")
                waitFor("camera_signin_found")
                type("camera_user", "tester")
                type("camera_password", "secret")
                click("camera_signin_next")
                waitFor("camera_check_passed")
                hideKeyboard()
            }
            Case.CAMERA_CHECK_UNPLAYABLE -> {
                pickTapo()
                click("camera_find_next")
                waitFor("camera_signin_found")
                type("camera_user", "tester")
                type("camera_password", "secret")
                click("camera_signin_next")
                waitFor("camera_check_no_picture")
                hideKeyboard()
            }
            Case.STREAM_PICK -> waitFor("camera_streams_apply")
            Case.CAMERA_EDIT -> waitFor("camera_last_check")
            Case.SETTINGS_SAFETY_NOTE -> {
                compose.onNodeWithTag("settings_safety_note").performScrollTo()
                click("settings_safety_note")
                waitFor("safety_note")
            }
            Case.LOG -> waitFor("log_screen")
            else -> Unit
        }
        compose.waitForIdle()
    }

    /** What each case must show besides what every screen must. */
    private fun rules(case: Case): ScreenRules = when (case) {
        Case.HOME_NO_CAMERA, Case.HOME_OFF, Case.HOME_CONNECTING, Case.HOME_CONNECTED, Case.HOME_INTERRUPTED, Case.HOME_ENDED ->
            ScreenRules(covers = listOf(HOME_COVER), musts = homeMusts(), moreBelow = HOME_MORE_BELOW)
        // F5a: the words in place of the picture, whole. Reached by scrolling: at a large font on a
        // small phone the picture stands below the state and the fold, as it always has (CI run
        // 51502217574: de, phone-small, font 2.0, the words at 448 to 589 dp behind the buttons).
        Case.HOME_PICTURE_OLD, Case.HOME_PICTURE_STUCK, Case.HOME_PICTURE_NONE, Case.HOME_PICTURE_UNPLAYABLE ->
            ScreenRules(
                covers = listOf(HOME_COVER),
                musts = homeMusts() + Must.text(
                    "the words in place of the picture",
                    words.getString(
                        when (case) {
                            Case.HOME_PICTURE_STUCK -> R.string.home_picture_stuck
                            Case.HOME_PICTURE_NONE -> R.string.home_picture_none
                            Case.HOME_PICTURE_UNPLAYABLE -> R.string.home_picture_unplayable
                            else -> R.string.home_picture_old
                        },
                    ),
                    Room.REACHABLE,
                ),
                moreBelow = HOME_MORE_BELOW,
            )
        // #284: the notes about the phone and the way to Android's page of "Do not disturb".
        Case.HOME_DEVICE_NOTES ->
            ScreenRules(
                covers = listOf(HOME_COVER),
                musts = homeMusts() + listOf(
                    Must.tag("the note on the volume under Do not disturb", "home_volume_zero_dnd_hint", Room.REACHABLE),
                    Must.tag("the note on Do not disturb", "home_dnd_hint", Room.REACHABLE),
                    Must.tag("the way to Do not disturb", "home_open_dnd", Room.REACHABLE),
                    Must.tag("the note on Bluetooth", "home_bluetooth_hint", Room.REACHABLE),
                ),
                moreBelow = HOME_MORE_BELOW,
            )
        Case.HOME_DND_VOLUME ->
            ScreenRules(
                covers = listOf(HOME_COVER),
                musts = homeMusts() + listOf(
                    Must.tag("the note on the volume under Do not disturb", "home_volume_zero_dnd_hint", Room.REACHABLE),
                    Must.tag("the way to Do not disturb", "home_volume_zero_open_dnd", Room.REACHABLE),
                ),
                moreBelow = HOME_MORE_BELOW,
            )
        Case.HOME_ALARM, Case.HOME_TEST_ALARM ->
            ScreenRules(
                covers = listOf(HOME_COVER),
                musts = homeMusts() + Must.tag("acknowledge alarm", "home_acknowledge", Room.WHOLE_AT_REST),
                moreBelow = HOME_MORE_BELOW,
            )
        // F23, issue #326: besides, the sentence about the tone on the card, whole once scrolled to.
        Case.HOME_ALARM_TONE_MISSING ->
            ScreenRules(
                covers = listOf(HOME_COVER),
                musts = homeMusts() + listOf(
                    Must.tag("acknowledge alarm", "home_acknowledge", Room.WHOLE_AT_REST),
                    Must.tag("the sentence about the alarm tone", "home_alarm_tone_missing", Room.REACHABLE),
                ),
                moreBelow = HOME_MORE_BELOW,
            )
        // The test alarm under a mode, with monitoring off: besides, the way to the mode's page
        // below the card's sentence (review of PR #357).
        Case.HOME_TEST_ALARM_TONE_MISSING ->
            ScreenRules(
                covers = listOf(HOME_COVER),
                musts = homeMusts() + listOf(
                    Must.tag("acknowledge alarm", "home_acknowledge", Room.WHOLE_AT_REST),
                    Must.tag("the sentence about the alarm tone", "home_alarm_tone_missing", Room.REACHABLE),
                    Must.tag("the way to Do not disturb", "home_alarm_tone_missing_open_dnd", Room.REACHABLE),
                ),
                moreBelow = HOME_MORE_BELOW,
            )
        // Besides, the way to Android's page of "Do not disturb"; the note of #284 is left out
        // during an alarm (owner decision of 24.12.2026), which the test checks itself.
        Case.HOME_ALARM_UNDER_MODE ->
            ScreenRules(
                covers = listOf(HOME_COVER),
                musts = homeMusts() + listOf(
                    Must.tag("acknowledge alarm", "home_acknowledge", Room.WHOLE_AT_REST),
                    Must.tag("the sentence about the alarm tone", "home_alarm_tone_missing", Room.REACHABLE),
                    Must.tag("the way to Do not disturb", "home_open_dnd", Room.REACHABLE),
                ),
                moreBelow = HOME_MORE_BELOW,
            )
        Case.HOME_CAMERA_CHOICE, Case.START_CHECK, Case.CAMERA_SEARCH_DIALOG, Case.STREAM_PICK -> ScreenRules(dialogOnly = true)
        Case.ALARM_SCREEN, Case.ALARM_SCREEN_TEST -> ScreenRules(musts = listOf(Must.tag("acknowledge alarm", "alarm_acknowledge", Room.WHOLE_AT_REST)))
        Case.SETUP_SAFETY_NOTE -> ScreenRules(musts = listOf(SAFETY_NOTE))
        Case.SETUP_TEST_ALARM_SOUNDING -> ScreenRules(musts = listOf(Must.tag("acknowledge test alarm", "setup_alarm_acknowledge", Room.WHOLE_AT_REST)))
        Case.SETUP_TEST_ALARM_TONE_MISSING -> ScreenRules(
            musts = listOf(
                Must.tag("acknowledge test alarm", "setup_alarm_acknowledge", Room.WHOLE_AT_REST),
                Must.tag("the sentence about the alarm tone", "setup_alarm_tone_missing", Room.REACHABLE),
            ),
        )
        Case.CAMERAS_LOCKED -> ScreenRules(musts = listOf(Must.tag("acknowledge alarm", "cameras_acknowledge", Room.WHOLE_AT_REST)))
        Case.SETTINGS_SAFETY_NOTE -> ScreenRules(dialogOnly = true, musts = listOf(SAFETY_NOTE))
        Case.LOG -> ScreenRules(technicalTags = setOf("log_line"))
        // Issue #356: the hint to another stream and the way to it.
        Case.CAMERA_CHECK_UNPLAYABLE -> ScreenRules(
            musts = listOf(
                Must.tag("the hint to another stream", "camera_check_other_stream_hint", Room.REACHABLE),
                Must.tag("the way to another stream", "camera_check_streams", Room.REACHABLE),
            ),
        )
        else -> ScreenRules()
    }

    /** F23, issue #326: the sentence about the tone a case shows, or none. */
    private fun toneNote(case: Case): AlarmToneNote? = when (case) {
        Case.HOME_ALARM_TONE_MISSING, Case.SETUP_TEST_ALARM_TONE_MISSING -> AlarmToneNote.VOLUME_ZERO
        Case.HOME_TEST_ALARM_TONE_MISSING, Case.HOME_ALARM_UNDER_MODE -> AlarmToneNote.SILENCED_BY_MODE
        else -> null
    }

    /** O13, O11: the state with its first line at rest, and the safety note of the home screen reachable. */
    private fun homeMusts(): List<Must> = listOf(
        Must.tag("the state", "home_state", Room.FIRST_LINE_AT_REST),
        Must.text("the safety note", words.getString(R.string.home_disclaimer), Room.REACHABLE),
    )

    @Composable
    private fun Home(ui: MonitorUi, camera: Camera? = CAMERA, choices: List<CameraChoice> = emptyList()) {
        // A player that plays nothing, so that the buttons look as in the app.
        val player = remember { ExoPlayer.Builder(context).build() }
        DisposableEffect(player) { onDispose { player.release() } }
        HomeScreen(
            controller = player,
            camera = camera,
            cameraLoaded = true,
            credentialsLost = false,
            ui = ui,
            keepScreenOn = false,
            onStart = { },
            onStop = { },
            onAcknowledge = { },
            onDismissNotice = { },
            onDismissEnded = { },
            onOpenCamera = { },
            onOpenSettings = { },
            cameraChoices = choices,
        )
    }

    @Composable
    private fun Setup(step: SetupStep, sounding: Boolean = false) {
        Bars {
            SetupScreen(
                step = step,
                situation = SITUATION,
                camera = if (step in WITH_CAMERA) CAMERA else null,
                settings = AppSettings(),
                monitoring = false,
                deviceState = { NOTHING_YET },
                onTest = { ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER) },
                onFixStartProblem = { },
                onOpenCamera = { },
                onNext = { },
                onBack = if (step == SetupStep.SAFETY_NOTE) null else ({ }),
                testAlarmSounding = sounding,
                onTestAlarm = { },
                onAcknowledgeTestAlarm = { },
            )
        }
    }

    @Composable
    private fun CameraPage(
        stored: Camera?,
        monitoring: Boolean = false,
        check: suspend (String) -> LiveCheck = { LiveCheck(PICTURE_AND_SOUND, soundArrived = true, preview = null) },
    ) {
        Bars {
            CameraScreen(
                camera = stored,
                newId = { "new" },
                credentialsLost = false,
                monitoring = monitoring,
                busy = false,
                saveFailed = false,
                onTest = { ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER) },
                onTestAudioOnly = { ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER) },
                onAllowLocalNetwork = { },
                onSearch = { flowOf(SearchState(cameras = FOUND, finished = true)) },
                onFindStreams = { _, _, _, _, _ -> StreamsResult.Found(STREAMS) },
                onSave = { },
                onDelete = { },
                onBack = { },
                onCheck = check,
                lastCheck = stored?.let { LastCheck(LAST_CHECK_AT, it.settings.mainUrl, picture = true) },
            )
        }
    }

    @Composable
    private fun Settings(category: SettingsCategory?) {
        // "Advanced" open on every page, so that its rows are checked too.
        val nav = remember { SettingsNav(category = category, open = SettingsCategory.entries) }
        Bars {
            SettingsScreen(
                settings = AppSettings(),
                monitoring = false,
                onChange = { },
                fileNote = null,
                fileNoteNames = "",
                onExport = { },
                onImport = { },
                onShowSetup = { },
                onBack = { },
                nav = nav,
            )
        }
    }

    /** The bars of a phone, for the screens that keep clear of them themselves. */
    @Composable
    private fun Bars(content: @Composable () -> Unit) {
        Box(Modifier.fillMaxSize().padding(top = STATUS_BAR_DP.dp, bottom = NAVIGATION_BAR_DP.dp)) { content() }
    }

    /** The window of the run, see the class. */
    @Composable
    private fun Frame(content: @Composable () -> Unit) {
        val look = run.look
        val base = LocalContext.current
        val localized = remember(base) {
            object : ContextWrapper(base) {
                override fun getResources(): Resources = words
            }
        }
        val configuration = remember {
            Configuration(words.configuration).apply {
                screenWidthDp = look.widthDp
                screenHeightDp = look.heightDp
                smallestScreenWidthDp = minOf(look.widthDp, look.heightDp)
                orientation = if (look.widthDp > look.heightDp) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
                fontScale = run.fontScale
            }
        }
        focus = LocalFocusManager.current
        hostView = LocalView.current
        CompositionLocalProvider(
            LocalDensity provides Density(density(look), run.fontScale),
            LocalContext provides localized,
            LocalConfiguration provides configuration,
            LocalResources provides words,
            LocalHomeInsets provides WindowInsets(top = STATUS_BAR_DP.dp, bottom = NAVIGATION_BAR_DP.dp),
        ) {
            Box(
                Modifier
                    .size(look.widthDp.dp, look.heightDp.dp)
                    // The bars of the emulator are not those of the look.
                    .consumeWindowInsets(WindowInsets.safeDrawing)
                    .testTag(ScreenRules.FRAME_TAG),
            ) {
                NapTheme { content() }
            }
        }
    }

    /** As many pixels per dp as fit the look on the emulator, at most its own. */
    private fun density(look: Look): Float {
        val metrics = context.resources.displayMetrics
        return minOf(metrics.density, metrics.widthPixels / look.widthDp.toFloat(), metrics.heightPixels * FIT / look.heightDp)
    }

    // ---- Steps ----

    private fun waitFor(tag: String) {
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
    }

    /**
     * The search finds several cameras, so none is chosen and "Next" does nothing until one is
     * (run 51454118584: the sign-in page never came). The first one, the Tapo, is chosen.
     */
    private fun pickTapo() {
        waitFor("camera_search_result_${TAPO.host}")
        click("camera_search_result_${TAPO.host}")
        waitFor("camera_find_next")
    }

    /** By its action, not by a tap: at a large font the button may stand below the fold. */
    private fun click(tag: String) {
        compose.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
    }

    private fun type(tag: String, text: String) {
        compose.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.SetText) { it(AnnotatedString(text)) }
        compose.waitForIdle()
    }

    /** The keyboard away, should typing have brought it: the window of the test must keep its size. */
    private fun hideKeyboard() {
        compose.runOnIdle { focus?.clearFocus(force = true) }
        val until = SystemClock.elapsedRealtime() + KEYBOARD_MS
        while (SystemClock.elapsedRealtime() < until && keyboardShown()) SystemClock.sleep(POLL_MS)
        compose.waitForIdle()
    }

    private fun keyboardShown(): Boolean {
        var shown = false
        instrumentation.runOnMainSync {
            val insets = hostView?.let(ViewCompat::getRootWindowInsets)
            shown = insets?.isVisible(WindowInsetsCompat.Type.ime()) == true
        }
        return shown
    }

    companion object {
        private const val LOG_TAG = "ScreenMatrixTest"
        private const val UI_WAIT_MS = 10_000L
        private const val KEYBOARD_MS = 3_000L
        private const val POLL_MS = 100L

        /** The bars of a phone: status bar, and the navigation bar (as [HomeLayoutUiTest] gives them). */
        const val STATUS_BAR_DP = 24
        const val NAVIGATION_BAR_DP = 48

        /** The share of the emulator's height the screen may take: the window is a little smaller. */
        private const val FIT = 0.85f

        val LANGUAGES = listOf("en", "de", "es", "fr", "it", "nl", "pl", "pt-BR")
        val FONTS = listOf(1f, 1.3f, 2f)

        val SMALL_PHONE = Look("phone-small", 320, 640)
        val PHONE = Look("phone", 411, 891)

        /** The phone of the store pictures (spec 12.7 R5a). */
        val STORE_PHONE = Look("store-phone", 411, 731)
        val FOLDABLE_OUTER = Look("foldable-outer", 360, 800)
        val FOLDABLE_INNER = Look("foldable-inner", 673, 841)
        val TABLET_LANDSCAPE = Look("tablet-landscape", 1280, 800)
        val TABLET_UPRIGHT = Look("tablet-upright", 800, 1280)
        /** Enough of the safety note to know it in a finding, which quotes the start of a text. */
        const val NOTE_START = 16

        val LOOKS = listOf(SMALL_PHONE, PHONE, STORE_PHONE, FOLDABLE_OUTER, FOLDABLE_INNER, TABLET_LANDSCAPE, TABLET_UPRIGHT)

        /**
         * The pull requests' sample, about a minute: the safety note of the home screen during an
         * alarm on the store phone in Spanish (half a line of it stood above "Acknowledge alarm" in
         * the store pictures, at font scale 1.0) and in German; the alarm screen and the safety note
         * of the setup at twice the font on a small phone in French; a page of the settings; a tablet.
         */
        val SMOKE = listOf(
            Run("es", STORE_PHONE, 1f, listOf(Case.HOME_ALARM), subset = true),
            // The layout of main before PR 282: the check must find the note behind the buttons. On
            // the store phone without a camera picture the note now fits even so (run 51306813604,
            // nothing more below); on the small phone at 1.3 it stands wholly below the fold.
            Run("es", SMALL_PHONE, 1.3f, listOf(Case.HOME_ALARM), subset = true, counterProof = true),
            Run("de", STORE_PHONE, 1f, listOf(Case.HOME_ALARM), subset = true),
            Run("fr", SMALL_PHONE, 2f, listOf(Case.ALARM_SCREEN, Case.SETUP_SAFETY_NOTE), subset = true),
            Run("pl", PHONE, 1.3f, listOf(Case.SETTINGS_ALARM), subset = true),
            // #320: the names under "Advanced" whole, long words divided at a syllable.
            // With the list: the values of the categories at twice the font, which may end with "…"
            // after three lines (S3) and in no other line; the log says "allowed" where one does.
            Run("de", SMALL_PHONE, 2f, listOf(Case.SETTINGS_LIST, Case.SETTINGS_ALARM, Case.SETTINGS_DIAGNOSTICS), subset = true),
            Run("nl", SMALL_PHONE, 2f, listOf(Case.SETTINGS_ALARM, Case.SETTINGS_DIAGNOSTICS), subset = true),
            Run("it", TABLET_LANDSCAPE, 1f, listOf(Case.HOME_ALARM), subset = true),
            // #284: the warning lines about the phone, at twice the font on the small phone, and
            // the check before the start with every problem, among them "Do not disturb".
            Run("de", SMALL_PHONE, 2f, listOf(Case.HOME_DEVICE_NOTES, Case.HOME_DND_VOLUME, Case.START_CHECK), subset = true),
            Run("pl", SMALL_PHONE, 1.3f, listOf(Case.HOME_DEVICE_NOTES, Case.HOME_DND_VOLUME), subset = true),
            // The names of the assistant's parts, measured: in Polish they did not fit side by side
            // at font 1.3 on either phone and ended with "…" (review of #320, S2).
            Run("pl", SMALL_PHONE, 1.3f, listOf(Case.CAMERA_FIND, Case.CAMERA_SIGN_IN, Case.CAMERA_CHECK), subset = true),
            Run("pl", PHONE, 1.3f, listOf(Case.CAMERA_FIND), subset = true),
            // Big run 51456837247, block 6: the labels of the address fields stood above the room
            // Material keeps for them and were cut off, and "connection" of "Test connection" was
            // divided, at twice the font on the small phone; the fade stood over one pixel of
            // nothing on the inner screen of a foldable at 1.3.
            Run("en", SMALL_PHONE, 2f, listOf(Case.CAMERA_EDIT), subset = true),
            Run("en", FOLDABLE_INNER, 1.3f, listOf(Case.HOME_CONNECTED), subset = true),
            // The same run: "Batterijoptimalisatie" divided without a hyphen in the state of the step.
            Run("nl", SMALL_PHONE, 2f, listOf(Case.SETUP_BATTERY), subset = true),
            // Screens block of run 51514408221: the label of the main stream's address in its border,
            // cut in seven languages at font 1.3 on the small phone.
            Run("de", SMALL_PHONE, 1.3f, listOf(Case.CAMERA_EDIT), subset = true),
            Run("it", SMALL_PHONE, 1.3f, listOf(Case.CAMERA_EDIT), subset = true),
            // The words in place of the picture, whole (big run 51456837247, block 6): without an
            // alarm and in a test alarm at twice the font on the small phone, during an alarm on
            // the phone, and in a test alarm on the store phone.
            Run("it", SMALL_PHONE, 2f, listOf(Case.HOME_OFF, Case.HOME_TEST_ALARM), subset = true),
            Run("it", PHONE, 2f, listOf(Case.HOME_ALARM), subset = true),
            Run("de", STORE_PHONE, 2f, listOf(Case.HOME_TEST_ALARM), subset = true),
            // "Bild ist alt" and "Bild hängt", the longest of these words (review of #332), at twice
            // the font on the small phone, where they get smaller rather than be cut off.
            Run("de", SMALL_PHONE, 2f, listOf(Case.HOME_PICTURE_OLD, Case.HOME_PICTURE_STUCK), subset = true),
            // Issue #323: the words of a camera with sound only, in the same place.
            Run("de", SMALL_PHONE, 2f, listOf(Case.HOME_PICTURE_NONE), subset = true),
            // Issue #356: the words of a picture this phone cannot show, there and on the check page.
            Run("de", SMALL_PHONE, 2f, listOf(Case.HOME_PICTURE_UNPLAYABLE, Case.CAMERA_CHECK_UNPLAYABLE), subset = true),
            // Issue #326: the sentence about a missing alarm tone on the card and in the setup, at
            // twice the font on the small phone, and during an alarm on the store phone, where the
            // safety note stood whole without scrolling before.
            Run(
                "de",
                SMALL_PHONE,
                2f,
                listOf(
                    Case.HOME_ALARM_TONE_MISSING,
                    Case.HOME_TEST_ALARM_TONE_MISSING,
                    Case.SETUP_TEST_ALARM_TONE_MISSING,
                    Case.HOME_ALARM_UNDER_MODE,
                ),
                subset = true,
            ),
            Run("es", STORE_PHONE, 1f, listOf(Case.HOME_ALARM_TONE_MISSING), subset = true),
        ) +
            // Where the safety note is reached only by scrolling during an alarm (PR 282): the
            // acknowledge and the state must stand at rest; the log says how much of the note does.
            LANGUAGES.flatMap { language ->
                listOf(1.3f, 2f).map { font -> Run(language, SMALL_PHONE, font, listOf(Case.HOME_ALARM), subset = true) }
            }

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun runs(): List<Array<Any>> = plan(InstrumentationRegistry.getArguments()).map { arrayOf<Any>(it) }

        /** The runs the arguments ask for; see the class. An unknown name fails the class at once. */
        fun plan(arguments: Bundle): List<Run> {
            fun list(name: String): List<String>? =
                arguments.getString(name)?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.takeIf { it.isNotEmpty() }
            val languages = list("screensLanguages")
            val sizes = list("screensSizes")
            val fonts = list("screensFonts")
            val cases = list("screensCases")
            val whole = arguments.getString("screens") == "all"
            if (!whole && languages == null && sizes == null && fonts == null && cases == null) return SMOKE
            languages?.forEach { require(it in LANGUAGES) { "screensLanguages: unknown $it; known: $LANGUAGES" } }
            val looks = sizes?.map { name -> LOOKS.firstOrNull { it.name == name } ?: throw IllegalArgumentException("screensSizes: unknown $name; known: ${LOOKS.map { it.name }}") }
            val scales = fonts?.map { it.toFloatOrNull() ?: throw IllegalArgumentException("screensFonts: not a number: $it") }
            val picked = cases?.map { id -> Case.entries.firstOrNull { it.id == id } ?: throw IllegalArgumentException("screensCases: unknown $id; known: ${Case.entries.map { it.id }}") }
            return (languages ?: LANGUAGES).flatMap { language ->
                (looks ?: LOOKS).flatMap { look ->
                    (scales ?: FONTS).map { scale -> Run(language, look, scale, picked ?: Case.entries, subset = picked != null) }
                }
            }
        }

        private val HOME_COVER = Cover(tag = "home_bottom_actions", behind = "home_content")

        /** O13, F8: the fade above the bottom of the home screen while more is below. */
        private val HOME_MORE_BELOW = MoreBelow(tag = "home_more_below", content = "home_content")

        /** O13: every statement of the safety note of the setup and the settings, each whole in view once scrolled to. */
        private val SAFETY_NOTE = Must.tag("the safety note", "safety_note", Room.REACHABLE, eachText = true)

        private const val ALARM_SECONDS = 754L
        private const val REPEAT_MINUTES = 5
        private const val LEVEL_DBFS = -45
        private const val QUIET_MINUTES = 3

        /** 12 December 2026, 21:40 UTC: a made-up time of the last check. */
        private const val LAST_CHECK_AT = 1_797_111_600_000L
        private val BATTERY = BatteryNow(64, onCharger = false)

        private val CAMERA = Camera(
            "screen-matrix",
            CameraSettings(name = "Nursery", mainUrl = "rtsp://192.0.2.10:554/stream1", backgroundUrl = "rtsp://192.0.2.10:554/stream2"),
            Credentials("tester", "secret"),
        )
        private val CHOICES = listOf(
            CameraChoice("screen-matrix", "Nursery", "192.0.2.10"),
            CameraChoice("second", "Living room", "192.0.2.11"),
            CameraChoice("third", "Bedroom upstairs", "192.0.2.12"),
        )
        private val TAPO = FoundCamera(host = "192.0.2.10", model = "Tapo C110", deviceId = "urn:uuid:tapo", rtspPorts = listOf(554), onvif = true)
        private val FOUND = listOf(
            TAPO,
            FoundCamera(host = "192.0.2.11", name = "Reolink E1", rtspPorts = listOf(554)),
            FoundCamera(host = "192.0.2.99"),
        )
        private val STREAMS = listOf(
            FoundStream("mainStream", 2304, 1296, "rtsp://192.0.2.10:554/stream1"),
            FoundStream("minorStream", 1280, 720, "rtsp://192.0.2.10:554/stream2"),
            FoundStream("jpegStream", 640, 360, "rtsp://192.0.2.10:554/stream8"),
        )
        private val PICTURE_AND_SOUND = ConnectionTestResult.Reachable(
            listOf(StreamTrack(TrackKind.VIDEO, "H.264", "1920x1080"), StreamTrack(TrackKind.AUDIO, "AAC", "16000 Hz")),
        )
        /** Issue #356: a picture track no decoder of this phone takes, and sound. */
        private val UNPLAYABLE_PICTURE = ConnectionTestResult.Reachable(
            listOf(StreamTrack(TrackKind.VIDEO, "video/hevc", "2304x1296", playable = false), StreamTrack(TrackKind.AUDIO, "AAC", "16000 Hz")),
        )
        private val SITUATION = SetupSituation(localNetworkPermission = true)
        private val WITH_CAMERA = setOf(SetupStep.CONNECTION_TEST, SetupStep.NOTIFICATIONS, SetupStep.BATTERY, SetupStep.TEST_ALARM)

        /** A new phone: nothing allowed yet, battery optimisation on (as in `SetupPicturesTest`). */
        private val NOTHING_YET = DeviceState(
            mediaVolumePercent = 80,
            alarmVolumePercent = 70,
            bluetoothOutput = false,
            batteryOptimized = true,
            batteryPercent = 90,
            charging = true,
            localNetworkAllowed = false,
            notificationsAllowed = false,
        )
    }
}
