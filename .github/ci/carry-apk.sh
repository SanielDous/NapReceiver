#!/usr/bin/env bash
# Hands on the debug APK on main when a merge changed nothing the build reads (issue #156, job
# "Build and lint app" in ci.yml). Takes the artifact napreceiver-foss-debug of the green push run
# of ci.yml for the commit directly before this one on main, and of no other: an older run would
# lack the app changes of the commits between. That run's APK may itself have been handed on; the
# chain is unbroken, because each link is a direct predecessor whose merge changed nothing the
# build reads. Fails, so that the job builds, when that run is missing, not green (cancelled or
# failed, for example) or its artifact is gone (expired after 14 days, for example).
#
# Usage: carry-apk.sh <folder> <commit before this one>
# Needs gh with GH_TOKEN (actions: read) and GITHUB_REPOSITORY. The cases are in .github/ci/test.sh.
set -euo pipefail

folder=$1
before=$2

if [[ ! "$before" =~ ^[0-9a-f]{40}$ ]]; then
  echo "::warning::No commit before this one; building the APK."
  exit 1
fi

# Filtered here, not with --status and --event: with those, the newest runs were missing from the
# answer of GitHub (tried on 16.12.2026). A commit can have several runs (a rerun is the same run;
# a run started by hand is not a push): the newest green push run of that commit counts.
run=$(gh run list --repo "$GITHUB_REPOSITORY" --workflow ci.yml --branch main --limit 50 \
  --json databaseId,headSha,event,conclusion \
  --jq "[.[] | select(.event == \"push\" and .headSha == \"$before\" and .conclusion == \"success\")][0].databaseId // empty")

if [[ -z "$run" ]]; then
  echo "::warning::The run of the commit before this one ($before) is missing or not green; building the APK."
  exit 1
fi

mkdir -p "$folder"
if ! gh run download "$run" --repo "$GITHUB_REPOSITORY" --name napreceiver-foss-debug --dir "$folder" ||
  ! compgen -G "$folder/*.apk" > /dev/null; then
  echo "::warning::The APK of run $run ($before) could not be downloaded; building it."
  exit 1
fi

message="Nothing the build reads changed since $before. This is the APK of its run $run, with the same app code. Its log names the commit it was built from, which may be earlier."
echo "::notice title=APK handed on::$message"
echo "$message" >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
