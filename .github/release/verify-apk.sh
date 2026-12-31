#!/usr/bin/env bash
# Checks the release APK that Gradle built and copies it to build/release/ under its release name.
#
#   verify-apk.sh <version> <signed|unsigned>
#
# - versionName and versionCode match the version (spec R3: 1.4.2 -> 10402).
# - it was built with R8, and the mapping file beside it belongs to its code (issue #417, spec R11);
#   that file is copied to build/mapping/NapReceiver-<version>-foss-mapping.txt.
# - no code in it uses a class, method or field it has no access to after R8 (check_access.py).
# - the languages, icons and layouts of the sources are still in it (check_resources.py).
# - signed: the APK carries a valid v2/v3 signature, and it is not the debug key.
# - unsigned: the APK carries no signature at all.
set -euo pipefail

version="$1"
mode="$2"

shopt -s nullglob
apks=(app/build/outputs/apk/foss/release/*.apk)
if (( ${#apks[@]} != 1 )); then
  echo "::error::Expected exactly one foss release APK, found ${#apks[@]}: ${apks[*]:-none}"
  exit 1
fi
apk="${apks[0]}"

build_tools="$ANDROID_HOME/build-tools/$(find "$ANDROID_HOME/build-tools" -mindepth 1 -maxdepth 1 -printf '%f\n' | sort -V | tail -n 1)"

expected_code=$(bash "$(dirname "$0")/version-code.sh" "$version") || {
  echo "::error::Version $version has no versionCode (spec R3)"
  exit 1
}

badging="$("$build_tools/aapt2" dump badging "$apk" | head -n 1)"
echo "$badging"
if [[ "$badging" != *"versionCode='$expected_code' versionName='$version'"* ]]; then
  echo "::error::$apk does not carry versionName $version and versionCode $expected_code"
  exit 1
fi

mkdir -p build/mapping
python3 -I "$(dirname "$0")/check_mapping.py" "$apk" app/build/outputs/mapping/fossRelease/mapping.txt \
  --out "build/mapping/NapReceiver-$version-foss-mapping.txt" || exit 1
python3 -I "$(dirname "$0")/check_access.py" "$apk" || exit 1
python3 -I "$(dirname "$0")/check_resources.py" "$apk" || exit 1

if [[ "$mode" == signed ]]; then
  certs="$("$build_tools/apksigner" verify --verbose --print-certs "$apk")"
  echo "$certs" | grep -E '^(Verified using|Signer #1 certificate DN)'
  if [[ "$certs" == *"CN=Android Debug"* ]]; then
    echo "::error::$apk is signed with a debug key"
    exit 1
  fi
else
  if "$build_tools/apksigner" verify "$apk" > /dev/null 2>&1; then
    echo "::error::$apk is signed although no signing key was given"
    exit 1
  fi
  echo "Unsigned, as expected without the signing secrets."
fi

mkdir -p build/release
target="build/release/NapReceiver-$version-foss.apk"
if [[ "$mode" != signed ]]; then
  target="build/release/NapReceiver-$version-foss-unsigned.apk"
fi
cp "$apk" "$target"
(cd build/release && sha256sum "$(basename "$target")" > "$(basename "$target").sha256")
echo "Ready: $target"
