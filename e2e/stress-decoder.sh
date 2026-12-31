#!/usr/bin/env bash
# THROWAWAY (issue 336): runs the stress test again and again and counts native crashes.
# Usage: stress-decoder.sh <mode method> <runs> <failures per run> <out>
set -uo pipefail
method=$1 runs=$2 failures=$3 out=$4
pkg=io.github.sanieldous.napreceiver
mkdir -p "$out"
adb install -r -g app/build/outputs/apk/foss/debug/app-foss-debug.apk
adb install -r -g app/build/outputs/apk/androidTest/foss/debug/app-foss-debug-androidTest.apk
adb shell pm list instrumentation
adb logcat -G 16M
for k in $(seq 1 "$runs"); do
  adb logcat -c
  timeout 420 adb shell am instrument -w -e decoderFailures "$failures" \
    -e class "$pkg.FailedDecoderCrashE2eTest#$method" "$pkg.debug.test/androidx.test.runner.AndroidJUnitRunner" > "$out/run-$k.txt" 2>&1
  adb logcat -d > "$out/logcat-$k.txt"
  fatal=$(grep -c 'Codec reported err 0xe' "$out/logcat-$k.txt")
  crash=$(grep -c 'Fatal signal' "$out/logcat-$k.txt")
  last=$(grep 'FailedDecoderCrash: .*survived' "$out/logcat-$k.txt" | tail -1 | sed 's/.*FailedDecoderCrash: //')
  echo "RESULT $method run $k: err0xe=$fatal crashes=$crash ok=$(grep -c '^OK (' "$out/run-$k.txt") last: $last" | tee -a "$out/summary.txt"
  [[ $crash == 0 ]] || grep -hE 'Fatal signal|DEBUG   : +#0[0-9] ' "$out/logcat-$k.txt" | cut -c1-200 | head -12
  [[ $k != 1 ]] || cat "$out/run-1.txt"
done
