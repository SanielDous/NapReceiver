#!/usr/bin/env bash
# Checks the App Bundle of the play variant before it may leave the runner (spec R6).
#
#   verify-bundle.sh <bundle.aab> <version> <expected SHA-256 of the upload certificate>
#
# - package name io.github.sanieldous.napreceiver (no .debug suffix),
# - versionName and versionCode match the version (spec R3: 1.4.2 -> 10402),
# - not debuggable,
# - permissions, exported components, start-up initializers and backup rules as the spec has them
#   (N4, N5, S7; check_manifest.py),
# - built with R8, with the mapping file of this very code inside, which Google Play needs to show
#   real names in crash reports (issue #417, spec R11; ../release/check_mapping.py),
# - signed (JAR signature, as Gradle signs bundles), every entry, by exactly one signer,
# - that signer's certificate has the expected SHA-256 fingerprint (the variable
#   PLAY_UPLOAD_CERT_SHA256) and is not a debug certificate.
#
# Needs java, jarsigner, keytool and python3 on the PATH and bundletool as $BUNDLETOOL_JAR.
# The cases are in .github/play/test-verify-bundle.sh.
set -euo pipefail

aab="$1"
version="$2"
expected="$3"
package=io.github.sanieldous.napreceiver
: "${BUNDLETOOL_JAR:?BUNDLETOOL_JAR is not set}"

fail() {
  echo "::error::$aab: $*"
  exit 1
}

[[ -f "$aab" ]] || fail "no such file"
expected_code=$(bash "$(dirname "$0")/../release/version-code.sh" "$version" 2> /dev/null) ||
  fail "'$version' is not a version like 1.4.2 with minor and patch below 100"
expected_fingerprint=$(tr -d ': \t\r\n' <<< "$expected" | tr '[:lower:]' '[:upper:]')
[[ "$expected_fingerprint" =~ ^[0-9A-F]{64}$ ]] || fail "the expected fingerprint (PLAY_UPLOAD_CERT_SHA256) is not a SHA-256 fingerprint"

# The manifest of the base module, as bundletool reads it.
attribute() {
  java -jar "$BUNDLETOOL_JAR" dump manifest --bundle="$aab" --xpath="$1" | tr -d '\r\n'
}
manifest=$(java -jar "$BUNDLETOOL_JAR" dump manifest --bundle="$aab") || fail "bundletool cannot read the manifest"
got_package=$(attribute /manifest/@package)
got_code=$(attribute /manifest/@android:versionCode)
got_name=$(attribute /manifest/@android:versionName)
echo "Manifest: package=$got_package versionCode=$got_code versionName=$got_name"
[[ "$got_package" == "$package" ]] || fail "package is '$got_package', expected $package"
[[ "$got_code" == "$expected_code" ]] || fail "versionCode is '$got_code', expected $expected_code"
[[ "$got_name" == "$version" ]] || fail "versionName is '$got_name', expected $version"
if grep -Eq 'android:debuggable="(true|-1)"' <<< "$manifest"; then
  fail "the bundle is debuggable"
fi
manifest_file=$(mktemp)
trap 'rm -f "$manifest_file"' EXIT
printf '%s\n' "$manifest" > "$manifest_file"
differences=$(python3 -I "$(dirname "$0")/check_manifest.py" "$manifest_file") ||
  fail "the manifest differs from the spec: $(tr '\n' ';' <<< "$differences")"
echo "Manifest: permissions, exported components, initializers and backup rules as in the spec."

python3 -I "$(dirname "$0")/../release/check_mapping.py" "$aab" || fail "no usable mapping file of R8 (see above)"

# The signature. jarsigner -verify fails on a broken signature; an unsigned bundle passes it with
# "jar is unsigned", so the output is checked as well.
verification=$(jarsigner -J-Duser.language=en -verify "$aab" 2>&1) || fail "the signature does not verify: $verification"
grep -q '^jar verified\.' <<< "$verification" || fail "the bundle is not signed"
if grep -qi 'unsigned entries' <<< "$verification"; then
  fail "the bundle contains unsigned entries"
fi
certificates=$(keytool -J-Duser.language=en -printcert -jarfile "$aab" 2>&1) || fail "keytool cannot read the signer: $certificates"
signers=$(grep -c '^Signer #' <<< "$certificates" || true)
(( signers == 1 )) || fail "expected exactly one signer, found $signers"
if grep -q 'CN=Android Debug' <<< "$certificates"; then
  fail "the bundle is signed with a debug key"
fi
got_fingerprint=$(grep -E '^\s*SHA256:' <<< "$certificates" | head -n 1 | sed -E 's/^\s*SHA256:\s*//' | tr -d ': \r' | tr '[:lower:]' '[:upper:]')
grep -E '^(Owner|Issuer):' <<< "$certificates" | head -n 2
echo "Signer SHA-256: $got_fingerprint"
[[ "$got_fingerprint" == "$expected_fingerprint" ]] || fail "signed with the certificate $got_fingerprint, expected $expected_fingerprint (PLAY_UPLOAD_CERT_SHA256)"

echo "Bundle checked: $package $version ($expected_code), signed with the expected upload certificate."
