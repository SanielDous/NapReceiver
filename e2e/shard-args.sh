#!/usr/bin/env bash
# Prints the Gradle argument that picks the test classes of one of the three shards in which the
# pipeline runs the end-to-end tests in parallel (spec 13.4). Usage: shard-args.sh 1|2|3
#
# Shards 1 and 2 name their classes; shard 3 runs every class that is not named there, so a new
# test class always runs, in shard 3. Name only classes that exist on main: the test runner fails
# on a class it cannot load. The lists are balanced by the run time of the classes, and the classes
# run in the order given.
set -euo pipefail

package=io.github.sanieldous.napreceiver
# The lists are balanced by the run time of the classes in the JUnit XML of the green run
# 50060792433 of #168 (December 2026), with VideoRepairE2eTest as #168 leaves it (its three tests
# of a minute and more replaced by two, about 340 s): about 44 minutes of tests in all, shard 3 a
# little less than the others at first would be best, because new classes land there.
#   shard 1: 325 + 232 + 93 + 49 + 31 + 27 + 16 + 30 + 6 + 0 + 53 s = about 862 s
#   shard 2: 102 + 65 + 92 + 31 + 11 + 340 + 47 + 207 s             = about 895 s
#   shard 3: all others (MonitoringE2eTest 255 s, BackgroundFallbackE2eTest 143 s,
#            VideoAfterHoursE2eTest 103 s, SystemBarsE2eTest 68 s, FullScreenControlsE2eTest
#            66 s and 18 smaller)                                    = about 909 s
shard1=(
  OutageE2eTest
  NotificationPictureE2eTest
  CameraFlowUiTest
  ReturnSoonerE2eTest
  MediaCardTest
  ServiceNoticesE2eTest
  AlarmFromServiceE2eTest
  HomeLayoutUiTest
  HearingAndChecksUiTest
  AlarmPlayerTest
  NavigationUiTest
)
# ResumeAfterDeathTest comes last: some of its tests date a run back by up to three minutes of
# SystemClock.elapsedRealtime() and wait until the emulator has been up that long; last, they
# never have to.
shard2=(
  CameraSetupUiTest
  RestartNoticeTest
  SettingsUiTest
  AlarmLeavesScreensTest
  HomeScreenUiTest
  VideoRepairE2eTest
  ScreensUiTest
  ResumeAfterDeathTest
)

classes() {
  local IFS=,
  echo "${*/#/$package.}"
}

argument=-Pandroid.testInstrumentationRunnerArguments
case "${1:-}" in
  1) echo "$argument.class=$(classes "${shard1[@]}")" ;;
  2) echo "$argument.class=$(classes "${shard2[@]}")" ;;
  3) echo "$argument.notClass=$(classes "${shard1[@]}" "${shard2[@]}")" ;;
  *) echo "usage: $0 1|2|3" >&2; exit 2 ;;
esac
