#!/usr/bin/env bash
# Switches off background work of the emulator image that takes the Wi-Fi away from the tests.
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
