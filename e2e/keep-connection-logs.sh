#!/usr/bin/env bash
# Keeps what tells why a test run lost the emulator (issues #413, #429): only the connection of adb,
# the emulator itself, or the whole machine. Gradle's logcat of a test ends where the connection did.
# Usage:
#   keep-connection-logs.sh start <output directory>   once, before the first run
#   keep-connection-logs.sh before <run's directory>   before each run
#   keep-connection-logs.sh device <run's directory>   after a failed run, with the emulator running
#   keep-connection-logs.sh stop <output directory>    after the last run
#   keep-connection-logs.sh host <output directory>    at the end of the job, also without an emulator
#
# start: a log buffer that holds a whole run, and the load and memory of this machine every second
#   until stop (load.txt, vmstat with the time).
# before: device-before.txt, as device.txt below.
# device: waits up to a minute for an emulator that is just coming back, so that the next run does not
#   start without it, and keeps its log (logcat.txt.gz: adbd names there the connection that ended) and
#   device.txt: how long it has been up, the process ids of system_server and adbd, which differ from
#   device-before.txt if it or its adbd started again, and its clock between two looks at the clock of
#   this machine: a drop lasts about half a second, and the two clocks differ by nearly as much.
# host: the log of the adb server (adb.log), and memory.txt with the memory at the end, the processes
#   the machine's kernel killed for want of memory, and the end of its log.
#
# The output of the emulator itself is in the log of the step. Never fails: the tests judge the run.
set -uo pipefail

what=$1
out=$2
mkdir -p "$out"

on_device() { timeout 20 adb shell "$@" 2>&1 | tr -d '\r'; }

state() {
  echo "host_clock_before=$(date -u '+%m-%d %H:%M:%S.%3N')"
  # Nanoseconds, cut to what logcat shows.
  echo "device_clock=$(on_device "date '+%m-%d %H:%M:%S.%N'" | cut -c1-18)"
  echo "host_clock_after=$(date -u '+%m-%d %H:%M:%S.%3N')"
  echo "uptime=$(on_device cat /proc/uptime)"
  echo "system_server=$(on_device pidof system_server)"
  echo "adbd=$(on_device pidof adbd)"
}

case "$what" in
  start)
    # The image's own size lost the start of a run in 22 of 45 logs (e2e/big-run/suite.sh).
    timeout 20 adb logcat -G 64M > /dev/null 2>&1 || echo "::warning::Could not enlarge the log buffer."
    nohup vmstat -w -t 1 > "$out/load.txt" 2>&1 < /dev/null &
    echo "$!" > "$out/load.pid"
    ;;
  stop)
    [[ -s "$out/load.pid" ]] && kill "$(cat "$out/load.pid")" 2> /dev/null
    rm -f "$out/load.pid"
    ;;
  before)
    state > "$out/device-before.txt"
    ;;
  device)
    if ! timeout 60 adb wait-for-device; then
      echo "::warning::No emulator within a minute after the failed run."
      echo "no device" > "$out/device.txt"
      exit 0
    fi
    state > "$out/device.txt"
    timeout 60 adb logcat -d -b all -v threadtime 2> /dev/null | gzip > "$out/logcat.txt.gz"
    # Only since this run began: an earlier drop says nothing about this failure. That a drop was the
    # reason is for the reader to judge, so the line gives the time only.
    since=$(sed -n 's/^device_clock=\([0-9][0-9]-[0-9][0-9] [0-9:.]*\)$/\1/p' "$out/device-before.txt" 2> /dev/null)
    if [[ -n "$since" ]]; then
      dropped=$(gzip -dc "$out/logcat.txt.gz" | grep -E ' adbd *: .*connection terminated' | awk -v since="$since" '($1 " " $2) >= since' | tail -5)
      [[ -n "$dropped" ]] && echo "The emulator's adbd noted the end of a connection during this run (issue #413): $dropped"
    fi
    ;;
  host)
    cp "${TMPDIR:-/tmp}/adb.$(id -u).log" "$out/adb.log" 2> /dev/null || echo "No log of the adb server."
    {
      free -m
      if messages=$(sudo -n dmesg -T 2>&1); then
        echo "== processes the kernel killed for want of memory"
        grep -iE 'out of memory|oom-kill|killed process' <<< "$messages" || echo none
        echo "== the end of the kernel's log"
        tail -300 <<< "$messages"
      else
        echo "The kernel's log could not be read: ${messages:0:200}"
      fi
    } > "$out/memory.txt" 2>&1
    ;;
  *)
    echo "::warning::keep-connection-logs.sh: unknown part $what"
    ;;
esac
exit 0
