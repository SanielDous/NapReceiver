#!/usr/bin/env bash
# Hands on the debug APK on main when a merge changed nothing the build reads (issue #156, job
# "Build and lint app" in ci.yml): downloads the artifact napreceiver-foss-debug of the newest
# green push run of ci.yml on main into the given folder. Fails when there is none (expired after
# 14 days, for example); the job then builds the APK itself.
#
# Usage: carry-apk.sh <folder>   Needs GH_TOKEN with actions: read, and GITHUB_REPOSITORY.
set -euo pipefail

folder=$1
mkdir -p "$folder"
# Filtered here, not with --status and --event: with those, the newest runs were missing from the
# answer of GitHub (tried on 16.12.2026).
runs=$(gh run list --repo "$GITHUB_REPOSITORY" --workflow ci.yml --branch main --limit 30 \
  --json databaseId,headSha,event,conclusion \
  --jq '.[] | select(.event == "push" and .conclusion == "success") | "\(.databaseId) \(.headSha)"')

while read -r run sha; do
  [[ -n "$run" ]] || continue
  if gh run download "$run" --repo "$GITHUB_REPOSITORY" --name napreceiver-foss-debug --dir "$folder" 2> /dev/null &&
    compgen -G "$folder/*.apk" > /dev/null; then
    message="Nothing the build reads changed. This is the APK of run $run, built from $sha with the same app code; the commit in its log is that one."
    echo "::notice title=APK handed on::$message"
    echo "$message" >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
    exit 0
  fi
done <<< "$runs"

echo "::warning::No APK of an earlier green run on main found; building it."
exit 1
