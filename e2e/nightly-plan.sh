#!/usr/bin/env bash
# Decides which Android versions a nightly run (nightly.yml) tests (issue #156, spec 13.4 T4c).
# Prints lines for $GITHUB_OUTPUT:
#
#   apis=36 37.0     the Android versions, separated by spaces
#   matrix=<JSON>    the matrix of the test jobs
#   reason=<text>    why, for the summary of the run
#
# Usage: nightly-plan.sh <event> <schedule> <api37>
#   event      schedule, workflow_dispatch or pull_request
#   schedule   the cron entry that started a scheduled run (github.event.schedule), else empty;
#              the weekly one is "37 2 * * 6". Not the clock: scheduled runs may start hours late.
#   api37      true when a manual run asks for API 37.0 as well
#
# Every night runs API 36, changed or not: repeated nights on the same commit are how flaky tests
# show. API 37.0, whose emulator image cannot decode the picture yet, runs only in the scheduled
# night to Saturday (UTC), the one before the weekend, so that a fixed image is still noticed, and
# in a manual run that asks for it.
set -euo pipefail

event=$1 schedule=$2 api37=$3
weekly='37 2 * * 6'

with_37=false
case "$event" in
  schedule)
    if [[ "$schedule" == "$weekly" ]]; then
      with_37=true
      reason="Weekly night: API 36 and API 37.0."
    else
      reason="API 36. API 37.0 runs in the night to Saturday (UTC) and when started by hand with it."
    fi
    ;;
  workflow_dispatch)
    if [[ "$api37" == true ]]; then
      with_37=true
      reason="Started by hand, with API 37.0."
    else
      reason="Started by hand, API 36 only."
    fi
    ;;
  *)
    reason="Trial run ($event), API 36 only."
    ;;
esac

if [[ "$with_37" == true ]]; then
  apis="36 37.0"
  matrix='{"api":["36","37.0"],"shard":[1,2,3,4,5,6,7],"include":[{"api":"37.0","optional":true}]}'
else
  apis="36"
  matrix='{"api":["36"],"shard":[1,2,3,4,5,6,7]}'
fi

echo "apis=$apis"
echo "matrix=$matrix"
echo "reason=$reason"
