#!/usr/bin/env bash
# Downloads Google's bundletool, checks it against the pinned SHA-256 and sets BUNDLETOOL_JAR for
# the next steps. Needs BUNDLETOOL_VERSION and BUNDLETOOL_SHA256 (set in the workflows).
set -euo pipefail

: "${BUNDLETOOL_VERSION:?}" "${BUNDLETOOL_SHA256:?}"
jar="$RUNNER_TEMP/bundletool.jar"
curl --fail --silent --show-error --location --output "$jar" \
  "https://github.com/google/bundletool/releases/download/$BUNDLETOOL_VERSION/bundletool-all-$BUNDLETOOL_VERSION.jar"
echo "$BUNDLETOOL_SHA256  $jar" | sha256sum --check --strict
echo "BUNDLETOOL_JAR=$jar" >> "$GITHUB_ENV"
