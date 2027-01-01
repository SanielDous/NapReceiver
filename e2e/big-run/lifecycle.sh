#!/usr/bin/env bash
# Block 3 of the big run (e2e/big-run/README.md): the real lifecycle. What the instrumented tests can
# only stand in for (ResumeAfterDeathTest), done for real from the host with adb: the process is
# killed, crashed and force-stopped, the phone reboots, the app is updated, the phone dozes.
#
# Usage: lifecycle.sh <runs> <out>
#
# Each case is a test case of the class io.github.sanieldous.napreceiver.Lifecycle:
#
#   kill                 kill -9 of the process while monitoring, as the low-memory killer does:
#                        Android restarts the sticky service, monitoring resumes, the notice tells
#                        the gap and names no error and no update (F41)
#   crash                `am crash`: restarted, resumed, the notice names the error, the log the
#                        last crash (F41, F43)
#   takeover             killed twice: the second run finds the notice "monitoring runs again" and the
#                        group's summary of the first and takes the summary over; it posts the notice
#                        anew, but not the summary (issue #370, PR #366). The first run finds
#                        neither and must post the summary before the notice
#   kill-under-alarm     the camera is away and the alarm sounds unacknowledged, screen off; killed:
#                        the alarm sounds again by itself at once, posted by the new process, with
#                        its notification and its screen; "acknowledge" ends it, and the camera that
#                        comes back connects (F41, issue #370, PR #392)
#   give-up-under-alarm  three crashes in a row, the third under an unacknowledged alarm, screen off:
#                        the app resumes no more and says so by an alarm that opens its screen over the
#                        old alarm's notification; the same after `kill -9` under that alarm;
#                        "acknowledge" leaves only the notice, and nothing starts again (F41, issue #395)
#   force-stop           `am force-stop`: nothing restarts; opening the app shows the hint (F42)
#   force-stop-reminder  the same with the reminder of 14.3 On: opening the app after a forced stop
#                        shows no reminder of a restart (Android 15+ sends BOOT_COMPLETED to an app
#                        that leaves the stopped state, though the phone did not restart)
#   reboot               reboot with the reminder setting On: the notification of 14.3 appears;
#                        monitoring does not start by itself (section 7); opening the app takes the
#                        notification away and shows no hint of F42
#   reboot-off           the same with the setting Off (its default): no notification
#   update-same          `adb install -r` of the same build while monitoring: resumed, the notice
#                        names the update and has no sound (F44)
#   update-from-release  the debug build of the last release tag (LAST_RELEASE_APK) monitors, the
#                        current build is installed over it: camera and settings survive, resumed (F44)
#   update-to-minified   only in block 8 (LIFECYCLE_CASES): the release build of the last version before
#                        R8 monitors (BEFORE_R8_APK), and the release build with R8, as it ships
#                        (BUILDS/shipped.apk), is installed over it. Everything after the update is
#                        looked at from outside, because no test can attach to a shrunk app: cameras,
#                        credentials and settings, the alarm in the stored time, the settings screen
#                        and a setting written anew (issue #417)
#   doze                 screen off, unplugged, `deviceidle force-idle` for HOLD_S seconds: still
#                        connected, no outage (N6)
#   wedge                playback stuck in the process (test hook) while monitoring: the alarm, then,
#                        once acknowledged, the app ends its own process for real; Android restarts the
#                        service, the alarm sounds again, the camera comes back (F41, issue #316)
#   wedge-open           the same with the app open in front from the beginning
#   wedge-off            the same at a start: it fails without an alarm; the process stays while the app
#                        is in front, ends once it is left, nothing restarts, the next start connects
#   app-standby          standby bucket "restricted", screen off, unplugged: recorded only (spec T4e)
#   battery-saver        battery saver on, screen off, unplugged: recorded only (spec T4e)
#
# The app is driven by the steps of LifecycleSteps (app/src/androidTestBigRun), started with
# `am instrument --no-restart`: it attaches to the running process and leaves it running, where a
# plain `am instrument` force-stops the app before and after. Every case begins clean (force-stop,
# `pm clear`, permissions granted again) and restores the device in a trap. A failed case does not
# stop the next.
#
# Writes per run k: <out>/rep-k/results/TEST-lifecycle.xml, <out>/rep-k/status (0 or 1) and
# <out>/rep-k/evidence/<case>/ (steps, services, notifications, logcat, the app's log per step).
#
# LIFECYCLE_CASES picks cases (space-separated), HOLD_S the time in Doze, standby and battery saver.
# The cases are called by name ("case_$case"), which shellcheck cannot follow.
# shellcheck disable=SC2329
set -uo pipefail

# A late release that was built without R8 (issue #417). It stays: a phone can come from it, or
# from an older one, at any time, and `prepare` can only drive a build whose names are not changed.
before_r8=v0.16.23
if [[ "${1:-}" == --before-r8 ]]; then
  echo "$before_r8"
  exit 0
fi

runs=$1
out=$2
here=$(cd "$(dirname "$0")" && pwd)
# The build the cases run on:
#   debug      the debug build (block 3)
#   shipped    the release build with R8, byte for byte as release-tests.sh leaves it (block 9, issue
#              #417): no test attaches to it, every step is judged from outside (shipped.sh)
#   r8-tests   the release build with R8 and rules for what the tests use, debuggable by its manifest
#              alone: the switches for tests work in it, so it runs what `shipped` cannot (the wedge)
#   update     only the case update-to-minified, which brings its own builds
build=${LIFECYCLE_BUILD:-debug}
case "$build" in
  debug) pkg=io.github.sanieldous.napreceiver.debug ;;
  shipped | r8-tests | update) pkg=io.github.sanieldous.napreceiver ;;
  *) echo "::error::LIFECYCLE_BUILD must be debug, shipped, r8-tests or update, not '$build'."; exit 2 ;;
esac
runner=$pkg.test/androidx.test.runner.AndroidJUnitRunner
steps=io.github.sanieldous.napreceiver.LifecycleSteps
activity=$pkg/io.github.sanieldous.napreceiver.MainActivity
app_apk=${APP_APK:-app/build/outputs/apk/foss/debug/app-foss-debug.apk}
test_apk=${TEST_APK:-app/build/outputs/apk/androidTest/foss/debug/app-foss-debug-androidTest.apk}
last_apk=${LAST_RELEASE_APK:-}
read -r -a cases <<< "${LIFECYCLE_CASES:-kill crash takeover kill-under-alarm give-up-under-alarm wedge wedge-open wedge-off force-stop force-stop-reminder reboot reboot-off update-same update-from-release doze app-standby battery-saver}"
if [[ "$build" == shipped ]]; then app_apk=${BUILDS:?}/shipped.apk; fi
# The name the results carry, so that the report tells the builds apart.
case "$build" in
  shipped) class=LifecycleShipped ;;
  r8-tests) class=LifecycleR8 ;;
  *) class=Lifecycle ;;
esac
hold=${HOLD_S:-90}
media=/sdcard/Android/media/$pkg/bigrun-lifecycle
mkdir -p "$out"

a() { timeout 120 adb "$@"; }
sh() { timeout 120 adb shell "$@" | tr -d '\r'; }

# --- one case ------------------------------------------------------------------------------------
# Inside a case (a subshell): $case, $dir. fail records the first failure; note adds to system-out.

note() { echo "$*" | tee -a "$dir/system-out.txt"; }
fail() {
  note "FAILED: $*"
  [[ -s "$dir/failure.txt" ]] || echo "$*" > "$dir/failure.txt"
  return 1
}

app_pid() { sh pidof "$pkg"; }

# SIGKILL for the app's process, as the low-memory killer sends it. Android 13 does not let run-as
# do it (SELinux: denied { sigkill } from runas_app, run 52810851316); there the root shell of the
# test image does. A case goes on only when the process is really gone.
kill_app() { # kill_app <pid>
  local by
  for by in "run-as $pkg" "su 0"; do
    sh "$by kill -9 $1" > /dev/null 2>&1
    for _ in 1 2 3 4 5; do
      [[ " $(app_pid) " == *" $1 "* ]] || { note "killed pid $1 with SIGKILL (${by%% *})"; return 0; }
      sleep 0.2
    done
  done
  fail "the process $1 could not be killed; the case proves nothing"
  return 1
}
# Captured first: with pipefail, grep -q ending a pipe early would fail it by SIGPIPE.
service_runs() { local dump; dump=$(sh dumpsys activity services "$pkg"); grep -q 'ServiceRecord.*MonitorService' <<< "$dump"; }

# The notifications of the app, from the dump of the notification service, record by record.
notifications() {
  sh dumpsys notification --noredact | awk -v pkg="pkg=$pkg " '
    /NotificationRecord\(/ { keep = index($0, pkg) > 0 }
    keep { print }'
}
has_notification() { local dump; dump=$(notifications); grep -q "NotificationRecord(.* id=$1 " <<< "$dump"; }

evidence() { # evidence <label>
  sh dumpsys activity services "$pkg" > "$dir/services-$1.txt" 2>&1
  notifications > "$dir/notifications-$1.txt" 2>&1
}

# Whether adb lost the emulator before a step began. The try ended within ten seconds: a drop at the
# start ends it at once (0.3 s in the drops seen), and one later on may hide a step that hung, which a
# second try could turn green. And adb itself says so, or the emulator's adbd wrote
# since the step's start that the connection ended (the step then has no output at all, big run
# 52875686195). Not a step that ran into its time limit, exit 124, and not one that was only silent.
# The app's process is still the same, and neither the output nor the log has a word of the runner
# about the step.
adb_was_lost() { # adb_was_lost <step> <exit code> <output> <pid before> <time of the device at the start> <seconds it took>
  (($2 != 124)) || return 1
  (($6 < 10)) || return 1
  ! grep -q INSTRUMENTATION <<< "$3" || return 1
  timeout 30 adb wait-for-device || return 1
  local why
  why=$(grep -m 1 -E "^(adb|error): (device offline|device '[^']*' not found|no devices/emulators found)" <<< "$3")
  if [[ -z "$why" && -n "$5" ]]; then
    why=$(timeout 60 adb logcat -d -T "$5" -s adbd:I | tr -d '\r' | grep -m 1 -o 'connection terminated.*')
  fi
  [[ -n "$why" ]] || return 1
  [[ -n "$4" && "$(app_pid)" == "$4" ]] || return 1
  local log
  log=$(timeout 60 adb logcat -d -s TestRunner:I) || return 1
  ! grep -q "started: $1(" <<< "$log" || return 1
  note "step $1: adb had lost the emulator before the step began ($why); started once more"
  # verdict.py names it in the job's summary and in the report.
  echo "$case: step $1" >> "$dir/../../restarted-steps.txt"
}

clock() { echo "$SECONDS"; }

# step <name> [-e key value ...]: a step of LifecycleSteps in the running process.
step() {
  local name=$1 output file code pid since
  shift
  file="$dir/step-$(printf %02d "$step_count")-$name.txt"
  step_count=$((step_count + 1))
  timeout 30 adb wait-for-device
  pid=$(app_pid)
  if [[ -z "$pid" ]]; then
    fail "step $name: the app's process does not run (nothing to attach to)"
    return 1
  fi
  # The connection of adb can drop for a moment ("adb: device offline", "adbd: write failed", 0.7 s in
  # big run 52875686195). A step that adb could not begin is started once more, and only then
  # (adb_was_lost).
  local attempt began
  for attempt in 1 2; do
    since=$(sh date "'+%m-%d %H:%M:%S.000'")
    began=$(clock)
    # waitForActivitiesToComplete=false: the runner would finish the app's activities at the end.
    output=$(timeout 300 adb shell am instrument -w -r --no-restart -e class "$steps#$name" -e case "$case" \
      -e waitForActivitiesToComplete false "$@" "$runner" 2>&1)
    code=$?
    output=${output//$'\r'/}
    if ((attempt == 2)) || ! adb_was_lost "$name" "$code" "$output" "$pid" "$since" "$(($(clock) - began))"; then break; fi
  done
  echo "$output" > "$file"
  if grep -q '^OK (1 test)' <<< "$output"; then
    note "step $name: passed"
    return 0
  fi
  local reason
  reason=$(awk '/INSTRUMENTATION_STATUS: stack=/ { found = 1; sub(/.*stack=/, "") } found && n < 30 { print; n++ }' <<< "$output")
  [[ -n "$reason" ]] || reason=$(tail -n 15 <<< "$output")
  screen "step-$name"
  fail "step $name failed:
$reason"
}

# The words of a string of the app in English, the language of the emulator.
words() {
  python3 -I - "$1" <<'EOF2'
import sys
import xml.etree.ElementTree as ET
for item in ET.parse("app/src/main/res/values/strings.xml").getroot().iter("string"):
    if item.get("name") == sys.argv[1]:
        print("".join(item.itertext()).replace("\\'", "'").replace('\\"', '"'))
EOF2
}

# The window in front, as uiautomator reads it, and a picture of it.
screen() { # screen <label>
  # Without the last one first: a dump that fails would leave it to be read as the window of now.
  rm -f "$dir/window-$1.xml"
  sh "rm -f /sdcard/bigrun-window.xml; uiautomator dump /sdcard/bigrun-window.xml" > /dev/null 2>&1
  a pull /sdcard/bigrun-window.xml "$dir/window-$1.xml" > /dev/null 2>&1
  a exec-out screencap -p > "$dir/screen-$1.png" 2> /dev/null
}

shows() { # shows <label> <text>: whether the window in front has the text
  screen "$1"
  grep -qF "text=\"$2\"" "$dir/window-$1.xml" 2> /dev/null
}

open_app() {
  sh input keyevent KEYCODE_WAKEUP > /dev/null
  sh wm dismiss-keyguard > /dev/null
  sh am start -W -n "$activity" > "$dir/start-$step_count.txt"
  local deadline=$((SECONDS + 20))
  until [[ -n "$(app_pid)" ]]; do
    ((SECONDS < deadline)) || { fail "the app did not start"; return 1; }
    sleep 1
  done
  sleep 2
}

to_background() { # leaves the app as a user does at night: Home, screen off
  sh input keyevent KEYCODE_HOME > /dev/null
  sleep 1
  sh input keyevent KEYCODE_SLEEP > /dev/null
  # More than one sign of life (N7, every 5 s) on the disk.
  sleep 7
}

wait_new_process() { # wait_new_process <old pid> <seconds> <what>
  local old=$1 limit=$2 started=$SECONDS pid
  while ((SECONDS - started < limit)); do
    pid=$(app_pid)
    if [[ -n "$pid" && "$pid" != "$old" ]] && service_runs; then
      note "$3: the process runs again (pid $pid) after $((SECONDS - started)) s"
      return 0
    fi
    sleep 1
  done
  evidence "no-restart"
  fail "$3: Android did not start the app's service again within $limit s"
}

grant() {
  sh pm grant "$pkg" android.permission.POST_NOTIFICATIONS > /dev/null 2>&1
  if (($(sh getprop ro.build.version.sdk) >= 37)); then
    sh pm grant "$pkg" android.permission.ACCESS_LOCAL_NETWORK > /dev/null 2>&1
  fi
}

# The test camera of e2e/start-camera.sh; started again it keeps its container and its log.
camera=napreceiver-camera
camera_away() { docker stop -t 2 "$camera" > /dev/null && note "the camera is away"; }
camera_back() {
  [[ "$(docker inspect -f '{{.State.Running}}' "$camera")" == true ]] && return 0
  local since deadline
  since=$(date -u +%Y-%m-%dT%H:%M:%SZ)
  docker start "$camera" > /dev/null || { fail "the test camera did not start again"; return 1; }
  deadline=$((SECONDS + 30))
  until [[ "$(docker logs --since "$since" "$camera" 2>&1)" == *"is publishing to path 'cam'"* ]]; do
    ((SECONDS < deadline)) || { fail "the test camera did not publish again within 30 s"; return 1; }
    sleep 1
  done
  note "the camera is back"
}

restore_device() {
  sh am service-restart-backoff enable "$pkg" > /dev/null 2>&1
  sh cmd deviceidle unforce > /dev/null 2>&1
  sh dumpsys battery reset > /dev/null 2>&1
  sh am set-standby-bucket "$pkg" active > /dev/null 2>&1
  sh cmd power set-mode 0 > /dev/null 2>&1
  sh settings put global low_power 0 > /dev/null 2>&1
  sh cmd wifi set-wifi-enabled enabled > /dev/null 2>&1
  sh input keyevent KEYCODE_WAKEUP > /dev/null 2>&1
  sh wm dismiss-keyguard > /dev/null 2>&1
  sh am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS > /dev/null 2>&1
}

clean_app() {
  if [[ "$(installed_version)" != "$current_version" ]]; then
    note "reinstalling the current build (found version $(installed_version))"
    a uninstall "$pkg" > /dev/null 2>&1
    a install -r -t "$app_apk" > /dev/null || { fail "could not install the current build"; return 1; }
  fi
  sh am force-stop "$pkg" > /dev/null
  sh pm clear "$pkg" > /dev/null
  sh rm -rf "$media" > /dev/null 2>&1
  grant
}

installed_version() { local dump; dump=$(sh dumpsys package "$pkg"); grep -o 'versionCode=[0-9]*' <<< "$dump" | head -n 1; }

case_kill() {
  open_app && step prepare || return 1
  to_background
  local pid
  pid=$(app_pid)
  evidence "before"
  kill_app "$pid" || return 1
  wait_new_process "$pid" 90 "after the kill" || return 1
  step expectResumed -e after kill
}

case_crash() {
  open_app && step prepare || return 1
  to_background
  local pid
  pid=$(app_pid)
  evidence "before"
  sh am crash "$pkg"
  note "crashed pid $pid with am crash"
  wait_new_process "$pid" 90 "after the crash" || return 1
  step expectResumed -e after crash
}

# How often the process <pid> posted the notification <id>, by the event log. The lines are
# "[uid,pid,package,id,tag,...]": the pid is that of the app that posts, not of the log's writer.
posts_of() { # posts_of <pid> <id>
  timeout 60 adb logcat -d -b events > "$dir/events.txt" 2>&1
  grep -F "notification_enqueue" "$dir/events.txt" | grep -cE "\[[0-9]+,$1,$pkg,$2,"
}

# The ids 7 and 20 in the order in which the process <pid> posted them, "20 7" for example.
notice_order() { # notice_order <pid>
  timeout 60 adb logcat -d -b events > "$dir/events.txt" 2>&1
  grep -F "notification_enqueue" "$dir/events.txt" | grep -oE "\[[0-9]+,$1,$pkg,(7|20)," | sed -E 's/.*,([0-9]+),$/\1/' | paste -sd ' '
}

# "Monitoring runs again" (7) and the summary of its group (20) stand, each once.
notice_under_summary() { # notice_under_summary <label>
  local found summary
  evidence "$1"
  found=$(grep -c 'NotificationRecord(.* id=7 ' "$dir/notifications-$1.txt")
  summary=$(grep -c 'NotificationRecord(.* id=20 .*GROUP_SUMMARY.* groupKey=napreceiver\.notices' "$dir/notifications-$1.txt")
  note "$1: notice (7) listed $found time(s), summary (20) $summary time(s)"
  [[ "$found" == 1 && "$summary" == 1 && "$(grep -c 'NotificationRecord(.* id=20 ' "$dir/notifications-$1.txt")" == 1 ]] ||
    fail "$1: the notice (7) and the summary of napreceiver.notices (20) do not both stand once (notifications-$1.txt)"
}

# Kills the process <pid> and waits until Android's new one runs and posted its own notice. The
# notice of the run before still stands and would answer for the new one.
kill_and_resume() { # kill_and_resume <pid> <what>
  local new deadline
  kill_app "$1" || return 1
  wait_new_process "$1" 90 "$2" || return 1
  new=$(app_pid)
  deadline=$((SECONDS + 90))
  until (($(posts_of "$new" 7) > 0)); do
    ((SECONDS < deadline)) || { fail "$2: the process $new posted no notice (7) within 90 s"; return 1; }
    sleep 1
  done
  # The app looks at the summary again 1 s after a post, and once more 2 s later.
  sleep 5
  step expectResumed -e after kill
}

# Nothing here opens the app or touches a notification between the two kills: either could take the
# notice away, and the summary with it.
case_takeover() {
  open_app && step prepare || return 1
  to_background
  local first second
  kill_and_resume "$(app_pid)" "after the first kill" || return 1
  first=$(app_pid)
  sleep 5
  # The other half: this process found neither a notice nor a summary, as after both were swiped away
  # while no process ran. It must post the summary, and before the notice.
  local order
  order=$(notice_order "$first")
  note "the process $first posted, in this order: $order"
  [[ "$order" == "20 7"* ]] || { fail "issue #370: with neither standing, the process $first posted \"$order\", not the summary (20) and then the notice (7)"; return 1; }
  # The precondition: without both of them there is nothing to take over. The order above also shows
  # that a post of the summary can be seen in the event log.
  notice_under_summary "before" || return 1
  kill_and_resume "$first" "after the second kill" || return 1
  second=$(app_pid)
  sleep 5
  notice_under_summary "after"
  [[ "$(app_pid)" == "$second" ]] || fail "the process $second ended meanwhile"
  local notices summaries
  notices=$(posts_of "$second" 7)
  summaries=$(posts_of "$second" 20)
  note "the process $second posted the notice (7) $notices time(s), the summary (20) $summaries time(s)"
  ((notices > 0)) || fail "the process $second posted no notice (7)"
  ((summaries == 0)) || fail "issue #370: the new process posted the summary again ($summaries time(s)) instead of taking over the one that stands"
}

# Work for Android's notification service from outside the app, whose process dies here: with it the
# cancel of the old alarm notification takes longer. The shell posts, so the app's own rate stays.
notification_load() {
  sh 'i=0; while [ $i -lt 150 ]; do cmd notification post -t load bigrun "$i"; i=$((i+1)); done' > /dev/null 2>&1
}

screen_on() { local power; power=$(sh dumpsys power); grep -q 'mWakefulness=Awake' <<< "$power"; }

alarm_screen_in_front() {
  local activities
  activities=$(sh dumpsys activity activities)
  screen_on && grep -qE 'ResumedActivity.*AlarmActivity' <<< "$activities"
}

# An alarm switched the screen on. Off again, so that only a new alarm can open the screen. Not at
# once: a sleep key while the screen still comes on is lost (run 52805801021, 0.2 s after the wake).
screen_off_under_alarm() { # screen_off_under_alarm <label of the evidence> <id of the alarm's notification>
  local tries=0
  while ((tries < 3)); do
    tries=$((tries + 1))
    sleep 3
    sh input keyevent KEYCODE_SLEEP > /dev/null
    sleep 7
    screen_on || break
  done
  note "switched the screen off, tries: $tries"
  evidence "$1"
  has_notification "$2" || { fail "the notification of the alarm ($2) does not stand before the process ends"; return 1; }
  if screen_on; then fail "the screen is on before the process ends; it would prove nothing afterwards"; return 1; fi
}

case_kill-under-alarm() {
  # Android 14+ allows the alarm screen only to apps that may use full-screen notifications (F24).
  sh appops set "$pkg" USE_FULL_SCREEN_INTENT allow > /dev/null 2>&1
  open_app && step prepare -e grace 10 -e detection 3 || return 1
  to_background
  camera_away || { fail "the test camera did not stop"; return 1; }
  step expectAlarm || return 1
  screen_off_under_alarm "before" 2 || return 1
  local pid new deadline
  pid=$(app_pid)
  notification_load &
  local load=$!
  sleep 1
  local killed_at
  killed_at=$(sh date +%s%3N)
  kill_app "$pid" || { wait "$load"; return 1; }
  note "killed under the alarm at $killed_at"
  wait_new_process "$pid" 90 "after the kill" || { wait "$load"; return 1; }
  new=$(app_pid)
  step expectAlarmAgain -e killedAt "$killed_at"
  deadline=$((SECONDS + 5))
  until alarm_screen_in_front; do
    ((SECONDS < deadline)) || { evidence "no-screen"; screen "no-screen"; fail "the alarm screen is not in front after the restart"; break; }
    sleep 1
  done
  wait "$load"
  sh am force-stop com.android.shell > /dev/null 2>&1
  evidence "after"
  screen "after"
  local posts
  posts=$(posts_of "$new" 2)
  note "the process $new posted the alarm notification (2) $posts time(s)"
  ((posts > 0)) || fail "the process $new posted no alarm notification (2)"
  [[ "$(app_pid)" == "$new" ]] || fail "the process $new ended meanwhile"
  step acknowledge
  # Only now: a camera that is back earlier would silence the alarm (F25) and the case prove nothing.
  camera_back || return 1
  step expectBack
}

# Whether a notification of the app with this id was ever posted since the case began: the event log
# keeps it also when it stood for a second only.
was_posted() { # was_posted <id>
  timeout 60 adb logcat -d -b events > "$dir/events.txt" 2>&1
  local posted
  posted=$(grep -F "notification_enqueue" "$dir/events.txt" | grep -F "$pkg,$1," | head -n 1)
  [[ -n "$posted" ]]
}

# The process <pid> ended by a SIGKILL, as Android recorded it (reason 2, SIGNALED, status 9): not by
# a crash, a forced stop or for lack of memory. Android writes the reason a moment after the death.
ended_by_sigkill() { # ended_by_sigkill <pid>
  local record="" try
  for ((try = 0; try < 15; try++)); do
    sh dumpsys activity exit-info "$pkg" > "$dir/exit-info.txt" 2>&1
    if ! grep -q 'ApplicationExitInfo #' "$dir/exit-info.txt" && ((try == 14)); then
      note "exit-info names no ended process on this image; the reason is not judged"
      return 0
    fi
    record=$(awk -v pid="pid=$1" '
      /ApplicationExitInfo #/ { if (found) exit; record = "" }
      { record = record " " $0; for (i = 1; i <= NF; i++) if ($i == pid) found = 1 }
      END { if (found) print record }' "$dir/exit-info.txt")
    if grep -q 'reason=2 ' <<< "$record" && grep -Eq 'status=9( |$)' <<< "$record"; then
      note "exit: $(grep -o 'reason=.*status=[0-9]*' <<< "$record")"
      return 0
    fi
    sleep 1
  done
  fail "issue #316: the process $1 did not end by its own SIGKILL (reason 2, status 9) but: ${record:-no record of it}"
}

case_give-up-under-alarm() {
  # Android 14+ allows the alarm screen only to apps that may use full-screen notifications (F24).
  sh appops set "$pkg" USE_FULL_SCREEN_INTENT allow > /dev/null 2>&1
  open_app && step prepare -e grace 10 -e detection 3 || return 1
  # Android waits longer before each restart after repeated crashes, 30 minutes after the second one;
  # restore_device takes this back. After the step: Android drops the exception when the app is
  # installed anew, as the step does for the shipped build (run 53024285942).
  sh am service-restart-backoff disable "$pkg" > "$dir/restart-backoff.txt" 2>&1
  to_background
  local round pid began=$SECONDS
  for round in 1 2; do
    pid=$(app_pid)
    crash_app "$pid" "$began" "crash $round" || return 1
    began=$SECONDS
    wait_new_process "$pid" 90 "after crash $round" || return 1
    step expectResumed -e after crash -e grace 10 || return 1
  done
  camera_away || { fail "the test camera did not stop"; return 1; }
  step expectAlarm || return 1
  screen_off_under_alarm "before" 2 || return 1
  pid=$(app_pid)
  local died_at
  died_at=$(sh date +%s%3N)
  crash_app "$pid" "$began" "crash 3, under the alarm" || return 1
  ended_alarm_opens "$pid" "$died_at" "crash-3" || return 1
  # Once more, now from outside and under the alarm that monitoring ended.
  screen_off_under_alarm "before-kill" 11 || return 1
  pid=$(app_pid)
  died_at=$(sh date +%s%3N)
  kill_app "$pid" || return 1
  ended_alarm_opens "$pid" "$died_at" "kill" || return 1
  step acknowledgeEnded || return 1
  local started=$SECONDS
  while service_runs; do
    ((SECONDS - started < 10)) || { evidence "service-stays"; fail "the service still runs 10 s after \"acknowledge\""; return 1; }
    sleep 1
  done
  pid=$(app_pid)
  sleep 10
  evidence "acknowledged"
  if service_runs; then fail "the service runs again after \"acknowledge\""; fi
  [[ -z "$(app_pid)" || "$(app_pid)" == "$pid" ]] || fail "a new process started after \"acknowledge\""
}

# A crash that counts for F41: the run must have lived less than 3 minutes (ResumePolicy.QUICK_LIFE).
crash_app() { # crash_app <pid> <SECONDS at the latest start of its run> <what>
  local lived=$((SECONDS - $2))
  note "$3: am crash of pid $1, its run began at most $lived s ago"
  ((lived < 170)) || { fail "$3: the run may have lived for 3 minutes, so its end does not count; the case proves nothing"; return 1; }
  sh am crash "$pkg"
}

ended_alarm_opens() { # ended_alarm_opens <old pid> <ms of its end> <label>
  local new deadline
  wait_new_process "$1" 90 "after its end ($3)" || return 1
  new=$(app_pid)
  step expectEndedAlarm -e killedAt "$2" || return 1
  # Before any look at the notifications: the screen is what issue #395 is about, and the fault
  # ended-alarm-same-id must be caught here.
  deadline=$((SECONDS + 5))
  until alarm_screen_in_front; do
    ((SECONDS < deadline)) || { evidence "no-screen-$3"; screen "no-screen-$3"; fail "the alarm screen is not in front after the end of monitoring ($3)"; return 1; }
    sleep 1
  done
  step endedAlarmStands || return 1
  evidence "$3"
  screen "$3"
  [[ "$(app_pid)" == "$new" ]] || fail "the process $new ended meanwhile"
}

case_wedge() { wedge_case background; }
case_wedge-open() { wedge_case open; }

# Issue #370: the summary of the app's notices (20) must not stand without one of them. The app takes
# it away at once or, after a post, 2 s later (NotificationGroups.FRESH_MS). Looked at from before the
# process ends until the notices have settled, over the change of the process.
watch_summary() { # writes a line per look: ms, "alone", "with" or "none"; ends when $dir/watching goes
  while [[ -f "$dir/watching" ]]; do
    echo "$(date +%s%3N) $(notifications | awk '
      /NotificationRecord\(/ && /groupKey=napreceiver\.notices/ { if (/ id=20 /) summary = 1; else notice = 1 }
      END { print summary ? (notice ? "with" : "alone") : "none" }')"
    # Ten looks a second are enough for a stretch of 2 s, and leave adb room for the steps.
    sleep 0.1
  done > "$dir/summary-looks.txt"
}

summary_never_alone() {
  local looks with longest
  looks=$(wc -l < "$dir/summary-looks.txt")
  with=$(grep -c ' with$' "$dir/summary-looks.txt")
  longest=$(awk '$2 == "alone" { if (!since) since = $1; if ($1 - since > most) most = $1 - since; next } { since = 0 } END { print most + 0 }' "$dir/summary-looks.txt")
  note "summary (20): $looks looks, $with with a notice, $(grep -c ' alone$' "$dir/summary-looks.txt") alone, the longest stretch alone $longest ms"
  ((with > 0)) || fail "the summary (20) was never seen with a notice; the looks prove nothing"
  ((longest <= 2000)) || fail "issue #370: the summary (20) stood without a notice for $longest ms (summary-looks.txt)"
}

wedge_case() { # wedge_case background|open
  open_app && step prepare || return 1
  [[ "$1" == open ]] || to_background
  local pid
  pid=$(app_pid)
  evidence "before"
  touch "$dir/watching"
  watch_summary &
  local watcher=$!
  wedge_until_resumed "$pid"
  local result=$?
  # The app's looks after a post are over by then.
  ((result == 0)) && sleep 5
  rm -f "$dir/watching"
  wait "$watcher"
  ((result == 0)) || return 1
  summary_never_alone
  [[ "$1" == open ]] || notice_under_summary "after"
}

wedge_until_resumed() { # wedge_until_resumed <pid>
  local pid=$1
  # Returns with the acknowledgement still to come (3 s later): a step that is under way when the
  # process dies would count as crashed.
  step wedge || return 1
  wait_new_process "$pid" 90 "after the wedge" || return 1
  ended_by_sigkill "$pid"
  was_posted 10 || fail "F41: \"monitoring is restarting\" (10) was never posted"
  step expectResumedAfterWedge || return 1
  if has_notification 10; then fail "F41: \"monitoring is restarting\" (10) still stands after the restart"; fi
}

case_wedge-off() {
  # Stored first and opened anew: the app must stand on its home screen, not in the assistant.
  open_app && step storeOnly || return 1
  # Home first: Android writes what the app stored (apply) by then. Killed 50 ms after the step, the
  # app had lost it and opened in the assistant.
  sh input keyevent KEYCODE_HOME > /dev/null
  sleep 3
  sh am force-stop "$pkg"
  open_app || return 1
  local pid started
  pid=$(app_pid)
  step wedgeAtStart || return 1
  sleep 5
  [[ "$(app_pid)" == "$pid" ]] || { fail "the process ended in front of the user"; return 1; }
  sh input keyevent KEYCODE_HOME > /dev/null
  started=$SECONDS
  while [[ "$(app_pid)" == "$pid" ]]; do
    ((SECONDS - started < 20)) || { evidence "not-ended"; fail "the process did not end within 20 s after the app was left"; return 1; }
    sleep 1
  done
  note "the process ended $((SECONDS - started)) s after Home"
  has_notification 3 || fail "F22a: the notification of the failed start did not outlive the process"
  sleep 15
  ! service_runs || fail "F41: the service runs again though nothing was monitored"
  if was_posted 10; then fail "F41: a restart was announced though nothing was monitored"; fi
  evidence "ended"
  open_app || return 1
  step startAgain
}

case_force-stop() {
  open_app && step prepare || return 1
  to_background
  evidence "before"
  sh am force-stop "$pkg"
  note "force-stopped; waiting 20 s"
  sleep 20
  evidence "after"
  [[ -z "$(app_pid)" ]] || fail "F42, section 7: the process runs again after a forced stop (pid $(app_pid))"
  ! service_runs || fail "section 7: the service runs again after a forced stop"
  if has_notification 1; then fail "the notification of monitoring stands after a forced stop"; fi
  open_app || return 1
  sleep 3
  local hint
  hint=$(words home_ended_hint)
  shows "opened" "$hint" || fail "F42: the home screen does not show \"$hint\" (window-opened.xml)"
  step expectEndedHint
}

case_force-stop-reminder() {
  open_app && step prepare -e reminder on || return 1
  to_background
  sh am force-stop "$pkg"
  note "force-stopped with the reminder On"
  sleep 5
  open_app || return 1
  sleep 5
  evidence "opened"
  if has_notification 6; then fail "14.3: after a forced stop and opening the app, the reminder of a restart stands, though the phone did not restart"; fi
  # The app opening cancels it at once (MainActivity.onStart), but it was posted, with its sound:
  # the event log of the notification service keeps every notification that was posted.
  timeout 60 adb logcat -d -b events > "$dir/events.txt" 2>&1
  local posted
  posted=$(grep -F "notification_enqueue" "$dir/events.txt" | grep -F "$pkg,6," | head -n 1)
  if [[ -n "$posted" ]]; then
    fail "14.3: after a forced stop the app posted the reminder of a restart, though the phone did not restart: $posted"
  fi
  step expectEndedHint -e reminder on
}

case_reboot() { reboot_case on; }
case_reboot-off() { reboot_case off; }

reboot_case() { # reboot_case on|off
  local reminder=$1 deadline
  open_app && step prepare -e reminder "$reminder" || return 1
  to_background
  evidence "before"
  note "rebooting"
  a reboot
  sleep 5
  timeout 700 bash "$here/emulator.sh" wait-boot || { fail "the emulator did not come back after the reboot"; return 1; }
  bash "$here/../quiet-emulator.sh" > "$dir/quiet-emulator.txt" 2>&1
  grep '^::warning' "$dir/quiet-emulator.txt"
  note "booted; waiting until the broadcasts are delivered"
  timeout 300 adb shell am wait-for-broadcast-idle > "$dir/broadcast-idle.txt" 2>&1 || note "wait-for-broadcast-idle did not end cleanly"
  if [[ "$reminder" == on ]]; then
    deadline=$((SECONDS + 120))
    until has_notification 6; do
      if ((SECONDS >= deadline)); then
        evidence "after-boot"
        fail "14.3: the reminder \"monitoring is off since the restart\" did not appear within 120 s"
        break
      fi
      sleep 2
    done
    has_notification 6 && note "14.3: the reminder appeared"
    # The control for force-stop-reminder: the event log shows a reminder that was posted.
    timeout 60 adb logcat -d -b events > "$dir/events.txt" 2>&1
    grep -F "notification_enqueue" "$dir/events.txt" | grep -F "$pkg,6," | head -n 1 > "$dir/posted.txt"
    [[ -s "$dir/posted.txt" ]] || fail "the event log does not show the reminder that was posted: the check of force-stop-reminder would see nothing"
  else
    sleep 15
    if has_notification 6; then fail "14.3: the reminder appeared although the setting is Off"; fi
  fi
  evidence "after-boot"
  timeout 60 adb logcat -d -b all > "$dir/logcat-boot.txt" 2>&1
  grep 'napreceiver.*BootReceiver\|BOOT_COMPLETED' "$dir/logcat-boot.txt" | head -n 5 > "$dir/boot-receiver.txt"
  if [[ -s "$dir/boot-receiver.txt" ]]; then note "logcat: $(head -n 1 "$dir/boot-receiver.txt")"; else note "logcat names no start for BootReceiver"; fi
  ! service_runs || fail "section 7: monitoring started by itself after the reboot"
  open_app || return 1
  sleep 3
  if shows "opened" "$(words home_ended_hint)"; then fail "F42: the home screen shows the hint for a run of an earlier start of the phone"; fi
  # Without the window the check above would have seen nothing.
  grep -q '<node' "$dir/window-opened.xml" 2> /dev/null || fail "the window could not be read after the reboot (window-opened.xml)"
  step expectAfterReboot -e reminder "$reminder"
}

case_update-same() {
  open_app && step prepare || return 1
  to_background
  local pid
  pid=$(app_pid)
  evidence "before"
  a install -r -t "$app_apk" > "$dir/install.txt" 2>&1 || { fail "adb install -r failed: $(cat "$dir/install.txt")"; return 1; }
  note "installed the same build over itself"
  wait_new_process "$pid" 90 "after the update" || return 1
  step expectResumed -e after update
}

case_update-from-release() {
  [[ -n "$last_apk" && -f "$last_apk" ]] || { fail "no build of the last release (LAST_RELEASE_APK)"; return 1; }
  a uninstall "$pkg" > /dev/null 2>&1
  a install -t "$last_apk" > "$dir/install-old.txt" 2>&1 || { fail "could not install the last release: $(cat "$dir/install-old.txt")"; return 1; }
  grant
  note "installed the last release ${LAST_RELEASE_TAG:-} ($(installed_version))"
  open_app && step prepare || return 1
  to_background
  local pid
  pid=$(app_pid)
  evidence "before"
  a install -r -t "$app_apk" > "$dir/install.txt" 2>&1 || { fail "adb install -r of the current build failed: $(cat "$dir/install.txt")"; return 1; }
  note "installed the current build over it ($(installed_version))"
  wait_new_process "$pid" 90 "after the update" || return 1
  step expectResumed -e after update
}

# --- the update to the release build with R8 (issue #417) ---

# A stored file of the app, one value per line, sorted: the order in the file is that of a hash map.
# The root shell of the test image reads it; a release build is not debuggable.
stored() { sh su 0 cat "/data/data/$pkg/shared_prefs/$1.xml" | grep -E '<(string|int|long|boolean|float|set) ' | sed 's/^ *//' | sort; }

# How often the camera was read since the time $1 (docker's clock is the runner's). It asks for user
# name and password, so a reader proves credentials that could be decrypted.
readers_since() { docker logs --since "$1" "$camera" 2>&1 | grep -c "is reading from path 'cam'"; }
host_now() { date -u +%Y-%m-%dT%H:%M:%SZ; }

# A player with the usage of an alarm that has started, of the app or, as Ringtone may do it, of SystemUI.
alarm_plays() { local dump; dump=$(sh dumpsys audio | grep -E 'AudioPlaybackConfiguration .*usage=USAGE_ALARM'); grep -q 'state:started' <<< "$dump"; }

wait_for() { # wait_for <seconds> <what> <command ...>
  local limit=$1 what=$2 started=$SECONDS
  shift 2
  until "$@"; do
    ((SECONDS - started < limit)) || { evidence "timeout"; screen "timeout"; fail "timed out after $limit s waiting until $what"; return 1; }
    sleep 1
  done
  note "$what: after $((SECONDS - started)) s"
}

# The middle of what has this text or description in the window last looked at (window-tap.xml).
middle_of() { # middle_of <text>
  python3 -I - "$dir/window-tap.xml" "$1" <<'EOF3'
import re, sys
import xml.etree.ElementTree as ET
try:
    nodes = ET.parse(sys.argv[1]).getroot().iter("node")
except (OSError, ET.ParseError):
    nodes = []
for node in nodes:
    if sys.argv[2] in (node.get("text"), node.get("content-desc")):
        left, top, right, bottom = map(int, re.findall(r"\d+", node.get("bounds")))
        if right > left and bottom > top:
            print((left + right) // 2, (top + bottom) // 2)
            break
EOF3
}

# Taps what has this text or description, scrolling down for it. 1 if it is not there.
tap() { # tap <text>
  local try at
  for try in 1 2 3 4 5 6; do
    screen "tap"
    at=$(middle_of "$1")
    if [[ -n "$at" ]]; then
      sh input tap "$at" > /dev/null
      note "tapped \"$1\" at $at"
      sleep 2
      return 0
    fi
    ((try > 1)) && sh input swipe 500 1400 500 700 400 > /dev/null
    sleep 1
  done
  cp "$dir/window-tap.xml" "$dir/window-not-found.xml" 2> /dev/null
  cp "$dir/screen-tap.png" "$dir/screen-not-found.png" 2> /dev/null
  fail "\"$1\" is not on the screen (window-not-found.xml)"
}

notice_says() { # notice_says <text>: a notification of the app has it, whatever part of it
  local dump
  dump=$(notifications)
  grep -qF "$1" <<< "$dump"
}
camera_is_read_since() { (($(readers_since "$1") > 0)); }
alarm_rings() { has_notification 2 && alarm_plays; }
alarm_is_over() { ! has_notification 2 && ! alarm_plays; }
alarm_is_silent() { ! alarm_plays; }
no_crash() {
  # An empty log says "no crash" only if adb brought it (issue #413).
  local try
  for try in 1 2 3; do
    timeout 60 adb logcat -d -b crash > "$dir/crash.txt" 2>&1 && break
    ((try < 3)) || { fail "the crash log could not be read: $(tail -n 1 "$dir/crash.txt")"; return 1; }
    timeout 30 adb wait-for-device
  done
  if grep -q "$pkg" "$dir/crash.txt"; then fail "the app crashed (crash.txt): $(grep -m 3 -A 3 "$pkg" "$dir/crash.txt" | tr '\n' ' ')"; fi
}

case_update-to-minified() {
  update_to_minified
  local result=$?
  no_crash
  timeout 60 adb logcat -d > "$dir/logcat-release.txt" 2>&1
  camera_back
  a uninstall "$pkg.test" > /dev/null 2>&1
  a uninstall "$pkg" > /dev/null 2>&1
  return "$result"
}

update_to_minified() {
  local shipped=${BUILDS:?}/shipped.apk
  [[ -f "${BEFORE_R8_APK:-}" ]] || { fail "no release build of $before_r8 (BEFORE_R8_APK)"; return 1; }
  a uninstall "$pkg" > /dev/null 2>&1
  a install "$BEFORE_R8_APK" > "$dir/install-old.txt" 2>&1 || { fail "could not install $before_r8: $(cat "$dir/install-old.txt")"; return 1; }
  a install -r -t "$BUILDS/plain-test.apk" > "$dir/install-test.txt" 2>&1 || { fail "could not install the test: $(cat "$dir/install-test.txt")"; return 1; }
  grant
  sh appops set "$pkg" USE_FULL_SCREEN_INTENT allow > /dev/null 2>&1
  note "installed the release build of $before_r8 ($(installed_version))"
  # Detection 3 s and grace 10 s: an alarm after about 13 s, where the defaults give 35 s. And every
  # setting that is stored as the name of an enum, away from its default.
  open_app && step prepare -e grace 10 -e detection 3 -e names other || return 1
  to_background
  local pid cameras settings since
  pid=$(app_pid)
  evidence "before"
  cameras=$(stored cameras)
  settings=$(stored settings)
  # The camera's address stands there without credentials, which are encrypted: nothing secret.
  printf '%s\n' "$cameras" > "$dir/cameras-before.txt"
  printf '%s\n' "$settings" > "$dir/settings-before.txt"
  if ! grep -q 'ALWAYS_MAXIMUM' <<< "$settings" || ! grep -q '\.password"' <<< "$cameras"; then
    fail "the stored files could not be read before the update; the case would prove nothing"
    return 1
  fi

  since=$(host_now)
  sleep 1
  a install -r "$shipped" > "$dir/install.txt" 2>&1 || { fail "adb install -r of the shipped build failed: $(cat "$dir/install.txt")"; return 1; }
  note "installed the release build with R8 over it ($(installed_version))"
  wait_new_process "$pid" 90 "after the update" || return 1
  wait_for 60 "the camera is read again with its user name and password" camera_is_read_since "$since" || return 1
  wait_for 60 "\"Monitoring runs again\" stands (F44)" has_notification 7 || return 1
  evidence "after"
  notice_says "$(words notice_resumed_title)" || fail "F41: the notice does not say \"$(words notice_resumed_title)\""
  notice_says "$(words notice_after_update)" || fail "F44: the notice does not name the update"
  ! has_notification 2 || fail "an alarm stands after the update"
  stored cameras > "$dir/cameras-after.txt"
  stored settings > "$dir/settings-after.txt"
  [[ "$(cat "$dir/cameras-after.txt")" == "$cameras" ]] || fail "the stored cameras changed with the update (cameras-before.txt, cameras-after.txt)"
  [[ "$(cat "$dir/settings-after.txt")" == "$settings" ]] || fail "the stored settings changed with the update (settings-before.txt, settings-after.txt)"

  # The alarm, in the stored time.
  local cut rang
  camera_away || { fail "the test camera did not stop"; return 1; }
  cut=$SECONDS
  wait_for 60 "the alarm rings and its notification stands" alarm_rings || return 1
  rang=$((SECONDS - cut))
  note "the alarm rang $rang s after the camera had gone"
  # The camera is gone up to 2 s before the clock starts (docker stop -t 2); a look takes about a second.
  ((rang >= 9)) || fail "the alarm came after $rang s, before detection time and grace period (3 + 10 s) were over"
  ((rang <= 25)) || fail "the alarm came after $rang s, not after the stored 3 + 10 s (the defaults are 5 + 30 s)"
  wait_for 10 "the alarm screen is in front (F24)" alarm_screen_in_front || return 1
  screen "alarm"
  tap "$(words action_acknowledge)" || return 1
  wait_for 10 "the alarm is silent once acknowledged" alarm_is_silent || return 1
  since=$(host_now)
  camera_back || return 1
  wait_for 60 "the camera is read again after the outage" camera_is_read_since "$since" || return 1
  wait_for 30 "no alarm is left" alarm_is_over || return 1

  # The screens, and a setting written anew by the renamed code: all others must be written as they were.
  sh input keyevent KEYCODE_HOME > /dev/null
  sh am force-stop "$pkg" > /dev/null
  open_app || return 1
  tap "$(words action_settings)" || return 1
  screen "settings"
  local expected
  for expected in "Alarm after 10 s" "$(words settings_summary_full_volume)" "$(words settings_summary_calls_quieter)" "$(words settings_summary_noise_always)"; do
    sees "$expected" || fail "the settings do not show \"$expected\" (window-settings.xml, window-settings-2.xml)"
  done
  tap "$(words settings_group_display)" || return 1
  tap "$(words setting_theme_title)" || return 1
  sleep 2
  stored settings > "$dir/settings-written.txt"
  local changed
  changed=$(diff "$dir/settings-before.txt" "$dir/settings-written.txt" | grep '^[<>]')
  note "written anew: $(tr '\n' ' ' <<< "$changed")"
  [[ "$(grep -c '^' <<< "$changed")" == 2 && "$(grep -c 'name="theme"' <<< "$changed")" == 2 ]] ||
    fail "the settings written by the build with R8 differ in more than the theme (settings-before.txt, settings-written.txt)"
  [[ "$(stored cameras)" == "$cameras" ]] || fail "the stored cameras changed"
}

# Whether the settings list has the text in some row; it is longer than the window.
sees() { # sees <text>
  if [[ ! -f "$dir/window-settings-2.xml" ]]; then
    sh input swipe 500 1500 500 600 400 > /dev/null
    sleep 1
    screen "settings-2"
    sh input swipe 500 600 500 1700 400 > /dev/null
    sleep 1
  fi
  grep -qF -- "$1" "$dir/window-settings.xml" "$dir/window-settings-2.xml"
}

# The instrumented tests of the wedge (scenarios of WedgedPlaybackE2eTest and StuckPlayerE2eTest) in one
# run of the runner; only for the build r8-tests, the debug build runs them in its shards.
# run_classes <class,class ...> [am instrument argument ...]: test classes of the app on the build as it
# is installed, none skipped. The output is <case>.txt.
run_classes() {
  local classes=$1 output
  shift
  output=$(timeout 1500 adb shell am instrument -w -r "$@" -e class "$classes" "$runner" 2>&1)
  output=${output//$'\r'/}
  echo "$output" > "$dir/$case.txt"
  note "$(tail -n 4 <<< "$output")"
  if grep -qE 'INSTRUMENTATION_STATUS_CODE: -[34]' <<< "$output"; then fail "a test was skipped ($case.txt)"; return 1; fi
  grep -qE '^OK \([1-9][0-9]* tests?\)' <<< "$output" || fail "tests failed ($case.txt): $(grep -m 5 -E '^(INSTRUMENTATION_STATUS: stack=|There was|[0-9]+\) )' <<< "$output")"
}

# Left out: aQuietCameraWithAHealthyPlayerDoesNotAlarm proves by PlayerProbe that the player stood
# ready, and a release build has only a stub of it that knows no player (run 53024285942).
case_wedge-tests() {
  run_classes "io.github.sanieldous.napreceiver.WedgedPlaybackE2eTest,io.github.sanieldous.napreceiver.StuckPlayerE2eTest" \
    -e notClass "io.github.sanieldous.napreceiver.StuckPlayerE2eTest#aQuietCameraWithAHealthyPlayerDoesNotAlarm"
}

# Issue #414: what the alarm says when its tone does not play, and a rewrite that Android lost.
case_alarm-tone-tests() { run_classes "io.github.sanieldous.napreceiver.AlarmToneMissingE2eTest"; }

# shellcheck source=e2e/big-run/shipped.sh
if [[ "$build" == shipped ]]; then source "$here/shipped.sh"; fi

# hold_in <what> <command to enter> <command to check>: screen off, unplugged, the state for $hold s.
hold_in() {
  local what=$1 enter=$2 check=$3 waited=0
  open_app && step prepare || return 1
  to_background
  step mark || return 1
  sh input keyevent KEYCODE_SLEEP > /dev/null
  sh dumpsys battery unplug > /dev/null
  sh "$enter" > /dev/null
  note "$what: $(sh "$check")"
  while ((waited < hold)); do
    sleep 15
    waited=$((waited + 15))
    echo "$waited s: $(sh "$check"), service $(service_runs && echo runs || echo gone)" >> "$dir/hold.txt"
  done
  note "after $hold s: $(sh "$check")"
  evidence "held"
  restore_device
  sleep 2
}

case_doze() {
  hold_in "Doze" "cmd deviceidle force-idle deep" "cmd deviceidle get deep" || return 1
  grep -q IDLE "$dir/hold.txt" || note "the phone never showed IDLE in Doze"
  step expectContinued -e strict true
}

case_app-standby() {
  hold_in "standby bucket" "am set-standby-bucket $pkg restricted" "am get-standby-bucket $pkg" || return 1
  note "spec T4e: what happens in the standby bucket restricted is recorded, not judged"
  step expectContinued -e strict false
}

case_battery-saver() {
  hold_in "battery saver" "cmd power set-mode 1" "settings get global low_power" || return 1
  note "spec T4e: what happens with battery saver on is recorded, not judged"
  step expectContinued -e strict false
}

# Issue #370: Android dropped an update of one of the app's notifications. No case floods on purpose,
# so every id fails here. The verdict looks for this in the log of a whole run (rep-k/logcat*), which
# this block does not have: each case has its own log, and a reboot empties the buffer.
no_shed() {
  local shed
  shed=$(grep -E 'Package enqueue rate is .*Shedding -?[0-9]+\|io\.github\.sanieldous\.napreceiver' "$dir/logcat.txt" | sort -u)
  [[ -z "$shed" ]] || fail "issue #370: Android dropped notification updates of the app: $shed"
}

run_case() { # in a subshell
  case=$1
  dir=$2
  step_count=1
  mkdir -p "$dir"
  trap 'camera_back; restore_device' EXIT
  restore_device
  clean_app || return 1
  # So that the log of the case is whole. A reboot sets the size back.
  timeout 60 adb logcat -G 16M > /dev/null 2>&1
  # With the event log, which a plain -c leaves: a notification posted in an earlier case would count
  # as posted in this one.
  timeout 60 adb logcat -b all -c > /dev/null 2>&1
  "case_$case"
  local result=$?
  # The event log also says which window got a tap (input_interaction).
  timeout 60 adb logcat -d -b events > "$dir/events.txt" 2>&1
  # Block 9 has no log of the app that would name a crash. These cases crash it on purpose, and
  # update-to-minified looks for itself.
  if [[ "$build" == shipped || "$build" == r8-tests ]]; then
    case "$case" in
      crash | give-up-under-alarm) ;;
      *) no_crash ;;
    esac
  fi
  # A check that failed and went on (fail without return) fails the case as well.
  [[ -s "$dir/failure.txt" ]] && result=1
  # What the app's steps kept, before the next case clears it.
  a pull "$media" "$dir/app-log" > /dev/null 2>&1
  timeout 60 adb logcat -d > "$dir/logcat.txt" 2>&1
  no_shed || result=1
  grep ' LifecycleSteps: ' "$dir/logcat.txt" | sed 's/^.* LifecycleSteps: //' >> "$dir/system-out.txt"
  # A step that failed early leaves monitoring running; the next case begins with a force-stop anyway.
  [[ -n "$(app_pid)" ]] && step cleanup > /dev/null 2>&1
  return $result
}

# --- the runs ------------------------------------------------------------------------------------

write_results() { # write_results <run dir> <class> <case> ...
  python3 -I - "$@" <<'EOF'
import sys
from pathlib import Path
from xml.sax.saxutils import escape, quoteattr

run = Path(sys.argv[1])
group = "io.github.sanieldous.napreceiver." + sys.argv[2]
cases = sys.argv[3:]
parts, failures, total = [], 0, 0.0
for case in cases:
    folder = run / "evidence" / case
    seconds = float((folder / "seconds").read_text().strip()) if (folder / "seconds").is_file() else 0.0
    total += seconds
    out = (folder / "system-out.txt").read_text(encoding="utf-8", errors="replace") if (folder / "system-out.txt").is_file() else ""
    failure = (folder / "failure.txt").read_text(encoding="utf-8", errors="replace").strip() if (folder / "failure.txt").is_file() else ""
    result = (folder / "result").read_text().strip() if (folder / "result").is_file() else "missing"
    if result != "0" and not failure:
        failure = f"the case ended with {result} without a recorded reason"
    body = ""
    if failure:
        failures += 1
        body += f"<failure message={quoteattr(failure.splitlines()[0][:300])}>{escape(failure)}</failure>"
    body += f"<system-out>{escape(out)}</system-out>"
    parts.append(f'<testcase classname="{group}" name={quoteattr(case)} time="{seconds:.1f}">{body}</testcase>')
results = run / "results"
results.mkdir(parents=True, exist_ok=True)
(results / "TEST-lifecycle.xml").write_text(
    '<?xml version="1.0" encoding="UTF-8"?>\n'
    f'<testsuite name="{group}" tests="{len(cases)}" failures="{failures}" errors="0" skipped="0" time="{total:.1f}">\n'
    + "\n".join(parts) + "\n</testsuite>\n",
    encoding="utf-8",
)
print(f"{len(cases)} cases, {failures} failed")
EOF
}

if [[ "$build" == update ]]; then
  # The case installs its own builds, and nothing of $app_apk is there to clean.
  clean_app() { :; }
elif [[ "$build" == shipped ]]; then
  # The steps bring the test APK only to store the camera (outside_prepare).
  a install -r "$app_apk" || { echo "::error::Could not install the app."; exit 1; }
else
  a install -r -t "$app_apk" || { echo "::error::Could not install the app."; exit 1; }
  a install -r -t "$test_apk" || { echo "::error::Could not install the tests."; exit 1; }
fi
current_version=$(installed_version)
echo "Installed the current build ($current_version)."
bash "$here/../quiet-emulator.sh"
# The screen stays on unless a case switches it off.
sh settings put system screen_off_timeout 1800000 > /dev/null

status=0
for k in $(seq 1 "$runs"); do
  echo "::group::Run $k of $runs"
  run="$out/rep-$k"
  mkdir -p "$run/evidence"
  for c in "${cases[@]}"; do
    echo "--- $c"
    started=$SECONDS
    (run_case "$c" "$run/evidence/$c")
    echo "$?" > "$run/evidence/$c/result"
    echo "$((SECONDS - started))" > "$run/evidence/$c/seconds"
    echo "--- $c: $( [[ "$(cat "$run/evidence/$c/result")" == 0 ]] && echo passed || echo FAILED) in $((SECONDS - started)) s"
  done
  write_results "$run" "$class" "${cases[@]}"
  if grep -q '<failure' "$run/results/TEST-lifecycle.xml"; then
    echo 1 > "$run/status"
    status=1
  else
    echo 0 > "$run/status"
  fi
  echo "::endgroup::"
done
restore_device
exit "$status"
