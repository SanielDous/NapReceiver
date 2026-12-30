#!/usr/bin/env bash
# The probe of the player's position (app/src/debug/.../playback/PlayerProbe.kt) is for debug
# builds only. This check proves that it cannot reach users: each release APK given carries no
# line of the probe ("player probe:"), while a line of the app's own log is found there (so the
# search reads the code at all). The release build has its own PlayerProbe that does nothing.
#
#   check-no-probe.sh <apk> ...
set -euo pipefail

[[ $# -gt 0 ]] || { echo "::error::No APK given."; exit 1; }
for apk in "$@"; do
  text=$(unzip -p "$apk" 'classes*.dex' | strings -n 6)
  grep -q 'reconnect attempt ' <<< "$text" || {
    echo "::error::The search found no line of the app's log in $apk; it cannot prove anything."
    exit 1
  }
  if grep -q 'player probe:' <<< "$text"; then
    echo "::error::The release build $apk carries the probe of the player's position."
    exit 1
  fi
  echo "No probe of the player's position in $apk."
done
