#!/usr/bin/env bash
# Switches off background work of the emulator image that takes the Wi-Fi away from the tests, and
# waits until the image has the default alarm tone.
# Run on the running emulator, before the tests.
#
# The Google app binds the Wi-Fi slice of the Settings app now and then, and Settings Intelligence
# indexes the pages of Settings; both make Settings search for Wi-Fi networks, twice in a row,
# the second time for about 4 s. While the virtual Wi-Fi of the emulator searches, the stream of
# the test camera stalls: the AAC sound, a packet every 320 ms, then got nothing for 5 to 6 s, an
# outage the app reported as it should, in the middle of tests that expect none (runs 49717950256
# and 49379954133, both while Settings searched). The emulator's own searches are shorter (50 ms), but
# not harmless: see "Wi-Fi scans" below.
set -uo pipefail

for package in com.google.android.googlequicksearchbox com.google.android.settings.intelligence; do
  if result="$(adb shell pm disable-user --user 0 "$package" 2>&1)"; then
    echo "$result"
  else
    echo "::warning::Could not switch off $package: $result"
  fi
done

# Wi-Fi scans. A scan that completes on the virtual Wi-Fi can lose a packet of the camera's stream or
# of a connect: the sound output ran dry about 600 ms after its last sound, or a connect to the
# camera got no answer (big runs 51656579230, 51780678109, 51802830370, 51821537087 and
# 51822587541: 7 of 7 such failures had a scan complete within about a second). A phone scans too; what a scan does to the sound there is a
# device test (spec 13.5), and WifiScanE2eTest provokes scans on purpose. Everywhere else they are
# noise of the emulator.
# 1. No location: switching it on, or an app asking for it, starts scans.
# 2. No scan for location while Wi-Fi is off.
# 3. No scan while connected. Android looks for a better Wi-Fi at every screen-on and 20, 40, 80 and
#    160 s later (WifiConnectivityManager.startPeriodicScan), unless
#    config_wifi_framework_enable_associated_network_selection is false. Without a connection it still
#    scans, so the tests that take the Wi-Fi away get it back. An overlay made by root; an image that
#    refuses it says so here, and the big run's report counts the scans of every run.
adb shell cmd location set-location-enabled false > /dev/null 2>&1 || true
echo "Location enabled: $(adb shell cmd location is-location-enabled 2>&1 | tr -d '\r')"
adb shell settings put global wifi_scan_always_enabled 0 || echo "::warning::Could not switch off the scans for location"
wifi_resources="$(adb shell pm list packages 2> /dev/null | tr -d '\r' | sed -n 's/^package:\(.*wifi\.resources\)$/\1/p' | head -1)"
if [ -n "$wifi_resources" ]; then
  # 0x12 is the type of a boolean (TypedValue.TYPE_INT_BOOLEAN), 0x0 is false. The images differ in
  # the package name inside the resources and say nothing when a name does not match, so each is tried.
  overlay=""
  for name in "" "$wifi_resources:" "com.android.wifi.resources:"; do
    for only in "--target-name WifiCustomization" ""; do
      # shellcheck disable=SC2086 # $only is an option with its value, or nothing
      made="$(adb shell su 0 cmd overlay fabricate --target "$wifi_resources" $only --name QuietWifi \
        "${name}bool/config_wifi_framework_enable_associated_network_selection" 0x12 0x0 2>&1 | tr -d '\r')"
      made="$made $(adb shell su 0 cmd overlay enable --user 0 com.android.shell:QuietWifi 2>&1 | tr -d '\r')"
      overlay="$(adb shell cmd overlay list "$wifi_resources" 2>&1 | tr -d '\r' | grep QuietWifi)"
      echo "Wi-Fi overlay with '${name}bool/...' ${only:-without a target name}: ${overlay:-none} $made"
      case "$overlay" in "[x]"*) break 2 ;; esac
    done
  done
  case "$overlay" in
    "[x]"*) echo "No Wi-Fi scans while connected: $overlay ($wifi_resources)" ;;
    *)
      echo "::warning::Could not switch off the Wi-Fi scans while connected: ${overlay:-no overlay} ($wifi_resources)"
      adb shell cmd overlay dump com.android.shell:QuietWifi 2>&1 | tr -d '\r' | head -20
      ;;
  esac
else
  echo "::warning::Could not switch off the Wi-Fi scans while connected: no package of the Wi-Fi resources"
fi

# Issue #261: a test that switches "Do not disturb" on and dies before its teardown would leave it
# on for every class after it, with the alarm stream and the media stream muted. What was found
# is said first: on a fresh emulator, "Do not disturb" on is a finding (review of #284, L5).
zen="$(adb shell settings get global zen_mode 2>&1 | tr -d '\r')"
if [ "$zen" = "0" ]; then
  echo "Do not disturb was off (zen_mode 0)"
else
  echo "::warning::Do not disturb was on before the tests (zen_mode $zen); switching it off"
fi
if result="$(adb shell cmd notification set_dnd off 2>&1)"; then
  echo "Do not disturb off${result:+: $result}"
else
  echo "::warning::Could not switch off Do not disturb: $result"
fi

# A freshly created emulator has no default alarm tone until its first media scan, which starts
# after the boot is reported as completed. A test class that rings the alarm in that time finds no
# tone: AlarmPlayerTest failed as the first class of its shard (CI run 52652210027), right after the
# boot, and passed for as long as another class happened to run before it. Phones keep the setting
# over a restart. After the wait the tests run in any case, and say themselves what is missing.
tone=null
for ((second = 0; second < 90; second++)); do
  tone="$(adb shell settings get system alarm_alert 2>&1 | tr -d '\r')"
  case "$tone" in content://*) break ;; esac
  sleep 1
done
case "$tone" in
  content://*) echo "Default alarm tone set (after $second s)" ;;
  *) echo "::warning::No default alarm tone after $second s (alarm_alert: $tone)" ;;
esac
