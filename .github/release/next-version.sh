#!/usr/bin/env bash
# Works out the version the release logic (semantic-release, spec R1) would give the commit that is
# checked out, without publishing anything, and writes version=<x.y.z> to $GITHUB_OUTPUT; nothing
# when no release is due. Used by the dry run of release.yml and by play-bundle.yml.
#
# Needs: the full history with tags, HEAD on a local branch named release-dry-run, and
# semantic-release installed (npm ci --prefix .github/release). $SEMANTIC_RELEASE may point to
# that installation when it is not in the checked-out folder.
#
# Without a release tag semantic-release would start at 1.0.0, so a local tag v0.0.0 on the first
# commit stands in for the base tag of docs/releasing.md; it is never pushed. A dry run still
# checks that it may push: it pushes to a local bare copy of the repository instead, without the
# GitHub plugin, which would need write access.
set -euo pipefail

here=$(dirname "$0")
semantic_release=${SEMANTIC_RELEASE:-.github/release/node_modules/.bin/semantic-release}

if [[ -z "$(bash "$here/last-tag.sh")" ]]; then
  git tag v0.0.0 "$(git rev-list --max-parents=0 HEAD | tail -n 1)"
  echo "::notice title=No release tag yet::The dry run uses a local v0.0.0 on the first commit. A real release needs the base tag from docs/releasing.md."
fi

rm -rf "$RUNNER_TEMP/origin.git" build/next-release-version
git clone --quiet --bare . "$RUNNER_TEMP/origin.git"
jq '.plugins |= map(select((if type == "array" then .[0] else . end) != "@semantic-release/github"))' \
  .releaserc.json > "$RUNNER_TEMP/releaserc.json"
cp "$RUNNER_TEMP/releaserc.json" .releaserc.json
trap 'git checkout -- .releaserc.json' EXIT
env -u GITHUB_ACTIONS "$semantic_release" \
  --dry-run --no-ci --branches release-dry-run --repository-url "file://$RUNNER_TEMP/origin.git"

if [[ -f build/next-release-version ]]; then
  echo "version=$(cat build/next-release-version)" >> "$GITHUB_OUTPUT"
else
  echo "::notice title=No release due::No feat, fix, perf or breaking change since the last release tag."
fi
