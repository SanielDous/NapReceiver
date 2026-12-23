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
# The lists are balanced by the run time of the classes in the JUnit XML of run 51162684109 of
# #265 (December 2026). Before it, three shards took 21m / 21m40 / 20m on the clock with tests of
# about 1030 / 1083 / 995 s (run 51150651071), over the goal of 20 minutes. #265 brought a fourth
# shard with the tests of the alarm, the Wi-Fi loss, the wake lock and the alarm screen; their new
# classes run in shard 4 until they are on main. The classes keep the order they had.
#   shard 1: OutageE2eTest 329 s, NotificationPictureE2eTest 292 s and smaller = about 890 s
#   shard 2: VideoRepairE2eTest 343 s, ResumeAfterDeathTest 213 s and smaller  = about 875 s
#   shard 3: MonitoringE2eTest 280 s, BackgroundFallbackE2eTest 140 s,
#            DecoderErrorE2eTest 130 s, WifiLossE2eTest 115 s and smaller     = about 870 s
#   shard 4: all others, among them the new classes                             = about 900 s
# The first green run with these lists (51167900071) had tests of 947 / 886 / 835 / 900 s and
# took 20m / 19m50 / 17m35 / 18m40 on the clock.
# StreamFormatsE2eTest (scenario 15, about 260 s of tests) went to shard 3, the lightest in the
# last green run before it (51245793061: 931 / 876 / 865 / 894 s of tests, 19m37 / 18m17 / 18m20 /
# 18m43 on the clock).
# With it, shard 3 took 21m12 / 21m18 / 22m17 / 23m23 in four runs (the last on 990c92e, run
# 51286683856, shards 1, 2, 4: 20m13 / 18m28 / 19m43); PictureInPictureE2eTest (about 86 s)
# moved from shard 3 to shard 2, the shortest.
# SeveralCamerasE2eTest and SeveralCamerasUiTest (issue #250) are new as well and run in shard 4
# until a later change names them with their measured times.
shard1=(
  SurfaceStartProbeE2eTest
  OutageE2eTest
  NotificationPictureE2eTest
  CameraFlowUiTest
  ReturnSoonerE2eTest
  HomeLayoutUiTest
  HearingAndChecksUiTest
  AlarmPlayerTest
  SystemBarsE2eTest
)
# ResumeAfterDeathTest comes last: some of its tests date a run back by up to three minutes of
# SystemClock.elapsedRealtime() and wait until the emulator has been up that long; last, they
# never have to.
shard2=(
  CameraSetupUiTest
  SettingsUiTest
  VideoRepairE2eTest
  VideoAfterHoursE2eTest
  PictureInPictureE2eTest
  ResumeAfterDeathTest
)
shard3=(
  MonitoringE2eTest
  BackgroundFallbackE2eTest
  DecoderErrorE2eTest
  WifiLossE2eTest
  NavigationUiTest
  ScreensUiTest
  PictureInPictureLifecycleE2eTest
  StreamFormatsE2eTest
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
