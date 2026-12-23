#!/usr/bin/env bash
# Gives the sound path of the running emulator real-time priority on the runner, for the
# audible-sound tests. Run once the emulator has booted.
#
# Under load, above all while the emulator decodes the camera's H.264 picture, the threads that
# carry the sound from the emulator to PulseAudio fell behind; the audio driver in the emulator
# then failed every write ("pcm_writei failed ... I/O error") and its speaker stayed silent until
# the stream closed (runs of #272). The threads are PulseAudio's own and, in the emulator's
# QEMU, the PulseAudio client's ("threaded-ml") and those with "audio" or "snd" in their name.
set -uo pipefail

raise() { # pid tid name
  if sudo chrt -f -p 20 "$2" 2>/dev/null; then
    echo "real-time: $3 ($1/$2)"
  else
    echo "::warning::Could not give $3 ($1/$2) real-time priority."
  fi
}

for pid in $(pgrep -f 'qemu-system-x86_64' || true); do
  for task in /proc/"$pid"/task/*; do
    tid=${task##*/}
    name=$(cat "$task/comm" 2>/dev/null || true)
    echo "qemu thread $tid: $name" >> "${HOST_EAR_THREADS:-/dev/null}"
    case "$name" in
      *threaded-ml* | *audio* | *Audio* | *snd* | *pulse*) raise "$pid" "$tid" "$name" ;;
    esac
  done
done

for pid in $(pgrep -x pulseaudio || true); do
  for task in /proc/"$pid"/task/*; do
    raise "$pid" "${task##*/}" "pulseaudio:$(cat "$task/comm" 2>/dev/null)"
  done
done
exit 0
