#!/usr/bin/env python3
"""Tests of check_manifest.py. Run: python3 -I .github/play/test_check_manifest.py

The real bundle is checked in test-verify-bundle.sh; here each rule is broken once.
"""

import importlib.util
import sys
import unittest
from pathlib import Path

sys.dont_write_bytecode = True  # no __pycache__ next to the scripts
spec = importlib.util.spec_from_file_location("check_manifest", Path(__file__).with_name("check_manifest.py"))
check_manifest = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check_manifest)

PACKAGE = "io.github.sanieldous.napreceiver"
PERMISSIONS = "".join(f'<uses-permission android:name="android.permission.{name}"/>' for name in check_manifest.N5) + (
    f'<permission android:name="{PACKAGE}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION" android:protectionLevel="0x2"/>'
    f'<uses-permission android:name="{PACKAGE}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"/>'
)
APPLICATION = (
    '<application android:allowBackup="false" android:dataExtractionRules="@xml/data_extraction_rules"'
    ' android:fullBackupContent="@xml/backup_rules">'
    f'<activity android:name="{PACKAGE}.MainActivity" android:exported="true">'
    '<intent-filter><action android:name="android.intent.action.MAIN"/></intent-filter></activity>'
    f'<activity android:name="{PACKAGE}.AlarmActivity" android:exported="false"/>'
    f'<service android:name="{PACKAGE}.playback.MonitorService" android:exported="false">'
    '<intent-filter><action android:name="androidx.media3.session.MediaSessionService"/></intent-filter></service>'
    '<provider android:name="androidx.core.content.FileProvider" android:exported="false"/>'
    '<activity android:name="androidx.media3.session.BluetoothValidationActivity" android:exported="true"'
    ' android:permission="android.permission.BLUETOOTH_PRIVILEGED"/>'
    '<provider android:name="androidx.startup.InitializationProvider" android:exported="false">'
    '<meta-data android:name="androidx.lifecycle.ProcessLifecycleInitializer" android:value="androidx.startup"/>'
    '</provider>'
    '<receiver android:name="androidx.profileinstaller.ProfileInstallReceiver" android:exported="true"'
    ' android:permission="android.permission.DUMP"/>'
    "</application>"
)


def manifest(permissions=PERMISSIONS, application=APPLICATION):
    return (
        '<manifest xmlns:android="http://schemas.android.com/apk/res/android"'
        f' package="{PACKAGE}">{permissions}{application}</manifest>'
    )


class CheckManifestTest(unittest.TestCase):
    def test_the_app_as_the_spec_has_it_passes(self):
        self.assertEqual([], check_manifest.problems(manifest()))

    def test_another_permission_fails(self):
        extra = PERMISSIONS + '<uses-permission android:name="android.permission.ACCESS_FINE_LOCATION"/>'
        self.assertEqual(["permission not in N5: android.permission.ACCESS_FINE_LOCATION"], check_manifest.problems(manifest(extra)))
        sdk23 = PERMISSIONS + '<uses-permission-sdk-23 android:name="android.permission.CAMERA"/>'
        self.assertEqual(["permission not in N5: android.permission.CAMERA"], check_manifest.problems(manifest(sdk23)))

    def test_a_missing_permission_fails(self):
        fewer = PERMISSIONS.replace('<uses-permission android:name="android.permission.VIBRATE"/>', "")
        self.assertEqual(["permission of N5 missing: android.permission.VIBRATE"], check_manifest.problems(manifest(fewer)))

    def test_an_exported_component_fails(self):
        open_service = APPLICATION.replace(
            'MonitorService" android:exported="false"', 'MonitorService" android:exported="true"'
        )
        self.assertEqual(
            [f"exported component not allowed: {PACKAGE}.playback.MonitorService"],
            check_manifest.problems(manifest(application=open_service)),
        )
        open_provider = APPLICATION.replace(
            'FileProvider" android:exported="false"', 'FileProvider" android:exported="-1"'
        )
        self.assertEqual(
            ["exported component not allowed: androidx.core.content.FileProvider"],
            check_manifest.problems(manifest(application=open_provider)),
        )
        # Without the attribute an intent filter opens it.
        implicit = APPLICATION.replace('MonitorService" android:exported="false"', 'MonitorService"')
        self.assertEqual(
            [f"exported component not allowed: {PACKAGE}.playback.MonitorService"],
            check_manifest.problems(manifest(application=implicit)),
        )

    def test_an_allowed_component_without_its_permission_fails(self):
        unguarded = APPLICATION.replace(' android:permission="android.permission.DUMP"', "")
        self.assertEqual(
            ["androidx.profileinstaller.ProfileInstallReceiver is exported with the permission None, expected android.permission.DUMP"],
            check_manifest.problems(manifest(application=unguarded)),
        )

    def test_the_emoji_initializer_fails(self):
        emoji = APPLICATION.replace(
            "</provider><receiver",
            '<meta-data android:name="androidx.emoji2.text.EmojiCompatInitializer" android:value="androidx.startup"/></provider><receiver',
        )
        self.assertEqual(
            ["start-up initializer not allowed: androidx.emoji2.text.EmojiCompatInitializer"],
            check_manifest.problems(manifest(application=emoji)),
        )

    def test_backup_must_stay_off(self):
        on = APPLICATION.replace('android:allowBackup="false"', 'android:allowBackup="true"')
        self.assertEqual(["android:allowBackup is not false"], check_manifest.problems(manifest(application=on)))
        no_rules = APPLICATION.replace(' android:dataExtractionRules="@xml/data_extraction_rules"', "")
        self.assertEqual(["android:dataExtractionRules is missing"], check_manifest.problems(manifest(application=no_rules)))
        other_rules = APPLICATION.replace("@xml/backup_rules", "@xml/other_rules")
        self.assertEqual(
            ["android:fullBackupContent names @xml/other_rules, expected @xml/backup_rules"],
            check_manifest.problems(manifest(application=other_rules)),
        )

    def test_no_xml_fails(self):
        self.assertTrue(check_manifest.problems("not xml")[0].startswith("the manifest is no XML"))


if __name__ == "__main__":
    unittest.main()
