#!/usr/bin/env bash
# Self-test of verify-bundle.sh with real bundles, without any secret.
#
#   test-verify-bundle.sh <good.aab> <debuggable.aab> <other-package.aab>
#
# From the good one it makes two more: without the mapping file of R8, and with one of another code
# (the same file with another id; R8 gives the same code the same id, so the other two bundles here
# cannot serve for it: the one with another package name has the very same mapping file).
# All three are unsigned play release bundles built with -PappVersion=0.4.1; the second and third
# with test-bundle-variant.gradle, so that each is wrong in exactly one way. This script signs
# copies with a throw-away key made here and with the public debug key of the repository, and
# checks that verify-bundle.sh accepts only the right bundle, certificate and version.
set -uo pipefail

here=$(dirname "$0")
unsigned="$1"
debuggable="$2"
other_package="$3"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
failures=0

new_key() {
  keytool -J-Duser.language=en -genkeypair -keystore "$work/$1.p12" -storetype PKCS12 -storepass test-only \
    -alias "$1" -keyalg RSA -keysize 2048 -validity 2 -dname "CN=Throw-away test key $1" > /dev/null 2>&1
}
fingerprint() {
  keytool -J-Duser.language=en -list -v -keystore "$1" -storepass "$2" -alias "$3" | grep -E '^\s*SHA256:' | sed -E 's/^\s*SHA256:\s*//'
}
sign() { # sign <bundle> <key name>
  jarsigner -keystore "$work/$2.p12" -storepass test-only -sigalg SHA256withRSA -digestalg SHA-256 "$1" "$2" > /dev/null
}
new_key upload
new_key second
test_fingerprint=$(fingerprint "$work/upload.p12" test-only upload)
debug_fingerprint=$(fingerprint app/debug.keystore android androiddebugkey)

cp "$unsigned" "$work/test.aab" && sign "$work/test.aab" upload
cp "$unsigned" "$work/debug.aab"
jarsigner -keystore app/debug.keystore -storepass android -sigalg SHA256withRSA -digestalg SHA-256 "$work/debug.aab" androiddebugkey > /dev/null
cp "$debuggable" "$work/debuggable.aab" && sign "$work/debuggable.aab" upload
cp "$other_package" "$work/package.aab" && sign "$work/package.aab" upload
cp "$work/test.aab" "$work/two-signers.aab" && sign "$work/two-signers.aab" second
# Issue #417: a bundle without the mapping file of its code.
python3 -I - "$unsigned" "$work/no-mapping.aab" "$work/other-mapping.aab" <<'EOF'
import re, sys, zipfile
good, without, wrong = sys.argv[1:]
name = "BUNDLE-METADATA/com.android.tools.build.obfuscation/proguard.map"
foreign, changed = re.subn(rb"(?m)^(# pg_map_id: ).*$", rb"\g<1>" + b"0" * 64, zipfile.ZipFile(good).read(name))
assert changed == 1
with zipfile.ZipFile(good) as source, zipfile.ZipFile(without, "w") as a, zipfile.ZipFile(wrong, "w") as b:
    for entry in source.infolist():
        data = source.read(entry)
        if entry.filename != name:
            a.writestr(entry, data)
        b.writestr(entry, foreign if entry.filename == name else data)
EOF
sign "$work/no-mapping.aab" upload
sign "$work/other-mapping.aab" upload
# A file added after signing: covered by no signature.
cp "$work/test.aab" "$work/added.aab"
python3 -I -c 'import sys, zipfile; zipfile.ZipFile(sys.argv[1], "a").writestr("base/assets/added.txt", "not signed")' "$work/added.aab"

# expect "<case>" pass|fail <bundle> <version> <expected fingerprint>
expect() {
  local name=$1 want=$2 got
  shift 2
  if bash "$here/verify-bundle.sh" "$@" > "$work/out.txt" 2>&1; then got=pass; else got=fail; fi
  if [[ "$got" == "$want" ]]; then
    echo "ok    $name ($(grep -m 1 '::error::' "$work/out.txt" | sed 's/^::error:://' || true))"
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
expect "debuggable"                               fail "$work/debuggable.aab" 0.4.1 "$test_fingerprint"
expect "other package name"                       fail "$work/package.aab" 0.4.1 "$test_fingerprint"
expect "without the mapping file of R8"           fail "$work/no-mapping.aab" 0.4.1 "$test_fingerprint"
expect "with the mapping file of another build"   fail "$work/other-mapping.aab" 0.4.1 "$test_fingerprint"
expect "two signers"                              fail "$work/two-signers.aab" 0.4.1 "$test_fingerprint"
expect "entry added after signing"                fail "$work/added.aab" 0.4.1 "$test_fingerprint"
expect "other version"                            fail "$work/test.aab" 0.4.2 "$test_fingerprint"
expect "version out of the scheme"                fail "$work/test.aab" 0.100.1 "$test_fingerprint"
expect "no expected fingerprint"                  fail "$work/test.aab" 0.4.1 ""
expect "missing bundle"                           fail "$work/none.aab" 0.4.1 "$test_fingerprint"

if ((failures > 0)); then
  echo "$failures case(s) failed."
  exit 1
fi
echo "All cases passed."
