#!/usr/bin/env bash
# Runs the end-to-end tests several times in a row on the running emulator, for the nightly run
# (nightly.yml). A test that fails in some runs but not in all is flaky; junit-summary.py --repeats
# tells it apart from a test that always fails.
#
# Usage: repeat-tests.sh <runs> <output directory> [Gradle argument ...]
# TEST_TASK picks another build than the debug build (audible-sound.yml, build "release").
# With REPEAT_AFTER_ADB_DROP=true, a run that broke off only because adb lost the emulator is repeated
# once per job, and reported (run-shard.sh); what it kept lands in <output directory>/adb-drops.
# With AFTER_EACH_RUN set to a script, that script runs after each run with <output>/rep-k.
#
# The results of run k land in <output directory>/rep-k: the JUnit XML with a logcat per test
# and the HTML report, and after a failed run the log of the emulator; load.txt has the load of the
# machine meanwhile (keep-connection-logs.sh). Every run is started, also after a failed one. Exits with 1 if any run
# failed, after all runs.
set -uo pipefail

runs=$1
out=$2
shift 2

results=app/build/outputs/androidTest-results
reports=app/build/reports/androidTests
status=0
mkdir -p "$out"
tests=(./gradlew)
[[ "${REPEAT_AFTER_ADB_DROP:-}" == true ]] && tests=(bash "$(dirname "$0")/run-shard.sh" "$out/adb-drops")
bash "$(dirname "$0")/quiet-emulator.sh"
bash "$(dirname "$0")/watch-sheds.sh" "$out/shed-watch"
bash "$(dirname "$0")/keep-connection-logs.sh" start "$out"
for k in $(seq 1 "$runs"); do
  echo "::group::Run $k of $runs"
  rm -rf "$results" "$reports"
  # WifiLossE2eTest switches the Wi-Fi off; if a run was killed meanwhile, it would stay off.
  adb shell cmd wifi set-wifi-enabled enabled || echo "Could not switch the Wi-Fi on."
  bash "$(dirname "$0")/keep-connection-logs.sh" before "$out/rep-$k"
  # --rerun: the task would otherwise count as up to date after the first run.
  RUN_LABEL="run $k" "${tests[@]}" "${TEST_TASK:-:app:connectedFossDebugAndroidTest}" --rerun --console=plain "$@"
  code=$?
  if [[ "$code" != 0 ]]; then
    echo "Run $k of $runs failed."
    status=1
  fi
  mkdir -p "$out/rep-$k"
  # The exit code of the run, as e2e/big-run/suite.sh keeps it: a run that broke off without a
  # failed test is red in the big run's verdict (block 7; review of #275, S5).
  echo "$code" > "$out/rep-$k/status"
  [[ -d "$results" ]] && mv "$results" "$out/rep-$k/results"
  [[ -d "$reports" ]] && mv "$reports" "$out/rep-$k/report"
  [[ "$code" != 0 ]] && bash "$(dirname "$0")/keep-connection-logs.sh" device "$out/rep-$k"
  [[ -n "${AFTER_EACH_RUN:-}" ]] && { bash "$AFTER_EACH_RUN" "$out/rep-$k" || echo "$AFTER_EACH_RUN failed."; }
  echo "::endgroup::"
done
bash "$(dirname "$0")/watch-sheds.sh" --stop "$out/shed-watch"
bash "$(dirname "$0")/keep-connection-logs.sh" stop "$out"
exit "$status"
