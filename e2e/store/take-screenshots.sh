#!/usr/bin/env bash
# Takes the store screenshots of one language on the running emulator (issue #161). Run by
# .github/workflows/store-screenshots.yml inside the emulator step, with the test camera of
# e2e/store/mediamtx.yml running. Usage: take-screenshots.sh <language tag> <output folder>
#
# Sets a clean status bar (Android's demo mode: 07:30, battery full and charging as the app says,
# full Wi-Fi, no mobile data, no notification icons), runs StoreScreenshotsTest in that language and
# copies its pictures to <output folder>/<n>.png.
# Usage: take-screenshots.sh <language tag> <output folder> [phone|tablet]
#
# The steps marked "tablet only" were needed for the tablet emulator (run 49976226313); the phone
# skips them.
set -euo pipefail

locale=$1
out=$2
device=${3:-phone}

demo() {
  adb shell am broadcast -a com.android.systemui.demo -e command "$@" > /dev/null
}

# Whether Android asks whether to close an app that does not answer (the focused window).
# The output is kept first: "grep -q" stops reading at the first match, and under pipefail the
# writer that then fails (SIGPIPE) would make the whole pipe count as "no".
asking() {
  local windows
  windows=$(adb shell dumpsys window)
  grep -q 'mCurrentFocus=.*Application Not Responding' <<< "$windows"
}

# Tablet only. On the tablet, System UI did not answer for a while after the framework restarted in another
# language (run 49976226313, de-DE): Android asked whether to close it, over the app in every
# picture, and the demo mode below never reached it. Wait for it: tap "Wait" of such a question
# (found by its id in the dump of uiautomator, in any language) until nobody asks for 6 s.
# Sets asked=true when there was a question.
asked=false
wait_for_system_ui() {
  local bounds calm=0
  for _ in $(seq 1 60); do
    if asking; then
      asked=true
      calm=0
      echo "Android asks whether to close an app that does not answer: $(adb shell dumpsys window | grep -o 'mCurrentFocus=.*' | head -1)"
      adb shell uiautomator dump /data/local/tmp/screen.xml > /dev/null 2>&1 || true
      bounds=$(adb exec-out cat /data/local/tmp/screen.xml 2> /dev/null |
        grep -o 'resource-id="android:id/aerr_wait"[^>]*bounds="\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]"' |
        grep -o '\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]' || true)
      if [[ -n $bounds ]]; then
        read -r x1 y1 x2 y2 <<< "$(tr -c '0-9' ' ' <<< "$bounds")"
        adb shell input tap $(((x1 + x2) / 2)) $(((y1 + y2) / 2))
      fi
    else
      calm=$((calm + 1))
      ((calm < 3)) || return 0
    fi
    sleep 2
  done
  echo "::error::Android still asks whether to close an app that does not answer."
  exit 1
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
if [[ $device == tablet ]]; then
  wait_for_system_ui
fi
adb shell cmd wifi set-wifi-enabled enabled || echo "Could not switch the Wi-Fi on."
# The tile "Internet" above the shade (picture 4) shows the network Android really uses, which demo
# mode does not set; in one run it showed the mobile network. With mobile data off it is Wi-Fi.
adb shell svc data disable || echo "Could not switch mobile data off."
# Digital Wellbeing posted "updating" after the change of language on the tablet, into the shade of
# picture 4 (run 49976226313); a phone at night has no such notification either. On the phone too:
# without it, the tiles "Flashlight" and "Modes" above the shade of the de-DE picture 4 came out
# lighter than on main in four runs out of four (50080675269 to 50085227252), with it in none.
adb shell pm disable-user --user 0 com.google.android.apps.wellbeing > /dev/null || echo "Could not switch Digital Wellbeing off."

# The phone as the app prefers it: dark, like the app's default theme (also the status bar icons
# follow the phone's mode). No heads-up notifications, which would cover the alarm in the app (the
# alarm stands in the app itself). The hint of Android about leaving the full screen was seen.
adb shell cmd uimode night yes
adb shell settings put global heads_up_notifications_enabled 0
adb shell settings put secure immersive_mode_confirmations confirmed
# System UI redraws its bars for the dark mode; the demo mode below must come after that.
sleep 5

apply_demo() {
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
}
adb shell settings put global sysui_demo_allowed 1
apply_demo
# Tablet only. A question that came up meanwhile may have cost the demo mode its state: once more
# after it. (StoreScreenshotsTest also refreshes the Wi-Fi and notification icons before each
# picture and checks the Wi-Fi icon.)
if [[ $device == tablet ]]; then
  asked=false
  wait_for_system_ui
  if [[ $asked == true ]]; then
    apply_demo
    wait_for_system_ui
  fi
fi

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
