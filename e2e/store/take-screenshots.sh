#!/usr/bin/env bash
# Takes the store screenshots of one language on the running emulator (issue #161). Run by
# .github/workflows/store-screenshots.yml inside the emulator step, with the test camera of
# e2e/store/mediamtx.yml running. Usage: take-screenshots.sh <language tag> <output folder>
#
# Sets a clean status bar (Android's demo mode: 07:30, battery full and charging as the app says,
# full Wi-Fi, no mobile data, no notification icons), runs StoreScreenshotsTest in that language and
# copies its pictures to <output folder>/<n>.png.
set -euo pipefail

locale=$1
out=$2

demo() {
  adb shell am broadcast -a com.android.systemui.demo -e command "$@" > /dev/null
}

# The emulator changes its language (-change-locale) after the boot and then restarts the
# framework, while the script already runs. Wait until the framework is up again in that language:
# booted, the language set, and the system services answering. The broadcast goes to nobody (no app
# listens for PING); "am broadcast" only succeeds once the activity manager is up again, which the
# boot property alone does not show during the restart. "pm path android" does the same for the
# package manager, which Gradle needs to install the app.
sleep 20
ready=false
for _ in $(seq 1 90); do
  if [[ "$(adb shell getprop sys.boot_completed 2> /dev/null | tr -d '\r')" == 1 &&
    "$(adb shell getprop persist.sys.locale 2> /dev/null | tr -d '\r')" == "$locale" ]] &&
    adb shell am broadcast -a io.github.sanieldous.napreceiver.PING > /dev/null 2>&1 &&
    adb shell pm path android > /dev/null 2>&1; then
    ready=true
    break
  fi
  sleep 2
done
if [[ $ready != true ]]; then
  echo "::error::The emulator did not come up in $locale: locale '$(adb shell getprop persist.sys.locale | tr -d '\r')'."
  exit 1
fi
# The framework that just started brings System UI up a few seconds after it answers.
sleep 15
adb shell cmd wifi set-wifi-enabled enabled || echo "Could not switch the Wi-Fi on."
# The quick settings above the shade (picture 4) show the real state of the phone, which demo mode
# does not set. The tile "Internet" changed between runs (mobile network, or Wi-Fi with or without
# a validated internet connection, as the runner's network allows), so the shade shows tiles whose
# state is fixed: Bluetooth, flashlight, do not disturb, auto-rotate. Mobile data is off as well.
adb shell settings put secure sysui_qs_tiles "bt,flashlight,dnd,rotation"
adb shell svc data disable || echo "Could not switch mobile data off."

# The phone as the app prefers it: dark, like the app's default theme (also the status bar icons
# follow the phone's mode). No heads-up notifications, which would cover the alarm in the app (the
# alarm stands in the app itself). The hint of Android about leaving the full screen was seen.
adb shell cmd uimode night yes
adb shell settings put global heads_up_notifications_enabled 0
adb shell settings put secure immersive_mode_confirmations confirmed
# System UI redraws its bars for the dark mode; the demo mode below must come after that.
sleep 5

adb shell settings put global sysui_demo_allowed 1
demo enter
demo clock -e hhmm 0730
demo battery -e level 100 -e plugged true -e powersave false
demo network -e wifi show -e level 4 -e fully true
demo network -e mobile hide
demo network -e airplane hide
demo notifications -e visible false
demo status -e bluetooth hide -e volume hide -e alarm hide -e zen hide -e location hide -e mute hide -e speakerphone hide -e cast hide -e hotspot hide
# Once more after a pause: a status bar that System UI was still redrawing loses what it got.
sleep 3
demo network -e wifi show -e level 4 -e fully true
demo network -e mobile hide

# The pictures of a run land in the extra output of the test runner, which Gradle copies here.
results=app/build/outputs/connected_android_test_additional_output
rm -rf "$results"
./gradlew :app:connectedFossDebugAndroidTest --offline --console=plain \
  -Pandroid.testInstrumentationRunnerArguments.class=io.github.sanieldous.napreceiver.StoreScreenshotsTest \
  -Pandroid.testInstrumentationRunnerArguments.storeScreenshots=true \
  -Pandroid.testInstrumentationRunnerArguments.storeLocale="$locale"

mkdir -p "$out"
found=0
while IFS= read -r -d '' picture; do
  name=$(basename "$picture")
  cp "$picture" "$out/${name%%-*}.png"
  found=$((found + 1))
done < <(find "$results" -path '*/store/*.png' -print0)
echo "$found pictures for $locale in $out"
if ((found == 0)); then
  echo "::error::The test saved no pictures."
  exit 1
fi
