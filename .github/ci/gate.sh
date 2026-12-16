#!/usr/bin/env bash
# The verdict of the required check "End-to-end tests" in ci.yml (issue #156).
#
# Usage: gate.sh <changes result> <job name> <job result> <job needed> [<job name> <result> <needed> ...]
#
# Results are those of needs.<job>.result: success, failure, cancelled or skipped. "needed" is the
# output of changes.sh for the job (true, false, or empty when the sorting did not finish).
# Passes only when the sorting of the changed files succeeded and every job either succeeded or
# was skipped because the changes cannot affect it. A failed or cancelled job always fails the
# gate, and so does a job that was skipped although it was needed.
set -uo pipefail

changes=$1
shift
ok=true

if [[ "$changes" != success ]]; then
  echo "::error::Sorting the changed files ended with '$changes'. All jobs ran to be safe; fix the job 'Changed files'."
  ok=false
fi

while (($# >= 3)); do
  name=$1 result=$2 needed=$3
  shift 3
  if [[ "$result" == success ]]; then
    echo "$name: passed."
  elif [[ "$result" == skipped && "$needed" == false && "$changes" == success ]]; then
    echo "$name: skipped, the changes of this pull request cannot affect it."
  else
    echo "::error::$name: $result (needed: ${needed:-unknown})."
    ok=false
  fi
done

if (($# != 0)); then
  echo "::error::gate.sh: incomplete arguments: $*" >&2
  exit 2
fi

[[ "$ok" == true ]]
