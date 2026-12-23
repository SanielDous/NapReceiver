#!/usr/bin/env bash
# Gives the emulator a working audio path on the Linux runner. Run before the emulator starts.
# Used by every emulator of the tests: the end-to-end shards and the release smoke test (ci.yml),
# the audible-sound block (audible-sound.yml, through host-ear-setup.sh) and the big run.
#
# Why: with -noaudio, or without a sound server, the sound device of the API 35 and 36 images
# fails its writes ("pcm_writei failed ... I/O error" in logcat, 1400 to 4000 times a run). The
# app's AudioTrack then stalls ("device stall time corrected"), Media3's audio renderer reports
# "not ready" for a moment, and tests that watch the player became flaky (run 51259227184,
# NotificationPictureE2eTest). API 33 and 37.2 showed none.
#
# What it does:
# - PulseAudio with two null sinks: "ear", the emulator's speaker (host-ear.py records its
#   monitor), and "mic", a silent microphone, so that nothing of the speaker comes back.
# - A virtual display (Xvfb): only the emulator with a window has PulseAudio; its headless QEMU
#   (-no-window) fails with "Could not init `pa' audio driver". -qt-hide-window keeps the window
#   hidden.
# - Writes to $GITHUB_ENV (when set): DISPLAY, PULSE_SERVER, XDG_RUNTIME_DIR, the QEMU_ audio
#   variables, and EMULATOR_OPTIONS, the options every emulator starts with (the action's default
#   options without -noaudio and -no-window). Callers pass ${{ env.EMULATOR_OPTIONS }}.
#
# Usage: emulator-audio.sh <folder for the logs>
set -euo pipefail
out=${1:?usage: emulator-audio.sh <folder for the logs>}
mkdir -p "$out"

to_env() { [[ -n "${GITHUB_ENV:-}" ]] && echo "$1" >> "$GITHUB_ENV"; return 0; }

if ! command -v pulseaudio >/dev/null || ! command -v pactl >/dev/null || ! command -v Xvfb >/dev/null; then
  sudo apt-get update -q
  sudo apt-get install -y -q --no-install-recommends pulseaudio pulseaudio-utils xvfb
  # The X libraries of the emulator's window.
  sudo apt-get install -y -q --no-install-recommends \
    libxkbcommon-x11-0 libxcb-cursor0 libxcb-icccm4 libxcb-image0 libxcb-keysyms1 \
    libxcb-randr0 libxcb-render-util0 libxcb-shape0 libxcb-xinerama0 libxcb-xkb1 libxcb-xfixes0 \
    libnss3 libxcomposite1 libxcursor1 libxdamage1 libxi6 libxtst6 libgl1 libegl1 ||
    echo "::warning::Some X libraries of the emulator's window could not be installed."
fi

if [[ -z "${DISPLAY:-}" ]]; then
  nohup Xvfb :99 -screen 0 1280x1024x24 -nolisten tcp > "$out/xvfb.log" 2>&1 &
  export DISPLAY=:99
  to_env "DISPLAY=:99"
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

# A socket of its own without authentication, so that no cookie can stand in the way of the
# emulator; only the runner's own processes reach it.
socket="$XDG_RUNTIME_DIR/napreceiver-ear.sock"
pactl load-module module-native-protocol-unix auth-anonymous=1 socket="$socket"
server="unix:$socket"
pactl --server="$server" info >/dev/null && echo "PulseAudio answers on $server"
export PULSE_SERVER=$server QEMU_PA_SERVER=$server QEMU_PA_SINK=ear QEMU_PA_SOURCE=mic.monitor QEMU_AUDIO_DRV=pa
to_env "PULSE_SERVER=$server"
# QEMU's PulseAudio driver takes its server, sink and source from here.
to_env "QEMU_PA_SERVER=$server"
to_env "QEMU_PA_SINK=ear"
to_env "QEMU_PA_SOURCE=mic.monitor"
to_env "XDG_RUNTIME_DIR=$XDG_RUNTIME_DIR"
# The audio backend of the emulator's QEMU.
to_env "QEMU_AUDIO_DRV=pa"
to_env "EMULATOR_OPTIONS=-qt-hide-window -gpu swiftshader_indirect -no-snapshot -no-boot-anim"
