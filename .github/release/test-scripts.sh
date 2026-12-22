#!/usr/bin/env bash
# Self-test of the release scripts, without secrets, Gradle or GitHub. Run by the job "CI scripts"
# of ci.yml; locally: bash .github/release/test-scripts.sh (PYTHON=python where python3 is missing).
#
# - The versionCode scheme of spec R3 agrees in version-code.sh (used by verify-apk.sh and
#   .github/play/verify-bundle.sh), in version_code() of .github/play/play.py and in the examples
#   of docs/releasing.md and docs/Spezifikation.md. app/build.gradle.kts is checked by the job
#   "Release build smoke" of ci.yml, which builds with -PappVersion=0.99.99 and with 0.100.0.
# - last-tag.sh picks the newest strict release tag in the history of HEAD.
# - package-lock.json still replaces the npm CLI by the empty stub unused-npm.
set -uo pipefail

here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../.." && pwd)
python=${PYTHON:-python3}
failures=0

check() { # check <what> <expected> <got>
  if [[ "$2" == "$3" ]]; then
    echo "ok   $1"
  else
    echo "FAIL $1: expected '$2', got '$3'"
    failures=$((failures + 1))
  fi
}

# versionCode by play.py, or "refused".
play_code() {
  "$python" -I -B -c '
import sys
sys.path.insert(0, sys.argv[1])
import play
try:
    print(play.version_code(sys.argv[2]))
except play.Refusal:
    print("refused")
' "$root/.github/play" "$1" | tr -d '\r'
}

shell_code() {
  bash "$here/version-code.sh" "$1" 2> /dev/null || echo refused
}

# version and versionCode; "refused" where the scheme has no code for it.
table=(
  0.0.1:1
  0.1.0:100
  0.4.1:401
  0.9.9:909
  0.10.0:1000
  0.11.1:1101
  0.99.99:9999
  1.0.0:10000
  1.4.2:10402
  12.3.4:120304
  0.100.0:refused
  0.0.100:refused
  1.2:refused
  v1.2.3:refused
  1.2.3-rc.1:refused
  01.2.3:refused
  "":refused
)
for row in "${table[@]}"; do
  version=${row%:*} code=${row##*:}
  check "version-code.sh $version" "$code" "$(shell_code "$version")"
  check "play.py $version" "$code" "$(play_code "$version")"
done

# Every "x.y.z → code" in the docs, and at least the examples that are there today. A version on
# the right ("0.10.0 → 0.11.0") is a step between versions, no code.
examples=$(grep -ohE '[0-9]+\.[0-9]+\.[0-9]+ → [0-9]+(\.[0-9])?' "$root/docs/releasing.md" "$root/docs/Spezifikation.md" |
  grep -vE '\.[0-9]$' | sed -E 's/^([0-9.]+) → ([0-9]+)$/\1:\2/' | sort -u)
check "the docs give examples" true "$(grep -qx '1.4.2:10402' <<< "$examples" && grep -qx '0.4.1:401' <<< "$examples" && echo true)"
while IFS=: read -r version code; do
  [[ -n "$version" ]] && check "docs: $version → $code" "$code" "$(shell_code "$version")"
done <<< "$examples"

# The npm CLI of the unused npm plugin stays replaced by the empty stub (docs/releasing.md, "The
# tooling has no npm CLI inside"): a regenerated lockfile that brings npm back would install its
# 147 bundled packages and their Dependabot alerts again.
stub=$("$python" -I -B -c '
import json, sys
lock = json.load(open(sys.argv[1], encoding="utf-8"))["packages"]
npm = lock.get("node_modules/npm", {})
bundled = [k for k in lock if k.startswith("node_modules/npm/")]
print("stub" if npm.get("link") and npm.get("resolved") == "unused-npm" and not bundled else "npm is back")
' "$here/package-lock.json" | tr -d '\r')
check "package-lock.json keeps the npm stub" stub "$stub"

# last-tag.sh in a throw-away repository.
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
git_in() { git -C "$work" -c user.name=test -c user.email=test@example.invalid -c commit.gpgsign=false -c tag.gpgsign=false "$@"; }
last_tag() { (cd "$work" && bash "$here/last-tag.sh") | tr -d '\r'; }
git_in init --quiet -b main
git_in commit --quiet --allow-empty -m first
check "last-tag.sh without tags" "" "$(last_tag)"
git_in tag v1test
git_in tag v2.0
git_in tag release-3.0.0
check "last-tag.sh ignores tags that are no release" "" "$(last_tag)"
git_in tag v0.9.0
git_in commit --quiet --allow-empty -m second
git_in tag v0.10.0
git_in tag v0.11.0-rc.1
git_in tag v01.0.0
git_in tag v1.0.0x
check "last-tag.sh sorts by version, not by text" v0.10.0 "$(last_tag)"
git_in switch --quiet -c side
git_in commit --quiet --allow-empty -m side
git_in tag v0.12.0
git_in switch --quiet main
check "last-tag.sh ignores a tag outside the history of HEAD" v0.10.0 "$(last_tag)"
git_in commit --quiet --allow-empty -m third
git_in tag v0.10.10
check "last-tag.sh takes 0.10.10 over 0.10.0" v0.10.10 "$(last_tag)"

if ((failures > 0)); then
  echo "$failures check(s) failed."
  exit 1
fi
echo "All release script checks passed."
