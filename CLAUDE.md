# Notes for Claude sessions

What a session working in this repository should know before it changes anything. `CONTRIBUTING.md`
has the rules for every contributor; this file adds what an agent needs on top. Where the two
disagree, `CONTRIBUTING.md` and `docs/Spezifikation.md` win, and this file gets corrected.

## What this is

NapReceiver is an Android baby monitor: it plays the sound and picture of an RTSP camera in the
home network and raises an alarm when the connection is lost. People rely on that alarm. A change
that could make the alarm come late, quietly or not at all is the most serious kind of defect
here; a change that only looks risky for the alarm deserves the extra test run described below.

- `docs/Spezifikation.md` (German) is the source of truth. Code, tests and public texts follow it.
  If the code and the specification disagree, find out which one is wrong and say so; never bend
  one silently to the other. Where the specification is silent, ask the owner in an issue.
- Modules: `core` (plain Kotlin, unit tests) and `app` (Android, Compose, Media3). Flavours `foss`
  and `play`.
- The app itself never contacts a server on its own (N4), keeps credentials encrypted and out of
  every log (F4), and keeps camera names out of the diagnostic log.

## Where things run

- Locally: `./gradlew :core:test`, and the Python checks under `.github/` (`play/test_play.py`,
  `site/check_site.py`, `site/check_facts.py`, `store/check_texts.py`; run them with `python -I`).
- Android builds and all emulator tests run only in CI. Push a branch, open a draft pull request
  and read the runs with `gh`.
- Every pull request runs the end-to-end shards and a smoke test of a release build. Longer runs
  are scheduled (`nightly.yml`, and the big run below).

## The big emulator run

A weekly workflow with selectable blocks (Android versions, soak run, real process death and
reboot, network faults, camera variety, screens, audible sound, release build) and a counter-proof
that breaks the app on purpose and expects the tests to turn red. It does not run on every pull
request.

**Start it by hand on your branch before a merge whenever your change is risky**, and pick the
blocks your change touches: anything in `playback/`, the alarm, reconnecting, the audio path,
stored settings and their migration, permissions, or the lifecycle of the service. `e2e/README.md`
says how to start it and which block covers what. A red scheduled run opens an issue; work from
that issue.

Rules for the tests themselves:

- A flaky test is a finding. Fix the cause; do not retry it away and do not weaken the assertion.
- A skipped test must be on the allow-list with a reason, or the run fails.
- Interruptions of sound or picture under one second when a stream starts or changes are
  acceptable (N8); tests must not demand "never waits".
- A new feature comes with emulator tests. What the emulator cannot show (Bluetooth, the real
  loudspeaker, battery savers of phone makers, a real camera) goes into the device test list in
  the specification.

## Working conventions

- Language: code, comments, commits and pull requests in English; the specification and issue
  discussions in German. App texts: German is the original, seven translations follow it. Legal
  pages of the website exist in German and English only.
- Pull request titles follow Conventional Commits and are checked. Merges are squashes that take
  the pull request title, and a merged `feat` or `fix` publishes a new version automatically. So
  changes to the website, store texts, tests or CI alone are `docs:`, `test:` or `ci:`.
- Questions and decisions for the owner go into GitHub issues, in German, in plain words with a
  recommendation. Mark comments written by an agent with `<!-- claude -->` on the first line.
- Before a pull request that changes the app is merged: green CI, and an independent review that
  also checks the change against the specification. Building and reviewing are done by different
  agents. Parallel work happens in git worktrees; one thread merges.
- Translations are checked by back-translation against the German before they merge.
- Marketing texts (website, store) lead with the two things that set the app apart from the
  camera makers' apps and from other players, and that a baby monitor needs: the sound keeps
  playing in the background and with the screen off, and an alarm sounds when the connection is
  lost. Name both, not the alarm alone.
- Public texts (store, website, README) promise only what the app does. No promise that a child
  is "safe"; the safety note stays.

## Never

- No credentials, addresses or camera names from a real household in the repository, in examples,
  in issues or in test data. Use documentation addresses such as `192.0.2.10`.
- No signing keys or service account keys anywhere but GitHub secrets; do not read, create or
  change secrets, variables, environments, tags, rulesets or repository settings without the
  owner's word.
- No bypass of branch protection, no skipped hooks, no changed git identity.
- The Play workflows change what buyers see. Start them only with the owner's permission, one at
  a time, and never the production track.
- No prebuilt app file on GitHub releases.
