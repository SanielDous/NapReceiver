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
# The lists are balanced by the median run time of the classes in the JUnit XML of three green
# pull request runs (December 2026, issue #172; 49892825254, 49892939171, 49888702631): about
# 39 minutes of tests in all, shard 1 a little less than the others for the tests that #168 adds
# to NotificationPictureE2eTest, shard 3 a little less than shard 2, because new classes land there.
#   shard 1: 333 + 156 + 93 + 47 + 32 + 31 + 26 + 15 + 7 + 0 s     = about 740 s
#   shard 2: 145 + 100 + 62 + 89 + 49 + 25 + 10 + 71 + 46 + 207 s = about 804 s
#   shard 3: all others (MonitoringE2eTest 257 s, VideoAfterHoursE2eTest 89 s, SystemBarsE2eTest
#            69 s, FullScreenControlsE2eTest 67 s and 18 smaller)  = about 779 s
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
)
# ResumeAfterDeathTest comes last: some of its tests date a run back by up to three minutes of
# SystemClock.elapsedRealtime() and wait until the emulator has been up that long; last, they
# never have to.
shard2=(
  BackgroundFallbackE2eTest
  CameraSetupUiTest
  RestartNoticeTest
  SettingsUiTest
  NavigationUiTest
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
