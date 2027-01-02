#!/usr/bin/env bash
# Runs instrumented tests of the big run (e2e/big-run/README.md) several times in a row on the
# running emulator, and keeps the evidence of each run:
#
#   <out>/rep-<k>/results/       JUnit XML with a logcat per test (Android Gradle plugin)
#   <out>/rep-<k>/report/        the HTML report
#   <out>/rep-<k>/status         the exit code of this run: Gradle's, or 1 from run-shard.sh when Gradle
#                                reports success without the results of a whole run
#   <out>/rep-<k>/evidence/      per failed test the app's diagnostic log and a screenshot
#                                (EvidenceListener); the soak's samples
#   <out>/rep-<k>/logcat.txt.gz  the whole logcat of the device during the run
#   <out>/rep-<k>/recordings/    the screen, in pieces of 3 minutes, only of a run with a failure
#   <out>/rep-<k>/connectivity.txt  the networks of the device before the run
#   <out>/rep-<k>/jank.txt          SystemUI's process and Android's measurement of janky animations
#   <out>/rep-<k>/wifi-path.txt     whether the Wi-Fi reached the host before the run (emulator.sh wifi-path)
#   <out>/adb-drops/<n>/         a run that adb's lost connection broke off (e2e/run-shard.sh)
#
# Usage: suite.sh <runs> <out> <Gradle task> [Gradle argument ...]
# APP_ID names the package of the app under test (for its media folder), default the debug build.
# With REPEAT_AFTER_ADB_DROP=true, a run that broke off only because adb lost the emulator is repeated
# once per job, and the report names it (issue #413).
# Every run is started, also after a failed one; the exit code is 1 if any run failed.
set -uo pipefail

runs=$1
out=$2
task=$3
shift 3
app_id=${APP_ID:-io.github.sanieldous.napreceiver.debug}
evidence_dir="/sdcard/Android/media/$app_id/bigrun-evidence"
results=app/build/outputs/androidTest-results
reports=app/build/reports/androidTests
additional=app/build/outputs/connected_android_test_additional_output
recording_flag=$(mktemp)
tests=(./gradlew)
[[ "${REPEAT_AFTER_ADB_DROP:-}" == true ]] && tests=(bash "$(dirname "$0")/../run-shard.sh" "$out/adb-drops")
status=0
mkdir -p "$out"

# The screen recorder of Android stops after 3 minutes at most; a loop starts the next piece and
# keeps the last eight (24 minutes, a whole run of a shard) on the device. Small and slow, so that it
# takes little from the emulator's processors.
record() {
  local piece=0
  while [[ -s "$recording_flag" ]]; do
    adb shell screenrecord --bit-rate 400000 --time-limit 180 "/sdcard/bigrun-rec-$(printf %04d "$piece").mp4" > /dev/null 2>&1 || sleep 5
    adb shell rm -f "/sdcard/bigrun-rec-$(printf %04d $((piece - 8))).mp4" > /dev/null 2>&1 || true
    piece=$((piece + 1))
  done
}

# Before and after a run: the switch of quiet-emulator.sh, and the process whose lines in the log tell
# verdict.py whether it held (it can end SystemUI in the middle of a test).
jank_state() {
  echo "systemui=$(adb shell pidof com.android.systemui 2> /dev/null | tr -d '\r') enabled=$(adb shell device_config get interaction_jank_monitor enabled 2>&1 | tr -d '\r' | head -1)"
}

# An image listed in images.txt as reporting its play position late gets the argument the lag tests
# read (issue #348). API is the job's Android version (big-run.yml).
late_position=()
if [[ -n "${API:-}" ]] && awk -v api="$API" '$1 == "position-late" && $2 == api { found = 1 } END { exit !found }' "$(dirname "$0")/images.txt"; then
  echo "API $API reports its play position late (images.txt): positionReportedLate=true"
  late_position=(-Pandroid.testInstrumentationRunnerArguments.positionReportedLate=true)
fi

# The job of the ear's probe (EAR=true, plan.py's EAR_CLASSES) listens at the emulator's speaker,
# the null sink "ear" of emulator-audio.sh, without keeping the whole recording: only the probe's
# stretches (<out>/ear/tonestop-<n>.wav) and its marks.
ear=
if [[ "${EAR:-}" == true ]]; then
  mkdir -p "$out/ear"
  nohup python3 -I "$(dirname "$0")/../host-ear.py" --no-recording ear.monitor "$out/ear" 8766 > "$out/ear/host-ear.log" 2>&1 &
  ear=$!
fi

bash "$(dirname "$0")/../quiet-emulator.sh"
# The whole log of a run: with the image's own buffer 22 of 45 logs of trial 51821537087 had lost the
# start of the run, and what verdict.py looks for in them (crashes, notifications Android dropped)
# with it. verdict.py says so should a log begin late again.
adb logcat -G 64M || echo "::warning::Could not enlarge the log buffer."
for k in $(seq 1 "$runs"); do
  echo "::group::Run $k of $runs"
  run="$out/rep-$k"
  mkdir -p "$run"
  rm -rf "$results" "$reports" "$additional"
  adb shell cmd wifi set-wifi-enabled enabled || echo "Could not switch the Wi-Fi on."
  # The networks the tests find: WifiLossE2eTest needs validated mobile data beside the Wi-Fi.
  {
    echo "mobile_data=$(adb shell settings get global mobile_data | tr -d '\r') mobile_data_always_on=$(adb shell settings get global mobile_data_always_on | tr -d '\r')"
    adb shell dumpsys connectivity
    # The kernel's view beside Android's: a socket bound to wlan0 got ENETUNREACH while Android
    # listed a route of wlan0 to 10.0.2.0/24 (big run 51644298315).
    echo "== ip addr"; adb shell ip addr
    echo "== ip rule"; adb shell ip rule
    echo "== ip route show table all"; adb shell ip route show table all
  } > "$run/connectivity.txt" 2>&1 || true
  # Whether a socket bound to the Wi-Fi reaches the host in this run (emulator.sh, wifi_path):
  # verdict.py names a failure with ENETUNREACH in a run without that path after the environment.
  bash "$(dirname "$0")/emulator.sh" wifi-path > "$run/wifi-path.txt" 2>&1 || true
  adb shell rm -rf /sdcard/bigrun-rec-\*.mp4 "$evidence_dir" > /dev/null 2>&1 || true
  jank_state > "$run/jank.txt"
  adb logcat -c || true
  echo on > "$recording_flag"
  record &
  recorder=$!
  # --rerun: the task would otherwise count as up to date after the first run. The APKs stay
  # installed after the run, so that their media folder with the evidence is still there.
  RUN_LABEL="run $k" APP_ID="$app_id" "${tests[@]}" "$task" --rerun --console=plain \
    -PbigRun=true \
    -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true \
    -Pandroid.testInstrumentationRunnerArguments.listener=io.github.sanieldous.napreceiver.EvidenceListener \
    "${late_position[@]}" "$@"
  code=$?
  echo "$code" > "$run/status"
  jank_state >> "$run/jank.txt"
  # The same after the run, and the path once more: did it die during the run?
  {
    adb shell dumpsys connectivity
    echo "== ip addr"; adb shell ip addr
    echo "== ip rule"; adb shell ip rule
    echo "== ip route show table all"; adb shell ip route show table all
  } > "$run/connectivity-after.txt" 2>&1 || true
  bash "$(dirname "$0")/emulator.sh" wifi-path > "$run/wifi-path-after.txt" 2>&1 || true
  : > "$recording_flag"
  adb shell pkill -INT screenrecord > /dev/null 2>&1 || true
  wait "$recorder" 2> /dev/null || true
  [[ -d "$results" ]] && mv "$results" "$run/results"
  [[ -d "$reports" ]] && mv "$reports" "$run/report"
  [[ -d "$additional" ]] && mv "$additional" "$run/additional"
  adb logcat -d 2> /dev/null | gzip > "$run/logcat.txt.gz" || true
  adb logcat -g > "$run/logcat-buffers.log" 2>&1 || true
  adb pull "$evidence_dir" "$run/evidence" > /dev/null 2>&1 || true
  if [[ "$code" != 0 ]]; then
    echo "Run $k of $runs failed (exit code $code)."
    status=1
    mkdir -p "$run/recordings"
    for piece in $(adb shell ls /sdcard/ 2> /dev/null | tr -d '\r' | grep '^bigrun-rec-.*\.mp4$'); do
      adb pull "/sdcard/$piece" "$run/recordings/" > /dev/null 2>&1 || true
    done
  fi
  adb shell rm -f /sdcard/bigrun-rec-\*.mp4 > /dev/null 2>&1 || true
  echo "::endgroup::"
done
[[ -n "$ear" ]] && { kill "$ear" 2> /dev/null || true; }
rm -f "$recording_flag"
exit "$status"
