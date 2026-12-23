#!/usr/bin/env bash
# Watches the emulator's sound path while the audible-sound tests run, so that a failure of the
# emulator's audio driver ("pcm_writei failed ... I/O error" in logcat) can be explained later.
# Run once the emulator has booted; everything runs in the background and lands in <out>:
#
#   dmesg.txt   the kernel log of the emulator (virtio-snd, the guest's sound device, writes there
#               when a control message to the device times out or fails)
#   vmstat.txt  the runner's load every second: run queue, idle, I/O wait
#   top.txt     every 2 s the busiest processes of the runner and the busiest threads of QEMU
#
# Usage: host-ear-watch.sh <out>
set -uo pipefail
out=${1:?usage: host-ear-watch.sh <out>}
mkdir -p "$out"

# The guest's kernel log needs root; the emulator images google_apis allow it.
if adb root >/dev/null 2>&1; then
  adb wait-for-device
  for _ in $(seq 1 30); do
    [[ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]] && break
    sleep 1
  done
  # With the runner's time in front, to match the test logs (UTC on the runner and the emulator).
  nohup bash -c 'adb shell dmesg -w 2>&1 | while IFS= read -r line; do printf "%(%T)T %s\n" -1 "$line"; done' \
    > "$out/dmesg.txt" 2>&1 &
else
  echo "::warning::adb root failed; no kernel log of the emulator."
fi

nohup vmstat -t 1 > "$out/vmstat.txt" 2>&1 &

qemu=$(pgrep -f 'qemu-system-x86_64' | head -n 1 || true)
# A header and the first lines of each frame of top only: the busiest at that moment.
first='/^top - /{c=0} {c++; if (c <= 22) {print; fflush()}}'
nohup bash -c 'top -b -d 2 -w 200 | awk "$1"' _ "$first" > "$out/top.txt" 2>&1 &
if [[ -n "$qemu" ]]; then
  nohup bash -c 'top -b -H -d 2 -w 200 -p "$2" | awk "$1"' _ "$first" "$qemu" > "$out/top-qemu.txt" 2>&1 &
fi
echo "watching the sound path: QEMU ${qemu:-not found}, output in $out"
exit 0
