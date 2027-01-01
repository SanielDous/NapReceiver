#!/usr/bin/env bash
# Builds the release build of the play variant for the emulator tests (issue #417). R8 shrinks and
# renames it, so a test APK that uses the app's classes would not find them. Three builds in a row:
#
#   1. without R8: the app and its test APK, every name as in the source;
#   2. the app exactly as it ships, by app/proguard-rules.pro alone: <out>/shipped.apk;
#   3. the app that the instrumented tests run in: R8 with the same settings, and on top a keep rule
#      for each class and member the test APK uses, which R8's own TraceReferences lists from
#      build 1 (<out>/test-keep-rules.pro). Everything else is shrunk, optimised and renamed as
#      in the shipped app.
#
# So a test of the suite that passes in build 3 says nothing about code that only the rules of the
# tests keep. What proves the shipped APK itself, from outside and without a test APK, is the case
# update-to-minified of e2e/big-run/lifecycle.sh.
#
# Usage: release-tests.sh <out> [Gradle argument ...]
# Leaves <out>/shipped.apk, <out>/shipped-mapping.txt, <out>/plain.apk, <out>/plain-test.apk and
# <out>/test-keep-rules.pro, and build 3 in app/build, its names in <out>/tests-mapping.txt. The Gradle arguments a later
# connectedPlayReleaseAndroidTest needs are the same ones plus those in <out>/gradle-args.
# With RELEASE_TESTS_INSTRUMENTED=false it stops after build 2.
# With RELEASE_TESTS_DEBUGGABLE=true build 3 is debuggable by its manifest alone, so that the app's
# switches for tests work in it (block 10 of the big run; the wedge and the alarm tone in block 9).
# With RELEASE_FAULT=<file> builds 2 and 3 get rules that break them on purpose (counter-proof of the
# big run).
set -euo pipefail

out=$1
shift
mkdir -p "$out"
out=$(cd "$out" && pwd)
apks=app/build/outputs/apk

gradle() {
  local attempt
  for attempt in 1 2 3; do
    if ./gradlew "$@" --init-script e2e/release-smoke.gradle 2>&1 | tee "$out/gradle.log"; then return 0; fi
    if ! grep -q 'status code 429' "$out/gradle.log" || [[ $attempt == 3 ]]; then return 1; fi
    echo "::warning::Maven Central answered 429 Too Many Requests; trying again in $((attempt * 60)) s."
    sleep $((attempt * 60))
  done
}

the_apk() { # the_apk <folder> <target>
  local found=("$1"/*.apk)
  [[ ${#found[@]} == 1 && -f "${found[0]}" ]] || { echo "::error::Expected one APK in $1, found: ${found[*]}"; exit 1; }
  cp "${found[0]}" "$2"
}

echo "::group::1. Without R8"
gradle :app:assemblePlayRelease :app:assemblePlayReleaseAndroidTest -PreleaseWithoutR8=true "$@"
the_apk "$apks/play/release" "$out/plain.apk"
the_apk "$apks/androidTest/play/release" "$out/plain-test.apk"
echo "::endgroup::"

echo "::group::2. As it ships"
fault=()
if [[ -n "${RELEASE_FAULT:-}" ]]; then fault=("-PreleaseFault=$RELEASE_FAULT"); fi
gradle :app:assemblePlayRelease "${fault[@]}" "$@"
the_apk "$apks/play/release" "$out/shipped.apk"
cp app/build/outputs/mapping/playRelease/mapping.txt "$out/shipped-mapping.txt"
echo "::endgroup::"
python3 -I .github/release/check_mapping.py "$out/shipped.apk" "$out/shipped-mapping.txt"
python3 -I .github/release/check_access.py "$out/shipped.apk"
python3 -I .github/release/check_resources.py "$out/shipped.apk" --dump "$out/shipped-resources.txt"
bash .github/ci/package-size.sh "play APK without R8=$out/plain.apk" "play APK as it ships=$out/shipped.apk" |
  tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"
[[ "${RELEASE_TESTS_INSTRUMENTED:-true}" == true ]] || exit 0

echo "::group::3. With rules for what the tests use"
gradle :app:traceTestReferences -PreleaseWithoutR8=true "-PtraceTest=$out/plain-test.apk" \
  "-PtraceOut=$out/test-keep-rules.pro" "$@"
# As in app/proguard-rules.pro: what is kept may become public. Without this, code that R8 moves to
# another package loses its access to a kept class that is visible only in its own (the app then
# crashed at its start, run 53002686932).
sed -i 's/^-keep /-keep,allowaccessmodification /' "$out/test-keep-rules.pro"
arguments=("-PreleaseTestKeepRules=$out/test-keep-rules.pro" "${fault[@]}")
if [[ "${RELEASE_TESTS_DEBUGGABLE:-}" == true ]]; then arguments+=(-PreleaseTestDebuggable=true); fi
# A later build without one of them would make another app.
echo "${arguments[*]}" > "$out/gradle-args"
gradle :app:assemblePlayRelease :app:assemblePlayReleaseAndroidTest :app:resolveTestPlatform \
  "${arguments[@]}" "$@"
echo "::endgroup::"
cp app/build/outputs/mapping/playRelease/mapping.txt "$out/tests-mapping.txt"
python3 -I .github/release/check_access.py "$apks/play/release/"*.apk
echo "Rules for the tests: $(grep -c '^-keep' "$out/test-keep-rules.pro")"
