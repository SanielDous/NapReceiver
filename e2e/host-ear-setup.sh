#!/usr/bin/env bash
# Gives the emulator a speaker that the audible-sound tests can listen to (AudibleSoundE2eTest).
# Run on the Linux runner before the emulator starts, which must then start without -noaudio.
#
# emulator-audio.sh gives the emulator its speaker, the null sink "ear" of PulseAudio; host-ear.py
# records its monitor and answers the tests on port 8766 (10.0.2.2:8766 from the emulator).
#
# Usage: host-ear-setup.sh <output folder>.
set -euo pipefail
out=${1:?usage: host-ear-setup.sh <output folder>}
mkdir -p "$out"

# PulseAudio with the null sinks "ear" and "mic", the virtual display and the variables of the
# emulator: the same audio path as every other emulator of the tests.
# Sourced, so that the recorder below finds PulseAudio by the same variables.
source "$(dirname "$0")/emulator-audio.sh" "$out"

nohup python3 -I "$(dirname "$0")/host-ear.py" ear.monitor "$out" 8766 > "$out/host-ear.log" 2>&1 &
for _ in $(seq 1 20); do
  if grep -q "listening" "$out/host-ear.log" 2>/dev/null; then
    cat "$out/host-ear.log"
    # A first request: the recorder must deliver sound, here silence, in time.
    answer=$(python3 -I -c '
import socket, sys
with socket.create_connection(("127.0.0.1", 8766), timeout=15) as s:
    s.sendall(b"listen 500\n")
    print(s.makefile().readline().strip())
')
    echo "first request: $answer"
    [[ "$answer" == *'"rmsDbfs"'* ]] || { echo "::error::host-ear does not answer: $answer"; exit 1; }
    exit 0
  fi
  sleep 0.5
done
echo "::error::host-ear did not start"
cat "$out/host-ear.log"
exit 1
