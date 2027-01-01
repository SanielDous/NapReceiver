#!/usr/bin/env bash
# Sourced by lifecycle.sh when it runs against the APK exactly as it ships (LIFECYCLE_BUILD=shipped,
# block 9, issue #417). R8 has shrunk and renamed that app, so no test can attach to it: the cases stay
# those of lifecycle.sh, but every step of LifecycleSteps is replaced by a function below that looks from
# outside: at the connections to the test camera, at what Android plays, at the notifications, the
# screen in front and the process.
#
# What is lost against the debug build: the app's own log (the reason it names for a restart) and its
# inner state. Not run here: wedge, wedge-open and wedge-off, whose playback thread stands still only by a
# switch for tests, which an app that is not debuggable ignores; they run on another build
# (LIFECYCLE_BUILD=r8-tests).
#
# shellcheck shell=bash
# shellcheck disable=SC2154,SC2034,SC2329

# As `sh` in lifecycle.sh, but a look (dumpsys, pidof, the phone's clock, what the root shell reads) counts only
# once its whole answer has come. adb loses the emulator now and then for less than a second (issue #413), and an empty answer reads as "the process
# ended" (big run 53046673016) or, worse, as "no alarm stands". Such a look is taken again, at most twice, and
# noted; without an answer the case is red. Only looks: nothing that does something is ever repeated.
sh() {
  # The clean-up after the last case looks too, outside any case.
  local where=${dir:-$out}
  case "$*" in
    "dumpsys battery "*) timeout 120 adb shell "$@" | tr -d '\r'; return ;;
    "dumpsys "* | "pidof "* | "date "* | "su 0 cat "* | "su 0 ls "* | "su 0 sh -c 'cat "*) ;;
    *) timeout 120 adb shell "$@" | tr -d '\r'; return ;;
  esac
  local answer code try
  for try in 1 2 3; do
    answer=$(timeout 120 adb shell "$*; code=\$?; echo; echo \"end-of-look \$code\"" 2> "$where/look-error.txt")
    code=$?
    answer=${answer//$'\r'/}
    if [[ "${answer##*$'\n'}" =~ ^end-of-look\ ([0-9]+)$ ]]; then
      code=${BASH_REMATCH[1]}
      answer=${answer%$'\n'"end-of-look $code"}
      # A dumpsys that found no service or got no answer from it in time saw nothing either. It says so in
      # its text and still ends with 0, and the callers would read "nothing there". Only patterns that match:
      # replacing in the dump of the notifications, 400 kB, takes bash 25 s (run 53090480184).
      if [[ "$*" == "dumpsys "* ]] && { ((code != 0)) || [[ "$answer" != *[![:space:]]* || "$answer" == *"DUMP TIMEOUT"* || "$answer" == *"Can't find service"* ]]; }; then
        code="$code: $(grep -m 1 -E "DUMP TIMEOUT|Can't find service" <<< "$answer" || echo "no text")"
        break
      fi
      printf '%s' "$answer"
      return "$code"
    fi
    # A look that ran into its time limit is no lost connection: it may be the phone that hangs.
    [[ "$code" != 124 ]] || break
    echo "adb gave no whole answer to \"$*\" (try $try, exit $code): $(head -n 1 "$where/look-error.txt")" >> "$where/system-out.txt"
    timeout 30 adb wait-for-device
  done
  # Not by `fail`: its words would become the answer.
  echo "FAILED: no whole answer to \"$*\" (exit $code)" >> "$where/system-out.txt"
  [[ -s "$where/failure.txt" ]] || echo "no whole answer to \"$*\" (exit $code)" > "$where/failure.txt"
  return 1
}

# step <name> [-e key value ...], as in lifecycle.sh, judged from outside.
step() {
  local name=$1
  shift
  declare -gA with=()
  while (($# >= 3)); do
    with[$2]=$3
    shift 3
  done
  declare -F "outside_$name" > /dev/null || { fail "step $name has no look from outside (e2e/big-run/shipped.sh)"; return 1; }
  if "outside_$name"; then
    note "step $name, from outside: passed"
  else
    evidence "step-$name"
    screen "step-$name"
    fail "step $name, from outside: failed"
    return 1
  fi
}

# --- what shows from outside ---

# Connections of the emulator to the test camera, on the runner. Those of the camera's own ffmpeg belong
# to root in a container, whose process ss does not name.
camera_connections() { ss -Htnp state established '( dport = :8554 )' 2> /dev/null | grep -c 'users:'; }

# A player of the app's process <pid> with this usage has started.
app_plays() { # app_plays <pid> <usage>
  local dump
  dump=$(sh dumpsys audio | grep -E "AudioPlaybackConfiguration .*u/pid:[0-9]+/$1 .*usage=$2")
  grep -q 'state:started' <<< "$dump"
}

connected() {
  local pid
  pid=$(app_pid)
  [[ -n "$pid" ]] && (($(camera_connections) > 0)) && app_plays "$pid" USAGE_MEDIA
}
not_connected() { (($(camera_connections) == 0)); }
alarm_stands() { has_notification 2; }
no_alarm_stands() { ! has_notification 2 && ! has_notification 11; }

# Milliseconds since the time <ms> on the phone's clock.
# Without both times the answer is an hour: a limit worked out from it is then over, never endless.
since_phone() {
  local now
  now=$(sh date +%s%3N)
  if [[ "$now" =~ ^[0-9]+$ && "$1" =~ ^[0-9]+$ ]]; then echo $((now - $1)); else echo 3600000; fi
}

# The stored settings are those of `prepare`.
settings_kept() {
  stored settings > "$dir/settings-now.txt"
  [[ -s "$dir/settings-before.txt" ]] || { fail "the stored settings were not read before; the case would prove nothing"; return 1; }
  cmp -s "$dir/settings-before.txt" "$dir/settings-now.txt" || fail "the stored settings changed (settings-before.txt, settings-now.txt)"
}

# A new notification can stand over the screen for about 6 seconds. While it closes, Android's window
# can take a tap anywhere on the screen, and the app never sees it (big run 53038624064, trial
# 53044789396; for about 70 to 200 ms in each of 8 closings, trial 53046669325). So a tap that is made only once waits until it is gone.
heads_up_gone() { sleep 10; }

# Taps the button if the window in front shows it now.
tap_now() { # tap_now <text>
  local at
  screen "tap"
  at=$(middle_of "$1")
  [[ -n "$at" ]] || return 1
  sh input tap "$at" > /dev/null
  note "tapped \"$1\" at $at"
}

# Starts monitoring as a user does. The checks before a start may ask once more.
start_by_hand() {
  local try started
  for try in 1 2 3 4; do
    tap_now "$(words action_start_anyway)" || tap_now "$(words action_start)"
    started=$SECONDS
    while ((SECONDS - started < 12)); do
      if connected; then
        note "monitoring is connected and plays, tries: $try"
        return 0
      fi
      sleep 1
    done
  done
  fail "monitoring did not start by a tap within 4 tries"
}

# --- the steps ---

# The camera and the settings are stored by the same commit built without R8, by the step the debug
# build's cases use as well; then the shipped APK replaces it and is all that is left.
outside_prepare() {
  a install -r "$BUILDS/plain.apk" > "$dir/install-plain.txt" 2>&1 || { fail "could not install the build without R8: $(cat "$dir/install-plain.txt")"; return 1; }
  a install -r -t "$BUILDS/plain-test.apk" > "$dir/install-test.txt" 2>&1 || { fail "could not install the tests: $(cat "$dir/install-test.txt")"; return 1; }
  grant
  open_app || return 1
  local output
  output=$(timeout 120 adb shell am instrument -w -r --no-restart -e class "$steps#storeOnly" -e case "$case" \
    -e waitForActivitiesToComplete false -e grace "${with[grace]:-45}" -e detection "${with[detection]:-10}" \
    -e reminder "${with[reminder]:-off}" "$runner" 2>&1)
  output=${output//$'\r'/}
  echo "$output" > "$dir/step-storeOnly.txt"
  grep -q '^OK (1 test)' <<< "$output" || { fail "the camera could not be stored: $(tail -n 5 <<< "$output")"; return 1; }
  # Android has written what the app stored once the app has left the screen.
  sh input keyevent KEYCODE_HOME > /dev/null
  sleep 3
  sh am force-stop "$pkg" > /dev/null
  a uninstall "$pkg.test" > /dev/null 2>&1
  install_shipped || return 1
  open_app || return 1
  stored settings > "$dir/settings-before.txt"
  start_by_hand || return 1
  has_notification 1 || fail "the notification of monitoring does not stand"
}

# Installs the shipped APK and proves that it is this file, byte for byte.
install_shipped() {
  local there path
  a install -r "$app_apk" > "$dir/install-shipped.txt" 2>&1 || { fail "could not install the shipped build: $(cat "$dir/install-shipped.txt")"; return 1; }
  path=$(sh pm path "$pkg" | sed -n '1s/^package://p')
  there=$(sh sha256sum "$path" | cut -d' ' -f1)
  [[ "$there" == "$(sha256sum "$app_apk" | cut -d' ' -f1)" ]] || { fail "the installed app is not $app_apk"; return 1; }
  note "installed the shipped build, sha256 $there"
}

outside_expectResumed() {
  wait_for 90 "the camera is connected again and plays" connected || return 1
  wait_for 20 "the notice that monitoring runs again stands" has_notification 7 || return 1
  notice_says "$(words notice_resumed_title)" || { fail "F41: the notice does not say \"$(words notice_resumed_title)\""; return 1; }
  local error=no update=no
  notice_says "$(words notice_after_error)" && error=yes
  notice_says "$(words notice_after_update)" && update=yes
  note "the notice names an error: $error, an update: $update"
  case "${with[after]:-kill}" in
    crash) [[ "$error" == yes ]] || { fail "F41, F43: the notice does not name the error"; return 1; } ;;
    update) [[ "$update" == yes && "$error" == no ]] || { fail "F44: the notice names no update, or an error"; return 1; } ;;
    *) [[ "$update" == no && "$error" == no ]] || { fail "a kill is neither a crash nor an update"; return 1; } ;;
  esac
  no_alarm_stands || { fail "an alarm stands after a gap of seconds"; return 1; }
  settings_kept
}

outside_expectAlarm() {
  wait_for 120 "the notification of the alarm stands" alarm_stands || return 1
  # The fault shipped-alarm-stripped is caught by these words.
  wait_for 15 "the alarm is heard" alarm_plays || return 1
  notice_says "$(words action_acknowledge)" || fail "the notification of the alarm has no \"$(words action_acknowledge)\""
}

outside_expectAlarmAgain() {
  local left
  left=$((30 - $(since_phone "${with[killedAt]}") / 1000))
  ((left > 0)) || left=1
  wait_for "$left" "the alarm is heard again after the restart" alarm_plays || return 1
  note "the alarm was heard at the latest $(since_phone "${with[killedAt]}") ms after the kill"
  wait_for 5 "the notification of the alarm stands again" alarm_stands || return 1
  local until=$((SECONDS + 8)) looks=0
  while ((SECONDS < until)); do
    looks=$((looks + 1))
    alarm_plays || { fail "the alarm stopped sounding by itself"; return 1; }
    alarm_stands || { fail "issue #370: the alarm sounds without its notification"; return 1; }
  done
  note "$looks looks, the sound and the notification at each"
}

# "Acknowledge" on the alarm screen, by a tap: the sound and the notification go and stay away.
acknowledged_by_hand() { # acknowledged_by_hand <id>
  heads_up_gone
  tap "$(words action_acknowledge)" || return 1
  wait_for 10 "the alarm is silent once acknowledged" alarm_is_silent || return 1
  local until=$((SECONDS + 6)) looks=0
  sleep 1
  while ((SECONDS < until)); do
    looks=$((looks + 1))
    if alarm_plays; then fail "the alarm sounds again right after \"acknowledge\""; return 1; fi
    if has_notification "$1"; then fail "the notification of the alarm ($1) stands after \"acknowledge\""; return 1; fi
  done
  note "$looks looks, neither the sound nor the notification"
}

outside_acknowledge() {
  acknowledged_by_hand 2 || return 1
  if ! service_runs || ! has_notification 1; then fail "monitoring does not go on after \"acknowledge\""; fi
}

outside_expectBack() {
  wait_for 90 "the camera is connected again and plays" connected || return 1
  wait_for 20 "no alarm is left" alarm_is_over
}

outside_expectEndedAlarm() {
  local left
  left=$((30 - $(since_phone "${with[killedAt]}") / 1000))
  ((left > 0)) || left=1
  wait_for "$left" "the alarm that monitoring ended is heard" alarm_plays || return 1
  note "the alarm was heard at the latest $(since_phone "${with[killedAt]}") ms after the death"
}

outside_endedAlarmStands() {
  local until=$((SECONDS + 8)) looks=0
  while ((SECONDS < until)); do
    looks=$((looks + 1))
    has_notification 11 || { fail "the notification of the alarm that monitoring ended (11) does not stand"; return 1; }
    if has_notification 2; then fail "the notification of the old alarm (2) stands beside it"; return 1; fi
    has_notification 7 || { fail "the notice that monitoring ended (7) does not stand beside the alarm"; return 1; }
    alarm_plays || { fail "the alarm that monitoring ended stopped sounding"; return 1; }
  done
  notice_says "$(words alarm_title_ended)" || { fail "the alarm does not say \"$(words alarm_title_ended)\""; return 1; }
  not_connected || { fail "the app is connected to the camera though monitoring ended"; return 1; }
  note "$looks looks, the alarm (11) and the notice (7) at each"
}

outside_acknowledgeEnded() {
  acknowledged_by_hand 11 || return 1
  has_notification 7 || fail "the notice that monitoring ended (7) went with the alarm"
}

outside_expectEndedHint() {
  sleep 5
  not_connected || { fail "the app is connected to the camera though nobody started it"; return 1; }
  if [[ "${with[reminder]:-off}" == on ]] && has_notification 6; then
    fail "14.3: the reminder of a restart stands, though the phone did not restart"
    return 1
  fi
  settings_kept || return 1
  # The stored camera still works: it starts by a tap.
  start_by_hand
}

no_reminder() { ! has_notification 6; }
outside_expectAfterReboot() {
  wait_for 20 "14.3: the reminder goes once the app is open" no_reminder || return 1
  not_connected || { fail "section 7: the app is connected to the camera though nobody started it"; return 1; }
  settings_kept || return 1
  start_by_hand
}

outside_mark() {
  wait_for 60 "the camera is connected and plays" connected || return 1
  sleep 1
  host_now > "$dir/mark"
  sleep 1
}

outside_expectContinued() {
  local anew
  anew=$(readers_since "$(cat "$dir/mark")")
  note "since the mark: $anew new connections to the camera"
  connected || { fail "monitoring is no longer connected, or plays nothing"; return 1; }
  ((anew == 0)) || { fail "the camera was read anew $anew time(s): there was an outage"; return 1; }
  no_alarm_stands || fail "an alarm stands"
}

outside_cleanup() { sh am force-stop "$pkg" > /dev/null; }

# --- cases of this build only ---

# The smallest look at the shipped APK, for every pull request (ci.yml, "Release build smoke"): a
# fresh install starts and shows its first screen. Needs neither a camera nor the build without R8.
case_open() {
  a uninstall "$pkg" > /dev/null 2>&1
  install_shipped || return 1
  grant
  open_app || return 1
  local pid text
  pid=$(app_pid)
  text=$(words setup_safety_title)
  sleep 3
  shows "first" "$text" || fail "the first screen does not show \"$text\" (window-first.xml)"
  [[ -n "$pid" && "$(app_pid)" == "$pid" ]] || fail "the process ended after the start"
}

# The camera is gone when Android starts the service again: nobody would know without the alarm.
case_kill-camera-gone() {
  sh appops set "$pkg" USE_FULL_SCREEN_INTENT allow > /dev/null 2>&1
  open_app && step prepare -e grace 10 -e detection 3 || return 1
  to_background
  local pid killed_at
  pid=$(app_pid)
  camera_away || { fail "the test camera did not stop"; return 1; }
  killed_at=$(sh date +%s%3N)
  kill_app "$pid" || return 1
  if has_notification 2; then fail "the alarm stood before the kill; the case proves nothing"; return 1; fi
  wait_new_process "$pid" 90 "after the kill" || return 1
  # Detection time and grace period, and the seconds until Android starts the service.
  wait_for 60 "an alarm is heard though the camera never came back" alarm_plays || return 1
  note "heard at the latest $(since_phone "$killed_at") ms after the kill"
  wait_for 10 "the alarm screen is in front" alarm_screen_in_front || return 1
  evidence "alarm"
  step acknowledge || return 1
  camera_back || return 1
  step expectBack
}

# --- the soak (LIFECYCLE_CASES=soak): SOAK_MINUTES with outages, measured by the root shell ---

players() { sh "su 0 sh -c 'cat /proc/$1/task/*/comm'" 2> /dev/null | grep -c '^ExoPlayer:Playb'; }
# Monitoring has ended: Android no longer counts the service as started, and nothing plays or is connected.
# The service itself and its idle player stay as long as the main screen exists, which is bound to it and
# lets go in onDestroy; from outside that screen cannot be closed without ending the process.
monitoring_ended() {
  local dump pid
  dump=$(sh dumpsys activity services "$pkg")
  pid=$(app_pid)
  [[ -n "$pid" && -n "$dump" ]] && ! grep -q 'startRequested=true' <<< "$dump" && not_connected && ! app_plays "$pid" USAGE_MEDIA
}
wake_locks() { sh dumpsys power | awk '/^ *Wake Locks:/ { on = 1; next } on && !/^  / { on = 0 } on' | grep -E "uid=$uid( |\)|$)|WorkSource\{$uid"; }
no_wake_lock() { [[ -z "$(wake_locks)" ]]; }

# One line of soak-samples.csv. The Java heap counts only after a full collection; SIGUSR1 asks ART for
# one, and ART says in the log that it does. Without that line the heap is "not measured".
soak_sample() { # soak_sample <label>
  local pid heap="not measured" pss threads fds plain began meminfo log
  pid=$(app_pid)
  began=$(sh "date '+%m-%d %H:%M:%S.000'")
  sh "su 0 kill -10 $pid" > /dev/null 2>&1
  sleep 3
  meminfo=$(sh dumpsys meminfo "$pid")
  log=$(timeout 30 adb logcat -d -T "$began" --pid="$pid" 2> /dev/null)
  if grep -q 'SIGUSR1 forcing GC' <<< "$log"; then
    heap=$(awk '/^ *Dalvik Heap/ { print $(NF - 1); exit }' <<< "$meminfo")
  fi
  pss=$(sed -nE 's/.*TOTAL PSS: *([0-9]+).*/\1/p' <<< "$meminfo" | head -n 1)
  threads=$(sh "su 0 ls /proc/$pid/task" | wc -w)
  sh "su 0 ls -l /proc/$pid/fd" | grep -- '->' > "$dir/fds-now.txt"
  fds=$(wc -l < "$dir/fds-now.txt")
  plain=$(grep -cvE 'goldfish|dmabuf|ashmem|sync_file' "$dir/fds-now.txt")
  echo "$1,$(((SECONDS - soak_began) / 60)),$pid,${pss:-not measured},$heap,$threads,$(players "$pid"),$fds,$plain,$(wake_locks | wc -l)" |
    tee -a "$dir/soak-samples.csv"
  { echo "## $1, minute $(((SECONDS - soak_began) / 60))"; sed -E 's/.*-> //; s/[0-9]+/N/g' "$dir/fds-now.txt" | sort | uniq -c | sort -rn; } >> "$dir/soak-fds.txt"
  # A soak without measurements proves nothing about leaks.
  if [[ -z "$pss" ]] || ((fds == 0 || threads == 0)); then fail "the process could not be measured from outside"; fi
}

in_the_dark() {
  sh input keyevent KEYCODE_HOME > /dev/null
  sleep 2
  sh input keyevent KEYCODE_SLEEP > /dev/null
  sleep 3
  if screen_on; then fail "the screen is on; the soak is for the screen off"; return 1; fi
}

soak_alarm() { # the camera is away until the alarm; it ends by itself when the camera is back (F25)
  camera_away || return 1
  wait_for 60 "the alarm rings and its notification stands" alarm_rings || return 1
  wait_for 10 "the alarm wakes the phone and opens its screen" alarm_screen_in_front || return 1
  camera_back || return 1
  wait_for 90 "the camera is connected again and plays" connected || return 1
  wait_for 20 "the alarm is over" alarm_is_over
}

soak_hang() { # shorter than detection time and grace period (3 + 10 s): no alarm
  docker pause "$camera" > /dev/null || { fail "the test camera did not pause"; return 1; }
  sleep 6
  docker unpause "$camera" > /dev/null || { fail "the test camera did not go on"; return 1; }
  local until=$((SECONDS + 15))
  while ((SECONDS < until)); do
    if alarm_plays; then fail "a hang of 6 s raised an alarm"; return 1; fi
  done
  wait_for 60 "the camera is connected again and plays" connected
}

soak_stop() {
  open_app || return 1
  heads_up_gone
  tap "$(words action_stop)" || return 1
  # The question's button has the name of the one that asked, so the question itself is looked for.
  shows "question" "$(words stop_question_title)" || { fail "one tap on stop did not bring the question"; return 1; }
  tap_now "$(words action_stop)" || { fail "the question before the stop has no button to stop"; return 1; }
  sleep 2
  sh input keyevent KEYCODE_HOME > /dev/null
  wait_for 30 "monitoring has ended and nothing plays" monitoring_ended || return 1
  wait_for 30 "no wake lock of the app is left" no_wake_lock || return 1
  sleep 10
  # One idle player belongs to the open main screen; one more was not released.
  (($(players "$(app_pid)") <= 1)) || { fail "$(players "$(app_pid)") players after the stop, at most one is idle for the open screen"; return 1; }
}

case_soak() {
  local minutes=${SOAK_MINUTES:-60} soak_began=$SECONDS uid pid began next_event round=0 minute=0
  sh appops set "$pkg" USE_FULL_SCREEN_INTENT allow > /dev/null 2>&1
  open_app && step prepare -e grace 10 -e detection 3 || return 1
  uid=$(sh cmd package list packages -U "$pkg" | sed -nE "s/^package:$pkg uid:([0-9]+).*/\1/p" | head -n 1)
  [[ -n "$uid" ]] || { fail "the app's uid could not be read"; return 1; }
  pid=$(app_pid)
  echo "label,minute,pid,pss_kb,heap_kb,threads,players,fds,fds_without_graphics,wake_locks" > "$dir/soak-samples.csv"
  # The first monitoring and the first alarm of a process create what it keeps for good.
  in_the_dark && soak_alarm && soak_stop || return 1
  soak_sample "before" || return 1
  open_app && start_by_hand && in_the_dark || return 1
  began=$SECONDS
  next_event=$((SECONDS + 300))
  while ((SECONDS - began < minutes * 60)); do
    connected || { fail "minute $minute: not connected outside an outage of the script"; return 1; }
    no_alarm_stands || { fail "minute $minute: an alarm stands outside an outage of the script"; return 1; }
    if screen_on; then fail "minute $minute: the screen is on"; return 1; fi
    [[ "$(app_pid)" == "$pid" ]] || { fail "minute $minute: the process ended"; return 1; }
    soak_sample "monitoring" || return 1
    (($(players "$pid") == 1)) || { fail "minute $minute: $(players "$pid") players instead of one"; return 1; }
    ! no_wake_lock || { fail "minute $minute: monitoring holds no wake lock (N6)"; return 1; }
    if ((SECONDS >= next_event && minutes * 60 - (SECONDS - began) > 180)); then
      if ((round % 2 == 0)); then
        soak_alarm || return 1
      else
        soak_hang || return 1
      fi
      round=$((round + 1))
      in_the_dark || return 1
      next_event=$((next_event + 300))
    fi
    minute=$((minute + 1))
    while ((SECONDS - began < minute * 60)); do sleep 1; done
  done
  note "outages of the script: $round"
  ((round > 0)) || { fail "no outage was played; the soak proves nothing"; return 1; }
  soak_stop || return 1
  [[ "$(app_pid)" == "$pid" ]] || { fail "the process ended meanwhile"; return 1; }
  soak_sample "after" || return 1
  note "$(cat "$dir/soak-samples.csv")"
  local grown
  grown=$(python3 -I "$here/soak_bounds.py" "$dir/soak-samples.csv") || { fail "${grown:-the growth of the app could not be judged}"; return 1; }
  note "$grown"
}
