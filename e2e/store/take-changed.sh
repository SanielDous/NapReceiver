#!/usr/bin/env bash
# Takes the store screenshots of a run into the metadata folder, but only those whose pixels
# changed (issue #161): a picture encoded anew with the same content is no change, so that a run
# without a change in the app proposes nothing. Usage: take-changed.sh <shots> <metadata folder>
#
# <shots> holds <language>/images/<device folder>/<n>.png, as the artifacts of the workflow Store
# screenshots, with the device folders phoneScreenshots and tenInchScreenshots. A picture the run
# did not take again is removed, in the languages and devices it took. Writes
# changed=true|false to $GITHUB_OUTPUT and a list of the changed pictures to
# $RUNNER_TEMP/changed.md.
#
# The artifacts are data from another job, so nothing in them is trusted: the tree may hold the
# fixed languages, their fixed folders and pictures named 1.png to 8.png, regular files of at most 8 MB
# (Play's limit), and nothing else. They pass Play's rules (check_images.py check) before any of
# them is decoded for a comparison, and only the fixed names, never a name from the artifact, get
# into the list.
set -euo pipefail

shots=$1
metadata=$2
here=$(dirname "$0")
images="$here/../../.github/store/check_images.py"
languages=(de-DE en-US)
devices=(phoneScreenshots tenInchScreenshots)
max_bytes=$((8 * 1024 * 1024))
list=${RUNNER_TEMP:-/tmp}/changed.md
: > "$list"
changed=false
raw="https://raw.githubusercontent.com/${GITHUB_REPOSITORY:-SanielDous/NapReceiver}/store/screenshots"

fail() {
  echo "::error::$1"
  exit 1
}

# Everything below <shots> must be one of these, with nothing else and no symbolic link.
allowed() {
  local language device
  for language in "${languages[@]}"; do
    for device in "${devices[@]}"; do
      case $1 in
        "$language" | "$language/images" | "$language/images/$device") [[ -d "$shots/$1" ]] && return 0 ;;
        "$language/images/$device"/[1-8].png) [[ -f "$shots/$1" ]] && return 0 ;;
      esac
    done
  done
  return 1
}

[[ -d "$shots" && ! -L "$shots" ]] || fail "The pictures of the run are missing."
while IFS= read -r -d '' entry; do
  relative=${entry#"$shots"/}
  if [[ -L "$entry" ]] || ! allowed "$relative"; then
    fail "The artifacts hold an entry that is not a store picture; nothing is taken."
  fi
  if [[ -f "$entry" ]] && (($(stat -c %s "$entry") > max_bytes)); then
    fail "A picture of the artifacts is larger than 8 MB; nothing is taken."
  fi
done < <(find "$shots" -mindepth 1 -print0)
for language in "${languages[@]}"; do
  for device in "${devices[@]}"; do
    compgen -G "$shots/$language/images/$device/[1-8].png" > /dev/null || fail "The run took no pictures in $language for $device."
  done
done
python3 -I "$images" check "$shots"

note() {
  if [[ -f "$2" ]]; then
    echo "- $1: \`$2\` ([picture]($raw/$2))" >> "$list"
  else
    echo "- $1: \`$2\`" >> "$list"
  fi
  echo "$1: $2"
  changed=true
}

for language in "${languages[@]}"; do
  for device in "${devices[@]}"; do
    folder=$shots/$language/images/$device
    target=$metadata/$language/images/$device
    mkdir -p "$target"
    for n in 1 2 3 4 5 6 7 8; do
      picture=$folder/$n.png
      [[ -f "$picture" ]] || continue
      if [[ ! -f "$target/$n.png" ]]; then
        cp "$picture" "$target/$n.png"
        note new "$target/$n.png"
        continue
      fi
      status=0
      python3 -I "$images" changed "$target/$n.png" "$picture" || status=$?
      case $status in
        0) ;;
        10)
          cp "$picture" "$target/$n.png"
          note changed "$target/$n.png"
          ;;
        *) fail "Could not compare $target/$n.png with the new picture." ;;
      esac
    done
    # Pictures of the repository the run did not take again; their names come from the repository.
    for old in "$target"/*; do
      [[ -e "$old" ]] || continue
      if [[ ! -f "$folder/$(basename "$old")" ]]; then
        rm "$old"
        note removed "$old"
      fi
    done
  done
done

python3 -I "$images" check "$metadata"
echo "changed=$changed" >> "${GITHUB_OUTPUT:-/dev/null}"
echo "Pictures changed: $changed"
