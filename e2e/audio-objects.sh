#!/usr/bin/env bash
# Keeps Android's audio objects after a run of the audible-sound tests, to tell whether they pile
# up from run to run (on API 33 the alarm's loop restart grew from 0.6 to 1.5 s over three runs,
# run 51283076681). Writes the dumps of AudioFlinger, the audio service and the media player
# service, and the sound processes' memory, into <dir>, and one line of counts into
# <dir>/audio-objects.txt and the log. By then Gradle has uninstalled the app, so what is left of
# it is left in Android's media processes.
#
# Usage: audio-objects.sh <dir>. Called by repeat-tests.sh (AFTER_EACH_RUN) after each run.
set -uo pipefail

dir=$1
mkdir -p "$dir"
adb shell dumpsys media.audio_flinger > "$dir/audio_flinger.txt" 2>&1 || true
adb shell dumpsys audio > "$dir/audio.txt" 2>&1 || true
adb shell dumpsys media.player > "$dir/media_player.txt" 2>&1 || true
adb shell ps -A -o PID,RSS,NAME > "$dir/ps.txt" 2>&1 || true

af=$dir/audio_flinger.txt
# AudioFlinger: processes registered for notifications, session references, and the tracks of
# all threads (the sum of the "N Tracks" lines).
clients=$(awk '/^Notification Clients:/{on=1; next} on && /^ +pid +uid/{next} on && /^ +[0-9]+ +[0-9]+ /{n++; next} {on=0} END{print n+0}' "$af")
sessions=$(awk '/^Global session refs:/{on=1; next} on && /^ +session +cnt/{next} on && /^ +[0-9]+ +[0-9]+ /{n++; next} {on=0} END{print n+0}' "$af")
tracks=$(awk '/^-? +[0-9]+ Tracks/{sub(/^-? +/, ""); n += $1} END{print n+0}' "$af")
# The audio service: the players it knows of now, and of them the app's.
players=$(grep -c 'AudioPlaybackConfiguration piid:' "$dir/audio.txt" || true)
app_players=$(grep 'AudioPlaybackConfiguration piid:' "$dir/audio.txt" | grep -c 'napreceiver' || true)
# The media player service: its clients (each MediaPlayer, also the alarm's Ringtone).
media_clients=$(grep -c -E '^ +(Client|client)' "$dir/media_player.txt" || true)
# The memory of the sound processes, in kB.
rss=$(awk '$3 ~ /^(audioserver|mediaserver|media\.swcodec|media\.extractor|media\.codec)/{printf "%s%s %s", sep, $3, $2; sep=", "}' "$dir/ps.txt")
line="audio objects: AudioFlinger clients $clients, session refs $sessions, tracks $tracks; players $players (the app's $app_players); media player clients $media_clients; memory (kB RSS) $rss"
echo "$line" | tee "$dir/audio-objects.txt"
