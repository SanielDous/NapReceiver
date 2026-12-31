#!/usr/bin/env bash
# The counter-proof of the big run builds debug builds that are broken on purpose (Faults.kt). This
# check proves that such a switch cannot reach users:
#
#   check-no-faults.sh release <apk> ...    each APK carries no fault: no "counterproof:" in its code,
#                                           while a line of the app's own log is found there (so the
#                                           search reads the code at all)
#   check-no-faults.sh fault <fault>        the debug build of a counter-proof job was built with its
#                                           fault (its generated BuildConfig names it)
#
# The fault names reach a build only through BuildConfig.FAULT of a debug build ("counterproof:<name>")
# and the debug Faults.kt that compares with them; the release build has neither.
set -euo pipefail

strings_of() {
  unzip -p "$1" 'classes*.dex' | strings -n 6
}

case "${1:-}" in
  release)
    shift
    [[ $# -gt 0 ]] || { echo "::error::No APK given."; exit 1; }
    for apk in "$@"; do
      text=$(strings_of "$apk")
      grep -q 'reconnect attempt ' <<< "$text" || {
        echo "::error::The search found no line of the app's log in $apk; it cannot prove anything."
        exit 1
      }
      if found=$(grep -o 'counterproof:[a-z-]*' <<< "$text" | sort -u) && [[ -n "$found" ]]; then
        echo "::error::The release build $apk carries switches of the counter-proof: $found"
        exit 1
      fi
      echo "No switch of the counter-proof in $apk."
    done
    ;;
  fault)
    fault=$2
    # Every debug build holds the names (in Faults.kt); only BuildConfig says which one is on.
    config=$(find app/build/generated -name BuildConfig.java | grep -i 'foss' | grep -i 'debug' | grep -iv 'androidtest' | head -n 1 || true)
    [[ -n "$config" ]] || { echo "::error::No BuildConfig.java of the foss debug build found."; exit 1; }
    grep -q "FAULT = \"counterproof:$fault\"" "$config" || {
      echo "::error::The debug build was not built with the fault $fault: $(grep FAULT "$config" || echo 'no FAULT field')"
      exit 1
    }
    echo "The debug build has the fault $fault ($config)."
    ;;
  *)
    echo "usage: $0 release <apk> ... | fault <fault>" >&2
    exit 2
    ;;
esac
