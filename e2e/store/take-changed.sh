#!/usr/bin/env bash
# Takes the store screenshots of a run into the metadata folder, but only those whose pixels
# changed (issue #161): a picture encoded anew with the same content is no change, so that a run
# without a change in the app proposes nothing. Usage: take-changed.sh <shots> <metadata folder>
#
# <shots> holds <language>/images/phoneScreenshots/<n>.png, as the artifacts of the workflow Store
# screenshots. A picture the run did not take again is removed, in the languages it took. Writes
# changed=true|false to $GITHUB_OUTPUT and a list of the changed pictures to
# $RUNNER_TEMP/changed.md.
set -euo pipefail

shots=$1
metadata=$2
here=$(dirname "$0")
list=${RUNNER_TEMP:-/tmp}/changed.md
: > "$list"
changed=false
raw="https://raw.githubusercontent.com/${GITHUB_REPOSITORY:-SanielDous/NapReceiver}/store/screenshots"

note() {
  if [[ -f "$2" ]]; then
    echo "- $1: \`$2\` ([picture]($raw/$2))" >> "$list"
  else
    echo "- $1: \`$2\`" >> "$list"
  fi
  echo "$1: $2"
  changed=true
}

for folder in "$shots"/*/images/phoneScreenshots; do
  language=$(basename "$(dirname "$(dirname "$folder")")")
  target=$metadata/$language/images/phoneScreenshots
  mkdir -p "$target"
  for picture in "$folder"/*.png; do
    name=$(basename "$picture")
    if [[ ! -f "$target/$name" ]]; then
      cp "$picture" "$target/$name"
      note new "$target/$name"
      continue
    fi
    status=0
    python3 -I "$here/../../.github/store/check_images.py" changed "$target/$name" "$picture" || status=$?
    case $status in
      0) ;;
      10)
        cp "$picture" "$target/$name"
        note changed "$target/$name"
        ;;
      *)
        echo "::error::Could not compare $target/$name with the new picture."
        exit 1
        ;;
    esac
  done
  for old in "$target"/*; do
    [[ -e "$old" ]] || continue
    if [[ ! -f "$folder/$(basename "$old")" ]]; then
      rm "$old"
      note removed "$old"
    fi
  done
done

python3 -I "$here/../../.github/store/check_images.py" check "$metadata"
echo "changed=$changed" >> "${GITHUB_OUTPUT:-/dev/null}"
echo "Pictures changed: $changed"
