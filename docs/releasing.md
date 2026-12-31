# Releasing

NapReceiver is released by the workflow `.github/workflows/release.yml` with
[semantic-release](https://semantic-release.gitbook.io/). Background and decisions: spec
sections 12.3 and 12.7, and issue #33.

**A GitHub release contains no app file.** It is the tag, the source code GitHub packs for every
tag, the release notes, and the two [mapping files of R8](#r8-and-the-mapping-file). They hold names
of the public source code and nothing anybody could install. The finished app will be available only through Google Play
(decision of 12 December 2026, spec 12.3). The workflows for Play are in use since 17 December
2026; they run only by hand, with the set-up in [Google Play](#google-play). Anybody can build the
app from the source (see the [README](../README.md#building)).

## How it works

Pull requests are squash-merged, so their titles become the commits on `main`
(see [CONTRIBUTING.md](../CONTRIBUTING.md)). After every push to `main` the workflow:

1. Reads the commits since the last release tag and works out whether a new version is due
   (job **Work out the version**).
2. If one is due, and only then: builds the `foss` release APK with that version, signs it with
   the release key and checks it (version, R8 with its mapping file, valid signature, not the debug key) (job **Build and
   check the signed APK**). This build is a gate: if it or its checks fail, no tag and no release
   are created. The APK is not uploaded, neither to the release nor as a run artifact, and is
   deleted from the runner.
3. Tags the commit (`v0.4.1`), creates a GitHub release with the release notes and attaches the
   mapping files (job **Publish the release**). It stops before the tag if semantic-release now works out another
   version than the one that was built.

**Who holds what.** The three steps are three jobs on fresh runners, so that the release tooling
(semantic-release and its roughly 300 npm packages) and the signing key are never on the same
runner (decided on 22 Dec 2026, issue #263):

| Job | Runs | Environment and secrets | Token |
|---|---|---|---|
| Work out the version | npm tooling (semantic-release, dry run against a local copy) | none | read the code |
| Build and check the signed APK | Gradle, the repository's shell scripts, pinned actions; **no npm package** | `release`: the four signing secrets | read the code |
| Publish the release | npm tooling (semantic-release) | none | write: tag and GitHub release |

No job on `main` restores a cache (Gradle, build or npm cache).

**The tooling has no npm CLI inside.** semantic-release depends on its npm plugin, which brings a
whole copy of the npm CLI (about 150 bundled packages, among them `tar`, `glob`, `minimatch` and
`promzard`). This project does not publish to npm and `.releaserc.json` does not load that
plugin, so nothing ever runs it. `.github/release/package.json` therefore replaces it with the
empty package `.github/release/unused-npm` (`overrides`), so that this unused code is neither
installed next to the release jobs nor reported by Dependabot. If the npm plugin is ever added to
`.releaserc.json`, remove the override first.

Pushes without a release-relevant commit end after about half a minute and build nothing. The
debug build of every push to `main` stays in `ci.yml`. It is kept as the run artifact
`napreceiver-foss-debug` for 14 days (3 days for the build of a pull request), for tests on devices; the newest green CI run on `main`
always has it. A merge that changes only documentation, the site or the store texts does not
build again: it hands on the APK of the run of the commit before it, with the same app code; if
that run is missing or not green, it builds. It is signed with the shared debug
key that is in the repository, so it is no release and not a way to get the app; the README
does not point to it.

| Commit on `main` | Next version | Release? |
|---|---|---|
| `fix: ...`, `perf: ...` | Patch: 0.4.1 → 0.4.2 | Yes |
| `feat: ...` | Minor: 0.4.1 → 0.5.0 | Yes |
| `feat!: ...` or `fix!: ...`, or a line `BREAKING CHANGE:` in the message | Major: 0.4.1 → 1.0.0 | Yes |
| A revert made by git (`Revert "..."` with "This reverts commit ...") | Patch | Yes |
| `docs:`, `test:`, `ci:`, `build:`, `refactor:`, `chore:` | – | No |

Several commits since the last release give one release with the highest step. Use `fix:` and
`feat:` only for changes that reach the app; a fix of the pipeline is `ci:`. A revert of a
change that was already released is best titled `fix: ...`, so that it brings a release.

**Breaking changes hide in squash bodies.** The squash commit carries the messages of all
commits of the pull request in its body. A line starting with `BREAKING CHANGE:` (or
`BREAKING-CHANGE:`) in any of them makes the next release a major one, 1.0.0 from 0.x, even if
the title has no `!`. Before merging, look through the body GitHub proposes and remove such a
line unless the major step is meant.

**Version numbers.** The versions start at 0.1.0 and stay at 0.x until a pull request with `!`
in its title declares the first stable version 1.0.0 (for example
`feat!: first stable release`). The `versionCode` is computed from the version (spec R3):
`major * 10000 + minor * 100 + patch`, so 0.4.1 → 401 and 1.4.2 → 10402. It only grows as long
as minor and patch stay below 100; the build fails rather than produce a smaller code. At
0.99.x the next `feat` therefore fails the release build after the merge; by then it is time for
1.0.0.

**Release notes** are written in English from the pull request titles, grouped into Features,
Bug fixes, Performance and Reverts. They live in the GitHub release only. `CHANGELOG.md` is not
updated by the workflow, because that would need a commit of the pipeline on `main`.

**Builds without the pipeline** use the version 0.1.0 and stay unsigned (release) or use the
shared debug key (debug). The pipeline passes the version as `-PappVersion=1.4.2` and the key
through the environment variables `NAPRECEIVER_KEYSTORE_FILE`, `NAPRECEIVER_KEYSTORE_PASSWORD`,
`NAPRECEIVER_KEY_ALIAS` and `NAPRECEIVER_KEY_PASSWORD`. A release build never falls back to the
debug key.

## R8 and the mapping file

R8 shrinks, optimises and obfuscates the release build of both variants (issue #417, spec R11). The
project's rules, each with its reason, are in `app/proguard-rules.pro`.

Every build has its own mapping file, which turns the names in a stack trace back into those of the
source. Its id (`pg_map_id`) stands in the file's head and in the DEX files of the build;
`.github/release/check_mapping.py` checks that both agree. `.github/release/check_access.py` reads the
finished code of an APK and refuses it when a class uses something that R8 left it no access to.

| Where | Which | How long |
|---|---|---|
| In the App Bundle | `play`, for the crash reports in the Play Console. Nothing to upload by hand | with the version in Google Play |
| GitHub release, `NapReceiver-<version>-play-mapping.txt.gz` and `…-foss-mapping.txt.gz` | `play` and `foss`, from the build of the release (decision of 31 December 2026) | for good |
| Run of **Play: upload the app bundle**, artifact `napreceiver-mapping-play-<version>` | `play`, taken out of the very bundle; also from a dry run | 90 days |
| Run of **Release**, artifact `napreceiver-mapping-<version>` | `foss` and `play` | 90 days (3 for a pull request) |

`play-bundle.yml` stops, in a dry run too, when the bundle has no mapping file or that of another
build. So it no longer builds a tag from before R8 (0.16.23, for one).

The Play workflow builds the tag again. The file at the GitHub release fits that build as long as both
carry the same `pg_map_id`; both runs print it ("R8 mapping …"). Should they ever differ, take the file
of the Play run and attach it to the release by hand.

### Read a stack trace of a release

The first lines of a log that a user sends name the version and the variant. With the mapping file of
that build and `retrace` from the Android SDK command-line tools:

```sh
gh release download v<version> --pattern '*-play-mapping.txt.gz'
gunzip -c NapReceiver-<version>-play-mapping.txt.gz > mapping.txt
retrace mapping.txt stacktrace.txt
```

The log's line about the last crash (F43) holds one place in a short form, without the app's package,
for example `IllegalStateException at playback.a.b:455`. Write it as a stack trace first:

```text
java.lang.IllegalStateException
    at io.github.sanieldous.napreceiver.playback.a.b(SourceFile:455)
```

## Safety: three things must be in place

The release workflow creates a tag and a release only when all three hold:

1. The four signing secrets are set in the environment `release` (checked by the build job).
2. A release tag `vX.Y.Z` is in the history of `main`; at first the base tag `v0.0.0`. Tags
   that are not a plain version, such as `v1test`, do not count (checked by the version job).
3. The repository variable `RELEASES_ENABLED` is `true`. This is the switch (checked by the
   version job; without it the build job does not start).

If one of them is missing, it creates **no tag and no release**, writes a notice into the run
that says which one, and ends green. So the secrets and the base tag can be set up and tested
while publishing stays switched off.

## One-time set-up (owner)

Do the steps in this order: environment, secrets, manual dry run, base tag, switch. Only the
last step arms publishing.

The commands are for **PowerShell** on Windows. They also work in Git Bash, except where a
Bash variant is given.

### 1. Create the release key

On your own computer, not in the repository folder. `keytool` comes with every JDK.

```powershell
keytool -genkeypair -v -keystore napreceiver-release.jks -storetype PKCS12 -alias napreceiver -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=NapReceiver"
```

`keytool` asks for a password. Use a long random one from a password manager. With PKCS12 the
key has the same password as the keystore.

Note the SHA-256 fingerprint of the certificate. It identifies the key; it is also the upload key
for Google Play (spec R6, decided on 16 Dec 2026), whose workflow checks the fingerprint (step P1):

```powershell
keytool -list -v -keystore napreceiver-release.jks -alias napreceiver | Select-String SHA256
```

### 2. Back the key up

The key signs the gate build of the release workflow, the manual dry run and, as the upload key, the
bundles for Google Play ([Google Play](#google-play), step P0). An upload key that is lost or
leaked has to be reset through Google. If it leaks, someone else can sign builds that look like yours.

- Store `napreceiver-release.jks` and its password in your password manager (as an attachment),
  and keep a second copy offline, for example on a USB stick in a drawer.
- Never commit the file. `.gitignore` excludes `*.jks`, `*.keystore` (except the debug key) and
  `*.b64`.
- Delete the Base64 file from step 3 once the secret is set.

### 3. Set the secrets

The signing secrets are secrets of the GitHub environment `release`, not repository secrets.
The environment admits only `main` (deployment branches: selected branch `main`) and needs no
approval. So only the build job of the release workflow on `main` (after a push, or in a manual
run) can read them; pull requests and other branches cannot, and neither can the two jobs that
run semantic-release. Create the environment before the secrets: Settings →
Environments → New environment `release` → Deployment branches and tags → Selected branches and
tags → add `main`. Create it before the workflow first runs with it, because a job that names an
environment that does not exist creates it, without the branch rule.

Then: Settings → Environments → `release` → Environment secrets → Add environment secret.

| Secret | Value |
|---|---|
| `RELEASE_KEYSTORE_BASE64` | The keystore file as Base64, on one line |
| `RELEASE_KEYSTORE_PASSWORD` | The password from step 1 |
| `RELEASE_KEY_ALIAS` | `napreceiver` |
| `RELEASE_KEY_PASSWORD` | The password from step 1 (the same, because of PKCS12) |

Base64 of the keystore:

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes("$PWD\napreceiver-release.jks")) | Set-Content napreceiver-release.jks.b64
```

In Git Bash instead: `base64 -w0 napreceiver-release.jks > napreceiver-release.jks.b64`.

With the GitHub CLI, which asks for the passwords instead of taking them from the command line:

```powershell
Get-Content napreceiver-release.jks.b64 | gh secret set RELEASE_KEYSTORE_BASE64 --env release
gh secret set RELEASE_KEYSTORE_PASSWORD --env release
gh secret set RELEASE_KEY_ALIAS --env release --body napreceiver
gh secret set RELEASE_KEY_PASSWORD --env release
```

Then delete `napreceiver-release.jks.b64`.

Check with `gh secret list --env release`. `gh secret list` (without `--env`) should not show
these four names: a repository secret of the same name would be visible to every job, also
outside the environment. Delete it with `gh secret delete NAME`.

Every run of the build job on `main` is recorded as a deployment to `release` (Settings →
Environments, and on the start page of the repository), also when it only writes a notice and
releases nothing. After a push the build job runs only when a release is due and
`RELEASES_ENABLED` is `true` (GitHub checks the switch itself, not only the version job); a manual
run on `main` builds whenever a release is due, whatever the switch says. Pushes without a
release-relevant commit no longer show up there.

### 4. Test the key with a manual dry run

Actions → Release → Run workflow, branch `main`. The manual run makes a dry run: it shows the
next version and the release notes, builds the release APK with that version, signs it with the
key from the secrets and checks the signature. It creates no tag and no release, and by default
it keeps nothing.

- To install the signed build on your own phone, tick **Keep the signed APK as a run artifact
  for 1 day** when you start the run. The APK and its checksum are then attached to the run as
  `napreceiver-release-dry-run` for one day. The repository is public, so anybody logged in to
  GitHub can download it during that day; that is why it is off by default. This is a stopgap
  until the app is in a testing track of Google Play, not a way to distribute the app.
- The dry run computes a version only when a release is due. Without a `feat`, `fix` or `perf`
  since the last tag it builds nothing, so there is nothing to keep either.
- It signs only on `main`. A manual run on another branch builds unsigned and keeps nothing, so
  code that was not reviewed is never signed with the release key.
- Pull requests that change the release set-up run the same dry run, but outside the environment
  `release`: they see no signing secrets and never sign.
- A dry run goes through the same jobs as a release: the version job as on `main`, the build job
  (signed only in a manual run on `main`), and instead of the publish job **Publish (dry run)**,
  which installs the tooling afresh and checks that semantic-release still arrives at the version
  that was built. It has no right to write. A pull request that brings no release itself (a
  `ci:` or `docs:` change) puts an empty local commit `fix: stand-in for the release dry run` on
  top, never pushed, so that the build and the publish check still run, with the next patch
  version; a manual run builds only when a release is really due. What only a push to `main` does, and no dry run can
  show: the publish job's real tag push and GitHub release, and the build job entering `release`
  without a manual start.

### 5. Set the base tag

semantic-release starts at 1.0.0 when there is no release tag. The tag `v0.0.0` on the first
commit makes it start at 0.1.0 instead.

```powershell
git fetch origin
git tag v0.0.0 (git rev-list --max-parents=0 origin/main)
git push origin v0.0.0
```

In Git Bash the second line is `git tag v0.0.0 "$(git rev-list --max-parents=0 origin/main)"`.

The tag alone releases nothing while the switch is off. The runs on `main` then say which
version is due.

The first release lists every `feat` and `fix` merged so far. If you put the tag on the current
head of `main` instead (`git tag v0.0.0 origin/main`), only later commits count: the next `feat`
brings 0.1.0, but a `fix` alone brings 0.0.1 with versionCode 1. The tag on the first commit is
the better choice.

### 6. Switch publishing on

Settings → Secrets and variables → Actions → Variables → New repository variable:
`RELEASES_ENABLED` = `true`. It is a repository variable, not one of the environment: do not
create a variable of the same name in `release`, because it would take precedence there.

Setting the variable starts no run. **The very next push to `main`, of any type, also `docs:`
or `ci:`, releases 0.1.0**, because all `feat` and `fix` commits since `v0.0.0` count. The
release gets the tag `v0.1.0` and the release notes, no app file. After that, only `feat`, `fix`
and `perf` commits bring a new release.

To switch publishing off again, delete the variable or set it to anything else.

## Google Play

Three workflows connect the pipeline to the Play Console (spec 12.7, R6 to R9; issue #33). They
are in use since 17 December 2026, and each runs **only when you start it by hand** (Actions → the
workflow → Run workflow, branch `main`), never on a push, a schedule or a pull request, and each
stops before doing anything when a setting it needs is missing, naming that setting.

| Workflow | What it does | Writes to Google Play? |
|---|---|---|
| **Play: check the connection** (`play-check.yml`) | Shows that the credential works, and lists the tracks with their releases (name, status, version codes), the uploaded version codes and the languages of the store listing. | No |
| **Play: store listing** (`play-listing.yml`) | Mode `diff` (default) compares title, short and full description and the pictures (icon, feature graphic, phone and tablet screenshots) of every language in `fastlane/metadata/android/` with the live listing and shows the differences in the run summary. Mode `apply` writes what differs. Input **what**: `texts and images` (default), `texts` or `images`. | Only in mode `apply`, and only with **confirm** = `apply listing` |
| **Play: upload the app bundle** (`play-bundle.yml`) | Builds the signed App Bundle of the `play` variant from a release tag, checks it, and uploads it to a track as a release with "What's new". | Only with **dry run** switched off |

**Two environments.** The Google Play credential lives in its own GitHub environment `play`, the
signing key stays in `release`; both admit only `main`. `play-check` and `play-listing` run in
`play`. Of the bundle workflow, only the job that builds runs in `release`, and it is given no
Google Play setting at all. The three workflows run one at a time (Google Play allows one open edit
per account). Reading opens an edit, a draft copy of the app,
and deletes it again; nothing reaches Google Play until an edit is committed. The script that
talks to Google (`.github/play/play.py`) refuses every writing request unless the run is a real
upload or a confirmed `apply`, and checks the typed confirmations once more itself. Text from
Google Play, from the store files and from release notes goes only into the run summary, never
into the log.

**The bundle workflow in four jobs.**

1. *settings* (environment `play`) checks the Google Play settings before anything is built.
2. *build* (environment `release`) holds the upload key, runs Gradle with the code of the tag and
   checks the bundle. It has no OIDC token and references no Google Play secret or variable, so the
   Google credential (also the JSON-key fallback) is never delivered to the runner that runs
   Gradle. It reports the bundle's SHA-256 to the next job; the bundle file itself leaves this
   runner only for a real upload or with **build only: keep the bundle** (as a run artifact).
3. *upload* (environment `play`) runs on a fresh runner with the scripts of `main`, without the key
   and without Gradle. For a real upload it downloads the artifact by its id, checks that its
   SHA-256 is the one the build reported and runs the bundle check again, then uploads. A dry run
   only reads Google Play and never sees the bundle.
4. *cleanup* deletes the artifact whenever the build job ran, by its id or, if that got lost, by
   its name among the run's artifacts (if the delete fails, it expires after one day).

The split protects the credential, not the bundle: a build that was tampered with (say, through a
compromised Gradle plugin) still decides what this one upload contains. That is why the bundle is
checked twice, and why a release is a draft by default, which waits until you roll it out
(release status `completed` exists, but is chosen by hand).

**Safe defaults of the bundle workflow.**

- **Dry run is on.** It builds, checks the bundle, reads Google Play, checks that the version code
  is free and higher than what the track serves, picks the release notes, and shows all of it in
  the summary. It uploads nothing and commits nothing. It warns and names the languages whose
  "What's new" is missing, where a real upload would stop (see *Release notes* below).
- **Draft release.** With release status `draft` (default) the release waits in the Play Console
  until you roll it out there. `completed` rolls out at once to the testers of the track (or to
  everybody in production). As long as the app has never been published, Google accepts only
  drafts; the error then says so.
- **Held back from review where Google allows it, else sent for review.** The edit is committed
  with `changesNotSentForReview`, so that the change waits under Publishing overview until you
  send it. For an app whose changes Google always sends for review automatically, Google refuses
  that parameter ("changesNotSentForReview must not be set"); this app is such a case (the owner's
  runs since 20 Dec 2026). Then the workflow commits the same edit once more without it and
  the change goes to review, because **allow send for review** is on by default in `play-bundle`
  and `play-listing` (decided by the owner on 22 Dec 2026; before, it was off and every first run
  failed). The log says so ("Sent for review"). Switch it off to make sure nothing goes to review:
  then the run commits nothing and deletes the edit. Which case applies cannot be read through the
  API beforehand (see step P11). The guard against a review that is running (next point) does not
  depend on this switch.
- **A review that is running is never cancelled.** Every commit asks Google to refuse while
  changes of the app are in review (`changesInReviewBehavior=ERROR_IF_IN_REVIEW`); left unset,
  Google would cancel that review and send everything again. Then nothing is committed, the edit is
  discarded and the run fails with "Changes of this app are in review" (see *Changes in review*
  under P10). **replace review** cancels the review on purpose (`CANCEL_IN_REVIEW_AND_SUBMIT`).
- **Production** needs **confirm production** set to exactly `production <version>`, for example
  `production 0.4.1`.
- **Only reviewed code.** The tag must be in the history of `main`. A commit SHA of `main` is
  accepted only in a dry run, whose bundle stays on the build runner; its version is the one the
  release logic would give it (`.github/release/next-version.sh`), so its version code belongs to a
  coming release. The Gradle wrapper of the tag must be the one of `main`: the same wrapper jar,
  which the Gradle action validates, and the same `distributionUrl` and `distributionSha256Sum`,
  the checksum of the Gradle distribution that `main` pins (from
  [gradle.org](https://gradle.org/release-checksums/); Dependabot updates it with the version, see
  `PropertiesReconciler` in dependabot-core). The whole `gradle-wrapper.properties` must be equal,
  because Gradle uses the last of several lines for the same key. A tag made before a Gradle update
  therefore cannot be built any more; release a new version instead. A green CI does not prove
  that the pinned checksum is right: Gradle checks it only when it downloads the distribution,
  and CI may use a cached one. The value for Gradle 9.9.4 was checked against Gradle's
  `gradle-9.9.4-bin.zip.sha256` on services.gradle.org and the list on gradle.org.
- **The bundle is checked before anything leaves the runner, and again before the upload**
  (`.github/play/verify-bundle.sh`): package name `io.github.sanieldous.napreceiver`, versionName
  and versionCode from the tag (spec R3), not debuggable, built with R8 and with its mapping file inside, signed with exactly one certificate, no
  unsigned entries, not a debug certificate, and that certificate's SHA-256 equals the repository
  variable `PLAY_UPLOAD_CERT_SHA256`.
- **Where the bundle goes.** In a dry run it never leaves the build runner. For a real upload it is
  a run artifact from the build until the end of the run, when the cleanup job deletes it (one day
  at most, if the delete fails). With **build only: keep the bundle** (step P4) it is kept for one
  day and Google Play is not contacted at all. While an artifact exists, anybody logged in to
  GitHub can download it, because the repository is public. What that gives them: a copy of the
  paid app's binary, signed with the upload key. It can be turned into an installable app with
  public tools, and the source code is public anyway; it gives no access to Google Play, no key and
  no way to upload anything.

**Release notes ("What's new")** come from
`fastlane/metadata/android/<language>/changelogs/<versionCode>.txt` on `main` (for example
`changelogs/401.txt` for 0.4.1, `changelogs/1000.txt` for 0.10.0), at most 500 characters,
counted like the store check of pull requests. The upload job reads them from its checkout of
`main` when the run starts, not from the tag, so they can still be added after the release.

**Every store language needs one.** A real upload stops before the build, and once more before
it contacts Google Play, when the file for the tag's version code is missing or holds only white
space in any language folder under `fastlane/metadata/android/` (today ten: de-DE, en-US, es-419,
es-ES, fr-CA, fr-FR, it-IT, nl-NL, pl-PL, pt-BR). The error names every file to add. A dry run only
warns and lists the languages. Why: 0.10.0 went out without these files, Google Play got only the
English GitHub notes, and the Play Console showed placeholder texts in the other nine languages
that had to be replaced by hand.

The order of a release:

1. Find the next version and its code. The table at the top gives the step from the last tag
   (`git describe --tags --abbrev=0 origin/main`) and the titles of the pull requests merged
   since: one `feat` makes 0.10.0 → 0.11.0 (code 1100), only `fix` or `perf` 0.10.0 → 0.10.1
   (1001). To have the release logic work it out, run **Release** by hand on `main` (step 4, a dry
   run) or the dry run of **Play: upload the app bundle** with a commit SHA of `main` as ref; both
   use `.github/release/next-version.sh` and show the version in the log. The code is
   `major * 10000 + minor * 100 + patch`.
2. Best: put the notes for that code into every language folder in the pull request that brings
   the release, or in a `docs:` pull request merged before it. If you merged first, add them
   afterwards in a `docs:` pull request on `main` (it brings no release of its own).
3. Then start **Play: upload the app bundle**. The dry run shows the texts in its summary.

The escape: **notes from github** (off by default) lets a real upload go out without the files on
purpose. Then the run behaves as before: the languages that have a file get it; if no language
has one, the GitHub release notes of the tag go to `en-US`, as plain text, shortened to 500
characters, and every other language shows the English text. Without either, the release has no
notes (a warning says so).

### Settings: where each one lives

| Name | Kind | Where | Needed for | Value |
|---|---|---|---|---|
| `RELEASE_KEYSTORE_BASE64` and the other three `RELEASE_*` | Secrets | environment `release` | bundle (build job) | Already set (step 3). The release key is the upload key (R6, decided on 16 Dec 2026). |
| `PLAY_UPLOAD_KEYSTORE_BASE64`, `PLAY_UPLOAD_KEYSTORE_PASSWORD`, `PLAY_UPLOAD_KEY_ALIAS`, `PLAY_UPLOAD_KEY_PASSWORD` | Secrets | environment `release`; not set | the documented alternative of a separate upload key (step P0) | Like the `RELEASE_*` secrets, for that key |
| `PLAY_UPLOAD_CERT_SHA256` | Variable | **repository** (Settings → Secrets and variables → Actions → Variables) | bundle (build and upload job) | SHA-256 fingerprint of the upload certificate, with or without colons (step P1) |
| `PLAY_WIF_PROVIDER` | Variable | environment `play` | check, listing, bundle (settings and upload job) | `projects/<project number>/locations/global/workloadIdentityPools/github/providers/napreceiver` (step P7) |
| `PLAY_SERVICE_ACCOUNT` | Variable | environment `play` | as above | `play-publisher@<project id>.iam.gserviceaccount.com` (step P6) |
| `PLAY_SERVICE_ACCOUNT_JSON` | Secret | environment `play` | only as a temporary fallback instead of the two above | The JSON key of the service account (step P7) |

`PLAY_UPLOAD_CERT_SHA256` is a repository variable because two jobs in different environments need
it and a fingerprint is not secret; one copy cannot drift from another. Do not also set it in an
environment: a variable of an environment takes precedence over the repository variable of the
same name. Never put a Play setting into `release` or a signing secret into `play`.

The bundle workflow signs with the release key. If all four `PLAY_UPLOAD_*` secrets were set, it
would sign with that key instead; if only some are set, it stops and names the missing ones
instead of falling back. When both a Workload Identity provider and a JSON key are set, it uses
Workload Identity Federation and says that the key should be deleted.

### Owner settings on GitHub

- **Environment `release`, deployment branches: only `main`.** Already so; keep it. It keeps the
  signing key away from pull requests and other branches.
- **Environment `play`, deployment branches: only `main`. Create it yourself before the first Play
  run** (step P7). GitHub creates an environment that a workflow names but that does not exist
  yet, on the first run, **without any branch rule**. The Play workflows then stop at once,
  because such an environment holds no Play settings, but the empty environment stays
  unrestricted until you add the rule.
- **Required reviewers on `release`: no.** They would make every run that uses the environment
  wait for your approval, including the build job of every release after a merge to `main`.
- **Required reviewers on `play`: optional.** You as required reviewer would make every Play run
  (check, listing, and the settings and upload jobs of the bundle workflow) wait for your click in
  the run page; the release job is not affected. The Play workflows already run only when you
  start them, with dry run and draft as defaults and typed confirmations for production and
  `apply`, so the click adds a second look rather than a new barrier. To switch it on: Settings →
  Environments → `play` → Required reviewers → you (self-review is allowed by default).
- **A tag ruleset** (Settings → Rules → Rulesets → New tag ruleset): target `refs/tags/v*`, rules
  "Restrict updates" and "Restrict deletions" (not "Restrict creations", which semantic-release
  needs). A release tag then always names the same commit, which the bundle of a version is built
  from. The ruleset "release tags" is set up (checked 22 Dec 2026), **without bypass actors**: nobody,
  you included, can delete or move a `v*` tag while it is active. A half-made release is therefore
  finished by hand rather than by deleting its tag (see
  [When a release fails half way](#when-a-release-fails-half-way)).
- **Optional: require actions pinned to a full commit SHA** (Settings → Actions → General, if
  offered). All workflows already pin by SHA.
- **Delete the bundle artifact after the first manual upload** (P4).

### Set-up, in this order

Each step says what success looks like and what cannot be undone. The steps are called P0 to P12,
so that they do not collide with G1 to G6 of the spec. The Play Console's menu names were checked
on Google's help pages on 16 December 2026; the console may word them differently.

**P0. Upload key: the release key (spec R6, decided on 16 Dec 2026).** Google Play signs the app
for users with its own app signing key, generated by Google; the bundle we upload is signed with
an *upload key*. The release key of step 1 is the upload key: no new key and no new secret.
Google recommends that the upload key and the app signing key differ, which holds, because the
app signing key is Google's. The first upload (P5) registers the certificate it was signed with as
the upload key (UNVERIFIED on Google's pages; it is how the reset page describes the upload key).
It can be changed later only through an upload key reset on the Play app signing page ("Upload key
certificate" → Request upload key reset; presumably under Test and release → App integrity,
UNVERIFIED), which Google has to approve.
*Documented alternative, not used:* a separate upload key, created like step 1 with its own alias
and backed up like step 2, in the four `PLAY_UPLOAD_*` secrets. The workflow would then sign with
it; switching later means an upload key reset.

**P1. Set the expected certificate.** The fingerprint of the release key:

```powershell
keytool -list -v -keystore napreceiver-release.jks -alias napreceiver | Select-String SHA256
gh variable set PLAY_UPLOAD_CERT_SHA256 --body "AB:CD:...:EF"
```

A repository variable (no `--env`): the build job (environment `release`) and the upload job
(environment `play`) both need it, and a fingerprint is not secret. *Success:* `gh variable list`
shows it.

**P2. Paid app and price before any upload** (spec M7, [Play Console sheet](play-console.md),
sections 1 and 7). *Irreversible:* an app that was once offered for free can never become paid.
Set Paid and the price before step P5, also before an internal test.

**P3. A release tag.** The bundle is built from a release tag, so that its version code is the one
of a real release and is never used twice. Done: the base tag and the switch (steps 5 and 6
above) are set, and the release workflow has tagged every release since `v0.1.0` (version code
100). The GitHub release contains only the tag and the notes.

**P4. Build the first bundle.** Google requires the first bundle of a new app to be uploaded by
hand in the Play Console. `play-check` works before that: confirmed on 17 Dec 2026 by one green
run of the owner, which Google answered with 4 tracks, 0 bundles and 2 listings. Other API calls
before the first bundle were not tried. Actions → **Play: upload the
app bundle** → Run workflow, branch `main`: ref `v0.1.0`, tick **Build only: keep the bundle**.
This needs only the signing secrets and `PLAY_UPLOAD_CERT_SHA256`, no Google credential; the
jobs in the environment `play` are skipped.
*Success:* the run is green, its log says "Bundle checked: io.github.sanieldous.napreceiver 0.1.0
(100), signed with the expected upload certificate", and the run has the artifact
`napreceiver-play-bundle` with `NapReceiver-0.1.0-play.aab` and its checksum. Download it, then
delete the artifact (the run page → Artifacts → the bin icon): the repository is public, so
anybody logged in to GitHub could download it until then (what that means: see "Where the bundle
goes" above).

**P5. Upload it by hand.** Play Console → the app → Test and release → Testing → Internal testing
→ Create new release. Accept Play app signing with a key generated by Google (the default), upload
the `.aab`, add release notes, and save; roll it out to internal testers if you like (internal
testers get a paid app for free). *Irreversible:*

- the package name `io.github.sanieldous.napreceiver` is fixed for good;
- version code 100 is used for good, even if the release is deleted (a version code can be used
  only once; Google's [versioning page](https://developer.android.com/studio/publish/versioning));
- the upload key is registered (P0).

*Success:* App bundle explorer lists version code 100, and Play app signing shows an upload key
certificate whose SHA-256 is `PLAY_UPLOAD_CERT_SHA256`.

**P6. Google Cloud project, APIs and service account.** In the [Google Cloud
console](https://console.cloud.google.com/), with the Google account of the developer account:

1. Create a project, for example `napreceiver-play`. Note its project ID and project number.
2. Enable the **Google Play Android Developer API** (`androidpublisher.googleapis.com`), the
   **IAM Service Account Credentials API** (`iamcredentials.googleapis.com`) and the **Security
   Token Service API** (`sts.googleapis.com`). The token comes from the IAM Service Account
   Credentials API in both ways of P7.
3. Create a service account `play-publisher`, **with no roles in the project**. Its rights come
   from the Play Console (P8).

With the `gcloud` CLI (Cloud Shell in the browser has it):

```bash
PROJECT_ID=napreceiver-play
gcloud services enable androidpublisher.googleapis.com iamcredentials.googleapis.com sts.googleapis.com --project "$PROJECT_ID"
gcloud iam service-accounts create play-publisher --project "$PROJECT_ID" --display-name "Google Play publishing from GitHub Actions"
```

*Success:* the service account `play-publisher@napreceiver-play.iam.gserviceaccount.com` is listed
under IAM & Admin → Service accounts.

**P7. Create the environment `play`, then let GitHub Actions use the service account.**

**First, before any Play workflow runs:** create the environment `play` and restrict it to `main`.
If a Play workflow runs before that, GitHub creates `play` itself, without a branch rule (see
[Owner settings on GitHub](#owner-settings-on-github)). In the browser: Settings → Environments →
New environment `play` → Deployment branches and tags → Selected branches and tags → Add rule
`main`. Or with `gh` (run it yourself; the workflows never change settings):

```powershell
gh api -X PUT repos/SanielDous/NapReceiver/environments/play -F "deployment_branch_policy[protected_branches]=false" -F "deployment_branch_policy[custom_branch_policies]=true"
gh api -X POST repos/SanielDous/NapReceiver/environments/play/deployment-branch-policies -f name=main -f type=branch
gh api repos/SanielDous/NapReceiver/environments/play --jq .deployment_branch_policy
gh api repos/SanielDous/NapReceiver/environments/play/deployment-branch-policies --jq '.branch_policies[].name'
```

The commands work the same in Windows PowerShell 5.1 and in PowerShell 7 (no double quotes inside
the `--jq` filters). *Success:* the last two lines print
`{"custom_branch_policies":true,"protected_branches":false}` and `main`. All Play settings below go
into `play`, none into `release`. Run the `PUT` only once: running it again later replaces the
environment's protection rules with what it sends, which removes required reviewers you may have
added in the meantime.

Then **Workload Identity Federation** (WIF): GitHub gives each run a short-lived OIDC token; Google
exchanges it for a one-hour access token of the service account. No long-lived key exists
anywhere. The condition admits only this repository and its owner (by their numeric IDs
`1488315530` and `26697239`, which a renamed or re-created repository cannot take over), only jobs
in the environment `play`, only on `main`, only runs started by hand, and only the Play workflows.
Every claim the condition uses is also mapped to an attribute:

```bash
PROJECT_ID=napreceiver-play
PROJECT_NUMBER=$(gcloud projects describe "$PROJECT_ID" --format='value(projectNumber)')
gcloud iam workload-identity-pools create github --project "$PROJECT_ID" --location global \
  --display-name "GitHub Actions"
gcloud iam workload-identity-pools providers create-oidc napreceiver --project "$PROJECT_ID" \
  --location global --workload-identity-pool github \
  --issuer-uri "https://token.actions.githubusercontent.com" \
  --attribute-mapping "google.subject=assertion.sub,attribute.repository_id=assertion.repository_id,attribute.repository_owner_id=assertion.repository_owner_id,attribute.environment=assertion.environment,attribute.ref=assertion.ref,attribute.event_name=assertion.event_name,attribute.workflow_ref=assertion.workflow_ref" \
  --attribute-condition "assertion.repository_id == '1488315530' && assertion.repository_owner_id == '26697239' && assertion.environment == 'play' && assertion.ref == 'refs/heads/main' && assertion.event_name == 'workflow_dispatch' && assertion.workflow_ref.startsWith('SanielDous/NapReceiver/.github/workflows/play-')"
gcloud iam service-accounts add-iam-policy-binding "play-publisher@$PROJECT_ID.iam.gserviceaccount.com" \
  --project "$PROJECT_ID" --role roles/iam.workloadIdentityUser \
  --member "principalSet://iam.googleapis.com/projects/$PROJECT_NUMBER/locations/global/workloadIdentityPools/github/attribute.repository_id/1488315530"
echo "projects/$PROJECT_NUMBER/locations/global/workloadIdentityPools/github/providers/napreceiver"
```

Notes on the condition. The claims are those of GitHub's OIDC token
([reference](https://docs.github.com/en/actions/reference/security/oidc)). Google's
[WIF overview](https://docs.cloud.google.com/iam/docs/workload-identity-federation) describes
conditions over the mapped attributes, so every claim the condition reads is mapped as
`attribute.<claim>` above. If the provider refuses `assertion.<claim>` in the condition, write
the same condition with `attribute.<claim>` instead. It uses
`workflow_ref` (`SanielDous/NapReceiver/.github/workflows/play-check.yml@refs/heads/main`), the
workflow that was started, rather than `job_workflow_ref`, which GitHub describes for reusable
workflows. `startsWith` is a standard function of CEL, the language of conditions; Google accepts
the condition as written above, `startsWith` included: confirmed on 17 Dec 2026 by the owner's
first run of `play-check` (reading), with the provider as the owner created it. Should it ever be refused, replace the last part with
`assertion.workflow_ref in ['SanielDous/NapReceiver/.github/workflows/play-check.yml@refs/heads/main', ...]`
naming the three files. A renamed Play workflow needs a changed condition, and a new Play
workflow must keep the prefix `play-`.

Then set the two variables (the last line printed the provider name):

```powershell
gh variable set PLAY_WIF_PROVIDER --env play --body "projects/123456789012/locations/global/workloadIdentityPools/github/providers/napreceiver"
gh variable set PLAY_SERVICE_ACCOUNT --env play --body "play-publisher@napreceiver-play.iam.gserviceaccount.com"
```

Pools, providers and IAM bindings can take up to five minutes to take effect (Google's auth
action, README). The Play Developer API accepts a token obtained this way for reading (not stated
on a Google Play page): confirmed on 17 Dec 2026 by the owner's first run of `play-check` with
Workload Identity Federation and the provider as the owner created it. Writing depends on the
Play Console permissions of P8, not on the way the token was obtained.

*Temporary fallback, only if WIF does not work:* a **JSON key**. It loses everything the
condition above gives: the key is valid until deleted, and whoever holds it can use it from
anywhere, for any branch, workflow or machine; the branch rule of the environment `play` is then
the only fence. It is never given to the job that builds with the signing key.
Use it only until WIF works, then delete it in the Cloud console and the secret here. Service
accounts → `play-publisher` → Keys → Add key → JSON. Then:

```bash
gcloud iam service-accounts add-iam-policy-binding "play-publisher@$PROJECT_ID.iam.gserviceaccount.com" \
  --project "$PROJECT_ID" --role roles/iam.serviceAccountTokenCreator \
  --member "serviceAccount:play-publisher@$PROJECT_ID.iam.gserviceaccount.com"
```

```powershell
Get-Content play-publisher-key.json -Raw | gh secret set PLAY_SERVICE_ACCOUNT_JSON --env play
```

Delete the downloaded file at once; keep no copy.

**P8. Invite the service account in the Play Console.** Play Console (the developer account, not
the app) → Users and permissions → Invite new users → the e-mail address of the service account.
Leave the account permissions empty. Under App permissions add NapReceiver with only what is
needed now:

| Permission (Play Console name) | For | When |
|---|---|---|
| View app information (read-only) | `play-check`, `play-listing` diff, every run | Now |
| Release apps to testing tracks | Uploads to `internal` and `alpha` | Now |
| Release to production, exclude devices, and use Play App Signing | Production uploads from the pipeline | When the first production upload through the pipeline is wanted |
| Manage store presence | `play-listing` apply (texts and pictures) | Only when you want to use `apply`. Google's description of this permission also covers pricing; the workflows never touch the price, and the API they use has no field for the price of a paid app. |

Then Invite user. Whether "View app information" alone allows opening an edit to read
(`edits.insert`) is UNVERIFIED: if `play-check` answers HTTP 403 although everything else is
right, the read may need "Release apps to testing tracks" as well, which is granted anyway. There
is no Cloud console page to link any more ("You no longer need to link your developer account to
a Google Cloud Project", Google's getting-started page). *Success:* the service account is listed
under Users and permissions. A new service account sometimes needs time before the API accepts
it; reports speak of up to a day (UNVERIFIED, Google does not say). Until then `play-check`
answers HTTP 403 with a hint.

**P9. First `play-check`.** Actions → **Play: check the connection** → Run workflow, `main`.
*Success:* the summary says the credential works and shows the tracks with their releases, the
uploaded version codes and the languages of the listing. It works also before any bundle was
uploaded: confirmed on 17 Dec 2026 by one green run of the owner (4 tracks, 0 bundles, 2 listings).
*Failures:* a missing setting is named before anything runs; HTTP 403 → P6 to P8 (or wait);
HTTP 404 → Google Play does not know the package name for this account (check that the app exists
in the Play Console as `io.github.sanieldous.napreceiver`); a missing bundle is not the cause.

**P10. First `play-listing` diff.** Actions → **Play: store listing**, mode `diff`, what
`texts and images`. It compares the texts and the pictures under `fastlane/metadata/android/`
(see the [Play Console sheet](play-console.md)). *Success:* a table per language and field
(`same`, `changed`, `new`, `only in Google Play`) with a diff for each changed text, and a table
per language and image type with the same states, the number of pictures on each side and, for
screenshots, the positions that differ; nothing is changed. Where you typed texts into the console
or uploaded pictures by hand, decide which side is right: change the files in a pull request, or
(with "Manage store presence" granted, P8) run mode `apply` with confirm `apply listing` to write
the repository's texts and pictures. Apply never empties a field, never deletes an image type for
which the repository has no file, and never touches a language that has no folder in the
repository.

What the first diff should show, after the pictures were uploaded by hand from the files of the
repository: `same` for the feature graphic and the phone and tablet screenshots of en-US and
de-DE, `same` (or `changed`, if another file was uploaded) for the icon of the default language,
and `uses the default language's icon` for the other language, unless it has an icon of its own in
Google Play. If every picture shows as `changed` although the files are the ones you uploaded,
Google keeps another SHA-256 than the file's (see *Images* below) and the comparison cannot work as
designed: tell the maintainers instead of running `apply` (it would refuse to commit anyway).

What the owner's runs showed (19 and 20 Dec 2026): as long as the app was a draft that Google had
never reviewed, and while its first review ran, every `apply` failed at the commit with HTTP 403
("The caller does not have permission"), although reading and writing into the edit worked and the
service account had "Manage store presence"; uploading the first bundle by hand did not change
that. Once the first review was through (nothing left under "Changes in review" in the Publishing
overview), the same run committed at once. So a 403 at the commit before the first review is
finished is expected and is no sign of a missing permission. For this app Google also refuses to
hold changes back from review (`changesNotSentForReview must not be set`), so an `apply` commits
only with **allow send for review** on (the default since 22 Dec 2026), and every committed change
goes to review.

**Changes in review.** Google's reference for `edits.commit` says that a commit, unless told
otherwise, cancels the changes that are in review and sends everything again. So `play-listing`
and `play-bundle` tell it otherwise on every commit (`changesInReviewBehavior=ERROR_IF_IN_REVIEW`):
while changes of the app are in review, Google refuses the commit, and the run fails with "Changes
of this app are in review", in the log and in the run summary. Nothing was committed and the edit
is discarded (deleted, or it expires by itself). Wait until the Publishing overview in the Play
Console shows nothing under "Changes in review", then run again. To replace the review on purpose (for example to fix a mistake in what is
being reviewed), run with **replace review** on: the commit then cancels the review and sends
everything again (`CANCEL_IN_REVIEW_AND_SUBMIT`). Mode `diff`, dry runs and keep bundle commit
nothing and are not affected. **Not yet confirmed against the live API:** until the first real
refusal is seen, it is UNVERIFIED that Google's answer carries the reason `CHANGES_ALREADY_IN_REVIEW`
(the run also recognises status `FAILED_PRECONDITION` with the words "changes in review"; anything
else fails as an ordinary error, still with nothing committed), and how Google takes the parameter
together with `changesNotSentForReview` on the attempt to hold the change back. The run names it
there too; if Google refuses that combination, the run does not repeat the attempt without it (that
would be the cancelling default) but treats it like "must not be set": it sends the same edit for
review, still with the guard, only with **allow send for review** on. If Google answers that
attempt with another HTTP 400 that the run does not recognise, the run fails and says that this
attempt sent `changesInReviewBehavior` together with `changesNotSentForReview`, a combination not
confirmed against the live API, which may be the cause; nothing was committed; report it to the
maintainers. When you see the first such
refusal, tell the maintainers whether the run summary said "changes are in review".

To try an `apply` without anything going to review, switch **allow send for review** off: for
this app it then commits nothing. After an `apply`, run `diff` once more; it must
show `same` for every text and picture the repository has (and the states of the first diff for
what it does not have).

**Images.** `play-listing` handles the image types `icon`, `featureGraphic`, `phoneScreenshots`,
`sevenInchScreenshots` and `tenInchScreenshots` (not TV or Wear, which the app has none of). The
files are those of fastlane supply: `<language>/images/featureGraphic.png` (or `.jpg`),
`images/phoneScreenshots/1.png`, `2.png`, … and the same for the tablet folders. The icon is the
same in every language, so it is not copied into each folder: it is `site/icon-512.png`, which the
store check keeps the render of `docs/design/app-icon.svg`. It goes to the default language of
the listing and to languages that already have an icon of their own in Google Play; the others
show the default language's icon ("uses the default language's icon"), and uploading one to them
would only make a translated icon of each. A language's own `images/icon.png` (PNG only) is
uploaded to that language. Screenshots are named exactly `1` to `n` (PNG or JPEG), without gaps
and without other files in the folder. The comparison uses the SHA-256 that `edits.images.list` gives for each
picture, so `diff` downloads nothing. Screenshots are compared by position too, because the
listing shows them in upload order and the API can neither reorder nor replace a single
screenshot: in mode `apply` an image type of a language that differs in any way is replaced as a
whole (`edits.images.deleteall`, then `edits.images.upload` of the files in numeric order, 1, 2,
…, 10; the icon and the feature graphic the same way). Types that are the same are not touched.
Before the first request every picture is checked with the rules of the store check of pull
requests (`.github/store/check_images.py`) and against the upload limit of the API (15 MB); a
picture that fails stops the run before anything is read or written. Texts and pictures go into
one edit, committed once, with the same review handling as the texts (P11). Pictures are read
and written only for languages that have a listing in Google Play, or whose listing the same run
creates with the texts; a folder without a listing is reported, and `apply` then writes nothing.
Before the commit the run reads back every image type it wrote and commits only if the edit holds
as many pictures as the repository and, where Google gives a readable SHA-256, the same ones in
the same order: an answer of success alone proves nothing, because the API's discovery document
says that an upload for a language Google does not support does nothing. An error before the
commit (also a failed upload, a file that cannot be read, or a read-back that differs) deletes
the edit, so nothing of it reaches Google Play, and nothing is retried. Checked in Google's reference on 18 Dec 2026
([edits.images](https://developers.google.com/android-publisher/api-ref/rest/v3/edits.images),
its methods and the API's discovery document): the methods list (GET), deleteall (DELETE) and
upload (POST, media upload at `/upload/androidpublisher/v3/applications/…/listings/<language>/<imageType>`
with `uploadType=media`, the form of Google's [media upload page](https://developers.google.com/android-publisher/upload),
`image/*`, at most 15 MiB), the image types, and that each listed image has `id`, `url`, `sha1`
and `sha256`. The comparison by SHA-256 is confirmed (20 Dec 2026): after an `apply` of four
picture types the following `diff` showed no differences, and pictures uploaded by hand from the
repository's files showed as `same`; so Google lists the hash of the uploaded file, not of a
re-encoded copy. UNVERIFIED, because the reference does not say it: how the `sha256` is written
(hex is expected; base64 is accepted too, and an unreadable one counts as `changed`); that `list`
returns screenshots in upload order in every case; and that a picture uploaded to a language whose
listing has no own picture of that type does not change what other languages show.

**P11. First upload through the API.** After the next release tag (for example `v0.1.1`): **Play:
upload the app bundle** with ref `v0.1.1`, track `internal`, dry run on. Read the summary (version
code, release notes in every language, the track before; a warning "Release notes missing" means
the real upload would stop, see *Release notes*). Then the same with dry run off. What to expect
at the commit:

- Where Google holds the change back (not for this app): the run ends green with "held", and the release waits as
  a draft; roll it out in the Play Console (and send the change for review there if it asks).
- For this app Google refuses to hold changes back, so with **allow send for review** on (the
  default) the run commits the edit a second time without that parameter and ends green with "sent
  for review"; the log has the notice "Sent for review". With release status `draft` the edit goes
  to review, but the draft itself still reaches nobody until you roll it out.
- If the run was started with **allow send for review** off and ends with "Google Play sends the
  changes of this app for review automatically and refuses to hold them back", nothing was
  committed. Run again with it on. Whether the bundle uploaded into the deleted edit has used up its
  version code is UNVERIFIED: if the next run says the version code is already uploaded, the
  version needs a new release (a `fix:` or `feat:` merge).
- If it ends with "the commit may have gone through", look at the track in the Play Console before
  running again; nothing is retried.
- If it ends with "Changes of this app are in review", nothing was committed: wait until the
  Publishing overview shows nothing under "Changes in review" and run again, or run with **replace
  review** on to cancel that review on purpose (see *Changes in review* under P10).

*Success:* the internal track shows a draft release `0.1.1`. *Irreversible:* the version code is
used from the moment of the upload.

**P12. Production: promote the tested release in the Play Console.** The account was created
before 13 November 2023 (owner, 16 Dec 2026), so the closed test with 12 testers over 14 days for
new personal accounts (spec 12.3, item G1) does not apply; a test track is still where a version is
tried before production. The owner uses the closed test (`alpha`, since 0.10.0 on 22 Dec 2026)
and the internal track.

**The pipeline cannot move a version from one track to another.** Each run of **Play: upload the
app bundle** uploads a new bundle, and Google Play takes each version code only once: a version
that is already in a test track is refused ("Version code … is already uploaded to Google Play").
So there are two ways, and the first is the normal one:

1. **Normal: promote the tested release (Play Console, by hand).** Production gets the very bundle
   that was tested, with the same version code and its "What's new" in every language.
   1. Upload the version to a test track with the pipeline (P11, track `alpha` or `internal`) and
      test that build on the devices.
   2. Play Console → the app → Test and release → Testing → Closed testing (or Internal testing)
      → the track → Releases → the tested release → **Promote release** → **Production**.
   3. On the page that opens, check the release name, the bundle (its version code) and the notes,
      then **Next**.
   4. Choose how many users get it: a **staged rollout** with a percentage (for example 20 % for the
      first days; recommended for the first production release), or 100 %. Then **Save**.
   5. Publishing overview → **Send changes for review** (if the console asks). After Google's
      review the release reaches the chosen share of users; with "Managed publishing" switched on,
      only once you publish it there.
   6. Later: Production → Releases → **Update rollout** to raise the percentage, up to 100 %.

   The menu names follow Google's help pages; the console may word them differently (UNVERIFIED for
   the exact names). This way needs no workflow run and no Play API permission for production.
2. **Only for a version that was never uploaded: straight to production with the pipeline.** Track
   `production`, **confirm production** `production <version>`, and the permission "Release to
   production" of the third row in P8. This skips every test track, so the bundle reaches users
   without having been installed from Google Play before; use it only when there is a reason. The
   pipeline knows release status `draft` and `completed` only: with `draft` the release waits in
   the Play Console, where you choose a staged percentage and roll it out as in step 4 above; with
   `completed` it goes to all users after Google's review. A production upload through the API
   has not been tried against Google yet.

#### If a production release is bad

A version code that has reached users can never be taken back, and Google Play has no downgrade:
the way out is always a new, higher version.

1. **Stop it spreading (Play Console, by hand).** Production → Releases → the release → **Halt
   rollout**. Users who have the version keep it; nobody else gets it. This works for a staged
   rollout; whether Google lets you halt a release at 100 % is UNVERIFIED, so start the first
   production releases staged. A halted rollout can be resumed later with **Resume rollout**.
2. **Fix forward.** Merge the fix (or a revert of the bad change) as a pull request titled `fix:`:
   the release workflow tags a new patch version. Add its "What's new" in every language
   (`changelogs/<versionCode>.txt`), upload it with **Play: upload the app bundle** to a test track,
   test it, and promote it as in P12. If waiting for a test is worse than the risk, the same new
   version can go straight to production with the pipeline (way 2 above).
3. **What the pipeline cannot do:** promote a release between tracks, set or change a rollout
   percentage, halt or resume a rollout, or upload an older version again. All of that happens in
   the Play Console. It can only upload a new version to a track, as a draft or completed.

### Why our own script

The workflows talk to the [Play Developer API](https://developers.google.com/android-publisher)
with a small Python script on the standard library (`.github/play/play.py`, tested against fake
answers in `test_play.py`), and get the token from Google's own `google-github-actions/auth`,
pinned by commit. The alternatives were weighed (issue #33):

- **fastlane supply** (MIT): reads the same `fastlane/metadata` layout, but brings Ruby and a
  large tree of gems into the job that holds the Play credential, and cannot be pinned by commit
  the way actions are. Its handling of the review parameter (retry with what Google's error
  recommends) is the model for ours.
- **Gradle Play Publisher** (MIT): a Gradle plugin, so it would sit in the app's build for both
  variants (it is not shipped in the app, but every build, also of `foss`, would resolve it), its
  support for the Android Gradle plugin 9 is unclear, and it runs inside the build that holds the
  key.
- **`r0adkll/upload-google-play`** (MIT): a third-party action that would receive the credential;
  it uploads bundles but does not compare store listings.
- **Own script**: no third-party code with the credential besides Google's auth action, a dry run
  and a read-only diff exactly as needed, in a few hundred lines that the tests cover. The cost is
  maintenance if Google changes the API.

Sources, checked on 16 December 2026: [getting started](https://developers.google.com/android-publisher/getting_started)
(Cloud project, API, service account invited under Users and permissions, no linking),
[edits](https://developers.google.com/android-publisher/edits) (one open edit per user; the API
works only on an app with a bundle uploaded through the Play Console, which does not hold for
reading: the owner's first run read the app with no bundle, 17 Dec 2026),
[commit](https://developers.google.com/android-publisher/api-ref/rest/v3/edits/commit)
(`changesNotSentForReview`; the wording of Google's two refusals as handled in
[fastlane supply](https://github.com/fastlane/fastlane/blob/master/supply/lib/supply/client.rb),
`commit_current_edit!`, and its options `changes_not_sent_for_review`, default false, and
`rescue_changes_not_sent_for_review`, default true, [docs](https://docs.fastlane.tools/actions/supply/)),
[tracks](https://developers.google.com/android-publisher/tracks) and
[edits.tracks](https://developers.google.com/android-publisher/api-ref/rest/v3/edits.tracks)
(release status draft, inProgress, halted, completed),
[listings](https://developers.google.com/android-publisher/api-ref/rest/v3/edits.listings),
[images](https://developers.google.com/android-publisher/api-ref/rest/v3/edits.images) (18 Dec 2026) and
[image types](https://developers.google.com/android-publisher/api-ref/rest/v3/AppImageType),
[permissions](https://support.google.com/googleplay/android-developer/answer/9844686),
[Play app signing](https://support.google.com/googleplay/android-developer/answer/9842756),
[versioning](https://developer.android.com/studio/publish/versioning),
[Workload Identity Federation](https://docs.cloud.google.com/iam/docs/workload-identity-federation-with-deployment-pipelines),
[GitHub OIDC claims](https://docs.github.com/en/actions/reference/security/oidc),
[google-github-actions/auth](https://github.com/google-github-actions/auth).

## Store screenshots

The phone and tablet screenshots of the store listing (spec 12.7 R5a, issue #161) are taken by
the workflow **Store screenshots** (`.github/workflows/store-screenshots.yml`), never by hand.

1. Actions → Store screenshots → Run workflow, on `main`. It takes about 20 minutes: for German
   and English a phone emulator of 1080 × 1920 px and a 10-inch tablet emulator of 2560 × 1440 px
   in landscape, each started in that language, with the test camera sending the drawn scene of
   `e2e/store/`.
2. The run keeps the pictures as the artifacts `store-screenshots-<device>-<locale>` (`phone` or
   `tablet`, `de-DE` or `en-US`). If their pixels differ from those in
   `fastlane/metadata/android/<locale>/images/phoneScreenshots/` and `tenInchScreenshots/`, it
   pushes them to the branch `store/screenshots`, started anew from `main`. Pictures that differ
   only by the noise of the video encoding count as the same. The summary of the run (and a notice on it) lists the changed
   pictures and links the comparison with `main`.
3. Open the pull request yourself from that link (title "docs: refresh the store screenshots").
   The workflow opens none: a pull request opened by a workflow would start no checks, and it
   needs no right on pull requests this way. Look at the pictures in it, then merge.
   The branch `store/screenshots` belongs to the workflow: the next run that changes a picture
   overwrites it, so do not commit to it. A run whose pictures equal those already on the branch
   does not push, and an open pull request keeps its checks.
   Known: picture 4 (the notification shade) can come out changed without a change in the app,
   because System UI draws the tiles above the shade and its "no notifications" text in one of two
   brightnesses from run to run. If that is the only change, do not merge it.
   The site shows scaled-down copies of phone pictures 1, 2 and 4 (spec W7). The workflow
   builds them (`.github/site/app_pictures.py build`) in the same commit as the store pictures, so
   the check **Site** of the pull request stays green; look at the copies under `site/img/` too.
4. After the merge, run **Play: store listing** with mode `diff` (what `images` is enough), then
   mode `apply` with confirm `apply listing`: it replaces the phone and tablet screenshots of each
   language that changed, in the order of their numbers (see *Images* under
   [Set-up](#set-up-in-this-order), P10).

Run it after a change to a screen that the pictures show, and before a release that changes how
the app looks.

Picture 7 shows the small window of picture-in-picture above a plain page of notes. That page is
`NeutralPageActivity` of the test APK (`app/src/androidTest/java/`), never part of the app, so
that no launcher, other app or brand gets into a store picture; its words are in the language of
the picture.

A run on another branch than `main` only keeps the artifacts; it proposes nothing. A pull request
that changes what the pictures show together with the test (as the one that added picture 7,
issue #242) runs the workflow on its own branch, downloads the four artifacts into one folder and
takes them with `bash e2e/store/take-changed.sh <folder> fastlane/metadata/android`, then
`python3 -I .github/site/app_pictures.py build` for the site copies, and commits both.

To change the camera scene, edit `e2e/store/scene.py`, which builds the room from 3D
coordinates and writes `scene.svg`; render `scene.png` (1280 × 720) from it with `rsvg-convert` as the
script's docstring says (the store check compares the two), and run the workflow; nothing else changes.

## When a release fails half way

The jobs run in the order version → build → publish, and only the last one writes anything. So
the tag never exists before the signed build of its commit has passed. What a failure leaves
behind, by job:

- **Work out the version fails** (for example npm cannot install the tooling): nothing was built
  and nothing written. Re-run the failed jobs (Actions → the run → Re-run failed jobs) or push the
  next commit.
- **Build fails** (Gradle, signing, or the APK check): no tag and no release. A cause outside the
  code (a hiccup of a download, the runner) is fixed by **Re-run failed jobs**: GitHub keeps the
  version job's result, builds the same commit again, and the publish job follows. A cause in the
  code needs a pull request; its merge brings a new run, which releases the fix together with
  the earlier commits in one version.
- **Publish fails before the tag** (npm install, or semantic-release refuses because it now works
  out another version than the one built): no tag. **Re-run failed jobs** runs only the publish
  job again, against the APK check that already passed for the same commit; the key is not needed
  again.
- **Publish fails with "Mapping files missing"**: tag and release exist, only the two files are not
  attached. **Re-run failed jobs** attaches them and changes nothing else.
- **Publish fails after the tag** (semantic-release pushes the tag before it creates the GitHub
  release, so for example GitHub does not accept the release): the tag exists without a release.
  A re-run or a new run sees the tag and releases nothing, because for semantic-release the
  version is already out; its step "Check the tag and the release" then fails with "Release
  missing". Keep the tag (it names the commit whose signed build passed) and create
  the release by hand, with the notes the version job printed (its step "Work out the next
  version" shows them; their links point to the runner's local copy of the repository, so
  replace `https:/home/runner/work/_temp/origin` with
  `https://github.com/SanielDous/NapReceiver` in `notes.md`):
  ```powershell
  gh release create v0.4.1 --verify-tag --title v0.4.1 --notes-file notes.md
  ```
  The tag cannot simply be deleted instead: the tag ruleset of
  [Owner settings on GitHub](#owner-settings-on-github) has no bypass, so `git push origin
  --delete v0.4.1` is refused for everybody. Only if the commit really must not be that version,
  switch the ruleset off (Settings → Rules → Rulesets → "release tags" → Enforcement: Disabled),
  delete the tag (`git push origin --delete v0.4.1`, `git tag -d v0.4.1`), switch it on again and
  **Re-run failed jobs**, which creates tag and release again with the same version.
- **A manual run while a release waits**: GitHub keeps only one waiting run per branch. A manual
  run on `main` started while a release run is running and a newer push is already waiting
  replaces the waiting push run; that release then comes with the next push, or re-run the
  cancelled run.
- **`main` moved on meanwhile**: a re-run of an older run builds its commit but semantic-release
  does not publish from a commit that is behind `main` (the publish job ends green with the notice
  "Not released here"). The run of the newest commit releases everything in one version.

Do not move a tag once a version built from it has gone anywhere else, for example to Google
Play: a version number must always stand for the same code. A tag whose release was only
half created and never reached anyone may be deleted as above, with the ruleset switched off for it.

## Not covered yet

- **Google Play runs by hand only (spec R6 to R9).** The workflows of [Google Play](#google-play)
  are in use since 17 December 2026, each started by the owner. The App Bundle is built again from
  the tag by `play-bundle.yml`; it is not attached to the GitHub release. Moving a release between
  tracks, rollout percentages and halting a rollout stay in the Play Console (P12).
- **Notice when the store listing drifts (spec R8, next step).** Not switched on. Planned: a
  read-only `play-listing` diff after every merge that touches `fastlane/` and once a day, which
  opens or updates an issue "Store listing differs" and closes it once both sides agree (issue
  #33). It needs the credential outside a manual run, so it waits for the owner's yes: with WIF
  the provider condition would also have to admit those runs (for example a third environment
  with a read-only service account that has only "View app information").
- **Pictures of the store listing, the rest.** `play-listing` compares and uploads icon, feature
  graphic and screenshots (see *Images* under [Set-up](#set-up-in-this-order)), but only when
  started by hand: a merge of new screenshots does not upload them by itself. The upload has run
  against Google Play (20 Dec 2026); what the reference does not say and that run did not show is
  marked UNVERIFIED there. TV and
  Wear pictures, the TV banner and a promo video are not handled (the app has none).
- **Price in the Play Console (spec 12.5 M7, issue #137).** The `play` variant is a paid app for
  €5, with no billing code in the app. Create the app as paid and set up the payments profile and
  the price before the first release in any track: an app once offered for free can never become
  paid. Testers in closed and open tests have to buy a paid app (only internal testing is free);
  this account needs no closed test (P12). The refund promise (on request up to one week after
  buying) is handled in the Play Console's order management. These facts come from research of
  14 December 2026; check them before creating the app.
- **F-Droid (possible, not planned).** It is not a channel of the project and is not
  advertised. Because F-Droid builds apps itself from the tag, it stays possible later. A build
  recipe would have to pass the version (`-PappVersion=…`, from the tag name), because the
  version is not written into `app/build.gradle.kts`.
- **Store texts and "What's new"** under `fastlane/metadata/android/` (spec R5) are not
  generated from the release notes; they are written by hand for each version, in every
  language (see *Release notes* under Google Play). The bundle workflow uses the GitHub release
  notes only with **notes from github**. What to enter by hand in the Play Console is in
  [play-console.md](play-console.md).
- **Follow-ups for the workflow:**
  - `play-bundle.yml` still installs and runs semantic-release in its build job (environment
    `release`) when a dry run is given a commit SHA instead of a release tag, to work out that
    commit's version; the key is decoded only after that step, on the same runner. A real upload
    builds only from a tag and runs no npm package. Moving that step into a job of its own, as in
    the release workflow, would close it.
  - Check the SHA-256 fingerprint of the signing certificate of the APK against
    `PLAY_UPLOAD_CERT_SHA256`, as the bundle workflow does, instead of only refusing the debug key.
