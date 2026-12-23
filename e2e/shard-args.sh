#!/usr/bin/env bash
# Prints the Gradle argument that picks the test classes of one of the five shards in which the
# pipeline runs the end-to-end tests in parallel (spec 13.4). Usage: shard-args.sh 1|2|3|4|5
#
# Shards 1 to 4 name their classes; shard 5 runs every class that is not named there, so a new
# test class always runs, in shard 5. Name only classes that exist on main: the test runner fails
# on a class it cannot load. The lists are balanced by the run time of the classes, and the classes
# run in the order given.
set -euo pipefail

package=io.github.sanieldous.napreceiver
# The lists are balanced by the run time of the classes in the JUnit XML of CI run 51316657957 of
# #269 (December 2026, with StreamFormatsE2eTest). Its four shards had tests of 1001 / 1021 / 1064
# / 1065 s and took 20m13 / 21m36 / 22m35 / 21m26 on the clock, about 4 to 5 minutes more than the
# tests each. 4151 s of tests do not fit four shards under the goal of 20 minutes (spec T4b), so
# there are five, of about 810 to 850 s of tests:
#   shard 1: OutageE2eTest 335 s, CameraFlowUiTest 112 s and smaller               = about 810 s
#   shard 2: VideoRepairE2eTest 343 s, ResumeAfterDeathTest 225 s,
#            CameraSetupUiTest 153 s, VideoAfterHoursE2eTest 109 s                   = about 830 s
#   shard 3: MonitoringE2eTest 289 s, BackgroundFallbackE2eTest 144 s,
#            DecoderErrorE2eTest 130 s and smaller                                  = about 850 s
#   shard 4: NotificationPictureE2eTest 296 s, AlarmToneE2eTest 106 s and smaller   = about 820 s
#   shard 5: all others, StreamFormatsE2eTest 246 s the longest, and new classes    = about 845 s
# The first run with five shards (CI 51318352743, before StreamFormatsE2eTest) took 15 to 20
# minutes on the clock.
# DeviceNotesE2eTest (#284, about 150 s: 131 s for its seven tests in CI 51345084468 and one more)
# went to shard 1, the lightest.
shard1=(
  OutageE2eTest
  CameraFlowUiTest
  ReturnSoonerE2eTest
  HomeLayoutUiTest
  HearingAndChecksUiTest
  AlarmPlayerTest
  SystemBarsE2eTest
  ScreensUiTest
  RtspsE2eTest
  DeviceNotesE2eTest
)
# ResumeAfterDeathTest comes last: some of its tests date a run back by up to three minutes of
# SystemClock.elapsedRealtime() and wait until the emulator has been up that long; last, they
# never have to.
shard2=(
  CameraSetupUiTest
  VideoRepairE2eTest
  VideoAfterHoursE2eTest
  ResumeAfterDeathTest
)
shard3=(
  MonitoringE2eTest
  BackgroundFallbackE2eTest
  DecoderErrorE2eTest
  WifiLossE2eTest
  PictureInPictureE2eTest
  NavigationUiTest
  PictureInPictureLifecycleE2eTest
)
shard4=(
  NotificationPictureE2eTest
  AlarmRepeatE2eTest
  RestartNoticeTest
  CameraSoundE2eTest
  FullScreenControlsE2eTest
  MonitoringScenariosE2eTest
  SetupUiTest
  AlarmToneE2eTest
)

classes() {
  local IFS=,
  echo "${*/#/$package.}"
}

argument=-Pandroid.testInstrumentationRunnerArguments
# PROBE (throwaway pull request, never merged): five emulators play the screen's picture after
# different predecessors. P = the classes before the red "old start" in CI run 51366010489.
probe=ScreenPictureSequencesE2eTest
s10="$probe#s10_startByIntentRightAfterTheAppOpened"
before=(AlarmFromServiceE2eTest AlarmGapsTest AlarmLeavesScreensTest AlarmRepeatE2eTest AlarmScreenE2eTest
  AlarmToneE2eTest AppLanguagesTest AppManifestTest AudibleSoundE2eTest)
# Third probe run: the old start of the variety branch with the dump of the surface.
old=CameraOldStartProbeE2eTest
show="$old#theOldStartShowsThePicture"
pause="$old#theOldStartAfterAPause"
cred=CameraCredentialsE2eTest
# Fourth probe run: the same with VarietyFlow.waitUntil letting Compose work while it waits.
case "${1:-}" in
  1) echo "$argument.class=$(classes "$show")" ;;
  2) echo "$argument.class=$(classes "$cred" "$show")" ;;
  3) echo "$argument.class=$(classes "${before[@]}" CameraPicturesTest "$show")" ;;
  4) echo "$argument.class=$(classes "$pause")" ;;
  5) echo "$argument.class=$(classes "$cred" "$pause")" ;;
  *) echo "usage: $0 1|2|3|4|5" >&2; exit 2 ;;
esac
