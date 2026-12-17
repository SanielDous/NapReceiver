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
# The lists are balanced by the run time of the classes in the JUnit XML of run 50153973775 of
# #180 (December 2026), which added DecoderErrorE2eTest (about 120 s) to shard 3: about 47
# minutes of tests in all, shard 3 a little less than the others at first would be best, because
# new classes land there. SystemBarsE2eTest (66 s) moved from shard 3 to shard 1 for it.
#   shard 1: about 893 s + 66 s                                      = about 959 s
#   shard 2: 144 + 65 + 93 + 28 + 11 + 331 + 48 + 210 s              = about 935 s
#   shard 3: all others (MonitoringE2eTest 252 s, BackgroundFallbackE2eTest 137 s,
#            DecoderErrorE2eTest 119 s, VideoAfterHoursE2eTest 103 s,
#            FullScreenControlsE2eTest 64 s and smaller)              = about 923 s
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
  SystemBarsE2eTest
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
