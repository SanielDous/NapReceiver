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
# The lists are balanced by the run time of the classes in the JUnit XML of run 51086765260 of
# #245 (December 2026), which added the two classes of picture-in-picture to shard 3. The shards
# then took 22m17 / 17m42 / 25m12 on the clock, with tests of about 1068 / 872 / 1248 s.
# PictureInPictureE2eTest (59 s), PictureInPictureLifecycleE2eTest (39 s) and
# VideoAfterHoursE2eTest (105 s) moved from shard 3 to shard 2 for it. Shard 3 a little less than
# the others is best, because new classes land there.
#   shard 1: OutageE2eTest 341 s, NotificationPictureE2eTest 307 s and smaller = about 1068 s
#   shard 2: about 872 s + 59 + 39 + 105 s                                    = about 1075 s
#   shard 3: all others (MonitoringE2eTest 276 s, BackgroundFallbackE2eTest 145 s,
#            DecoderErrorE2eTest 130 s, FullScreenControlsE2eTest 66 s and smaller) = about 1045 s
# SeveralCamerasE2eTest and SeveralCamerasUiTest (issue #250) are new and run in shard 3 for now;
# a later change can name them here with their measured times.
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
  VideoAfterHoursE2eTest
  PictureInPictureE2eTest
  PictureInPictureLifecycleE2eTest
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
