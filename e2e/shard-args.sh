#!/usr/bin/env bash
# Prints the Gradle argument that picks the test classes of one of the three shards in which the
# pipeline runs the end-to-end tests in parallel (spec 13.4). Usage: shard-args.sh 1|2|3
#
# Shards 1 and 2 name their classes; shard 3 runs every class that is not named there, so a new
# test class always runs, in shard 3. Name only classes that exist on main: the test runner fails
# on a class it cannot load. The lists are balanced by the run time of the classes.
set -euo pipefail

package=io.github.sanieldous.napreceiver
shard1=(
  OutageE2eTest
  MediaCardTest
  ServiceNoticesE2eTest
  AlarmFromServiceE2eTest
  HearingAndChecksUiTest
  AlarmPlayerTest
)
shard2=(
  ResumeAfterDeathTest
  RestartNoticeTest
  SettingsUiTest
  AlarmLeavesScreensTest
  HomeScreenUiTest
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
