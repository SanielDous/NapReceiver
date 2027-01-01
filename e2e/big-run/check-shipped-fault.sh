#!/usr/bin/env bash
# Whether R8 took calls of the alarm tone out of an APK (e2e/big-run/shipped-faults/).
#
#   check-shipped-fault.sh none <apk>                     the calls are there: every normal build
#   check-shipped-fault.sh shipped-alarm-stripped <apk>   those that play it are gone: a job of the counter-proof
#   check-shipped-fault.sh tone-check-blind <apk>         those that ask whether it plays are gone: another
set -euo pipefail

fault=$1
apk=$2
dexdump="$ANDROID_HOME/build-tools/$(find "$ANDROID_HOME/build-tools" -mindepth 1 -maxdepth 1 -printf '%f\n' | sort -V | tail -n 1)/dexdump"
folder=$(mktemp -d)
trap 'rm -rf "$folder"' EXIT
unzip -q "$apk" 'classes*.dex' -d "$folder"
code=$("$dexdump" -d "$folder"/classes*.dex | grep -E 'invoke-virtual.*Landroid/media/Ringtone;\.(play:\(\)V|stop:\(\)V|isPlaying:\(\)Z)' || true)
plays=$(grep -c 'Ringtone;\.play:' <<< "$code" || true)
# The stop of the tone stays in every build: without it the search read nothing.
stops=$(grep -c 'Ringtone;\.stop:' <<< "$code" || true)
asks=$(grep -c 'Ringtone;\.isPlaying:' <<< "$code" || true)
echo "$apk: $plays calls of Ringtone.play(), $stops of Ringtone.stop(), $asks of Ringtone.isPlaying()"
((stops > 0)) || { echo "::error::The search found no call of Ringtone.stop() in $apk; it cannot prove anything."; exit 1; }
case "$fault" in
  none) ((plays > 0)) || { echo "::error::R8 took the calls that play the alarm tone out of $apk."; exit 1; }
        ((asks > 0)) || { echo "::error::R8 took the calls that ask whether the alarm tone plays out of $apk."; exit 1; } ;;
  shipped-alarm-stripped) ((plays == 0)) || { echo "::error::$apk still plays the alarm tone; the fault $fault is not in it."; exit 1; } ;;
  tone-check-blind) ((asks == 0 && plays > 0)) || { echo "::error::$apk still asks whether the alarm tone plays; the fault $fault is not in it."; exit 1; } ;;
  *) echo "::error::Unknown fault of the shipped APK: $fault"; exit 1 ;;
esac
