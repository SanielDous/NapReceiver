#!/usr/bin/env bash
# Prints the versionCode of a version (spec R3): major * 10000 + minor * 100 + patch, so
# 1.4.2 -> 10402. Refuses, with exit code 1, anything that is no version like 1.4.2 and a minor or
# patch of 100 or more, which would not keep the code growing.
#
#   version-code.sh <version>
#
# The same rule lives in app/build.gradle.kts and in version_code() of .github/play/play.py; the
# release checks verify-apk.sh and .github/play/verify-bundle.sh use this script.
# .github/release/test-scripts.sh checks that all of them agree, and with the examples of the docs.
set -euo pipefail

version=${1-}
if [[ ! "$version" =~ ^(0|[1-9][0-9]*)\.(0|[1-9][0-9]?)\.(0|[1-9][0-9]?)$ ]]; then
  echo "'$version' is not a version like 1.4.2 with minor and patch below 100" >&2
  exit 1
fi
echo $((BASH_REMATCH[1] * 10000 + BASH_REMATCH[2] * 100 + BASH_REMATCH[3]))
