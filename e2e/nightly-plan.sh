#!/usr/bin/env bash
# Decides what a nightly run (nightly.yml) tests (issue #156, spec 13.4 T4c). Prints lines for
# $GITHUB_OUTPUT:
#
#   apis=36          the Android versions, separated by spaces
#   matrix=<JSON>    the matrix of the test jobs: each version in every shard of e2e/shard-args.sh
#   reason=<text>    why, for the summary of the run
#
# Usage: nightly-plan.sh <event>   (schedule, workflow_dispatch or pull_request)
#
# Every night runs API 36, changed or not: repeated nights on the same commit are how flaky tests
# show. The other Android versions (33, 35, 37 on its image 37.2) run in block 1 of the weekly big run
# (big-run.yml, e2e/big-run/README.md), which replaced the weekly night with API 37.0.
set -euo pipefail

event=${1:-}
case "$event" in
  schedule) reason="API 36. The other Android versions run in the weekly big run (big-run.yml)." ;;
  workflow_dispatch) reason="Started by hand, API 36." ;;
  *) reason="Trial run ($event), API 36." ;;
esac

# The shards are those of e2e/shard-args.sh, however many it has.
shards=()
while bash "$(dirname "$0")/shard-args.sh" $((${#shards[@]} + 1)) > /dev/null 2>&1; do
  shards+=($((${#shards[@]} + 1)))
done
((${#shards[@]} > 0)) || { echo "e2e/shard-args.sh names no shard" >&2; exit 1; }

echo "apis=36"
echo "matrix={\"api\":[\"36\"],\"shard\":[$(IFS=,; echo "${shards[*]}")]}"
echo "reason=$reason"
