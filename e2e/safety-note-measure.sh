#!/usr/bin/env bash
# Throwaway, never merged (#403): one run of SafetyNoteMeasure per phone size, bars and font size.
set -euo pipefail
app=io.github.sanieldous.napreceiver.debug
adb install -r -t "$(find app/build/outputs/apk/foss/debug -name '*.apk' | head -1)"
adb install -r -t "$(find app/build/outputs/apk/androidTest/foss/debug -name '*.apk' | head -1)"
runner=$(adb shell pm list instrumentation | tr -d '\r' | grep "target=$app" | sed 's/^instrumentation://; s/ .*//')
failed=0
run() { # case, px, dpi, font, bars, [sized]
  local mode=com.android.internal.systemui.navbar.gestural other=com.android.internal.systemui.navbar.threebutton
  [[ $5 == buttons ]] && { other=$mode; mode=com.android.internal.systemui.navbar.threebutton; }
  adb shell cmd overlay disable "$other" || true
  adb shell cmd overlay enable "$mode" || true
  adb shell wm size "$2"; adb shell wm density "$3"; adb shell settings put system font_scale "$4"
  sleep 8
  echo "== $1: $(adb shell wm size | tr -d '\r' | tail -1), $(adb shell wm density | tr -d '\r' | tail -1), font $(adb shell settings get system font_scale | tr -d '\r')"
  adb shell cmd overlay list | grep navbar | tr -d '\r' || true
  local extra=(); [[ -n "${6:-}" ]] && extra=(-e sized "$6")
  adb shell am instrument -w -e class io.github.sanieldous.napreceiver.SafetyNoteMeasure -e case "$1" "${extra[@]}" "$runner" | tee run.txt
  grep -q '^OK (1 test)' run.txt || failed=1
}
for bars in gestures buttons; do
  for font in 1.0 1.15; do
    run "360x800-$font-$bars" 1080x2400 480 "$font" $bars
    run "360x640-$font-$bars" 1080x1920 480 "$font" $bars
    run "320x640-$font-$bars" 960x1920 480 "$font" $bars
  done
done
# As the red test sees it: the small emulator of the pull requests, the phone drawn into its window.
run "test-360x800-1.15" 320x640 160 1.0 buttons 360x800x1.15
mkdir -p measured
adb exec-out run-as "$app" tar c -C files/measure . | tar x -C measured
cat measured/*.csv
exit $failed
