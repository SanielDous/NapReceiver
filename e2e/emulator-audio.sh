#!/usr/bin/env bash
# Gives the emulator a working audio path on the Linux runner. Run before the emulator starts.
# Used by every emulator of the tests: the end-to-end shards and the release smoke test (ci.yml),
# the audible-sound block (audible-sound.yml, through host-ear-setup.sh) and the big run.
#
# Why: the sound device of the API 35 and 36 images fails its writes ("pcm_writei failed ... I/O
# error" in logcat), with -noaudio and with this sound server alike; the server does not remove
# the errors. Per job (three runs each), shards 1/2/3/4 and the release smoke test:
#   CI 51268465538 (PR #288):  1736 / 1546 / 3226 / 1324, smoke 100
#   CI 51296566536 (6ab47343): 2033 / 5513 / 2236 / 2176, smoke 65
# The errors sit below Android, in the emulator's sound device (virtio-snd): the app's AudioTrack
# never ran dry ("sound output ran dry" in its log), it only reported a stall ("device stall time
# corrected"). The images of API 33 and 37.2 showed none (audible-sound runs of #285).
# What the server brings that is measured: the driver errors become countable in every job
# (audio-driver-errors.py), and every emulator has the same audio path as the audible-sound block,
# which needs it to hear the speaker. Fewer flaky player tests are not shown: the shards are green
# with it as without it. It costs no measurable time: the shards took 1060 to 1199 s with it (the
# two CIs above) and 1103 to 1335 s without (six CIs of other pull requests on the same day,
# 51284818588 to 51305855715).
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
# - With EMULATOR_AUDIO_DEBS set to a folder (the workflows restore it with actions/cache, keyed on
#   the runner image), the packages are installed from the .deb files there without touching the
#   mirror; a folder that cannot serve all of them falls back to the mirror, and what the mirror
#   delivers lands in the folder for the next job.
#
# Usage: emulator-audio.sh <folder for the logs>
set -euo pipefail
out=${1:?usage: emulator-audio.sh <folder for the logs>}
mkdir -p "$out"

to_env() { [[ -n "${GITHUB_ENV:-}" ]] && echo "$1" >> "$GITHUB_ENV"; return 0; }

if ! command -v pulseaudio >/dev/null || ! command -v pactl >/dev/null || ! command -v Xvfb >/dev/null; then
  # pulseaudio depends on libasound2-plugins, the ALSA plugins, which pull in FFmpeg's codecs:
  # 30 of the 40 MB and most of the 57 packages to download. Nothing here goes through ALSA:
  # QEMU talks to PulseAudio itself (QEMU_AUDIO_DRV=pa) and host-ear.py records with parec. An
  # empty package that provides libasound2-plugins stands in for it.
  stand_in=$(mktemp -d)
  mkdir -p "$stand_in/pkg/DEBIAN"
  cat > "$stand_in/pkg/DEBIAN/control" << 'EOF'
Package: napreceiver-no-alsa-plugins
Version: 1.0
Architecture: all
Maintainer: NapReceiver end-to-end tests <noreply@example.invalid>
Provides: libasound2-plugins
Description: Empty stand-in for libasound2-plugins on the test runner
 The emulator's audio path does not use ALSA; this keeps FFmpeg's codecs off the runner.
EOF
  dpkg-deb --root-owner-group --build "$stand_in/pkg" "$stand_in/no-alsa-plugins.deb"
  sudo dpkg -i "$stand_in/no-alsa-plugins.deb"
  audio_packages=(pulseaudio pulseaudio-utils xvfb)
  # The X libraries of the emulator's window.
  window_packages=(libxkbcommon-x11-0 libxcb-cursor0 libxcb-icccm4 libxcb-image0 libxcb-keysyms1
    libxcb-randr0 libxcb-render-util0 libxcb-shape0 libxcb-xinerama0 libxcb-xkb1 libxcb-xfixes0
    libnss3 libxcomposite1 libxcursor1 libxdamage1 libxi6 libxtst6 libgl1 libegl1)

  # The runners' package mirror sometimes crawls at 20 to 30 KB/s for minutes, steadily, so that
  # no retry starts (CI 51520229647: 9.5 MB in 5 min 1 s; big run 51456837247 and CI 51546370916
  # ran out of the step's 6 minutes the same way). The packages of an image are the same in every
  # job: from the cache, no byte comes from the mirror.
  debs=${EMULATOR_AUDIO_DEBS:-}
  from_cache=false
  if [[ -n "$debs" ]] && compgen -G "$debs/*.deb" > /dev/null; then
    # dpkg itself, not apt: apt resolves the files against the image's package lists, which are
    # older than the folder (it was filled after `apt-get update`), and then wants to download
    # (CI 51559066706 and 51570134371: "Unable to fetch some archives" in every job, with all 29
    # files there). dpkg installs exactly these files; a missing dependency fails here, and the
    # mirror takes over.
    if sudo dpkg -i "$debs"/*.deb; then
      from_cache=true
      echo "The audio path's packages came from the cache ($(find "$debs" -name '*.deb' | wc -l) files)."
    else
      echo "::warning title=Audio packages from the mirror::The cached packages of the audio path did not suffice (dpkg above says why); downloading them from the runners' mirror, which sometimes crawls."
    fi
  fi
  if [[ "$from_cache" != true ]]; then
    # Retry a stalled download instead of waiting on it. The calling step has a time limit of its
    # own; when it runs out, emulator-audio-failed.sh names the failure.
    apt_opts=(-o Acquire::Retries=3 -o Acquire::http::Timeout=30)
    if [[ -n "$debs" ]]; then
      # What is downloaded is kept in the folder, for actions/cache to save.
      mkdir -p "$debs/partial"
      apt_opts+=(-o "Dir::Cache::Archives=$debs/")
    fi
    sudo apt-get "${apt_opts[@]}" update -q
    # -f: a cache attempt that failed half-way leaves packages unpacked but not configured.
    sudo apt-get "${apt_opts[@]}" install -y -q -f --no-install-recommends "${audio_packages[@]}"
    sudo apt-get "${apt_opts[@]}" install -y -q --no-install-recommends "${window_packages[@]}" ||
      echo "::warning::Some X libraries of the emulator's window could not be installed."
    if [[ -n "$debs" ]]; then
      sudo rm -rf "${debs:?}/partial" "${debs:?}/lock"
      sudo chown -R "$(id -u):$(id -g)" "$debs"
    fi
  fi
fi
# For emulator-audio-failed.sh: the packages are in place.
touch "$out/packages-installed"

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
