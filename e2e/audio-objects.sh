#!/usr/bin/env bash
# Keeps Android's audio objects after a run of the audible-sound tests, to tell whether they pile
# up from run to run (on API 33 the alarm's loop restart grew from 0.6 to 1.5 s over three runs,
# run 51283076681). Writes the dumps of AudioFlinger and of the audio service into <dir> and one
# line of counts into <dir>/audio-objects.txt and the log.
#
# Usage: audio-objects.sh <dir>. Called by repeat-tests.sh (AFTER_EACH_RUN) after each run.
set -uo pipefail

dir=$1
mkdir -p "$dir"
adb shell dumpsys media.audio_flinger > "$dir/audio_flinger.txt" 2>&1 || true
adb shell dumpsys audio > "$dir/audio.txt" 2>&1 || true
app_uid=$(adb shell cmd package list packages -U io.github.sanieldous.napreceiver.debug 2>/dev/null |
  sed -n 's/^package:io\.github\.sanieldous\.napreceiver\.debug uid:\([0-9]*\).*/\1/p' | head -n 1)

# AudioFlinger: the clients (processes with tracks) and the tracks of all output threads (the rows
# under each "Type Id Active ..." header up to the next line that is no row).
clients=$(awk '/^Clients:/{on=1; next} on && /^ +pid:/{n++; next} on{on=0} END{print n+0}' "$dir/audio_flinger.txt")
tracks=$(awk '/^ +Type +Id +Active/{on=1; next} on && /^ +[A-Za-z]* *[0-9]+ /{n++; next} {on=0} END{print n+0}' "$dir/audio_flinger.txt")
# The audio service: every player Android knows of, by state, and those of the app.
players=$(grep -c 'AudioPlaybackConfiguration piid:' "$dir/audio.txt" || true)
released=$(grep 'AudioPlaybackConfiguration piid:' "$dir/audio.txt" | grep -c 'state:released' || true)
app_players=0
[[ -n "$app_uid" ]] && app_players=$(grep 'AudioPlaybackConfiguration piid:' "$dir/audio.txt" | grep -c "u/pid:$app_uid/" || true)
line="audio objects: AudioFlinger clients $clients, tracks $tracks; players $players ($released released), of the app (uid ${app_uid:-?}) $app_players"
echo "$line" | tee "$dir/audio-objects.txt"
