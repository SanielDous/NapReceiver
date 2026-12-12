#!/usr/bin/env bash
# Prints the newest release tag (vX.Y.Z) in the history of HEAD, or nothing.
#
# Only strict semantic versions count, as for semantic-release: a tag such as v1test is ignored by
# semantic-release, so counting it here would let the first release become 1.0.0.
set -euo pipefail

git tag --list 'v*' --merged HEAD | grep -E '^v(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$' | sort -V | tail -n 1 || true
