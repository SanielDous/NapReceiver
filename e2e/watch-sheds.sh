#!/usr/bin/env bash
# Records what Android's NotificationManagerService logs during a test run, for
# shed-notifications.py (issue #370). Usage: watch-sheds.sh <output directory>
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
set -uo pipefail

out=$1
mkdir -p "$out"

watch() {
  while true; do
    adb logcat -b system -v threadtime 2> /dev/null |
      grep --line-buffered -E 'beginning of system|NotificationService *:' >> "$out/notification-service.txt"
    # The emulator is gone after the tests: nothing more to read.
    sleep 2
    adb get-state > /dev/null 2>&1 || { sleep 10; adb get-state > /dev/null 2>&1 || return 0; }
  done
}

# Detached from the output of the step, which would otherwise wait for it.
watch < /dev/null > /dev/null 2>&1 &
disown
echo "Recording the log of NotificationService to $out/notification-service.txt"
