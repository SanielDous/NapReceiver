# Releasing

NapReceiver is released by the workflow `.github/workflows/release.yml` with
[semantic-release](https://semantic-release.gitbook.io/). Background and decisions: spec
sections 12.3 and 12.7, and issue #33.

**A GitHub release contains no app file.** It is the tag, the source code GitHub packs for every
tag, and the release notes. The finished app will be available only through Google Play
(decision of 12 December 2026, spec 12.3). The workflows for Play are prepared but not switched on:
they run only by hand and need the set-up in [Google Play](#google-play). Anybody can build the
app from the source (see the [README](../README.md#building)).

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
`napreceiver-foss-debug` for 14 days, for tests on devices. It is signed with the shared debug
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
  until the app is in a testing track of Google Play, not a way to distribute the app.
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

## Google Play

Three workflows connect the pipeline to the Play Console (spec 12.7, R6 to R9; issue #33). They
are prepared, not switched on: each runs **only when you start it by hand** (Actions → the
workflow → Run workflow, branch `main`), never on a push, a schedule or a pull request, and each
stops before doing anything when a setting it needs is missing, naming that setting.

| Workflow | What it does | Writes to Google Play? |
|---|---|---|
| **Play: check the connection** (`play-check.yml`) | Shows that the credential works, and lists the tracks with their releases (name, status, version codes), the uploaded version codes and the languages of the store listing. | No |
| **Play: store listing** (`play-listing.yml`) | Mode `diff` (default) compares title, short and full description of every language in `fastlane/metadata/android/` with the live listing and shows the differences in the run summary. Mode `apply` writes the fields that differ. | Only in mode `apply`, and only with **confirm** = `apply listing` |
| **Play: upload the app bundle** (`play-bundle.yml`) | Builds the signed App Bundle of the `play` variant from a release tag, checks it, and uploads it to a track as a release with "What's new". | Only with **dry run** switched off |

All three use the GitHub environment `release`, which admits only `main`, and run one at a time
(Google Play allows one open edit per account). Reading opens an edit, a draft copy of the app,
and deletes it again; nothing reaches Google Play until an edit is committed.

**Safe defaults of the bundle workflow.**

- **Dry run is on.** It builds, checks the bundle, reads Google Play, checks that the version code
  is free and higher than what the track serves, picks the release notes, and shows all of it in
  the summary. It uploads nothing and commits nothing.
- **Draft release.** With release status `draft` (default) the release waits in the Play Console
  until you roll it out there. `completed` rolls out at once to the testers of the track (or to
  everybody in production).
- **Held back from review.** The edit is committed with `changesNotSentForReview` unless you
  switch **send for review** on; the change then waits under Publishing overview until you send
  it. If Google answers that this app does not accept that (it can happen while the app is not
  published), the error says to run again with send for review on. (UNVERIFIED when exactly
  Google refuses it.)
- **Production** needs **confirm production** set to exactly `production <version>`, for example
  `production 0.4.1`.
- **Only reviewed code.** The tag must be in the history of `main`. A commit SHA of `main` is
  accepted only in a dry run that keeps nothing; its version is the one the release logic would
  give it (`.github/release/next-version.sh`), so its version code belongs to a coming release and
  must not leave the runner.
- **The bundle is checked before anything leaves the runner** (`.github/play/verify-bundle.sh`):
  package name `io.github.sanieldous.napreceiver`, versionName and versionCode from the tag
  (spec R3), not debuggable, signed with exactly one certificate, not a debug certificate, and
  that certificate's SHA-256 equals the variable `PLAY_UPLOAD_CERT_SHA256`.
- **The bundle is not kept**, like the APK of the release job (R4), except with **build only:
  keep the bundle** (see step G4): then it is a run artifact for one day, and the workflow does not
  contact Google Play at all.

**Release notes ("What's new")** come from
`fastlane/metadata/android/<language>/changelogs/<versionCode>.txt` on `main` (for example
`changelogs/401.txt` for 0.4.1), for every language that has such a file; at most 500 characters,
which the store check of pull requests also checks. If no language has one, the GitHub release
notes of the tag are used for `en-US`, as plain text, shortened to 500 characters. German users
then see the English text. Without either, the release has no notes (a warning says so).

### Settings in the environment `release`

All of them are set in Settings → Environments → `release`, not as repository secrets or
variables (a repository secret of the same name would be visible to every job).

| Name | Kind | Needed for | Value |
|---|---|---|---|
| `PLAY_UPLOAD_CERT_SHA256` | Variable | bundle | SHA-256 fingerprint of the upload certificate, with or without colons (step G1) |
| `PLAY_WIF_PROVIDER` | Variable | check, listing, bundle upload (preferred way) | `projects/<project number>/locations/global/workloadIdentityPools/github/providers/napreceiver` (step G7) |
| `PLAY_SERVICE_ACCOUNT` | Variable | as above | `play-publisher@<project id>.iam.gserviceaccount.com` (step G6) |
| `PLAY_SERVICE_ACCOUNT_JSON` | Secret | only instead of the two above | The JSON key of the service account (step G7, fallback) |
| `PLAY_UPLOAD_KEYSTORE_BASE64`, `PLAY_UPLOAD_KEYSTORE_PASSWORD`, `PLAY_UPLOAD_KEY_ALIAS`, `PLAY_UPLOAD_KEY_PASSWORD` | Secrets | bundle, only with a separate upload key (option B) | Like the `RELEASE_*` secrets of step 3, for the upload key |
| `RELEASE_KEYSTORE_BASE64` and the other three `RELEASE_*` | Secrets | bundle, when the release key is the upload key (option A) | Already set (step 3) |

The bundle workflow signs with the separate upload key when all four `PLAY_UPLOAD_*` secrets are
set, otherwise with the release key. If only some of the four are set, it stops and names the
missing ones instead of falling back. When both a Workload Identity provider and a JSON key are
set, it uses Workload Identity Federation and says that the key can be deleted.

### Set-up, in this order

Each step says what success looks like and what cannot be undone. The Play Console's menu names
were checked on Google's help pages on 16 December 2026; the console may word them differently.

**G0. Decide the upload key (spec R6, your decision).** Google Play signs the app for users with
its own app signing key; the bundle we upload is signed with an *upload key*. Two options:

- **A: the release key of step 1 is also the upload key.** No new key and no new secret. The
  bundle workflow uses the `RELEASE_*` secrets.
- **B: a separate upload key.** Create it like step 1 with its own alias, for example
  `napreceiver-upload` in `napreceiver-upload.jks`, back it up like step 2, and set the four
  `PLAY_UPLOAD_*` secrets like step 3 (`gh secret set PLAY_UPLOAD_KEYSTORE_BASE64 --env release`
  and so on). A leak of one key then does not touch the other.

Google recommends that the upload key and the app signing key differ; both options meet that,
because the app signing key is generated by Google. *Decide before step G4:* the first upload
registers the certificate it was signed with as the upload key. That can be changed later only
through an upload key reset on the Play app signing page of the Play Console ("Upload key
certificate" → Request upload key reset; the page is presumably under Test and release → App
integrity, UNVERIFIED), which Google has to approve. (That the first upload registers
the key is UNVERIFIED on Google's pages; it is how the reset page describes the upload key.)

**G1. Set the expected certificate.** The fingerprint of the chosen key:

```powershell
keytool -list -v -keystore napreceiver-release.jks -alias napreceiver | Select-String SHA256
gh variable set PLAY_UPLOAD_CERT_SHA256 --env release --body "AB:CD:...:EF"
```

(For option B, the upload keystore and its alias.) A fingerprint is not secret. *Success:*
`gh variable list --env release` shows it.

**G2. Paid app and price before any upload** (spec M7, [Play Console sheet](play-console.md),
sections 1 and 7). *Irreversible:* an app that was once offered for free can never become paid.
Set Paid and the price before step G4, also before an internal test.

**G3. A release tag.** The bundle is built from a release tag, so that its version code is the one
of a real release and is never used twice. Until now no release exists: set the base tag and the
switch (steps 5 and 6 above). The next push to `main` then creates `v0.1.0` (version code 100).
The GitHub release contains only the tag and the notes.

**G4. Build the first bundle.** Google requires the first bundle of a new app to be uploaded by
hand in the Play Console; the API works only on an app that has one. Actions → **Play: upload the
app bundle** → Run workflow, branch `main`: ref `v0.1.0`, tick **Build only: keep the bundle**.
This needs only the signing secrets and `PLAY_UPLOAD_CERT_SHA256`, no Google credential.
*Success:* the run is green, its log says "Bundle checked: io.github.sanieldous.napreceiver 0.1.0
(100), signed with the expected upload certificate", and the run has the artifact
`napreceiver-play-bundle` with `NapReceiver-0.1.0-play.aab` and its checksum. Download it, then
delete the artifact (the run page → Artifacts → the bin icon): the repository is public, so
anybody logged in to GitHub could download it until then.

**G5. Upload it by hand.** Play Console → the app → Test and release → Testing → Internal testing
→ Create new release. Accept Play app signing with a key generated by Google (the default), upload
the `.aab`, add release notes, and save; roll it out to internal testers if you like (internal
testers get a paid app for free). *Irreversible:*

- the package name `io.github.sanieldous.napreceiver` is fixed for good;
- version code 100 is used for good, even if the release is deleted (a version code can be used
  only once; Google's [versioning page](https://developer.android.com/studio/publish/versioning));
- the upload key is registered (G0).

*Success:* App bundle explorer lists version code 100, and Play app signing shows an upload key
certificate whose SHA-256 is `PLAY_UPLOAD_CERT_SHA256`.

**G6. Google Cloud project, APIs and service account.** In the [Google Cloud
console](https://console.cloud.google.com/), with the Google account of the developer account:

1. Create a project, for example `napreceiver-play`. Note its project ID and project number.
2. Enable the **Google Play Android Developer API** (`androidpublisher.googleapis.com`) and the
   **IAM Service Account Credentials API** (`iamcredentials.googleapis.com`), and, for Workload
   Identity Federation, the **Security Token Service API** (`sts.googleapis.com`). The token
   comes from the IAM Service Account Credentials API in both ways of G7.
3. Create a service account `play-publisher`, **with no roles in the project**. Its rights come
   from the Play Console (G8).

With the `gcloud` CLI (Cloud Shell in the browser has it):

```bash
PROJECT_ID=napreceiver-play
gcloud services enable androidpublisher.googleapis.com iamcredentials.googleapis.com sts.googleapis.com --project "$PROJECT_ID"
gcloud iam service-accounts create play-publisher --project "$PROJECT_ID" --display-name "Google Play publishing from GitHub Actions"
```

*Success:* the service account `play-publisher@napreceiver-play.iam.gserviceaccount.com` is listed
under IAM & Admin → Service accounts.

**G7. Let GitHub Actions use the service account.** Preferred: **Workload Identity Federation**
(WIF). GitHub gives each run a short-lived OIDC token; Google exchanges it for a one-hour access
token of the service account. No long-lived key exists anywhere. The condition admits only this
repository (by its numeric ID `1488315530`, which cannot be taken over by renaming), only jobs in
the environment `release`, and only on `main`:

```bash
PROJECT_ID=napreceiver-play
PROJECT_NUMBER=$(gcloud projects describe "$PROJECT_ID" --format='value(projectNumber)')
gcloud iam workload-identity-pools create github --project "$PROJECT_ID" --location global \
  --display-name "GitHub Actions"
gcloud iam workload-identity-pools providers create-oidc napreceiver --project "$PROJECT_ID" \
  --location global --workload-identity-pool github \
  --issuer-uri "https://token.actions.githubusercontent.com" \
  --attribute-mapping "google.subject=assertion.sub,attribute.repository_id=assertion.repository_id,attribute.environment=assertion.environment,attribute.ref=assertion.ref" \
  --attribute-condition "assertion.repository_id == '1488315530' && assertion.environment == 'release' && assertion.ref == 'refs/heads/main'"
gcloud iam service-accounts add-iam-policy-binding "play-publisher@$PROJECT_ID.iam.gserviceaccount.com" \
  --project "$PROJECT_ID" --role roles/iam.workloadIdentityUser \
  --member "principalSet://iam.googleapis.com/projects/$PROJECT_NUMBER/locations/global/workloadIdentityPools/github/attribute.repository_id/1488315530"
echo "projects/$PROJECT_NUMBER/locations/global/workloadIdentityPools/github/providers/napreceiver"
```

Then set the two variables (the last line printed the provider name):

```powershell
gh variable set PLAY_WIF_PROVIDER --env release --body "projects/123456789012/locations/global/workloadIdentityPools/github/providers/napreceiver"
gh variable set PLAY_SERVICE_ACCOUNT --env release --body "play-publisher@napreceiver-play.iam.gserviceaccount.com"
```

Pools, providers and IAM bindings can take up to five minutes to take effect (Google's auth
action, README). Whether the Play Developer API accepts a token obtained this way is not stated
on a Google Play page: it is the service account's own token, so it should, and others report it
working (UNVERIFIED until the first `play-check`).

Fallback, only if WIF does not work: a **JSON key**. Service accounts → `play-publisher` → Keys →
Add key → JSON. Then:

```bash
gcloud iam service-accounts add-iam-policy-binding "play-publisher@$PROJECT_ID.iam.gserviceaccount.com" \
  --project "$PROJECT_ID" --role roles/iam.serviceAccountTokenCreator \
  --member "serviceAccount:play-publisher@$PROJECT_ID.iam.gserviceaccount.com"
```

```powershell
Get-Content play-publisher-key.json -Raw | gh secret set PLAY_SERVICE_ACCOUNT_JSON --env release
```

Delete the downloaded file at once; keep no copy. The key does not expire by itself: if it ever
leaks, delete it in the Cloud console. If WIF works later, delete the key there and the secret
here.

**G8. Invite the service account in the Play Console.** Play Console (the developer account, not
the app) → Users and permissions → Invite new users → the e-mail address of the service account.
Leave the account permissions empty. Under App permissions add NapReceiver with only:

| Permission (Play Console name) | For |
|---|---|
| View app information (read-only) | `play-check`, `play-listing` diff, every run |
| Release apps to testing tracks | Uploads to `internal` and `alpha` |
| Manage store presence | `play-listing` apply. Note: Google's description of this permission also covers pricing; the workflows never touch the price, and the API they use has no field for the price of a paid app. |
| Release to production, exclude devices, and use Play App Signing | Only when production uploads from the pipeline are wanted; it can be added later |

Then Invite user. There is no Cloud console page to link any more ("You no longer need to link your
developer account to a Google Cloud Project", Google's getting-started page). *Success:* the
service account is listed under Users and permissions. A new service account sometimes needs time
before the API accepts it; reports speak of up to a day (UNVERIFIED, Google does not say). Until
then `play-check` answers HTTP 403 with a hint.

**G9. First `play-check`.** Actions → **Play: check the connection** → Run workflow, `main`.
*Success:* the summary says the credential works and shows the track `internal` with release
`0.1.0`, status as you left it in G5, version code 100. *Failures:* a missing setting is named
before anything runs; HTTP 403 → G6 to G8 (or wait); HTTP 404 → the app has no bundle yet (G5).

**G10. First `play-listing` diff.** Actions → **Play: store listing**, mode `diff`. It compares
the texts under `fastlane/metadata/android/` (see the [Play Console sheet](play-console.md)). *Success:*
a table per language and field (`same`, `changed`, `new`, `only in Google Play`) and a diff for
each change; nothing is changed. Where you typed texts into the console by hand, decide which side
is right: change the files in a pull request, or run mode `apply` with confirm `apply listing`
to write the repository's texts. Apply never empties a field and never touches a language that
has no folder in the repository; by default the change waits in the Play Console until you send
it for review.

**G11. First upload through the API.** After the next release tag (for example `v0.1.1`): **Play:
upload the app bundle** with ref `v0.1.1`, track `internal`, dry run on. Read the summary (version
code, release notes, the track before). Then the same with dry run off. *Success:* the internal
track shows a draft release `0.1.1`; roll it out in the Play Console. *Irreversible:* the version
code is used from the moment of the upload.

**G12. Later: closed test and production.** Track `alpha` is the closed test of G1 (spec 12.3;
testers of a paid app buy it). Production needs production access from Google after the closed
test, the permission of the last row in G8, and confirm production `production <version>`.

### Why our own script

The workflows talk to the [Play Developer API](https://developers.google.com/android-publisher)
with a small Python script on the standard library (`.github/play/play.py`, tested against fake
answers in `test_play.py`), and get the token from Google's own `google-github-actions/auth`,
pinned by commit. The alternatives were weighed (issue #33):

- **fastlane supply** (MIT): reads the same `fastlane/metadata` layout, but brings Ruby and a
  large tree of gems into the job that holds the upload key and the Play credential, and cannot be
  pinned by commit the way actions are.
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
works only on an app with a bundle uploaded through the Play Console),
[commit](https://developers.google.com/android-publisher/api-ref/rest/v3/edits/commit)
(`changesNotSentForReview`), [tracks](https://developers.google.com/android-publisher/tracks) and
[edits.tracks](https://developers.google.com/android-publisher/api-ref/rest/v3/edits.tracks)
(release status draft, inProgress, halted, completed),
[listings](https://developers.google.com/android-publisher/api-ref/rest/v3/edits.listings) and
[image types](https://developers.google.com/android-publisher/api-ref/rest/v3/AppImageType),
[permissions](https://support.google.com/googleplay/android-developer/answer/9844686),
[Play app signing](https://support.google.com/googleplay/android-developer/answer/9842756),
[versioning](https://developer.android.com/studio/publish/versioning),
[Workload Identity Federation](https://docs.cloud.google.com/iam/docs/workload-identity-federation-with-deployment-pipelines),
[google-github-actions/auth](https://github.com/google-github-actions/auth).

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

- **Google Play is prepared, not switched on (spec R6 to R9).** The workflows of
  [Google Play](#google-play) exist; nothing runs until the owner has done its set-up and starts
  a workflow by hand. The App Bundle is built again from the tag by `play-bundle.yml`; it is not
  attached to the GitHub release.
- **Notice when the store listing drifts (spec R8, next step).** Not switched on. Planned: a
  read-only `play-listing` diff after every merge that touches `fastlane/` and once a day, which
  opens or updates an issue "Store listing differs" and closes it once both sides agree (issue
  #33). It needs the credential outside a manual run, so it waits for the owner's yes: with WIF
  the provider condition would also have to admit those runs (for example a second environment
  with a read-only service account that has only "View app information").
- **Pictures of the store listing.** `play-listing` counts icon, feature graphic and phone
  screenshots in Google Play but does not upload pictures yet; the repository has none (R5).
- **Price in the Play Console (spec 12.5 M7, issue #137).** The `play` variant is a paid app for
  €5, with no billing code in the app. Create the app as paid and set up the payments profile and
  the price before the first release in any track, including the closed test: an app once
  offered for free can never become paid. Testers in closed and open tests have to buy a paid
  app (only internal testing is free), so the 12 testers of the required closed test buy it and
  can be refunded afterwards. The refund promise (on request up to one week after buying) is
  handled in the Play Console's order management. These facts come from research of
  14 December 2026; check them before creating the app.
- **Upload key for Play App Signing (open, for the owner).** Whether the release key from step 1
  becomes the upload key (option A) or a separate upload key is created (option B) is not
  decided; see step G0. The bundle workflow supports both.
- **F-Droid (possible, not planned).** It is not a channel of the project and is not
  advertised. Because F-Droid builds apps itself from the tag, it stays possible later. A build
  recipe would have to pass the version (`-PappVersion=…`, from the tag name), because the
  version is not written into `app/build.gradle.kts`.
- **Store texts and "What's new"** under `fastlane/metadata/android/` (spec R5) are not
  generated from the release notes. The bundle workflow falls back to the GitHub release notes
  when no `changelogs/<versionCode>.txt` exists. What to enter by hand in the Play Console is in
  [play-console.md](play-console.md).
- **Follow-ups for the workflow:**
  - Split the release job into a build-and-sign job with `contents: read` and a publish job
    without the key, so that no job holds the key and the right to push tags together.
  - Check the SHA-256 fingerprint of the signing certificate against a repository variable,
    instead of only refusing the debug key.
