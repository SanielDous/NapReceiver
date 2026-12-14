package io.github.sanieldous.napreceiver.ui

import android.app.Activity
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import io.github.sanieldous.napreceiver.R
import io.github.sanieldous.napreceiver.core.alarm.AlarmSound
import io.github.sanieldous.napreceiver.core.settings.AlarmVolume
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.settings.CallBehavior
import io.github.sanieldous.napreceiver.core.settings.NoiseVibration
import io.github.sanieldous.napreceiver.core.settings.SettingsSpec
import io.github.sanieldous.napreceiver.core.settings.Theme
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Spec section 14: few basic settings, the rest under "Advanced" (S3), all of them in groups by
 * what they are about (issue #93). Each setting explains itself, shows its default and can be put
 * back to it (S4). A value that makes monitoring less safe shows what follows from it (S5).
 *
 * Only settings that already do something are shown. The others of section 14 appear together
 * with the function they belong to.
 */
@Composable
fun SettingsScreen(
    settings: AppSettings,
    monitoring: Boolean,
    onChange: ((AppSettings) -> AppSettings) -> Unit,
    fileNote: FileNote?,
    fileNoteNames: String,
    onExport: (Uri) -> Unit,
    onImport: (Uri) -> Unit,
    onShowSetup: () -> Unit,
    onBack: () -> Unit,
    testAlarmSounding: Boolean = false,
    testAlarmEnded: MonitorMode.TestAlarmEnded? = null,
    onTestAlarm: () -> Unit = {},
    onAcknowledgeTestAlarm: () -> Unit = {},
) {
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) onExport(uri)
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onImport(uri)
    }
    val default = remember { AppSettings() }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }
    var safetyNote by rememberSaveable { mutableStateOf(false) }
    var confirmVpnOverMobileData by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = { ScreenTopBar(title = stringResource(R.string.settings_title), onBack = onBack, backTag = "settings_back") },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (monitoring) {
                Text(
                    stringResource(R.string.settings_apply_on_next_start),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("settings_next_start"),
                )
            }

            // S3: the advanced settings join the groups they belong to. The switch for them stands
            // first, so that what it adds appears below it and not out of sight above. O11: one
            // element with its name, the role of a switch and its state, like the other switches.
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .toggleable(value = advanced, role = Role.Switch, onValueChange = { advanced = it })
                    .testTag("settings_advanced"),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.settings_advanced), style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.settings_advanced_text), style = MaterialTheme.typography.bodySmall)
                }
                Switch(checked = advanced, onCheckedChange = null)
            }

            GroupHeading(R.string.settings_group_alarm, "settings_group_alarm")
            NumberSetting(
                tag = "settings_grace",
                title = R.string.setting_grace_title,
                description = R.string.setting_grace_text,
                unit = SettingUnit.SECONDS,
                value = settings.gracePeriodSeconds,
                default = SettingsSpec.gracePeriodSeconds.default,
                min = SettingsSpec.gracePeriodSeconds.min,
                max = SettingsSpec.gracePeriodSeconds.max,
                warning = R.string.setting_grace_warning
                    .takeIf { settings.gracePeriodSeconds > SettingsSpec.gracePeriodSeconds.default },
                onChange = { onChange { current -> current.copy(gracePeriodSeconds = it) } },
            )
            SwitchSetting(
                tag = "settings_vibration",
                title = R.string.setting_vibration_title,
                description = R.string.setting_vibration_text,
                checked = settings.alarmVibration,
                default = default.alarmVibration,
                warning = R.string.setting_vibration_warning.takeIf { !settings.alarmVibration },
                onChange = { onChange { current -> current.copy(alarmVibration = it) } },
            )
            AlarmSoundSetting(
                soundUri = settings.alarmSoundUri,
                onChange = { uri -> onChange { current -> current.copy(alarmSoundUri = uri) } },
            )
            // O12: hear what was just chosen, the way of a real alarm; the screen stays open.
            TestAlarmControls(
                sounding = testAlarmSounding,
                ended = testAlarmEnded,
                monitoring = monitoring,
                repeatMinutes = settings.alarmRepeatMinutes,
                primary = false,
                tag = "settings_test_alarm",
                onStart = onTestAlarm,
                onAcknowledge = onAcknowledgeTestAlarm,
            )
            SwitchSetting(
                tag = "settings_alarm_maximum",
                title = R.string.setting_alarm_maximum_title,
                description = R.string.setting_alarm_maximum_text,
                checked = settings.alarmVolume == AlarmVolume.ALWAYS_MAXIMUM,
                default = default.alarmVolume == AlarmVolume.ALWAYS_MAXIMUM,
                onChange = { on ->
                    onChange { current -> current.copy(alarmVolume = if (on) AlarmVolume.ALWAYS_MAXIMUM else AlarmVolume.SYSTEM) }
                },
            )
            if (advanced) {
                NumberSetting(
                    tag = "settings_detection",
                    title = R.string.setting_detection_title,
                    description = R.string.setting_detection_text,
                    unit = SettingUnit.SECONDS,
                    value = settings.detectionTimeSeconds,
                    default = SettingsSpec.detectionTimeSeconds.default,
                    min = SettingsSpec.detectionTimeSeconds.min,
                    max = SettingsSpec.detectionTimeSeconds.max,
                    warning = R.string.setting_detection_warning
                        .takeIf { settings.detectionTimeSeconds > SettingsSpec.detectionTimeSeconds.default },
                    onChange = { onChange { current -> current.copy(detectionTimeSeconds = it) } },
                )
                SwitchSetting(
                    tag = "settings_silence_on_reconnect",
                    title = R.string.setting_silence_on_reconnect_title,
                    description = R.string.setting_silence_on_reconnect_text,
                    checked = settings.silenceAlarmOnReconnect,
                    default = default.silenceAlarmOnReconnect,
                    onChange = { onChange { current -> current.copy(silenceAlarmOnReconnect = it) } },
                )
                val rampSpec = SettingsSpec.alarmRampSeconds
                SwitchSetting(
                    tag = "settings_ramp",
                    title = R.string.setting_ramp_title,
                    description = R.string.setting_ramp_text,
                    checked = settings.alarmRampSeconds != null,
                    default = rampSpec.default != null,
                    onChange = { on -> onChange { current -> current.copy(alarmRampSeconds = if (on) rampSpec.default else null) } },
                )
                settings.alarmRampSeconds?.let { seconds ->
                    NumberSetting(
                        tag = "settings_ramp_seconds",
                        title = R.string.setting_ramp_seconds_title,
                        description = null,
                        unit = SettingUnit.SECONDS,
                        value = seconds,
                        default = rampSpec.default ?: rampSpec.min,
                        min = rampSpec.min,
                        max = rampSpec.max,
                        warning = R.string.setting_ramp_warning.takeIf { seconds > (rampSpec.default ?: rampSpec.min) },
                        onChange = { onChange { current -> current.copy(alarmRampSeconds = it) } },
                    )
                }
                NumberSetting(
                    tag = "settings_repeat",
                    title = R.string.setting_repeat_title,
                    description = R.string.setting_repeat_text,
                    unit = SettingUnit.MINUTES,
                    value = settings.alarmRepeatMinutes,
                    default = SettingsSpec.alarmRepeatMinutes.default,
                    min = SettingsSpec.alarmRepeatMinutes.min,
                    max = SettingsSpec.alarmRepeatMinutes.max,
                    warning = R.string.setting_repeat_warning
                        .takeIf { settings.alarmRepeatMinutes > SettingsSpec.alarmRepeatMinutes.default },
                    onChange = { onChange { current -> current.copy(alarmRepeatMinutes = it) } },
                )
                NumberSetting(
                    tag = "settings_reconnect_delay",
                    title = R.string.setting_reconnect_delay_title,
                    description = R.string.setting_reconnect_delay_text,
                    unit = SettingUnit.SECONDS,
                    value = settings.maxReconnectDelaySeconds,
                    default = SettingsSpec.maxReconnectDelaySeconds.default,
                    min = SettingsSpec.maxReconnectDelaySeconds.min,
                    max = SettingsSpec.maxReconnectDelaySeconds.max,
                    warning = R.string.setting_reconnect_delay_warning
                        .takeIf { settings.maxReconnectDelaySeconds > SettingsSpec.maxReconnectDelaySeconds.default },
                    onChange = { onChange { current -> current.copy(maxReconnectDelaySeconds = it) } },
                )
            }

            // Everything in this group is advanced.
            if (advanced) {
                GroupHeading(R.string.settings_group_sound, "settings_group_sound")
                SwitchSetting(
                    tag = "settings_call_quieter",
                    title = R.string.setting_call_quieter_title,
                    description = R.string.setting_call_quieter_text,
                    checked = settings.callBehavior == CallBehavior.DUCK,
                    default = default.callBehavior == CallBehavior.DUCK,
                    onChange = { on ->
                        onChange { current -> current.copy(callBehavior = if (on) CallBehavior.DUCK else CallBehavior.PAUSE_AND_RESUME) }
                    },
                )
                NoiseVibrationSetting(
                    value = settings.noiseVibration,
                    default = default.noiseVibration,
                    onChange = { choice -> onChange { current -> current.copy(noiseVibration = choice) } },
                )
                val hintSpec = SettingsSpec.silenceHintMinutes
                SwitchSetting(
                    tag = "settings_silence_hint",
                    title = R.string.setting_silence_hint_title,
                    description = R.string.setting_silence_hint_text,
                    checked = settings.silenceHintMinutes != null,
                    default = hintSpec.default != null,
                    onChange = { on -> onChange { current -> current.copy(silenceHintMinutes = if (on) hintSpec.default else null) } },
                )
                settings.silenceHintMinutes?.let { minutes ->
                    NumberSetting(
                        tag = "settings_silence_hint_minutes",
                        title = R.string.setting_silence_hint_minutes_title,
                        description = null,
                        unit = SettingUnit.MINUTES,
                        value = minutes,
                        default = hintSpec.default ?: hintSpec.min,
                        min = hintSpec.min,
                        max = hintSpec.max,
                        warning = null,
                        onChange = { onChange { current -> current.copy(silenceHintMinutes = it) } },
                    )
                }
            }

            GroupHeading(R.string.settings_group_warnings, "settings_group_warnings")
            val batterySpec = SettingsSpec.lowBatteryPercent
            SwitchSetting(
                tag = "settings_battery_warning",
                title = R.string.setting_battery_warning_title,
                description = R.string.setting_battery_warning_text,
                checked = settings.lowBatteryPercent != null,
                default = batterySpec.default != null,
                warning = R.string.setting_battery_warning_off.takeIf { settings.lowBatteryPercent == null },
                onChange = { on -> onChange { current -> current.copy(lowBatteryPercent = if (on) batterySpec.default else null) } },
            )
            settings.lowBatteryPercent?.let { percent ->
                NumberSetting(
                    tag = "settings_battery_warning_percent",
                    title = R.string.setting_battery_warning_percent_title,
                    description = null,
                    unit = SettingUnit.PERCENT,
                    value = percent,
                    default = batterySpec.default ?: batterySpec.min,
                    min = batterySpec.min,
                    max = batterySpec.max,
                    warning = R.string.setting_battery_warning_lowered
                        .takeIf { percent < (batterySpec.default ?: batterySpec.min) },
                    onChange = { onChange { current -> current.copy(lowBatteryPercent = it) } },
                )
            }
            if (advanced) {
                val volumeSpec = SettingsSpec.lowMediaVolumePercent
                SwitchSetting(
                    tag = "settings_volume_warning",
                    title = R.string.setting_volume_warning_title,
                    description = R.string.setting_volume_warning_text,
                    checked = settings.lowMediaVolumePercent != null,
                    default = volumeSpec.default != null,
                    warning = R.string.setting_volume_warning_off.takeIf { settings.lowMediaVolumePercent == null },
                    onChange = { on -> onChange { current -> current.copy(lowMediaVolumePercent = if (on) volumeSpec.default else null) } },
                )
                settings.lowMediaVolumePercent?.let { percent ->
                    NumberSetting(
                        tag = "settings_volume_warning_percent",
                        title = R.string.setting_volume_warning_percent_title,
                        description = null,
                        unit = SettingUnit.PERCENT,
                        value = percent,
                        default = volumeSpec.default ?: volumeSpec.min,
                        min = volumeSpec.min,
                        max = volumeSpec.max,
                        warning = null,
                        onChange = { onChange { current -> current.copy(lowMediaVolumePercent = it) } },
                    )
                }
                SwitchSetting(
                    tag = "settings_alarm_volume_warning",
                    title = R.string.setting_alarm_volume_warning_title,
                    description = R.string.setting_alarm_volume_warning_text,
                    checked = settings.warnOnLowAlarmVolume,
                    default = default.warnOnLowAlarmVolume,
                    warning = R.string.setting_alarm_volume_warning_off.takeIf { !settings.warnOnLowAlarmVolume },
                    onChange = { onChange { current -> current.copy(warnOnLowAlarmVolume = it) } },
                )
                SwitchSetting(
                    tag = "settings_bluetooth_warning",
                    title = R.string.setting_bluetooth_warning_title,
                    description = R.string.setting_bluetooth_warning_text,
                    checked = settings.warnOnBluetoothOutput,
                    default = default.warnOnBluetoothOutput,
                    warning = R.string.setting_bluetooth_warning_off.takeIf { !settings.warnOnBluetoothOutput },
                    onChange = { onChange { current -> current.copy(warnOnBluetoothOutput = it) } },
                )
            }

            GroupHeading(R.string.settings_group_display, "settings_group_display")
            SwitchSetting(
                tag = "settings_theme_system",
                title = R.string.setting_theme_title,
                description = R.string.setting_theme_text,
                checked = settings.theme == Theme.FOLLOW_SYSTEM,
                default = default.theme == Theme.FOLLOW_SYSTEM,
                onChange = { on -> onChange { current -> current.copy(theme = if (on) Theme.FOLLOW_SYSTEM else Theme.DARK) } },
            )
            if (advanced) {
                SwitchSetting(
                    tag = "settings_keep_screen_on",
                    title = R.string.setting_keep_screen_on_title,
                    description = R.string.setting_keep_screen_on_text,
                    checked = settings.keepScreenOnWithVideo,
                    default = default.keepScreenOnWithVideo,
                    onChange = { onChange { current -> current.copy(keepScreenOnWithVideo = it) } },
                )
                SwitchSetting(
                    tag = "settings_level_in_notification",
                    title = R.string.setting_level_notification_title,
                    description = R.string.setting_level_notification_text,
                    checked = settings.levelInNotification,
                    default = default.levelInNotification,
                    onChange = { onChange { current -> current.copy(levelInNotification = it) } },
                )
                // F11a: what the picture shows, where, and what it costs, before it is switched on.
                SwitchSetting(
                    tag = "settings_notification_picture",
                    title = R.string.setting_notification_picture_title,
                    description = R.string.setting_notification_picture_text,
                    checked = settings.notificationPicture,
                    default = default.notificationPicture,
                    warning = R.string.setting_notification_picture_warning.takeIf { settings.notificationPicture },
                    onChange = { onChange { current -> current.copy(notificationPicture = it) } },
                )
                // Only with the picture on; it keeps its value while that is off.
                SwitchSetting(
                    tag = "settings_picture_lock_screen",
                    title = R.string.setting_picture_lock_screen_title,
                    description = R.string.setting_picture_lock_screen_text,
                    checked = settings.pictureOnLockScreen,
                    default = default.pictureOnLockScreen,
                    warning = R.string.setting_picture_lock_screen_warning
                        .takeIf { settings.notificationPicture && settings.pictureOnLockScreen },
                    enabled = settings.notificationPicture,
                    onChange = { onChange { current -> current.copy(pictureOnLockScreen = it) } },
                )
                SwitchSetting(
                    tag = "settings_start_after_restart",
                    title = R.string.setting_start_after_restart_title,
                    description = R.string.setting_start_after_restart_text,
                    checked = settings.startAfterBoot,
                    default = default.startAfterBoot,
                    onChange = { onChange { current -> current.copy(startAfterBoot = it) } },
                )
            }

            // N4a, issue #131: everything in this group is advanced. Switching it on asks first (S5).
            if (advanced) {
                GroupHeading(R.string.settings_group_connection, "settings_group_connection")
                SwitchSetting(
                    tag = "settings_vpn_mobile",
                    title = R.string.setting_vpn_mobile_title,
                    description = R.string.setting_vpn_mobile_text,
                    checked = settings.vpnOverMobileData,
                    default = default.vpnOverMobileData,
                    warning = R.string.setting_vpn_mobile_warning.takeIf { settings.vpnOverMobileData },
                    onChange = { on ->
                        if (on) {
                            confirmVpnOverMobileData = true
                        } else {
                            onChange { current -> current.copy(vpnOverMobileData = false) }
                        }
                    },
                )
                // S3: unlike the other settings, this one holds for a running monitoring as well,
                // from its next connection attempt, either way; a connection that stands stays.
                if (monitoring) {
                    Text(
                        stringResource(R.string.setting_vpn_mobile_running),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("settings_vpn_mobile_running"),
                    )
                }
            }

            if (advanced) {
                GroupHeading(R.string.settings_group_diagnostics, "settings_group_diagnostics")
                DiagnosticLogSetting(
                    detailed = settings.diagnosticLog,
                    default = default.diagnosticLog,
                    onChange = { onChange { current -> current.copy(diagnosticLog = it) } },
                )
            }

            HorizontalDivider()
            // S7: settings and cameras as a file, without passwords.
            Text(
                stringResource(R.string.settings_file_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            Text(stringResource(R.string.settings_file_hint), style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(
                    onClick = { exporter.launch(EXPORT_FILE_NAME) },
                    modifier = Modifier.testTag("settings_export"),
                ) {
                    Text(stringResource(R.string.action_save_settings_file))
                }
                OutlinedButton(
                    // The service works with the stored camera while it runs.
                    onClick = { importer.launch(arrayOf("text/*", "application/octet-stream")) },
                    enabled = !monitoring,
                    modifier = Modifier.testTag("settings_import"),
                ) {
                    Text(stringResource(R.string.action_read_settings_file))
                }
            }
            if (monitoring) Text(stringResource(R.string.settings_file_not_while_monitoring), style = MaterialTheme.typography.bodySmall)
            fileNote?.let { note ->
                val text = when (note) {
                    FileNote.SAVED -> stringResource(R.string.settings_file_saved)
                    FileNote.SAVED_SOME_LEFT_OUT ->
                        stringResource(R.string.settings_file_saved) + " " + stringResource(R.string.settings_file_left_out, fileNoteNames)
                    FileNote.NOT_SAVED -> stringResource(R.string.settings_file_not_saved)
                    FileNote.NOT_READ -> stringResource(R.string.settings_file_not_read)
                    FileNote.NOT_WHILE_MONITORING -> stringResource(R.string.settings_file_not_while_monitoring)
                    FileNote.CAMERA_FAILED -> stringResource(R.string.settings_file_camera_failed)
                    FileNote.READ -> stringResource(R.string.settings_file_read)
                    FileNote.READ_CAMERA ->
                        stringResource(R.string.settings_file_read) + " " + stringResource(R.string.settings_file_camera, fileNoteNames)
                    FileNote.READ_CAMERA_WITHOUT_PASSWORD ->
                        stringResource(R.string.settings_file_read) + " " + stringResource(R.string.settings_file_camera, fileNoteNames) +
                            " " + stringResource(R.string.settings_file_password)
                }
                Text(
                    text,
                    color = if (note.failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    // The file picker closes and this is the only answer; TalkBack reads it.
                    modifier = Modifier
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag("settings_file_note"),
                )
            }

            HorizontalDivider()
            // O8, O13: the guided first start and the safety note stay within reach.
            Text(
                stringResource(R.string.settings_setup_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            Text(stringResource(R.string.settings_setup_text), style = MaterialTheme.typography.bodySmall)
            // One below the other: long words and large fonts must fit.
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onShowSetup, modifier = Modifier.testTag("settings_show_setup")) {
                    Text(stringResource(R.string.action_show_setup))
                }
                OutlinedButton(onClick = { safetyNote = true }, modifier = Modifier.testTag("settings_safety_note")) {
                    Text(stringResource(R.string.action_safety_note))
                }
            }

            HorizontalDivider()
            TextButton(
                onClick = { confirmReset = true },
                enabled = settings != default,
                modifier = Modifier.testTag("settings_reset_all"),
            ) {
                Text(stringResource(R.string.action_reset_all))
            }
        }
    }

    if (safetyNote) {
        AlertDialog(
            onDismissRequest = { safetyNote = false },
            title = { Text(stringResource(R.string.setup_safety_title)) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) { SafetyNoteText(vpnOverMobileData = settings.vpnOverMobileData) }
            },
            confirmButton = {
                TextButton(onClick = { safetyNote = false }, modifier = Modifier.testTag("settings_safety_note_close")) {
                    Text(stringResource(R.string.action_close))
                }
            },
        )
    }

    if (confirmVpnOverMobileData) {
        AlertDialog(
            onDismissRequest = { confirmVpnOverMobileData = false },
            modifier = Modifier.testTag("settings_vpn_mobile_dialog"),
            title = { Text(stringResource(R.string.setting_vpn_mobile_confirm_title)) },
            text = { Text(stringResource(R.string.setting_vpn_mobile_confirm_text), modifier = Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmVpnOverMobileData = false
                        onChange { current -> current.copy(vpnOverMobileData = true) }
                    },
                    modifier = Modifier.testTag("settings_vpn_mobile_confirm"),
                ) {
                    Text(stringResource(R.string.action_allow))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmVpnOverMobileData = false }, modifier = Modifier.testTag("settings_vpn_mobile_cancel")) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text(stringResource(R.string.settings_reset_title)) },
            text = { Text(stringResource(R.string.settings_reset_text)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmReset = false
                        onChange { default }
                    },
                    modifier = Modifier.testTag("settings_reset_confirm"),
                ) {
                    Text(stringResource(R.string.action_reset_all))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmReset = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}

private const val EXPORT_FILE_NAME = "napreceiver-settings.txt"

/** Issue #93: the title of a group of settings, a heading for TalkBack. */
@Composable
private fun GroupHeading(text: Int, tag: String) {
    Text(
        stringResource(text),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .padding(top = 8.dp)
            .semantics { heading() }
            .testTag(tag),
    )
}

/** S7: what the last saving or reading of a settings file did. */
enum class FileNote(val failed: Boolean = false) {
    SAVED,
    SAVED_SOME_LEFT_OUT,
    NOT_SAVED(failed = true),
    NOT_READ(failed = true),
    NOT_WHILE_MONITORING(failed = true),
    CAMERA_FAILED(failed = true),
    READ,
    READ_CAMERA,
    READ_CAMERA_WITHOUT_PASSWORD,
}

/**
 * Section 14.2, "Alarmton": the sound of the alarm, chosen from the sounds of the phone with the
 * picker of the system. Without a choice the alarm sound set on the phone is used.
 */
@Composable
private fun AlarmSoundSetting(soundUri: String?, onChange: (String?) -> Unit) {
    val context = LocalContext.current
    var notUsable by rememberSaveable { mutableStateOf(false) }
    val title by produceState<String?>(initialValue = null, soundUri) {
        value = soundUri?.let { uri ->
            withContext(Dispatchers.IO) {
                runCatching {
                    val tone = RingtoneManager.getRingtone(context, Uri.parse(uri))
                    // Asking for the name prepares a player; it is given back at once.
                    tone?.getTitle(context).also { tone?.stop() }
                }.getOrNull()
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val picked = runCatching {
            result.data?.let { IntentCompat.getParcelableExtra(it, RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java) }
        }.getOrNull() ?: return@rememberLauncherForActivityResult
        when {
            // "Default" in the picker means: whatever is set on the phone, also after it changes.
            picked == Settings.System.DEFAULT_ALARM_ALERT_URI -> {
                notUsable = false
                onChange(null)
            }
            // A sound the alarm would not play is not stored: the screen must not promise it.
            AlarmSound.isPlayable(picked.toString()) -> {
                notUsable = false
                onChange(picked.toString())
            }
            else -> notUsable = true
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.setting_alarm_sound_title), style = MaterialTheme.typography.titleSmall)
        Text(
            if (soundUri == null) stringResource(R.string.setting_alarm_sound_default) else title ?: stringResource(R.string.setting_alarm_sound_own),
            modifier = Modifier.testTag("settings_alarm_sound_value"),
        )
        Text(stringResource(R.string.setting_alarm_sound_text), style = MaterialTheme.typography.bodySmall)
        if (notUsable) {
            Text(
                stringResource(R.string.setting_alarm_sound_not_usable),
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("settings_alarm_sound_not_usable"),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(
                onClick = {
                    val intent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                        .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
                        .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                        .putExtra(RingtoneManager.EXTRA_RINGTONE_DEFAULT_URI, Settings.System.DEFAULT_ALARM_ALERT_URI)
                        // S5: an alarm without a sound cannot be chosen.
                        .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
                        .putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, soundUri?.let(Uri::parse) ?: Settings.System.DEFAULT_ALARM_ALERT_URI)
                    // Not every phone has a picker for sounds.
                    notUsable = runCatching { picker.launch(intent) }.isFailure
                },
                modifier = Modifier.testTag("settings_alarm_sound"),
            ) {
                Text(stringResource(R.string.action_choose_alarm_sound))
            }
            if (soundUri != null) {
                TextButton(onClick = { onChange(null) }, modifier = Modifier.testTag("settings_alarm_sound_reset")) {
                    Text(stringResource(R.string.action_reset))
                }
            }
        }
    }
}

/**
 * Section 14.3, "Diagnose-Log", and N4: the switch for the detailed log, and the only way the log
 * leaves the phone. The text goes to the share sheet of Android; where it goes from there is the
 * choice of the user. Credentials were removed where they were recognised (F4).
 */
@Composable
private fun DiagnosticLogSetting(detailed: Boolean, default: Boolean, onChange: (Boolean) -> Unit) {
    val context = LocalContext.current
    val subject = stringResource(R.string.setting_diagnostic_log_subject)
    var note by remember { mutableStateOf<Int?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SwitchSetting(
            tag = "settings_diagnostic_log",
            title = R.string.setting_diagnostic_log_title,
            description = R.string.setting_diagnostic_log_text,
            checked = detailed,
            default = default,
            onChange = onChange,
        )
        OutlinedButton(
            onClick = {
                // Limited to what Android passes between apps in one piece.
                val text = DiagnosticLog.sharedText()
                note = if (text.isEmpty()) {
                    R.string.setting_diagnostic_log_empty
                } else {
                    val send = Intent(Intent.ACTION_SEND)
                        .setType("text/plain")
                        .putExtra(Intent.EXTRA_SUBJECT, subject)
                        .putExtra(Intent.EXTRA_TEXT, text)
                    val shown = runCatching { context.startActivity(Intent.createChooser(send, null)) }.isSuccess
                    R.string.setting_diagnostic_log_not_shared.takeIf { !shown }
                }
            },
            modifier = Modifier.testTag("settings_share_log"),
        ) {
            Text(stringResource(R.string.action_share_log))
        }
        note?.let {
            Text(stringResource(it), style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("settings_share_log_note"))
        }
    }
}

/** F33a: three choices, each with what it means in words. */
@Composable
private fun NoiseVibrationSetting(value: NoiseVibration, default: NoiseVibration, onChange: (NoiseVibration) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.selectableGroup()) {
        Text(stringResource(R.string.setting_noise_vibration_title), style = MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.setting_noise_vibration_text), style = MaterialTheme.typography.bodySmall)
        NoiseVibration.entries.forEach { choice ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .selectable(selected = value == choice, role = Role.RadioButton, onClick = { onChange(choice) })
                    .testTag("settings_noise_vibration_" + choice.name.lowercase()),
            ) {
                RadioButton(selected = value == choice, onClick = null)
                Text(stringResource(noiseVibrationLabel(choice)), modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp))
            }
        }
        if (value == NoiseVibration.NEVER) {
            Text(
                stringResource(R.string.setting_noise_vibration_warning),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        DefaultLine(
            text = stringResource(R.string.setting_noise_vibration_default),
            isDefault = value == default,
            onReset = { onChange(default) },
        )
    }
}

private fun noiseVibrationLabel(choice: NoiseVibration): Int = when (choice) {
    NoiseVibration.ALWAYS -> R.string.setting_noise_vibration_always
    NoiseVibration.WHEN_INAUDIBLE -> R.string.setting_noise_vibration_inaudible
    NoiseVibration.NEVER -> R.string.setting_noise_vibration_never
}

@Composable
private fun SwitchSetting(
    tag: String,
    title: Int,
    description: Int,
    checked: Boolean,
    default: Boolean,
    onChange: (Boolean) -> Unit,
    warning: Int? = null,
    enabled: Boolean = true,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        // O11: title and switch are one element, so that TalkBack says which switch it is.
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
                .testTag(tag),
        ) {
            Text(stringResource(title), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Switch(checked = checked, onCheckedChange = null, enabled = enabled)
        }
        Text(stringResource(description), style = MaterialTheme.typography.bodySmall)
        warning?.let {
            Text(stringResource(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        DefaultLine(
            text = stringResource(if (default) R.string.value_on else R.string.value_off),
            isDefault = checked == default,
            onReset = { onChange(default) },
        )
    }
}

/** The unit of a number setting: short on screen, spelled out for TalkBack. */
private enum class SettingUnit(val short: Int, val spoken: Int) {
    SECONDS(R.string.unit_seconds, R.plurals.spoken_seconds),
    MINUTES(R.string.unit_minutes, R.plurals.spoken_minutes),
    PERCENT(R.string.unit_percent, R.plurals.spoken_percent),
}

@Composable
private fun NumberSetting(
    tag: String,
    title: Int,
    description: Int?,
    unit: SettingUnit,
    value: Int,
    default: Int,
    min: Int,
    max: Int,
    warning: Int?,
    onChange: (Int) -> Unit,
) {
    // The slider moves freely; the setting changes when the finger lifts.
    var position by remember(value) { mutableFloatStateOf(value.toFloat()) }
    val name = stringResource(title)
    val shown = position.roundToInt()
    val spoken = pluralStringResource(unit.spoken, shown, shown)
    val less = stringResource(R.string.setting_less, name)
    val more = stringResource(R.string.setting_more, name)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Text(
                stringResource(unit.short, shown),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier
                    .testTag(tag + "_value")
                    // The slider says the value; read once is enough.
                    .clearAndSetSemantics { },
            )
        }
        description?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall) }
        // O11: a long range is hard to hit with a finger or with TalkBack's steps; the buttons
        // change the value by one.
        Row(verticalAlignment = Alignment.CenterVertically) {
            // From what is shown and at once, so that two quick taps count twice.
            fun step(by: Int) {
                val next = (position.roundToInt() + by).coerceIn(min, max)
                position = next.toFloat()
                onChange(next)
            }
            TextButton(
                onClick = { step(-1) },
                enabled = shown > min,
                modifier = Modifier
                    .semantics { contentDescription = less }
                    .testTag(tag + "_less"),
            ) {
                Text("−", style = MaterialTheme.typography.titleLarge, modifier = Modifier.clearAndSetSemantics { })
            }
            Slider(
                value = position,
                // Whole numbers only, so that the thumb always stands where the value is.
                onValueChange = { position = it.roundToInt().toFloat() },
                onValueChangeFinished = { onChange(position.roundToInt().coerceIn(min, max)) },
                valueRange = min.toFloat()..max.toFloat(),
                modifier = Modifier
                    .weight(1f)
                    .semantics {
                        contentDescription = name
                        stateDescription = spoken
                    }
                    .testTag(tag),
            )
            TextButton(
                onClick = { step(1) },
                enabled = shown < max,
                modifier = Modifier
                    .semantics { contentDescription = more }
                    .testTag(tag + "_more"),
            ) {
                Text("+", style = MaterialTheme.typography.titleLarge, modifier = Modifier.clearAndSetSemantics { })
            }
        }
        warning?.let {
            Text(stringResource(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        DefaultLine(
            text = stringResource(unit.short, default),
            isDefault = value == default,
            onReset = { onChange(default) },
        )
    }
}

/** S4: the default of a setting and the way back to it. */
@Composable
private fun DefaultLine(text: String, isDefault: Boolean, onReset: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.settings_default, text),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f),
        )
        if (!isDefault) {
            TextButton(onClick = onReset) { Text(stringResource(R.string.action_reset)) }
        }
    }
}
