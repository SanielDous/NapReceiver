#!/usr/bin/env bash
# Prints the Gradle argument that picks the test classes of one of the four shards in which the
# pipeline runs the end-to-end tests in parallel (spec 13.4). Usage: shard-args.sh 1|2|3|4
#
# Shards 1 to 3 name their classes; shard 4 runs every class that is not named there, so a new
# test class always runs, in shard 4. Name only classes that exist on main: the test runner fails
# on a class it cannot load. The lists are balanced by the run time of the classes, and the classes
# run in the order given.
set -euo pipefail

package=io.github.sanieldous.napreceiver
# The lists are balanced by the run time of the classes in the JUnit XML of run 51150651071 of
# #252 (December 2026), when three shards took 21m / 21m40 / 20m on the clock with tests of about
# 1030 / 1083 / 995 s, over the goal of 20 minutes. A fourth shard came with the tests of the
# alarm, the Wi-Fi loss, the wake lock and the alarm screen (coverage review T1 to T8), whose new
# classes land in shard 4 until they are on main; WifiLossE2eTest grew by about 60 s with them.
#   shard 1: OutageE2eTest 329 s, NotificationPictureE2eTest 298 s and smaller = about 900 s
#   shard 2: VideoRepairE2eTest 323 s, ResumeAfterDeathTest 205 s and smaller  = about 905 s
#   shard 3: MonitoringE2eTest 263 s, BackgroundFallbackE2eTest 141 s,
#            DecoderErrorE2eTest 128 s, WifiLossE2eTest about 110 s and smaller = about 900 s
#   shard 4: all others, the new classes (about 410 s) and some 460 s of older ones = about 870 s
shard1=(
  OutageE2eTest
  NotificationPictureE2eTest
  CameraFlowUiTest
  SystemBarsE2eTest
  HomeLayoutUiTest
  ReturnSoonerE2eTest
  HearingAndChecksUiTest
  AlarmPlayerTest
)
# ResumeAfterDeathTest comes last: some of its tests date a run back by up to three minutes of
# SystemClock.elapsedRealtime() and wait until the emulator has been up that long; last, they
# never have to.
shard2=(
  VideoRepairE2eTest
  CameraSetupUiTest
  VideoAfterHoursE2eTest
  SettingsUiTest
  RestartNoticeTest
  ResumeAfterDeathTest
)
shard3=(
  MonitoringE2eTest
  BackgroundFallbackE2eTest
  DecoderErrorE2eTest
  WifiLossE2eTest
  PictureInPictureE2eTest
  NavigationUiTest
  ScreensUiTest
  MediaCardTest
  PictureInPictureLifecycleE2eTest
  ServiceNoticesE2eTest
)

classes() {
  local IFS=,
  echo "${*/#/$package.}"
}

argument=-Pandroid.testInstrumentationRunnerArguments
case "${1:-}" in
  1) echo "$argument.class=$(classes "${shard1[@]}")" ;;
  2) echo "$argument.class=$(classes "${shard2[@]}")" ;;
  3) echo "$argument.class=$(classes "${shard3[@]}")" ;;
  4) echo "$argument.notClass=$(classes "${shard1[@]}" "${shard2[@]}" "${shard3[@]}")" ;;
  *) echo "usage: $0 1|2|3|4" >&2; exit 2 ;;
esac
