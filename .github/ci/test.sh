#!/usr/bin/env bash
# Self-test of changes.sh and gate.sh (issue #156), so that a wrong pattern cannot silently skip
# tests. Run: bash .github/ci/test.sh
set -uo pipefail

here=$(dirname "$0")
failures=0

# expect_jobs "<case>" "<unit> <build> <e2e>" <path>...
# The paths are what git diff --name-only --no-renames prints for the pull request.
expect_jobs() {
  local name=$1 want=$2
  shift 2
  local got
  got=$(printf '%s\n' "$@" | bash "$here/changes.sh" | cut -d= -f2 | paste -sd' ')
  if [[ "$got" == "$want" ]]; then
    echo "ok    $name"
  else
    echo "FAIL  $name: unit build e2e = '$got', expected '$want'"
    failures=$((failures + 1))
  fi
}

#           case                                     unit  build e2e
expect_jobs "docs only"                              "false false false" docs/Spezifikation.md docs/design/app-icon.svg
expect_jobs "Markdown at the top and in e2e"         "false false false" README.md CHANGELOG.md e2e/README.md
expect_jobs "licence"                                "false false false" LICENSE
expect_jobs "site only"                              "false false false" site/index.html site/de/impressum.html
expect_jobs "store texts only"                       "false false false" fastlane/metadata/android/en-US/title.txt
expect_jobs "site workflow"                          "false false false" .github/workflows/site.yml .github/site/htmlvalidate.json
expect_jobs "store workflow and its script"          "false false false" .github/workflows/store.yml .github/store/check_texts.py
expect_jobs "release set-up"                         "false false false" .github/workflows/release.yml .github/release/verify-apk.sh .releaserc.json
expect_jobs "Play workflows and their scripts"        "false false false" .github/workflows/play-bundle.yml .github/play/play.py .github/play/test-bundle-variant.gradle
expect_jobs "lookalike of the Play workflows"        "true true true"     .github/workflows/player.yml
expect_jobs "store screenshots workflow and camera"  "false false false" .github/workflows/store-screenshots.yml e2e/store/mediamtx.yml e2e/store/scene.png e2e/store/take-screenshots.sh
expect_jobs "store screenshots test class"          "false true true"    app/src/androidTest/kotlin/io/github/sanieldous/napreceiver/StoreScreenshotsTest.kt
expect_jobs "camera script shared with the store"   "false false true"   e2e/start-camera.sh e2e/store/mediamtx.yml
expect_jobs "store screenshots and icon"            "false false false" fastlane/metadata/android/de-DE/images/phoneScreenshots/1.png site/icon-512.png .github/store/check_images.py
expect_jobs "lookalike of the store camera folder"  "false false true"   e2e/storex/mediamtx.yml
expect_jobs "nightly workflow"                       "false false false" .github/workflows/nightly.yml
expect_jobs "title check, templates, dependabot"     "false false false" .github/workflows/pr-title.yml .github/ISSUE_TEMPLATE/1-bug.yml .github/pull_request_template.md .github/dependabot.yml
expect_jobs "app code"                               "false true true"    app/src/main/kotlin/io/github/sanieldous/napreceiver/MainActivity.kt
expect_jobs "app resources"                          "false true true"    app/src/main/res/values/strings.xml
expect_jobs "emulator test"                          "false true true"    app/src/androidTest/kotlin/io/github/sanieldous/napreceiver/OutageE2eTest.kt
expect_jobs "core code"                              "true true true"     core/src/main/kotlin/io/github/sanieldous/napreceiver/core/Watchdog.kt
expect_jobs "core unit test only"                    "true false false"   core/src/test/kotlin/io/github/sanieldous/napreceiver/core/WatchdogTest.kt
expect_jobs "e2e script"                             "false false true"   e2e/shard-args.sh
expect_jobs "e2e summary script"                     "false false true"   e2e/junit-summary.py
expect_jobs "list of expected skips"                 "false false true"   e2e/expected-skips.txt
expect_jobs "mixed docs and app"                     "false true true"    docs/Spezifikation.md app/src/main/res/values/strings.xml site/index.html
expect_jobs "mixed docs and core unit test"          "true false false"   README.md core/src/test/kotlin/X.kt
expect_jobs "root Gradle file"                       "true true true"     build.gradle.kts
expect_jobs "settings and properties"                "true true true"     settings.gradle.kts gradle.properties
expect_jobs "version catalogue"                      "true true true"     gradle/libs.versions.toml
expect_jobs "Gradle wrapper"                         "true true true"     gradle/wrapper/gradle-wrapper.properties gradlew
expect_jobs "app Gradle file"                        "false true true"    app/build.gradle.kts
expect_jobs "core Gradle file"                       "true true true"     core/build.gradle.kts
expect_jobs "Markdown inside a module"               "false true true"    app/src/main/assets/notes.md
expect_jobs "Markdown in the Gradle folder"          "true true true"     gradle/notes.md
expect_jobs "ci workflow"                            "true true true"     .github/workflows/ci.yml
expect_jobs "classification itself"                 "true true true"     .github/ci/changes.sh
expect_jobs "gate script"                            "true true true"     .github/ci/gate.sh
expect_jobs "shared e2e action"                      "true true true"     .github/actions/e2e-prepare/action.yml
expect_jobs "unknown workflow"                       "true true true"     .github/workflows/new.yml
expect_jobs "unknown top-level path"                 "true true true"     tools/generate.sh
expect_jobs "unknown top-level file"                 "true true true"     .editorconfig
expect_jobs "gitattributes"                          "true true true"     .gitattributes
expect_jobs "renamed from docs to app"               "false true true"    docs/notes.txt app/src/main/assets/notes.txt
expect_jobs "renamed from app to docs"               "false true true"    app/src/main/assets/notes.txt docs/notes.txt
expect_jobs "deleted app file"                       "false true true"    app/src/main/kotlin/io/github/sanieldous/napreceiver/Old.kt
expect_jobs "deleted docs file"                      "false false false" docs/old.md
expect_jobs "no paths at all"                        "true true true"
expect_jobs "path with spaces"                       "true true true"     "some folder/file name.txt"
expect_jobs "lookalike of docs"                      "true true true"     docsx/file.txt
expect_jobs "lookalike of site workflow"             "true true true"     .github/workflows/site.yml.bak
expect_jobs "Windows line ending"                    "false false false" $'docs/README.md\r'
expect_jobs "blank line after a docs path"           "false false false" docs/README.md ""
expect_jobs "git-quoted path"                        "true true true"     '"docs/\303\234.md"'
expect_jobs "Markdown in the CI scripts folder"      "true true true"     .github/ci/notes.md
expect_jobs "Markdown in an unknown module"          "true true true"     newmodule/src/main/assets/x.md
expect_jobs "README of buildSrc"                     "true true true"     buildSrc/README.md
expect_jobs "Markdown deeper in e2e"                 "false false true"     e2e/notes/x.md
expect_jobs "Markdown deeper in .github"             "true true true"     .github/x/notes.md
expect_jobs "folder named like the licence"          "true true true"     LICENSE-x/build.gradle.kts
expect_jobs "file named like the licence"            "true true true"     LICENSE.kts
expect_jobs "core test fixtures"                     "true true true"     core/src/testFixtures/X.kt
expect_jobs "bare docs file"                         "true true true"     docs
expect_jobs "Docs with a capital"                    "true true true"     Docs/a.md

# expect_gate "<case>" pass|fail <changes result> [<name> <result> <needed>]...
expect_gate() {
  local name=$1 want=$2 got
  shift 2
  if bash "$here/gate.sh" "$@" > /dev/null 2>&1; then got=pass; else got=fail; fi
  if [[ "$got" == "$want" ]]; then
    echo "ok    gate: $name"
  else
    echo "FAIL  gate: $name: $got, expected $want"
    failures=$((failures + 1))
  fi
}

expect_gate "all ran and passed"            pass success S success true E success true
expect_gate "all skipped, not needed"       pass success S skipped false E skipped false
expect_gate "scripts ran, e2e not needed"   pass success S success true E skipped false
expect_gate "a shard failed"                fail success S success true E failure true
expect_gate "a shard was cancelled"         fail success S success true E cancelled true
expect_gate "shards failed though not needed" fail success S skipped false E failure false
expect_gate "shards skipped though needed"  fail success S success true E skipped true
expect_gate "scripts failed"                fail success S failure true E success true
expect_gate "sorting failed, all passed"    fail failure S success "" E success ""
expect_gate "sorting failed, shards skipped" fail failure S skipped "" E skipped ""
expect_gate "sorting cancelled"             fail cancelled S skipped "" E skipped ""
expect_gate "sorting skipped"               fail skipped S skipped "" E skipped ""
expect_gate "needed is empty"               fail success S skipped "" E skipped ""
expect_gate "incomplete arguments"          fail success S success

# "CI result": the same script over every job (ci.yml passes them in this order).
result() { # <changes> <scripts> <needed> <unit> <needed> <build> <needed> <shards> <needed> <gate>
  expect_gate "$1" "$2" "$3" S "$4" "$5" U "$6" "$7" B "$8" "$9" E "${10}" "${11}" G "${12}" true
}
#      case                                         want changes   scripts   need  unit      need  build     need  shards    need  gate
result "CI result: everything ran and passed"       pass success   success   true  success   true  success   true  success   true  success
result "CI result: docs only"                       pass success   success   true  skipped   false skipped   false skipped   false success
result "CI result: core unit test only"             pass success   success   true  success   true  skipped   false skipped   false success
result "CI result: app only"                        pass success   success   true  skipped   false success   true  success   true  success
result "CI result: unit tests failed"               fail success   success   true  failure   true  success   true  success   true  failure
result "CI result: build failed"                    fail success   success   true  success   true  failure   true  success   true  success
result "CI result: build cancelled"                 fail success   success   true  success   true  cancelled true  success   true  success
result "CI result: a shard failed"                  fail success   success   true  success   true  success   true  failure   true  failure
result "CI result: run cancelled"                   fail success   cancelled true  cancelled true  cancelled true  cancelled true  failure
result "CI result: run cancelled while sorting"     fail cancelled skipped   ""    skipped   ""    skipped   ""    skipped   ""    failure
result "CI result: unit skipped although needed"    fail success   success   true  skipped   true  success   true  success   true  success
result "CI result: sorting failed, all ran"         fail failure   success   ""    success   ""    success   ""    success   ""    failure
result "CI result: gate failed alone"               fail success   success   true  success   true  success   true  success   true  failure
result "CI result: gate skipped"                    fail success   success   true  success   true  success   true  success   true  skipped
result "CI result: scripts skipped"                 fail success   skipped   true  skipped   false skipped   false skipped   false success
result "CI result: build skipped though needed"     fail success   success   true  success   true  skipped   true  success   true  success
result "CI result: unit cancelled, rest skipped"    fail success   success   true  cancelled true  skipped   false skipped   false success
result "CI result: gate cancelled"                  fail success   success   true  skipped   false skipped   false skipped   false cancelled

# expect_carry "<case>" carry|build <runs JSON> <download ok|fails> <commit before>  (carry-apk.sh)
# A stand-in for gh answers the run list from the JSON and the download as told.
fake_bin=$(mktemp -d)
cat > "$fake_bin/gh" << 'EOF'
#!/usr/bin/env bash
case "$1 $2" in
  "run list")
    while (($#)); do [[ "$1" == --jq ]] && { jq -r "$2" <<< "$FAKE_RUNS"; exit; }; shift; done ;;
  "run download")
    [[ "$FAKE_DOWNLOAD" == ok ]] || exit 1
    while (($#)); do [[ "$1" == --dir ]] && { mkdir -p "$2"; : > "$2/app-foss-debug.apk"; exit; }; shift; done ;;
esac
exit 1
EOF
chmod +x "$fake_bin/gh"
expect_carry() {
  local name=$1 want=$2 got dir
  dir=$(mktemp -d)
  if FAKE_RUNS=$3 FAKE_DOWNLOAD=$4 PATH="$fake_bin:$PATH" GITHUB_REPOSITORY=o/r GITHUB_STEP_SUMMARY=/dev/null \
    bash "$here/carry-apk.sh" "$dir" "$5" > /dev/null 2>&1; then got=carry; else got=build; fi
  rm -rf "$dir"
  if [[ "$got" == "$want" ]]; then
    echo "ok    carry: $name"
  else
    echo "FAIL  carry: $name: $got, expected $want"
    failures=$((failures + 1))
  fi
}
a=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
b=bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb
run() { echo "{\"databaseId\":$1,\"headSha\":\"$2\",\"event\":\"$3\",\"conclusion\":\"$4\"}"; }
expect_carry "predecessor green"                    carry "[$(run 3 $a push success),$(run 2 $b push success)]" ok "$a"
expect_carry "predecessor green, older run first"   carry "[$(run 3 $b push success),$(run 2 $a push success)]" ok "$a"
expect_carry "predecessor cancelled, older green"   build "[$(run 3 $a push cancelled),$(run 2 $b push success)]" ok "$a"
expect_carry "predecessor failed"                   build "[$(run 3 $a push failure),$(run 2 $b push success)]" ok "$a"
expect_carry "predecessor missing, older green"     build "[$(run 2 $b push success)]" ok "$a"
expect_carry "predecessor only by hand"             build "[$(run 3 $a workflow_dispatch success)]" ok "$a"
expect_carry "predecessor green, artifact expired"  build "[$(run 3 $a push success)]" fails "$a"
expect_carry "no commit before"                     build "[$(run 3 $a push success)]" ok ""
expect_carry "no runs at all"                       build "[]" ok "$a"
rm -rf "$fake_bin"

# expect_night "<case>" <event>  (e2e/nightly-plan.sh): always API 36, in every shard
expect_night() {
  local name=$1 out got
  out=$(bash "$here/../../e2e/nightly-plan.sh" "$2")
  got=$(sed -n 's/^apis=//p' <<< "$out")
  if [[ "$got" == 36 ]] && grep -q '^matrix={' <<< "$out" && grep -q '^reason=.' <<< "$out"; then
    echo "ok    night: $name"
  else
    echo "FAIL  night: $name: '$got', expected '36'"
    failures=$((failures + 1))
  fi
}

expect_night "scheduled"                "schedule"
expect_night "by hand"                  "workflow_dispatch"
expect_night "trial in a pull request"  "pull_request"

night_matrix=$(bash "$here/../../e2e/nightly-plan.sh" schedule | sed -n 's/^matrix=//p')
shard_count=0
while bash "$here/../../e2e/shard-args.sh" $((shard_count + 1)) > /dev/null 2>&1; do shard_count=$((shard_count + 1)); done
if python3 -c 'import json,sys; m=json.loads(sys.argv[1]); assert m=={"api":["36"],"shard":list(range(1,int(sys.argv[2])+1))}' "$night_matrix" "$shard_count"; then
  echo "ok    night: matrix, API 36 in all $shard_count shards"
else
  echo "FAIL  night: matrix: $night_matrix"
  failures=$((failures + 1))
fi

# expect_step "<case>" <expected starts> <passed|failed> <output of the first start> <its exit code> \
#             <pid after it> <log of the runner> [<log of adbd since the start>] [<seconds it took>]
# step of e2e/big-run/lifecycle.sh on a fake adb: started once more only when adb had lost the
# emulator before the step began. The second start always passes.
# shellcheck disable=SC2034,SC2317,SC2329  # used by the functions taken from lifecycle.sh
expect_step() {
  local name=$1 want="$2 $3" first=$4 first_code=$5 pid_after=$6 runner_log=$7 adbd_log=${8:-} took=${9:-1} work got result named
  work=$(mktemp -d)
  mkdir -p "$work/evidence/wedge-open"
  : > "$work/starts"
  result=$(
    case=wedge-open dir=$work/evidence/wedge-open step_count=1 steps=Steps runner=Runner
    timeout() { shift; "$@"; }
    adb() {
      case "$*" in
        *"am instrument"*)
          echo x >> "$work/starts"
          if (($(wc -l < "$work/starts") == 1)); then printf '%s\n' "$first"; return "$first_code"; fi
          printf 'INSTRUMENTATION_STATUS: numtests=1\r\nOK (1 test)\r\n' ;;
        logcat*"-T 12-31 06:51:55.000 -s adbd:I") echo "$adbd_log" ;;
        logcat*) echo "$runner_log" ;;
      esac
    }
    clock() { if [[ -s "$work/starts" ]]; then echo "$((100 + took))"; else echo 100; fi; }
    app_pid() { if [[ -s "$work/starts" ]]; then echo "$pid_after"; else echo 8802; fi; }
    sh() { echo "12-31 06:51:55.000"; }
    screen() { :; }
    note() { :; }
    fail() { return 1; }
    eval "$(sed -n '/^adb_was_lost() {/,/^}/p; /^step() {/,/^}/p' "$here/../../e2e/big-run/lifecycle.sh")"
    if step wedge; then echo passed; else echo failed; fi
  )
  got="$(wc -l < "$work/starts" | tr -d ' ') $result"
  named=$(cat "$work/restarted-steps.txt" 2> /dev/null)
  if [[ "$got" == "$want" ]] && { [[ "$2" == 1 && -z "$named" ]] || [[ "$2" == 2 && "$named" == "wedge-open: step wedge" ]]; }; then
    echo "ok    step: $name"
  else
    echo "FAIL  step: $name: '$got' ('$named'), expected '$want'"
    failures=$((failures + 1))
  fi
  rm -rf "$work"
}

begun="12-31 06:51:56.226  8802  8948 I TestRunner: started: wedge(io.example.LifecycleSteps)"
before="12-31 06:51:53.858  8802  8875 I TestRunner: started: prepare(io.example.LifecycleSteps)"
expect_step "passed at once"                          1 passed $'INSTRUMENTATION_STATUS: numtests=1\r\nOK (1 test)\r' 0 8802 "$begun"
expect_step "adb lost the emulator before the step"   2 passed "adb: device offline" 1 8802 "$before"
expect_step "adb found no emulator"                   2 passed "adb: no devices/emulators found" 1 8802 "$before"
expect_step "the step hung until its time limit"      1 failed "" 124 8802 "$before"
expect_step "time limit, and adb complained as well"  1 failed "adb: device offline" 124 8802 "$before"
expect_step "silent, without a word of adb"           1 failed "" 1 8802 "$before"
expect_step "adb lost it after the step began"        1 failed "adb: device offline" 1 8802 "$begun"
expect_step "the runner had spoken"                   1 failed $'INSTRUMENTATION_STATUS: numtests=1\nadb: device offline' 1 8802 "$before"
expect_step "the app's process is another one"        1 failed "adb: device offline" 1 9001 "$before"
expect_step "the app's process is gone"               1 failed "adb: device offline" 1 "" "$before"
dropped="12-31 06:51:55.376   537   565 I adbd    : host-17: connection terminated: write failed"
expect_step "adbd says the connection ended"          2 passed "" 1 8802 "$before" "$dropped"
expect_step "adbd says so, but the step had begun"    1 failed "" 1 8802 "$begun" "$dropped"
expect_step "adbd says so, but the time limit ended it" 1 failed "" 124 8802 "$before" "$dropped"
expect_step "adbd says so, but another app process"   1 failed "" 1 9001 "$before" "$dropped"
expect_step "adbd says so, just within ten seconds"  2 passed "" 1 8802 "$before" "$dropped" 9
expect_step "adb dropped while the step hung"        1 failed "" 1 8802 "$before" "$dropped" 100
expect_step "adb says so itself, but only late"      1 failed "adb: device offline" 1 8802 "$before" "" 10
expect_step "adbd wrote something else"               1 failed "" 1 8802 "$before" "12-31 06:51:55.904 537 537 I adbd    : authentication not required"
expect_step "the step failed"                         1 failed $'INSTRUMENTATION_STATUS: stack=boom\nFAILURES!!!' 0 8802 "$begun"

# expect_logs "<case>" <device|host> <file> <text it holds> [<exit code of the wait for the emulator>]
# e2e/keep-connection-logs.sh with a fake adb and a fake dmesg: what it keeps, and that it never fails.
expect_logs() {
  local name=$1 part=$2 file=$3 want=$4 wait_code=${5:-0} work code got
  work=$(mktemp -d)
  mkdir -p "$work/bin"
  cat > "$work/bin/adb" << FAKE
#!/usr/bin/env bash
case "\$*" in
  wait-for-device) exit $wait_code ;;
  logcat*) echo "$dropped" ;;
  *"date "*) echo "12-31 06:51:50.123456789" ;;
  *uptime) echo "939.10 12.00" ;;
  *"pidof system_server") echo 657 ;;
  *"pidof adbd") echo 531 ;;
esac
FAKE
  printf '#!/usr/bin/env bash\necho "[now] Out of memory: Killed process 3377 (qemu-system-x86)"\n' > "$work/bin/sudo"
  printf '#!/usr/bin/env bash\necho "Mem: 16000"\n' > "$work/bin/free"
  chmod +x "$work/bin/"*
  echo "emulator-5554: connection terminated: read failed" > "$work/adb.$(id -u).log"
  PATH="$work/bin:$PATH" TMPDIR="$work" bash "$here/../../e2e/keep-connection-logs.sh" "$part" "$work/out" > /dev/null
  code=$?
  case "$file" in *.gz) got=$(gzip -dc "$work/out/$file" 2>&1) ;; *) got=$(cat "$work/out/$file" 2>&1) ;; esac
  if [[ "$code" == 0 && "$got" == *"$want"* ]]; then
    echo "ok    logs: $name"
  else
    echo "FAIL  logs: $name: exit code $code, '$got'"
    failures=$((failures + 1))
  fi
  rm -rf "$work"
}

expect_logs "the emulator's log names the drop"      device logcat.txt.gz "host-17: connection terminated"
expect_logs "the emulator ran on"                    device device.txt $'uptime=939.10 12.00\nsystem_server=657\nadbd=531'
expect_logs "the emulator's clock"                   device device.txt "device_clock=12-31 06:51:50.123"
expect_logs "the emulator's state before a run"      before device-before.txt "adbd=531"
expect_logs "the emulator stays away"                device device.txt "no device" 124
expect_logs "the log of the adb server"              host adb.log "emulator-5554: connection terminated: read failed"
# expect_drop "<case>" <device clock before the run> <yes|no: the drop of 06:51:55.376 is named>
expect_drop() {
  local name=$1 before=$2 want=$3 work said got=no
  work=$(mktemp -d)
  mkdir -p "$work/bin" "$work/out"
  printf '#!/usr/bin/env bash\n[[ "$*" == logcat* ]] && echo "%s"\nexit 0\n' "$dropped" > "$work/bin/adb"
  chmod +x "$work/bin/adb"
  [[ -n "$before" ]] && echo "device_clock=$before" > "$work/out/device-before.txt"
  said=$(PATH="$work/bin:$PATH" bash "$here/../../e2e/keep-connection-logs.sh" device "$work/out")
  [[ "$said" == *"during this run"*host-17* ]] && got=yes
  if [[ "$got" == "$want" ]]; then
    echo "ok    logs: $name"
  else
    echo "FAIL  logs: $name: named: $got, expected $want"
    failures=$((failures + 1))
  fi
  rm -rf "$work"
}

expect_drop "a drop during the run is named"         "12-31 06:51:50.123" yes
expect_drop "an earlier drop is not the reason"      "12-31 06:55:00.000" no
expect_drop "without the start nothing is claimed"   "" no
expect_logs "the end of the kernel's log"            host memory.txt "== the end of the kernel's log"
expect_logs "the kernel killed the emulator"         host memory.txt "Killed process 3377 (qemu-system-x86)"

if ((failures > 0)); then
  echo "$failures case(s) failed."
  exit 1
fi
echo "All cases passed."
