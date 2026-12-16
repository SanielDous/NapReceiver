#!/usr/bin/env bash
# Self-test of changes.sh and gate.sh (issue #156), so that a wrong pattern cannot silently skip
# tests. Run: bash .github/ci/test.sh
set -uo pipefail

here=$(dirname "$0")
failures=0

# expect_jobs "<case>" "<unit> <build> <e2e> <scripts>" <path>...
# The paths are what git diff --name-only --no-renames prints for the pull request.
expect_jobs() {
  local name=$1 want=$2
  shift 2
  local got
  got=$(printf '%s\n' "$@" | bash "$here/changes.sh" | cut -d= -f2 | paste -sd' ')
  if [[ "$got" == "$want" ]]; then
    echo "ok    $name"
  else
    echo "FAIL  $name: unit build e2e scripts = '$got', expected '$want'"
    failures=$((failures + 1))
  fi
}

#           case                                     unit  build e2e   scripts
expect_jobs "docs only"                              "false false false false" docs/Spezifikation.md docs/design/app-icon.svg
expect_jobs "Markdown at the top and in e2e"         "false false false false" README.md CHANGELOG.md e2e/README.md
expect_jobs "licence"                                "false false false false" LICENSE LICENSE-EXCEPTION.md
expect_jobs "site only"                              "false false false false" site/index.html site/de/impressum.html
expect_jobs "store texts only"                       "false false false false" fastlane/metadata/android/en-US/title.txt
expect_jobs "site workflow"                          "false false false false" .github/workflows/site.yml .github/site/htmlvalidate.json
expect_jobs "store workflow and its script"          "false false false false" .github/workflows/store.yml .github/store/check_texts.py
expect_jobs "release set-up"                         "false false false false" .github/workflows/release.yml .github/release/verify-apk.sh .releaserc.json
expect_jobs "nightly workflow"                       "false false false false" .github/workflows/nightly.yml
expect_jobs "title check, templates, dependabot"     "false false false false" .github/workflows/pr-title.yml .github/ISSUE_TEMPLATE/1-bug.yml .github/pull_request_template.md .github/dependabot.yml
expect_jobs "app code"                               "false true true true"    app/src/main/kotlin/io/github/sanieldous/napreceiver/MainActivity.kt
expect_jobs "app resources"                          "false true true true"    app/src/main/res/values/strings.xml
expect_jobs "emulator test"                          "false true true true"    app/src/androidTest/kotlin/io/github/sanieldous/napreceiver/OutageE2eTest.kt
expect_jobs "core code"                              "true true true true"     core/src/main/kotlin/io/github/sanieldous/napreceiver/core/Watchdog.kt
expect_jobs "core unit test only"                    "true false false true"   core/src/test/kotlin/io/github/sanieldous/napreceiver/core/WatchdogTest.kt
expect_jobs "e2e script"                             "false false true true"   e2e/shard-args.sh
expect_jobs "e2e summary script"                     "false false true true"   e2e/junit-summary.py
expect_jobs "mixed docs and app"                     "false true true true"    docs/Spezifikation.md app/src/main/res/values/strings.xml site/index.html
expect_jobs "mixed docs and core unit test"          "true false false true"   README.md core/src/test/kotlin/X.kt
expect_jobs "root Gradle file"                       "true true true true"     build.gradle.kts
expect_jobs "settings and properties"                "true true true true"     settings.gradle.kts gradle.properties
expect_jobs "version catalogue"                      "true true true true"     gradle/libs.versions.toml
expect_jobs "Gradle wrapper"                         "true true true true"     gradle/wrapper/gradle-wrapper.properties gradlew
expect_jobs "app Gradle file"                        "false true true true"    app/build.gradle.kts
expect_jobs "core Gradle file"                       "true true true true"     core/build.gradle.kts
expect_jobs "Markdown inside a module"               "false true true true"    app/src/main/assets/notes.md
expect_jobs "Markdown in the Gradle folder"          "true true true true"     gradle/notes.md
expect_jobs "ci workflow"                            "true true true true"     .github/workflows/ci.yml
expect_jobs "classification itself"                 "true true true true"     .github/ci/changes.sh
expect_jobs "gate script"                            "true true true true"     .github/ci/gate.sh
expect_jobs "shared e2e action"                      "true true true true"     .github/actions/e2e-prepare/action.yml
expect_jobs "unknown workflow"                       "true true true true"     .github/workflows/new.yml
expect_jobs "unknown top-level path"                 "true true true true"     tools/generate.sh
expect_jobs "unknown top-level file"                 "true true true true"     .editorconfig
expect_jobs "gitattributes"                          "true true true true"     .gitattributes
expect_jobs "renamed from docs to app"               "false true true true"    docs/notes.txt app/src/main/assets/notes.txt
expect_jobs "renamed from app to docs"               "false true true true"    app/src/main/assets/notes.txt docs/notes.txt
expect_jobs "deleted app file"                       "false true true true"    app/src/main/kotlin/io/github/sanieldous/napreceiver/Old.kt
expect_jobs "deleted docs file"                      "false false false false" docs/old.md
expect_jobs "no paths at all"                        "true true true true"
expect_jobs "path with spaces"                       "true true true true"     "some folder/file name.txt"
expect_jobs "lookalike of docs"                      "true true true true"     docsx/file.txt
expect_jobs "lookalike of site workflow"             "true true true true"     .github/workflows/site.yml.bak
expect_jobs "Windows line ending"                    "false false false false" $'docs/README.md\r'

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

if ((failures > 0)); then
  echo "$failures case(s) failed."
  exit 1
fi
echo "All cases passed."
