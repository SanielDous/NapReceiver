#!/usr/bin/env bash
# Keeps ONE issue about the nightly end-to-end tests (nightly.yml), so that a red night is seen
# without a new issue each night:
#
#   failure: opens the issue "Nightly tests failing" with the summary of the night, or, while it
#            is open, adds the summary of the next red night to it as a comment.
#   success: closes that issue, with a comment naming the green run.
#
# Usage: nightly-issue.sh failure|success <summary file> <run URL> [--dry-run]
# Needs gh with GH_TOKEN and GH_REPO. --dry-run reads the issues but only prints what it would
# write; the runs of the pull request that changes the nightly use it. The big run
# (big-run.yml) keeps its own issue with the same script: ISSUE_TITLE, ISSUE_LABEL and ISSUE_WHAT
# name it.
set -euo pipefail

title=${ISSUE_TITLE:-Nightly tests failing}
label=${ISSUE_LABEL:-nightly}
what=${ISSUE_WHAT:-The nightly end-to-end tests}
result=$1
summary=$2
run_url=$3
dry_run=${4:-}

write() {
  if [[ "$dry_run" == --dry-run ]]; then
    echo "dry run, would call: gh $*"
  else
    gh "$@"
  fi
}

# The issue body has a limit of 65536 characters; the summary of a very red night may be longer.
body=$(mktemp)
{
  echo "$what failed in $run_url (spec section 13.4)."
  echo
  head -c 60000 "$summary"
} > "$body"

# Exact title, open, with the label: --search matches words, so the title is compared again.
number=$(gh issue list --state open --label "$label" --search "in:title \"$title\"" \
  --json number,title --jq "map(select(.title == \"$title\")) | .[0].number // empty")

case "$result" in
  failure)
    if [[ -n "$number" ]]; then
      echo "Issue #$number is open; adding this run to it."
      write issue comment "$number" --body-file "$body"
    else
      echo "Opening the issue \"$title\"."
      write label create "$label" --color BFD4F2 \
        --description "Failures of ${what,}" --force
      write issue create --title "$title" --label "$label" --body-file "$body"
    fi
    ;;
  success)
    if [[ -n "$number" ]]; then
      echo "The run was green; closing issue #$number."
      write issue close "$number" --comment "$what passed again in $run_url."
    else
      echo "The run was green and no issue is open."
    fi
    ;;
  *)
    echo "usage: $0 failure|success <summary file> <run URL> [--dry-run]" >&2
    exit 2
    ;;
esac
