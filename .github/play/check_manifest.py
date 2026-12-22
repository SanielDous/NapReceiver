#!/usr/bin/env python3
"""Checks the merged manifest of the release bundle against the spec (N4, N5, S7).

    python3 -I check_manifest.py <manifest.xml>

The file is the output of `bundletool dump manifest`. verify-bundle.sh calls this before a bundle
may leave the runner; AppManifestTest checks the same on the installed debug build. A library
update that adds a permission, an exported component or a start-up initializer fails here. Every
difference is named, nothing else is printed. The cases are in test_check_manifest.py.
"""

import sys
import xml.etree.ElementTree as ET

ANDROID = "{http://schemas.android.com/apk/res/android}"

# Spec N5, in its order.
N5 = [
    "INTERNET", "FOREGROUND_SERVICE", "FOREGROUND_SERVICE_MEDIA_PLAYBACK", "POST_NOTIFICATIONS", "WAKE_LOCK", "VIBRATE",
    "USE_FULL_SCREEN_INTENT", "ACCESS_LOCAL_NETWORK", "ACCESS_NETWORK_STATE", "ACCESS_WIFI_STATE",
    "CHANGE_WIFI_MULTICAST_STATE", "RECEIVE_BOOT_COMPLETED",
]

# Exported components and the permission a caller needs. Only the launcher is open to every app;
# the two from libraries are reachable only for the system (Bluetooth stack) and for adb (DUMP).
EXPORTED = {
    "io.github.sanieldous.napreceiver.MainActivity": None,
    "androidx.media3.session.BluetoothValidationActivity": "android.permission.BLUETOOTH_PRIVILEGED",
    "androidx.profileinstaller.ProfileInstallReceiver": "android.permission.DUMP",
}

COMPONENTS = ("activity", "activity-alias", "service", "receiver", "provider")


def true(value):
    return value is not None and value.strip().lower() in ("true", "-1")


def problems(text):
    """Every way the manifest differs from what the spec allows; empty if it is fine."""
    try:
        root = ET.fromstring(text)
    except ET.ParseError as error:
        return [f"the manifest is no XML: {error}"]
    found = []
    package = root.get("package", "")

    asked = {p.get(ANDROID + "name") for tag in ("uses-permission", "uses-permission-sdk-23") for p in root.iter(tag)}
    allowed = {"android.permission." + name for name in N5} | {package + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"}
    found += [f"permission not in N5: {name}" for name in sorted(asked - allowed)]
    found += [f"permission of N5 missing: {name}" for name in sorted(allowed - asked)]

    application = root.find("application")
    if application is None:
        return found + ["no <application>"]
    exported = {}
    for tag in COMPONENTS:
        for component in application.iter(tag):
            flag = component.get(ANDROID + "exported")
            # Without the attribute, a component with an intent filter is open (before Android 12).
            if true(flag) or (flag is None and component.find("intent-filter") is not None):
                permission = component.get(ANDROID + "permission")
                if tag == "provider":
                    permission = permission or component.get(ANDROID + "readPermission")
                exported[component.get(ANDROID + "name")] = permission
    for name, permission in sorted(exported.items()):
        if name not in EXPORTED:
            found.append(f"exported component not allowed: {name}")
        elif EXPORTED[name] != permission:
            found.append(f"{name} is exported with the permission {permission}, expected {EXPORTED[name]}")
    found += [f"exported component missing: {name}" for name in sorted(set(EXPORTED) - set(exported))]

    # N4: no start-up initializer that may make Google Play services download a font.
    for provider in application.iter("provider"):
        for meta in provider.iter("meta-data"):
            name = meta.get(ANDROID + "name", "")
            if "emoji" in name.lower():
                found.append(f"start-up initializer not allowed: {name}")

    # S7: no backup and no transfer to a new phone.
    if application.get(ANDROID + "allowBackup", "").strip().lower() not in ("false", "0"):
        found.append("android:allowBackup is not false")
    for attribute, rules in (("dataExtractionRules", "@xml/data_extraction_rules"), ("fullBackupContent", "@xml/backup_rules")):
        value = application.get(ANDROID + attribute, "").strip()
        if not value:
            found.append(f"android:{attribute} is missing")
        elif value != rules:
            found.append(f"android:{attribute} names {value}, expected {rules}")
    return found


def main(argv):
    if len(argv) != 2:
        print("usage: check_manifest.py <manifest.xml>", file=sys.stderr)
        return 2
    with open(argv[1], encoding="utf-8") as file:
        found = problems(file.read())
    for problem in found:
        print(problem)
    return 1 if found else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
