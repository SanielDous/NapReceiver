#!/usr/bin/env bash
# Records what Android's NotificationManagerService logs during a test run, for
# shed-notifications.py (issue #370). Usage:
#   watch-sheds.sh <output directory>         before the tests: starts the recording
#   watch-sheds.sh --stop <output directory>  after them, with the emulator still running
#
# The logcat that Gradle keeps per test does not hold these lines: its plugin asks for the buffer
# "main" only, and NotificationService writes to "system". No such file had a single line of it,
# while the whole log of the same device had "Package enqueue rate is ... Shedding" (big run
# 51802830370, API 35, shard 3). So this reads the
# system log of the device itself, from before the first test, in the background.
#
# Written to <output directory>/notification-service.txt: the lines of NotificationService and the
# line "beginning of system", which logcat prints when it reads that log at all. If the connection
# breaks, it is read again from the start of the log; shed-notifications.py counts a line once.
#
# --stop notes "recording complete" if the recorder lived until then, after reading the log once more
# in one go. A recorder that finds no device any more notes "recorder gave up". Without the first
# note, or with the second, shed-notifications.py fails: a recording that ended early would
# otherwise look like a run without a shed. --stop itself never fails; the check judges.
set -uo pipefail

stop=false
if [[ "${1:-}" == --stop ]]; then
  stop=true
  shift
fi
out=$1
log="$out/notification-service.txt"
wanted='beginning of system|NotificationService *:'
mkdir -p "$out"

if $stop; then
  if kill -0 "$(cat "$out/recorder.pid" 2> /dev/null)" 2> /dev/null &&
    timeout 60 adb logcat -d -b system -v threadtime > "$out/system.tmp" 2> /dev/null; then
    grep -E "$wanted" "$out/system.tmp" >> "$log"
    echo "recording complete" >> "$log"
    echo "Recording of NotificationService complete: $log"
  else
    echo "::warning::The recording of NotificationService ended before the tests did."
  fi
  rm -f "$out/system.tmp"
  touch "$out/stopped"
  exit 0
fi

record() {
  while true; do
    adb logcat -b system -v threadtime 2> /dev/null | grep --line-buffered -E "$wanted" >> "$log"
    # After --stop the emulator ends, and with it the recorder.
    [[ -e "$out/stopped" ]] && return 0
    sleep 2
    adb get-state > /dev/null 2>&1 && continue
    sleep 10
    adb get-state > /dev/null 2>&1 && continue
    [[ -e "$out/stopped" ]] || echo "recorder gave up: no device" >> "$log"
    return 0
  done
}

# Detached from the output of the step, which would otherwise wait for it.
record < /dev/null > /dev/null 2>&1 &
echo "$!" > "$out/recorder.pid"
disown
echo "Recording the log of NotificationService to $log"
