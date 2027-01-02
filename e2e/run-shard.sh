#!/usr/bin/env bash
# Runs the tests of one shard with Gradle, and once more if adb lost the emulator meanwhile and the
# evidence shows that only the connection broke (issue #413).
#
# This is no retry of a failed test. The owner's rule of issue #361 is that a fault of the test set-up
# is explained and the measurement is taken again; here the run does both by itself. adb_drop.py says
# what counts as evidence. Without all of it, and for everything else, the run stays red.
#
# Usage: run-shard.sh <directory for the drops> <Gradle argument ...>
# RUN_LABEL names the run in the report ("run 2"). Exits with Gradle's code, or with 1 when Gradle
# reports success without the results of a whole run; after a repeat the same for the repeat. One repeat at most per directory, that is per job: a second drop is kept and stays red.
#
# <directory>/<n>/ holds for drop n: drop.json (the evidence and the decision), what Gradle wrote, the
# results of the broken-off run, the emulator's log and the log of the adb server.
set -uo pipefail

drops=$1
shift
here=$(dirname "$0")
app_id=${APP_ID:-io.github.sanieldous.napreceiver.debug}
results=app/build/outputs/androidTest-results
adb_server_log="${TMPDIR:-/tmp}/adb.$(id -u).log"
work=$(mktemp -d)
token="$$-$(date +%s)"

# Gradle removes the app after the tests, also after a drop if adb is back by then (0.15 s after it in
# trial 53170818530). That ends the test process, whose life is part of the evidence. So the app stays,
# and this script removes it as Gradle would. A caller that wants it to stay says so itself (the big run).
stay=-Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true
keep=false
for argument in "$@"; do [[ "$argument" == "$stay" ]] && keep=true; done
$keep || set -- "$@" "$stay"

on_device() { timeout 20 adb shell "$@" 2> /dev/null | tr -d '\r'; }

# With its data, permissions and app ops. Left behind, they would be there in the next run.
remove_app() {
  local package said
  for package in "$app_id.test" "$app_id"; do
    said=$(timeout 60 adb uninstall "$package" 2>&1)
    [[ -n "$(on_device pm path "$package")" ]] && echo "::warning::$package could not be removed, the next run starts with its data: ${said:0:200}"
  done
  return 0
}

done_with_app() { $keep || remove_app; }

# What must be the same before and after a drop: the emulator's process on this machine, and on the
# device the processes that a new boot or a new adbd would change.
state() {
  echo "app=$(on_device pidof "$app_id")"
  echo "system_server=$(on_device pidof system_server)"
  echo "adbd=$(on_device pidof adbd)"
  echo "uptime=$(on_device cat /proc/uptime | cut -d' ' -f1)"
  echo "emulator=$(pgrep -f '/qemu-system-' | while read -r pid; do ps -o pid=,lstart= -p "$pid"; done | tr -s ' \n' ' ')"
}

# After a drop between two tests Gradle says "BUILD SUCCESSFUL" although the run broke off (2 of the 8
# drops of big run 53217576617). So a success counts only with the results of a whole run.
gradle() {
  local code
  ./gradlew "$@" 2>&1 | tee "$work/gradle.log"
  code=${PIPESTATUS[0]}
  [[ "$code" != 0 ]] && return "$code"
  python3 -I "$here/adb_drop.py" whole "$work" "$results"
}

# The log must reach back to the start of the run, or it proves nothing. The line of this script shows
# for the buffer "main" that it does; for "system" the start of the instrumentation does.
bash "$here/reset-phone.sh" save "$work/phone.txt"
timeout 20 adb logcat -G 64M > /dev/null 2>&1 || echo "::warning::Could not enlarge the log buffer."
on_device log -t RunShard "begins $token" > /dev/null
state > "$work/before.txt"
server_log_size=$(stat -c %s "$adb_server_log" 2> /dev/null || echo 0)

gradle "$@"
code=$?
[[ "$code" == 0 ]] && { done_with_app; rm -rf "$work"; exit 0; }

# Only the host's view so far: a failed run without a sign of a lost connection is over here.
tail -c "+$((server_log_size + 1))" "$adb_server_log" > "$work/adb.log" 2> /dev/null || true
if ! python3 -I "$here/adb_drop.py" suspected "$work" "$results"; then
  done_with_app
  rm -rf "$work"
  exit "$code"
fi

# At once: the test process must still be there, and it ends by itself some time after the drop.
if timeout 60 adb wait-for-device; then
  state > "$work/after.txt"
  timeout 90 adb logcat -d -b main,system,crash -v threadtime 2> /dev/null | gzip > "$work/logcat.txt.gz"
else
  echo "no device" > "$work/after.txt"
fi
echo "$token" > "$work/token"
mkdir -p "$drops"
n=$(($(find "$drops" -mindepth 1 -maxdepth 1 -type d | wc -l) + 1))
drop="$drops/$n"
mv "$work" "$drop"

if ! python3 -I "$here/adb_drop.py" judge "$drop" "$results" --app "$app_id" --label "${RUN_LABEL:-the run}"; then
  cp -R "$results" "$drop/results" 2> /dev/null || true
  done_with_app
  exit "$code"
fi

# The results of the broken-off run leave the place of the results: no test counts from two runs.
mv "$results" "$drop/results"
rm -rf app/build/reports/androidTests app/build/outputs/connected_android_test_additional_output
work=$(mktemp -d)
# The test that was cut off did not clean up. Here the app goes in the big run as well.
remove_app
bash "$here/reset-phone.sh" restore "$drop/phone.txt"
gradle "$@"
code=$?
done_with_app
rm -rf "$work"
python3 -I "$here/adb_drop.py" repeated "$drop" "$code"
exit "$code"
