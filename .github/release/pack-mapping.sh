#!/usr/bin/env bash
# Packs the mapping files of a release for the GitHub release (issue #417, spec R4 and R11).
#
#   pack-mapping.sh <version> <folder>
#
# <folder> holds the files as the build job left them. Leaves exactly NapReceiver-<version>-foss-mapping.txt.gz
# and NapReceiver-<version>-play-mapping.txt.gz there (77 MB of text each become a few) and fails if one is
# missing, is not from R8, or if anything else lies there: a GitHub release never carries an app file.
set -euo pipefail

version=$1
cd "$2"

for variant in foss play; do
  file="NapReceiver-$version-$variant-mapping.txt"
  if [[ ! -s "$file" ]] || ! head -n 50 "$file" | grep -q '^# pg_map_id: '; then
    echo "::error::$file is missing or is no mapping file of R8; nothing is released without it (spec R11)."
    exit 1
  fi
  gzip -9 -n -f "$file"
done
others=$(find . -mindepth 1 ! -name "NapReceiver-$version-foss-mapping.txt.gz" ! -name "NapReceiver-$version-play-mapping.txt.gz")
if [[ -n "$others" ]]; then
  echo "::error::Only the two mapping files may go to the GitHub release, but there is also: $others"
  exit 1
fi
ls -l
