#!/usr/bin/env bash
# Self-test of verify-bundle.sh with a real bundle, without any secret.
#
#   test-verify-bundle.sh <unsigned play release bundle built with -PappVersion=0.4.1>
#
# Signs copies of the bundle with a throw-away key made here and with the public debug key of the
# repository, and checks that verify-bundle.sh accepts only the right certificate and version.
set -uo pipefail

here=$(dirname "$0")
unsigned="$1"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
failures=0

keytool -J-Duser.language=en -genkeypair -keystore "$work/test.p12" -storetype PKCS12 -storepass test-only \
  -alias upload -keyalg RSA -keysize 2048 -validity 2 -dname "CN=Throw-away test key" > /dev/null 2>&1
fingerprint() {
  keytool -J-Duser.language=en -list -v -keystore "$1" -storepass "$2" -alias "$3" | grep -E '^\s*SHA256:' | sed -E 's/^\s*SHA256:\s*//'
}
test_fingerprint=$(fingerprint "$work/test.p12" test-only upload)
debug_fingerprint=$(fingerprint app/debug.keystore android androiddebugkey)

cp "$unsigned" "$work/test.aab"
jarsigner -keystore "$work/test.p12" -storepass test-only -sigalg SHA256withRSA -digestalg SHA-256 "$work/test.aab" upload > /dev/null
cp "$unsigned" "$work/debug.aab"
jarsigner -keystore app/debug.keystore -storepass android -sigalg SHA256withRSA -digestalg SHA-256 "$work/debug.aab" androiddebugkey > /dev/null

# expect "<case>" pass|fail <bundle> <version> <expected fingerprint>
expect() {
  local name=$1 want=$2 got
  shift 2
  if bash "$here/verify-bundle.sh" "$@" > "$work/out.txt" 2>&1; then got=pass; else got=fail; fi
  if [[ "$got" == "$want" ]]; then
    echo "ok    $name"
  else
    echo "FAIL  $name: $got, expected $want"
    sed 's/^/      /' "$work/out.txt"
    failures=$((failures + 1))
  fi
}

lower=$(tr '[:upper:]' '[:lower:]' <<< "$test_fingerprint" | tr -d ':')
expect "signed with the expected key"             pass "$work/test.aab" 0.4.1 "$test_fingerprint"
expect "fingerprint without colons, lower case"   pass "$work/test.aab" 0.4.1 "$lower"
expect "unsigned"                                 fail "$unsigned" 0.4.1 "$test_fingerprint"
expect "another certificate expected"             fail "$work/test.aab" 0.4.1 "$debug_fingerprint"
expect "debug key, even when expected"            fail "$work/debug.aab" 0.4.1 "$debug_fingerprint"
expect "other version"                            fail "$work/test.aab" 0.4.2 "$test_fingerprint"
expect "version out of the scheme"                fail "$work/test.aab" 0.100.1 "$test_fingerprint"
expect "no expected fingerprint"                  fail "$work/test.aab" 0.4.1 ""
expect "missing bundle"                           fail "$work/none.aab" 0.4.1 "$test_fingerprint"

if ((failures > 0)); then
  echo "$failures case(s) failed."
  exit 1
fi
echo "All cases passed."
