#!/usr/bin/env bash
# Prints the Gradle argument that picks the test classes of one of the eight shards in which the
# pipeline runs the end-to-end tests in parallel (spec 13.4). Usage: shard-args.sh 1|2|3|4|5|6|7|8
#
# Shards 1 to 5, 7 and 8 name their classes; shard 6 runs every class that is not named there, so a new
# test class always runs, in shard 6. Name only classes that exist on main: the test runner fails
# on a class it cannot load. The lists are balanced by the run time of the classes, and the classes
# run in the order given.
set -euo pipefail

package=io.github.sanieldous.napreceiver
# Current balance: eight shards since 31.12.2026. In twelve runs of the seven (CI 52867362507 to
# 52940943013) each took about 890 to 960 s, and shard 2 took 882 to 1009 s, once 1172 s (CI
# 52940943013, all tests passed, red by the budget). 6500 s of tests in seven shards are 930 s
# each, too close to the 1140 s of the budget; in eight they are about 815 s.
# A slow runner does not slow every class alike: in CI 52940943013 HomeLayoutUiTest took 316 s
# instead of 197 s and NavigationUiTest 110 s instead of 60 s, VideoRepairE2eTest, which mostly
# waits, 328 s instead of 316 s. So the classes that only draw screens (...UiTest) are spread over
# the shards: keep HomeLayoutUiTest, NavigationUiTest and CameraSetupUiTest from meeting in one.
# Shard 8 took AlarmRepeatE2eTest from shard 1, NavigationUiTest and AlarmToneMissingE2eTest from 2,
# PictureInPictureE2eTest from 3, AlarmToneE2eTest from 4, CameraSetupUiTest from 5,
# AlarmScreenCloseE2eTest from the catch-all, CameraSoundE2eTest and FullScreenControlsE2eTest from
# 7; shard 7 took SoundWithoutPictureE2eTest from the catch-all. Expected from the median of each
# class in the twelve runs: 840 / 805 / 825 / 810 / 830 / 735 / 835 / 800 s. The catch-all is the
# shortest, since new classes land there. The notes below are the history of the lists.
# Seven shards since 30.12.2026: with every pull request then open the six would have had about 1050
# to 1120 s of tests, and one runner took 1135 s for a list that took 1037 s on another (shard 2,
# CI 52817600258 and 52817610179). Shard 7 took CameraFlowUiTest from shard 1, StreamFormatsE2eTest
# from 2, VideoAfterHoursE2eTest and DecoderErrorE2eTest from 3, CameraSoundE2eTest and
# FullScreenControlsE2eTest from 4 and DeviceNotesE2eTest from 5. The catch-all gave
# AlarmToneMissingE2eTest and SetupPicturesTest to shard 2 and CameraPicturesTest to shard 3.
# Expected with #306, #364, #367 and #396: 925 / 935 / 935 / 905 / 935 / 920 / 915 s; a slow runner
# takes up to 5 % more.
# Balance of 25.12.2026. The catch-all had grown to
# 1449 s of tests (SoundLagE2eTest alone 506 s) and took 29 of the 30 minutes of its job (CI
# 51815009218; CI 51809089535 was cancelled by the limit). The first run of the new lists (CI
# 51821767677) had 938 / 1018 / 815 / 1003 / 959 / 842 s of tests and took 18 to 22 minutes on the
# clock. Three classes then left the catch-all again, to make room for the pull requests still open.
# Expected with all of them, from the larger of the times in CI 51821767677 and 52652210027:
# about 1060 / 1045 / 1040 / 1075 / 1070 / 1060 s, counting
#   in shard 1 SilentNetworkE2eTest (about 90 s),
#   in shard 3 StuckPlayerE2eTest (60 s; about 100 s since its quiet camera outlasts Media3's detector) and WedgedPlaybackE2eTest (125 s),
#   in shard 6 AlarmBesideBundleE2eTest (207 s), AlarmScreenCloseE2eTest (95 s),
#   NotificationRateE2eTest (51 s), BasicSignInE2eTest (21 s) and NoticeGroupE2eTest (45 s).
# 30.12.2026: AlarmPlayerTest (63 s) and MediaCardTest (33 s) went from the catch-all to shard 5, which
# had 947 s in CI 52769993054, before AlarmAfterRestartE2eTest (about 120 s) came to the 975 s of
# shard 6. Expected then: shard 5 about 1045 s, shard 6 about 1000 s, and 1115 s with
# AlarmScreenCloseE2eTest and BasicSignInE2eTest. LeaveHintE2eTest (24 s) went from shard 2 to 3:
# with the longer ResumeAfterDeathTest shard 2 had 1066 s in CI 52787097942, shard 3 872 s.
# FailedDecoderCrashE2eTest (#336, about 25 s) went to shard 4, expected to be the shortest.
# Budget: e2e/junit-summary.py --budget fails a shard of the pull requests whose tests take more
# than 1140 s (19 minutes, about 23 on the clock), so that a shard is rebalanced before it reaches
# the limit of its job. e2e/test_shard_args.py checks that every class runs in exactly one shard.
#
# FullScreenE2eTest and RenewalUnnoticedE2eTest (20 s each) went from the catch-all to shard 1 (945 s
# in CI 52792550334): with AlarmScreenCloseE2eTest and #392 shard 6 comes to about 1100 s.
#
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
# Rebalanced with the JUnit XML of CI run 51372295357 of #284, whose five shards had 1014 / 771 /
# 814 / 871 / 843 s of tests. NetworkFaultsE2eTest (#298, its sample of three faults, 38 s) joins
# shard 3; HomeLayoutUiTest (93 s) moves from shard 1 to 2, AlarmPlayerTest (63 s) from shard 1 to
# 5, LeaveHintE2eTest (22 s) from shard 5 to 3. Expected: 858 / 864 / 874 / 871 / 884 s.
# Six shards since #299 (block 5 of the big run). With the JUnit XML of CI run 51382166548 of #298
# (five shards of 855 / 951 / 953 / 858 / 885 s of tests; shards 2 and 3 were full) and the three
# classes of #299 (CameraVarietyE2eTest 38 s, CameraRestartE2eTest 28 s, CameraCredentialsE2eTest
# 17 s, their samples). Expected: 686 / 790 / 814 / 814 / 805 / 676 s.
# Two shards kept about 100 s free, so that the pull requests then open joined without a rebalance:
#   shard 1 for ShortHoldE2eTest of #286 (about 110 s in run 51321118532), named at its end;
#   shard 6, the catch-all, for ScreenMatrixTest of #296 (21 s in CI 51372116996, where #296 also
#   made CameraPicturesTest about 30 s longer): it lands there by itself.
# StuckPlayerE2eTest (#312, about 60 s) is named in shard 3, the shortest in CI run 51800453189 of
# #364 (15.5 min on the clock), where the catch-all shard 6 took 28.5 min of its 30.
# WedgedPlaybackE2eTest (#316, five tests, about 165 s) joins it: in shard 6 it ran into the job's
# limit of 30 min (CI run 51809089535 of #367, cancelled during its second test). NavigationUiTest
# (62 s) makes room and goes to shard 2, SilentNetworkE2eTest (#316, 62 s) to shard 1. Measured in
# CI 52786515922 of #364 without the two new classes: 977 / 999 / 967 / 1048 / 1051 / 957 s;
# expected with them: 1040 / 1060 / 1070 / 1050 / 1050 / 960 s.
shard1=(
  OutageE2eTest
  AlarmFromServiceE2eTest
  ReturnSoonerE2eTest
  HearingAndChecksUiTest
  SystemBarsE2eTest
  RtspsE2eTest
  FullScreenE2eTest
  RenewalUnnoticedE2eTest
  IdlePhoneE2eTest
  ShortHoldE2eTest
  SilentNetworkE2eTest
)
# ResumeAfterDeathTest comes last: some of its tests date a run back by up to three minutes of
# SystemClock.elapsedRealtime() and wait until the emulator has been up that long; last, they
# never have to.
# HomeLayoutUiTest comes first: VideoRepairE2eTest was red as the first class of the shard on a
# fresh emulator, in CI runs 51393866664 and 51398613288 (aCameraWithOneFrameEveryTwoSecondsIsNotToldAsOld,
# [23, 4, 4, 4] and [17, 3, 5, 4] frames per window). The order was not the cause: the test counted
# frames of the full rate still on their way after the switch, after any slow start (also second,
# in CI run 51417349133); the test waits for them now. The order stays; it costs nothing.
shard2=(
  HomeLayoutUiTest
  VideoRepairE2eTest
  SetupPicturesTest
  ResumeAfterDeathTest
)
shard3=(
  CameraPicturesTest
  MonitoringE2eTest
  WedgedPlaybackE2eTest
  BackgroundFallbackE2eTest
  PictureInPictureLifecycleE2eTest
  ServiceNoticesE2eTest
  StuckPlayerE2eTest
  LeaveHintE2eTest
)
shard4=(
  NotificationPictureE2eTest
  SoundLagE2eTest
  FailedDecoderCrashE2eTest
)
shard5=(
  WifiLossE2eTest
  ScreensUiTest
  MonitoringScenariosE2eTest
  NetworkFaultsE2eTest
  SetupUiTest
  CameraVarietyE2eTest
  CameraCredentialsE2eTest
  SettingsUiTest
  SetupPagesUiTest
  RestartNoticeTest
  CameraRestartE2eTest
  LanguageChangeE2eTest
  AlarmLeavesScreensTest
  AlarmPlayerTest
  MediaCardTest
)
shard7=(
  CameraFlowUiTest
  StreamFormatsE2eTest
  VideoAfterHoursE2eTest
  DecoderErrorE2eTest
  DeviceNotesE2eTest
  SoundWithoutPictureE2eTest
)
shard8=(
  CameraSetupUiTest
  NavigationUiTest
  AlarmToneE2eTest
  AlarmRepeatE2eTest
  AlarmToneMissingE2eTest
  AlarmScreenCloseE2eTest
  PictureInPictureE2eTest
  CameraSoundE2eTest
  FullScreenControlsE2eTest
)

# Classes that only the big run runs (block 1 of e2e/big-run/plan.py), never a shard of a pull
# request: the extra sessions of the short holds of issue #290, and the sound during Wi-Fi scans
# provoked on purpose.
bigRunOnly=(
  ShortHoldAllSessionsE2eTest
  WifiScanE2eTest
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
  4) echo "$argument.class=$(classes "${shard4[@]}")" ;;
  5) echo "$argument.class=$(classes "${shard5[@]}")" ;;
  6) echo "$argument.notClass=$(classes "${shard1[@]}" "${shard2[@]}" "${shard3[@]}" "${shard4[@]}" "${shard5[@]}" "${shard7[@]}" "${shard8[@]}" "${bigRunOnly[@]}")" ;;
  7) echo "$argument.class=$(classes "${shard7[@]}")" ;;
  8) echo "$argument.class=$(classes "${shard8[@]}")" ;;
  *) echo "usage: $0 1|2|3|4|5|6|7|8" >&2; exit 2 ;;
esac
