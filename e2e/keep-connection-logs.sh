#!/usr/bin/env bash
# Keeps what tells why a test run lost the emulator (issues #413, #429): only the connection of adb,
# the emulator itself, or the whole machine. Gradle's logcat of a test ends where the connection did.
# Usage:
#   keep-connection-logs.sh device <output directory>  after a failed run, with the emulator running
#   keep-connection-logs.sh host <output directory>    at the end of the job, also without an emulator
#
# device: waits up to a minute for an emulator that is just coming back, so that the next run does not
#   start without it, and keeps its whole log (logcat.txt.gz: adbd names there the connection that
#   ended) and device.txt: how long it has been up and the process ids of system_server and adbd,
#   which are new if it or its adbd started again.
# host: the log of the adb server (adb.log), and memory.txt with the memory of the machine and the
#   processes its kernel killed for want of memory.
#
# The output of the emulator itself is in the log of the step. Never fails: the tests judge the run.
set -uo pipefail

what=$1
out=$2
mkdir -p "$out"

case "$what" in
  device)
    if ! timeout 60 adb wait-for-device; then
      echo "::warning::No emulator within a minute after the failed run."
      echo "no device" > "$out/device.txt"
      exit 0
    fi
    timeout 60 adb logcat -d -b all -v threadtime 2> /dev/null | gzip > "$out/logcat.txt.gz"
    {
      echo "uptime=$(timeout 20 adb shell cat /proc/uptime 2>&1 | tr -d '\r')"
      echo "system_server=$(timeout 20 adb shell pidof system_server 2>&1 | tr -d '\r')"
      echo "adbd=$(timeout 20 adb shell pidof adbd 2>&1 | tr -d '\r')"
    } > "$out/device.txt"
    dropped=$(gzip -dc "$out/logcat.txt.gz" | grep -E ' adbd *: .*connection terminated' | tail -5)
    [[ -n "$dropped" ]] && echo "adb lost the emulator (issue #413): $dropped"
    ;;
  host)
    cp "${TMPDIR:-/tmp}/adb.$(id -u).log" "$out/adb.log" 2> /dev/null || echo "No log of the adb server."
    {
      free -m
      echo "== processes the kernel killed for want of memory"
      if messages=$(sudo -n dmesg -T 2>&1); then
        grep -iE 'out of memory|oom-kill|killed process' <<< "$messages" || echo none
      else
        echo "unknown, the kernel's log could not be read: ${messages:0:200}"
      fi
    } > "$out/memory.txt" 2>&1
    ;;
  *)
    echo "::warning::keep-connection-logs.sh: unknown part $what"
    ;;
esac
exit 0
