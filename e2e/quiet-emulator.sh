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

# Android's measurement of janky animations. By default it is on only in debuggable builds, as the
# images are, and on Android 16 it can end SystemUI: "decStrong() called on ... too many times" in
# SurfaceControl.nativeSurfaceFlushJankData, called by FrameTracker on the thread of the window
# animations (big run 52875686195). SystemUI then drops the lock screen and the notifications it showed,
# in the middle of a test. The switch is the one of InteractionJankMonitor. Alone it did not last:
# SystemUI measured again minutes later (trials 477, 479 and 480), so the sync of such flags from
# outside is switched off first. The big run counts what SystemUI still measures (jank.txt, verdict.py).
# Before anything here changes the screen: a measurement that has begun goes on for up to 10 s (trial
# 52925927831: one of the screen going off below ran out 8 s after the switch).
adb shell device_config set_sync_disabled_for_tests persistent > /dev/null 2>&1
echo "Sync of Android's flags: $(adb shell device_config get_sync_disabled_for_tests 2>&1 | tr -d '\r' | head -1)"
adb shell device_config put interaction_jank_monitor enabled false > /dev/null 2>&1
jank="$(adb shell device_config get interaction_jank_monitor enabled 2>&1 | tr -d '\r')"
if [ "$jank" = "false" ]; then
  echo "Measurement of janky animations: switched off"
else
  echo "::warning::Could not switch off the measurement of janky animations: $jank"
fi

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
# 51822587541: 7 of 7 such failures had a scan complete within about a second). A phone
# scans too; what a scan does to the sound there is a device test (spec 13.5), and WifiScanE2eTest
# provokes scans on purpose. Everywhere else they are noise of the emulator.
# 1. No location: switching it on, or an app asking for it, starts scans.
# 2. No scan for location while Wi-Fi is off.
# 3. No scan while connected. Android looks for a better Wi-Fi at every screen-on and 20, 40, 80 and
#    160 s later (WifiConnectivityManager.startPeriodicScan), unless the network selection while
#    connected is off. Without a connection it still scans, so the tests that take the Wi-Fi away get
#    it back. The setting lasts until the next boot. An overlay of the resource
#    config_wifi_framework_enable_associated_network_selection does not do it: the running framework
#    keeps the resources it has read (big run 52665856787: enabled on every image, scans went on).
#    An image that refuses says so here, and the big run's report counts the scans of every run.
adb shell cmd location set-location-enabled false > /dev/null 2>&1 || true
echo "Location enabled: $(adb shell cmd location is-location-enabled 2>&1 | tr -d '\r')"
adb shell settings put global wifi_scan_always_enabled 0 || echo "::warning::Could not switch off the scans for location"
# "enabled enabled" are Android's own values of the two settings before it; "-a 2" is the switch.
selection="$(adb shell cmd wifi set-network-selection-config enabled enabled -a 2 2>&1 | tr -d '\r' | head -3)"
# A series of scans that began at the boot goes on by its own timer, one scan every 160 s, and does
# not ask for the setting (big run 52679193450: 7 scans in each run of a shard whose tests leave the
# screen on). A change of the screen ends it, so the screen goes off and on once.
sleep 1
adb shell input keyevent KEYCODE_SLEEP
sleep 2
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard > /dev/null 2>&1
# The service writes the setting into its log at each change of the screen; the newest line counts,
# older ones are from before the command.
state=""
for ((try = 0; try < 10; try++)); do
  sleep 1
  state="$(adb shell dumpsys wifi 2> /dev/null | tr -d '\r' | grep -o 'isAssociatedNetworkSelectionEnabled=[a-z]*' | tail -1)"
  [ "${state#*=}" = "false" ] && break
done
if [ -z "$selection" ] && [ "${state#*=}" = "false" ]; then
  echo "Wi-Fi scans while connected: switched off"
else
  echo "::warning::Could not switch off the Wi-Fi scans while connected: ${selection:-no message} (${state:-the log does not say})"
fi
echo "Screen after that: $(adb shell dumpsys power 2> /dev/null | tr -d '\r' | grep -o 'mWakefulness=[A-Za-z]*' | head -1)"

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
