#!/usr/bin/env bash
# Says which jobs of ci.yml a pull request can affect (issue #156). Reads the changed paths, one
# per line, on standard input (git diff --name-only --no-renames: a renamed file comes as its old
# and its new path) and prints one line per job for $GITHUB_OUTPUT:
#
#   unit=true|false     Unit tests (:core:test)
#   build=true|false    Build and lint app
#   e2e=true|false      the end-to-end shards
#
# The rules are an allow-list: a job is skipped only when every path is known not to affect it.
# Any other path, a new top-level folder, a Gradle file, this script or ci.yml, runs everything.
# No paths at all also runs everything. The cases are in .github/ci/test.sh.
set -euo pipefail

# Paths that affect no build and no test of ci.yml: documentation, the project site and the store
# listing (each with its own workflow), and the files of the other workflows.
outside_the_build() {
  local path=$1
  case "$path" in
    docs/* | site/* | fastlane/*) return 0 ;;
    .github/ISSUE_TEMPLATE/* | .github/dependabot.yml) return 0 ;;
    .github/site/* | .github/store/* | .github/release/* | .releaserc.json) return 0 ;;
    .github/workflows/site.yml | .github/workflows/store.yml | .github/workflows/pr-title.yml) return 0 ;;
    .github/workflows/release.yml | .github/workflows/nightly.yml) return 0 ;;
    # The store screenshots (issue #161): their workflow runs by hand, with a test camera of its
    # own in e2e/store/. Their test class in the app is app code like any other.
    .github/workflows/store-screenshots.yml | e2e/store/*) return 0 ;;
    # The Play workflows run by hand only; their scripts are checked by play-tests.yml.
    .github/play/* | .github/workflows/play-*.yml) return 0 ;;
    LICENSE) return 0 ;;
  esac
  # Markdown only where it is known to be text for people: at the top, and directly in e2e/ and
  # .github/. In a module, or in a folder this list does not know, it could end up in the app.
  # (In a case pattern, * also matches a slash, hence the check for one.)
  local dir=${path%/*} name=${path##*/}
  [[ "$path" != */* ]] && dir=.
  case "$dir" in
    . | e2e | .github) [[ "$name" == *.md ]] && return 0 ;;
  esac
  return 1
}

# Whether one path can affect one job.
affects() {
  local job=$1 path=$2
  outside_the_build "$path" && return 1
  case "$job" in
    # :core:test builds and tests core only. The app's code and the emulator scripts are not in it.
    unit)
      case "$path" in app/* | e2e/*) return 1 ;; esac ;;
    # The app is built from app and core/src/main; the unit tests of core and the emulator
    # scripts are not part of it.
    build)
      case "$path" in core/src/test/* | e2e/*) return 1 ;; esac ;;
    # The emulator tests run the app, not the unit tests of core.
    e2e)
      case "$path" in core/src/test/*) return 1 ;; esac ;;
  esac
  return 0
}

paths=()
while IFS= read -r line || [[ -n "$line" ]]; do
  line=${line%$'\r'}
  [[ -n "$line" ]] && paths+=("$line")
done

for job in unit build e2e; do
  result=false
  if ((${#paths[@]} == 0)); then
    result=true
  else
    for path in "${paths[@]}"; do
      if affects "$job" "$path"; then
        result=true
        break
      fi
    done
  fi
  echo "$job=$result"
done
