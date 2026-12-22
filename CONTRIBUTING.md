# Contributing

Thank you for your interest in NapReceiver.

The app has releases, but its architecture can still change. Please open an
issue before starting larger work.

## Ground rules

- **Reliability first.** A lost connection must never turn into unnoticed
  silence. Changes to the watchdog, reconnect logic or alarm need unit tests.
- **Free dependencies only.** No Google Play services, Firebase, analytics or
  advertising libraries in the `foss` variant or in shared code.
- **Every library is listed with its licence.** The page "Licences" in the
  settings shows `app/src/main/assets/licences/libraries.txt`, and the build
  fails when that list and the modules of the release build differ, also in a
  Dependabot pull request that updates a library. Run
  `./gradlew :app:updateLicences` and commit the list it writes; a module of a
  group not listed yet gets `?` for its name and licence, which you fill in
  (with the licence's text as `<SPDX id>.txt` next to the list when it is new).
- **No network access beyond the local network.** No telemetry, no crash
  reporting to third parties.
- **No private data.** Never commit credentials, addresses or camera names
  from a real household, including in tests and examples. Use
  `rtsp://192.0.2.10:554/stream1` style documentation addresses.
- **Credentials never appear in logs.**
- **All user-visible text lives in resources**, in all eight languages of the
  app: English (`values`), German (`values-de`), Spanish (`values-es`), French
  (`values-fr`), Italian (`values-it`), Dutch (`values-nl`), Polish
  (`values-pl`) and Portuguese for Brazil (`values-pt-rBR`). A new string needs
  all eight: lint fails the build when one is missing. When you change the
  meaning of a string, change it in all eight too; lint does not notice a
  translation that says something else. If you cannot translate, say in the
  pull request which languages still need it.

## Languages

Code, commit messages and pull requests are in English. The
[specification](docs/Spezifikation.md) is in German and is the authoritative description of the
app. Issues are welcome in English or German.

## Workflow

1. Create a branch and open a pull request against `main`.
2. Run the checks. Locally, `./gradlew :core:test` needs no Android SDK; with the SDK, run
   `./gradlew :app:lintFossDebug` as well. On the pull request, all CI checks must pass:
   the unit tests, the build and lint of the app, the end-to-end tests in an emulator
   (see [e2e/README.md](e2e/README.md)) and the check of the title. A pull request that changes
   only documentation, the site or the store texts skips the build and the tests; their checks
   then count as passed. A nightly run on `main` repeats the end-to-end tests and reports flaky
   tests in the issue "Nightly tests failing".
3. For a risky change, start the big run on your branch before the merge:
   `gh workflow run big-run.yml --ref <branch>`, or only some of its blocks with
   `-f blocks=versions,soak` ([e2e/big-run/README.md](e2e/big-run/README.md)). It runs the whole
   suite on Android 13 to 17, a two-hour soak, real process deaths, reboots and updates, the suite
   against the release build and builds broken on purpose that must turn the tests red; each test
   three times, and a flaky test fails it. It also runs every Sunday on `main`.
4. Give the pull request a title in the
   [Conventional Commits](https://www.conventionalcommits.org/) format. Pull
   requests are squash-merged, so the title becomes the commit on `main`, and
   the release tooling derives the version number and the changelog from it
   ([docs/releasing.md](docs/releasing.md)).

### Pull request titles

`type(optional scope): summary`, for example `feat: add camera search` or
`fix(watchdog): detect a stalled stream`.

| Type | Use for | Effect on the version |
|---|---|---|
| `feat` | A new capability for users | Minor |
| `fix` | A bug fix for users | Patch |
| `perf` | A performance improvement | Patch |
| `docs` | Documentation and specification | None |
| `test` | Tests only | None |
| `ci`, `build` | Pipeline, build scripts, dependencies | None |
| `refactor` | Code change without a change in behaviour | None |
| `chore` | Anything else | None |
| `revert` | Reverting an earlier change | Depends |

A `!` after the type (`feat!: ...`) marks a breaking change.

## Licence of contributions

By contributing you agree that your contribution is licensed under
`GPL-3.0-or-later`, the plain licence in [LICENSE](LICENSE), without any
additional permission.
