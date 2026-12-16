# Releasing

NapReceiver is released by the workflow `.github/workflows/release.yml` with
[semantic-release](https://semantic-release.gitbook.io/). Background and decisions: spec
sections 12.3 and 12.7, and issue #33.

**A GitHub release contains no app file.** It is the tag, the source code GitHub packs for every
tag, and the release notes. The finished app will be available only through Google Play
(decision of 12 December 2026, spec 12.3); the workflows for Play do not exist yet. Anybody can
build the app from the source (see the [README](../README.md#building)).

## How it works

Pull requests are squash-merged, so their titles become the commits on `main`
(see [CONTRIBUTING.md](../CONTRIBUTING.md)). After every push to `main` the workflow:

1. Reads the commits since the last release tag and works out whether a new version is due.
2. If one is due, and only then: builds the `foss` release APK with that version, signs it with
   the release key and checks it (version, valid signature, not the debug key). This build is a
   gate: if it or its checks fail, no tag and no release are created. The APK is not uploaded,
   neither to the release nor as a run artifact, and is deleted from the runner.
3. Tags the commit (`v0.4.1`), and creates a GitHub release with the release notes.

Pushes without a release-relevant commit end after about half a minute and build nothing. The
debug build of every push to `main` stays in `ci.yml`. It is kept as the run artifact
`napreceiver-foss-debug` for 14 days, for tests on devices; the newest green CI run on `main`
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

## Safety: three things must be in place

The release job creates a tag and a release only when all three hold:

1. The four signing secrets are set in the environment `release`.
2. A release tag `vX.Y.Z` is in the history of `main`; at first the base tag `v0.0.0`. Tags
   that are not a plain version, such as `v1test`, do not count.
3. The repository variable `RELEASES_ENABLED` is `true`. This is the switch.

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

Note the SHA-256 fingerprint of the certificate. It identifies the key, for example in a later
check of the workflow (see [Not covered yet](#not-covered-yet)) or if the key is ever offered to
Google Play as the upload key:

```powershell
keytool -list -v -keystore napreceiver-release.jks -alias napreceiver | Select-String SHA256
```

### 2. Back the key up

Today the key signs only the gate build of the release job and the manual dry run; no APK signed
with it is published. It matters more if it is later used for Google Play (see
[Not covered yet](#not-covered-yet)): an upload key that is lost or leaked has to be reset
through Google. If it leaks, someone else can sign builds that look like yours.

- Store `napreceiver-release.jks` and its password in your password manager (as an attachment),
  and keep a second copy offline, for example on a USB stick in a drawer.
- Never commit the file. `.gitignore` excludes `*.jks`, `*.keystore` (except the debug key) and
  `*.b64`.
- Delete the Base64 file from step 3 once the secret is set.

### 3. Set the secrets

The signing secrets are secrets of the GitHub environment `release`, not repository secrets.
The environment admits only `main` (deployment branches: selected branch `main`) and needs no
approval. So only the release job on `main` and a manual dry run on `main` can read them; pull
requests and other branches cannot. Create the environment before the secrets: Settings →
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

Every run of the release job on `main` is recorded as a deployment to `release` (Settings →
Environments, and on the start page of the repository), also when it only writes a notice and
releases nothing.

### 4. Test the key with a manual dry run

Actions → Release → Run workflow, branch `main`. The manual run makes a dry run: it shows the
next version and the release notes, builds the release APK with that version, signs it with the
key from the secrets and checks the signature. It creates no tag and no release, and by default
it keeps nothing.

- To install the signed build on your own phone, tick **Keep the signed APK as a run artifact
  for 1 day** when you start the run. The APK and its checksum are then attached to the run as
  `napreceiver-release-dry-run` for one day. The repository is public, so anybody logged in to
  GitHub can download it during that day; that is why it is off by default. This is a stopgap
  until the Play workflows exist, not a way to distribute the app.
- The dry run computes a version only when a release is due. Without a `feat`, `fix` or `perf`
  since the last tag it builds nothing, so there is nothing to keep either.
- It signs only on `main`. A manual run on another branch builds unsigned and keeps nothing, so
  code that was not reviewed is never signed with the release key.
- Pull requests that change the release set-up run the same dry run, but outside the environment
  `release`: they see no signing secrets and never sign.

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

## When a release fails half way

The signed build and its checks run before anything is published. If they fail, there is no tag
and no release; fix the cause and push again or re-run the job.

semantic-release pushes the tag before it creates the GitHub release. If the run fails after
the tag (for example when GitHub does not accept the release), the tag exists without a
release, and a new run sees the tag and releases nothing.

1. Look at the failed run and fix the cause.
2. If a GitHub release for the tag exists in a half state, delete it (Releases → the release →
   Delete).
3. Delete the tag on GitHub and locally:
   ```powershell
   git push origin --delete v0.4.1
   git tag -d v0.4.1
   ```
4. Re-run the failed job (Actions → the run → Re-run failed jobs) or push the next commit to
   `main`. The release is then created again with the same version.

Do not move a tag once a version built from it has gone anywhere else, for example to Google
Play: a version number must always stand for the same code. A tag whose release was only
half created and never reached anyone may be deleted as above.

## Not covered yet

- **Google Play (spec R4, R6, issue #33).** The App Bundle of the `play` variant is not built
  yet, and it will not be attached to the GitHub release either. It comes with the Play
  workflows, which also decide how the bundle of a release gets to Play (for example built
  again from the tag).
- **Price in the Play Console (spec 12.5 M7, issue #137).** The `play` variant is a paid app for
  €5, with no billing code in the app. Create the app as paid and set up the payments profile and
  the price before the first release in any track, including the closed test: an app once
  offered for free can never become paid. Testers in closed and open tests have to buy a paid
  app (only internal testing is free), so the 12 testers of the required closed test buy it and
  can be refunded afterwards. The refund promise (on request up to one week after buying) is
  handled in the Play Console's order management. These facts come from research of
  14 December 2026; check them before creating the app.
- **Upload key for Play App Signing (open, for the owner).** Google Play signs the app for the
  users with its own app signing key; we sign the bundle we upload with an upload key. Whether
  the release key from step 1 becomes that upload key, or a separate upload key is created, is
  not decided. The release key may serve as the upload key only if the owner decides so.
- **F-Droid (possible, not planned).** It is not a channel of the project and is not
  advertised. Because F-Droid builds apps itself from the tag, it stays possible later. A build
  recipe would have to pass the version (`-PappVersion=…`, from the tag name), because the
  version is not written into `app/build.gradle.kts`.
- **Store texts and "What's new"** under `fastlane/metadata/android/` (spec R5) are not
  generated from the release notes. What to enter by hand in the Play Console is in
  [play-console.md](play-console.md).
- **Follow-ups for the workflow:**
  - Split the release job into a build-and-sign job with `contents: read` and a publish job
    without the key, so that no job holds the key and the right to push tags together.
  - Check the SHA-256 fingerprint of the signing certificate against a repository variable,
    instead of only refusing the debug key.
