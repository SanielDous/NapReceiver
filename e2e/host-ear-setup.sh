#!/usr/bin/env bash
# Gives the emulator a speaker that the audible-sound tests can listen to (AudibleSoundE2eTest).
# Run on the Linux runner before the emulator starts, which must then start without -noaudio.
#
# PulseAudio with two null sinks: "ear" is the emulator's speaker, and host-ear.py records its
# monitor and answers the tests on port 8766 (10.0.2.2:8766 from the emulator); "mic" only gives
# the emulator a silent microphone, so that nothing of the speaker comes back through it.
#
# Usage: host-ear-setup.sh <output folder>. Writes PULSE_SERVER and QEMU_AUDIO_DRV to
# $GITHUB_ENV when it is set, so that the emulator started later plays into PulseAudio.
set -euo pipefail
out=${1:?usage: host-ear-setup.sh <output folder>}
mkdir -p "$out"

if ! command -v pulseaudio >/dev/null || ! command -v parec >/dev/null || ! command -v Xvfb >/dev/null; then
  sudo apt-get update -q
  # Xvfb and the X libraries of the emulator's window: only the emulator with a window has
  # PulseAudio, its headless QEMU (-no-window) has none.
  sudo apt-get install -y -q --no-install-recommends pulseaudio pulseaudio-utils xvfb
  sudo apt-get install -y -q --no-install-recommends \
    libxkbcommon-x11-0 libxcb-cursor0 libxcb-icccm4 libxcb-image0 libxcb-keysyms1 \
    libxcb-randr0 libxcb-render-util0 libxcb-shape0 libxcb-xinerama0 libxcb-xkb1 libxcb-xfixes0 \
    libnss3 libxcomposite1 libxcursor1 libxdamage1 libxi6 libxtst6 libgl1 libegl1 ||
    echo "::warning::Some X libraries of the emulator's window could not be installed."
fi

# A virtual display for the emulator's window.
if [[ -z "${DISPLAY:-}" ]]; then
  nohup Xvfb :99 -screen 0 1280x1024x24 -nolisten tcp > "$out/xvfb.log" 2>&1 &
  export DISPLAY=:99
  [[ -n "${GITHUB_ENV:-}" ]] && echo "DISPLAY=:99" >> "$GITHUB_ENV"
fi

export XDG_RUNTIME_DIR=${XDG_RUNTIME_DIR:-/run/user/$(id -u)}
# The cookie of the default authentication: without its folder the daemon writes none, and a
# client that insists on one cannot connect.
mkdir -p "$HOME/.config/pulse"
pulseaudio --check 2>/dev/null || pulseaudio --daemonize=yes --exit-idle-time=-1 --high-priority=yes --log-level=info \
  --log-target=file:"$out/pulseaudio.log"
for _ in $(seq 1 20); do pactl info >/dev/null 2>&1 && break; sleep 0.5; done
pactl info

# An idle sink is suspended and its monitor then delivers nothing: the ear never sleeps.
pactl unload-module module-suspend-on-idle 2>/dev/null || true
pactl load-module module-null-sink sink_name=ear rate=44100 sink_properties=device.description=ear
pactl load-module module-null-sink sink_name=mic rate=44100 sink_properties=device.description=mic
pactl set-default-sink ear
pactl set-default-source mic.monitor
pactl list short sinks

# The emulator brings its own, older PulseAudio client, which failed on the default socket with
# "Failed to initialize PA context" (no cookie on the runner). A socket of its own without
# authentication: only the runner's own processes reach it.
socket="$XDG_RUNTIME_DIR/napreceiver-ear.sock"
pactl load-module module-native-protocol-unix auth-anonymous=1 socket="$socket"
server="unix:$socket"
pactl --server="$server" info >/dev/null && echo "PulseAudio answers on $server"
if [[ -n "${GITHUB_ENV:-}" ]]; then
  {
    echo "PULSE_SERVER=$server"
    # QEMU's PulseAudio driver takes its server from here.
    echo "QEMU_PA_SERVER=$server"
    echo "QEMU_PA_SINK=ear"
    echo "QEMU_PA_SOURCE=mic.monitor"
    echo "XDG_RUNTIME_DIR=$XDG_RUNTIME_DIR"
    # The audio backend of the emulator's QEMU.
    echo "QEMU_AUDIO_DRV=pa"
  } >> "$GITHUB_ENV"
fi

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
