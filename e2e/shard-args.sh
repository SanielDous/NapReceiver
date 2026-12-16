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
# The lists are balanced by the median run time of the classes in the JUnit XML of five green
# pull request runs (December 2026, issue #156): about 12 minutes of tests per shard, shard 3 a
# little less, because new classes land there.
#   shard 1: 331 + 157 + 106 + 47 + 32 + 27 + 16 + 7 + 0 s       = about 723 s
#   shard 2: 147 + 98 + 89 + 89 + 52 + 26 + 11 + 208 s           = about 720 s
#   shard 3: all others (MonitoringE2eTest 257 s and 18 smaller) = about 621 s, plus classes
#            added since, such as LegalPagesUiTest (#160)
shard1=(
  OutageE2eTest
  NotificationPictureE2eTest
  CameraFlowUiTest
  ReturnSoonerE2eTest
  MediaCardTest
  ServiceNoticesE2eTest
  AlarmFromServiceE2eTest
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
