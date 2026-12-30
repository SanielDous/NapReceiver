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
# and 49379954133, both while Settings searched). The emulator's own searches take 50 ms and stay.
set -uo pipefail

for package in com.google.android.googlequicksearchbox com.google.android.settings.intelligence; do
  if result="$(adb shell pm disable-user --user 0 "$package" 2>&1)"; then
    echo "$result"
  else
    echo "::warning::Could not switch off $package: $result"
  fi
done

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
