#!/usr/bin/env bash
# Diagnostics for the spike of the audible-sound block: which audio backends the emulator's QEMU
# knows and which PulseAudio client it loads. Prints only; never fails.
set -u
emulator_dir="$ANDROID_HOME/emulator"
for binary in "$emulator_dir/qemu/linux-x86_64/qemu-system-x86_64" "$emulator_dir/qemu/linux-x86_64/qemu-system-x86_64-headless"; do
  [[ -f "$binary" ]] || continue
  echo "== $binary"
  ldd "$binary" 2>/dev/null | grep -i -E 'pulse|asound|audio' || echo "(no audio library linked)"
  strings "$binary" | grep -E '^QEMU_(AUDIO|WAV|PA|ALSA|OSS|SDL)_|libpulse|libasound|^(pa|alsa|wav|none|sdl|oss|coreaudio|dsound)$|audio driver|PA context|pa_context' | sort -u | head -60
done
find "$emulator_dir" \( -name 'libpulse*' -o -name '*asound*' -o -name '*audio*.so*' \) 2>/dev/null | head -20
pgrep -a qemu-system | cut -c1-600 || true
for pid in $(pgrep qemu-system); do
  echo "== environment of $pid (audio)"
  tr '\0' '\n' < "/proc/$pid/environ" | grep -E 'PULSE|QEMU|XDG_RUNTIME|HOME' || true
  echo "== libraries of $pid (audio)"
  grep -i -E 'pulse|asound' "/proc/$pid/maps" | awk '{print $6}' | sort -u || true
done
exit 0
