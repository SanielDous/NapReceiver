#!/usr/bin/env bash
# Puts the emulator back after a test run that broke off in the middle of a test, for the repeat of
# run-shard.sh (issue #413, spec T4f). Tests undo what they change, but a test that was cut off did not.
#
# Usage:
#   reset-phone.sh save <file>      before the run: notes the settings that tests change
#   reset-phone.sh restore <file>   after the break: puts them back, and the rest to what it is on a
#                                   fresh emulator, then runs quiet-emulator.sh, the suite's own set-up
#
# Not put back, and said so: what quiet-emulator.sh does not know and no list here names, such as a
# notification of another app, the clock, the test addresses of Android's internet check (they run
# out by themselves) and a hotspot. The app's own data, permissions and app ops go with the app,
# which run-shard.sh removes. Never fails: a phone that is not as it was makes the repeat red.
set -uo pipefail

what=$1
file=$2
# <namespace> <key>: the settings tests change and put back themselves.
settings=("global animator_duration_scale" "global stay_on_while_plugged_in" "system screen_off_timeout" "secure wifi_apm_state")
# Streams: 3 media, 4 alarm.
streams=(3 4)

# adb shell reads its input to the end, which would be the rest of the list below (trial 53195712131).
on_device() { timeout 20 adb shell "$@" < /dev/null 2>&1 | tr -d '\r'; }

volume() { on_device cmd media_session volume --stream "$1" --get | grep -oE 'volume is [0-9]+' | grep -oE '[0-9]+'; }

# The first command works on API 33 and not on 36, the second the other way round, and both say
# nothing of it (trial 53202946329). So the volume is read again.
set_volume() {
  on_device cmd media_session volume --stream "$1" --set "$2" > /dev/null
  [[ "$(volume "$1")" == "$2" ]] || on_device cmd audio set-volume "$1" "$2" > /dev/null
  if [[ "$(volume "$1")" == "$2" ]]; then
    echo "  volume of stream $1 $2"
  else
    echo "::warning::Could not put back before the repeat: volume of stream $1 is $(volume "$1"), was $2"
  fi
}

put_back() {
  local name=$1 said
  shift
  # Most of these commands say nothing when they worked.
  if said=$(timeout 20 adb shell "$@" < /dev/null 2>&1); then
    echo "  $name"
  else
    echo "::warning::Could not put back before the repeat: $name: $(tr -d '\r' <<< "$said" | head -1)"
  fi
}

case "$what" in
  save)
    {
      for setting in "${settings[@]}"; do echo "setting $setting $(on_device settings get "$setting")"; done
      for stream in "${streams[@]}"; do echo "volume $stream $(volume "$stream")"; done
      echo "night $(on_device cmd uimode night | sed -n 's/^Night mode: //p')"
      echo "lock $(on_device locksettings get-disabled)"
    } > "$file"
    ;;
  restore)
    echo "The phone before the repeat, put back:"
    put_back "airplane mode off" cmd connectivity airplane-mode disable
    put_back "Wi-Fi on" cmd wifi set-wifi-enabled enabled
    put_back "Do not disturb off" cmd notification set_dnd off
    put_back "battery as it is" dumpsys battery reset
    put_back "no forced idle" dumpsys deviceidle unforce
    put_back "notification shade closed" cmd statusbar collapse
    while read -r kind first second third; do
      case "$kind" in
        setting)
          if [[ "$third" == null ]]; then
            put_back "$second unset" settings delete "$first" "$second"
          elif [[ "$third" =~ ^[0-9.]+$ ]]; then
            put_back "$second $third" settings put "$first" "$second" "$third"
          else
            echo "::warning::Not put back before the repeat, it could not be read: $second"
          fi ;;
        volume)
          if [[ "$second" =~ ^[0-9]+$ ]]; then
            set_volume "$first" "$second"
          else
            echo "::warning::Not put back before the repeat, it could not be read: volume of stream $first"
          fi ;;
        night) [[ "$first" =~ ^(yes|no|auto)$ ]] && put_back "night mode $first" cmd uimode night "$first" ;;
        lock) [[ "$first" =~ ^(true|false)$ ]] && put_back "lock screen off: $first" locksettings set-disabled "$first" ;;
      esac
    done < "$file"
    timeout 300 bash "$(dirname "$0")/quiet-emulator.sh" || echo "::warning::quiet-emulator.sh did not end before the repeat."
    ;;
esac
exit 0
